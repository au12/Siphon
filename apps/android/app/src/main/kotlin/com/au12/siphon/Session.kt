package com.au12.siphon

import android.content.Context
import com.au12.siphon.core.ConnectionPicker
import com.au12.siphon.core.NetworkPolicy
import com.au12.siphon.core.PlexAccount
import com.au12.siphon.core.PlexDirectory
import com.au12.siphon.core.PlexException
import com.au12.siphon.core.PlexHomeUser
import com.au12.siphon.core.PlexHttp
import com.au12.siphon.core.PlexPin
import com.au12.siphon.core.PlexServer
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.core.PlexServerInfo
import com.au12.siphon.core.PlexTv
import com.au12.siphon.core.ServerCaps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** Sign-in, the account's servers and the connection to the chosen one. */
class Session(private val context: Context, private val prefs: Prefs) {
    enum class Phase { LOADING, SIGNED_OUT, SIGNED_IN }
    sealed class Link {
        object Idle : Link()
        object Connecting : Link()
        object Online : Link()
        data class Offline(val why: String) : Link()
    }

    data class State(
        val phase: Phase = Phase.LOADING,
        val account: PlexAccount? = null,
        val servers: List<PlexServer> = emptyList(),
        val serverId: String? = null,
        val link: Link = Link.Idle,
        val info: PlexServerInfo? = null,
        val hevcEncoding: Boolean? = null,
        val client: PlexServerClient? = null,
        val sections: List<PlexDirectory> = emptyList(),
        /** The people in the account's Plex Home; empty when there's no Home. */
        val homeUsers: List<PlexHomeUser> = emptyList(),
    ) {
        val server: PlexServer? get() = servers.firstOrNull { it.id == serverId } ?: servers.firstOrNull()
        val isOnline: Boolean get() = link == Link.Online
        val downloadsAllowed: Boolean get() = server?.owned == true || info?.allowSync != false
        val canConvert: Boolean get() = (account?.hasPlexPass ?: false) && downloadsAllowed
        val serverCaps: ServerCaps get() = ServerCaps(canConvert, hevcEncoding)
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val http by lazy { PlexHttp(DeviceInfo.clientInfo(context, prefs)) }
    val tv get() = Demo.server?.let { PlexTv(http, it, it) } ?: PlexTv(http)
    private var token: String? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val clients = java.util.concurrent.ConcurrentHashMap<String, Pair<PlexServerClient, Long>>()
    private val connecting = HashMap<String, CompletableDeferred<PlexServerClient?>>()
    private val mutex = Mutex()

    private fun update(change: (State) -> State) { _state.value = change(_state.value) }

    suspend fun start() {
        token = TokenStore.load(context)
        if (token == null) { update { it.copy(phase = Phase.SIGNED_OUT) }; return }
        val account = prefs.string("account")?.let { runCatching { json.decodeFromString(PlexAccount.serializer(), it) }.getOrNull() }
        val servers = prefs.string("servers")?.let { runCatching { json.decodeFromString(ListSerializer(PlexServer.serializer()), it) }.getOrNull() } ?: emptyList()
        update { it.copy(phase = Phase.SIGNED_IN, account = account, servers = servers, serverId = prefs.string("serverId")) }
        refresh()
    }

    /** Screenshots and end-to-end runs against mock/server.py sign in by themselves. */
    suspend fun ensureDemoSignIn() {
        if (token != null) return
        // The emulator can take a moment to reach the mock server on the first launch.
        repeat(10) { attempt ->
            if (runCatching { complete("mock-token") }.onFailure { if (attempt == 9) AppLog.error("Demo sign-in failed: ${it.message}") }.isSuccess) return
            kotlinx.coroutines.delay(1500)
        }
    }

    suspend fun createPin(strong: Boolean): PlexPin = tv.createPin(strong)

    /** Native sign-in: email or username and password, plus the authenticator code when Plex asks for one. */
    suspend fun signIn(login: String, password: String, code: String?) {
        complete(tv.signIn(login.trim(), password, code))
    }
    suspend fun waitForToken(pin: PlexPin) = tv.waitForToken(pin)

    suspend fun complete(token: String) {
        val account = tv.account(token)
        TokenStore.save(context, token)
        this.token = token
        prefs.set("account", json.encodeToString(PlexAccount.serializer(), account))
        update { it.copy(account = account, phase = Phase.SIGNED_IN) }
        AppLog.info("Signed in as ${account.username}, Plex Pass: ${account.hasPlexPass}")
        refresh()
    }

    fun signOut() {
        TokenStore.clear(context)
        TokenStore.saveHome(context, null)
        token = null
        clients.clear()
        prefs.remove("account"); prefs.remove("servers"); prefs.remove("serverId")
        // The next account shouldn't see this one's library: drop saved library answers, screens and artwork.
        com.au12.siphon.core.PlexCache.store?.removeAll()
        com.au12.siphon.ui.ScreenMemory.clear()
        runCatching { coil3.SingletonImageLoader.get(context).let { it.memoryCache?.clear(); it.diskCache?.clear() } }
        _state.value = State(phase = Phase.SIGNED_OUT)
    }

    private val refreshLock = Mutex()
    @Volatile private var refreshedAt = 0L

    private fun recentlyRefreshed() = _state.value.link == Link.Online && System.currentTimeMillis() - refreshedAt < 20_000

    /**
     * Re-reads the account and servers, then connects. Overlapping calls (the app's start and its first ON_START both
     * ask) run one at a time, and one that finds a refresh finished in the last 20 seconds stops there unless [force].
     */
    suspend fun refresh(force: Boolean = false) {
        if (!force && recentlyRefreshed()) return
        refreshLock.withLock {
            if (!force && recentlyRefreshed()) return
            refreshNow()
        }
    }

    private suspend fun refreshNow() {
        val token = token ?: return
        try {
            val account = tv.account(token)
            val servers = tv.servers(token)
            var serverId = _state.value.serverId
            if (serverId == null || servers.none { it.id == serverId }) serverId = servers.firstOrNull { it.owned }?.id ?: servers.firstOrNull()?.id
            serverId?.let { prefs.set("serverId", it) }
            prefs.set("account", json.encodeToString(PlexAccount.serializer(), account))
            prefs.set("servers", json.encodeToString(ListSerializer(PlexServer.serializer()), servers))
            update { it.copy(account = account, servers = servers, serverId = serverId) }
        } catch (e: PlexException.Unauthorized) {
            update { it.copy(link = Link.Offline("Your Plex sign-in has expired. Sign in again in Settings.")) }
            return
        } catch (e: Exception) {
            AppLog.info("Couldn't refresh servers: ${e.message}")
        }
        connect()
    }

    suspend fun select(id: String) {
        prefs.set("serverId", id)
        update { it.copy(serverId = id, client = null, info = null, hevcEncoding = null, sections = emptyList()) }
        connect()
    }

    suspend fun connect() {
        val server = _state.value.server ?: run { update { it.copy(link = Link.Offline("No Plex server on this account.")) }; return }
        update { it.copy(link = Link.Connecting) }
        val c = client(server.id, fresh = true)
        if (c == null) {
            update { it.copy(client = null, link = Link.Offline("${server.name} isn't reachable from this network right now.")) }
            return
        }
        val sections = runCatching { c.sections() }.getOrDefault(emptyList()).filter { it.type == "movie" || it.type == "show" || (com.au12.siphon.ui.Features.music && it.type == "artist") }
        val info = runCatching { c.info() }.getOrNull()
        val hevc = if (server.owned) c.hevcEncoding() else null
        update { it.copy(client = c, link = Link.Online, sections = sections, info = info, hevcEncoding = hevc) }
        refreshedAt = System.currentTimeMillis()
        AppLog.info("Connected to ${server.name} (downloads allowed: ${info?.allowSync})")
    }

    /** A working connection to any of the account's servers, reused for ten minutes. */
    suspend fun client(serverId: String, fresh: Boolean = false): PlexServerClient? {
        val waiter: CompletableDeferred<PlexServerClient?>
        val mine: Boolean
        mutex.withLock {
            val cached = clients[serverId]
            if (!fresh && cached != null && System.currentTimeMillis() - cached.second < 600_000) return cached.first
            val running = connecting[serverId]
            if (running != null) { waiter = running; mine = false } else { waiter = CompletableDeferred(); connecting[serverId] = waiter; mine = true }
        }
        if (!mine) return waiter.await()
        val server = _state.value.servers.firstOrNull { it.id == serverId }
        val result = server?.let { s -> ConnectionPicker.pick(s, http)?.let { PlexServerClient(it, s.accessToken, http, cacheScope = s.id) } }
        mutex.withLock {
            connecting.remove(serverId)
            if (result != null) clients[serverId] = result to System.currentTimeMillis() else clients.remove(serverId)
        }
        waiter.complete(result)
        return result
    }

    fun forget(serverId: String) { clients.remove(serverId) }

    // Plex Home

    suspend fun loadHomeUsers() {
        val base = TokenStore.loadHome(context) ?: token ?: return
        val users = runCatching { tv.homeUsers(base) }.getOrDefault(emptyList())
        update { it.copy(homeUsers = users) }
    }

    /** Switches to another person in the Plex Home. Downloads stay; each syncs its watch state as the profile that made it. */
    suspend fun switchUser(user: PlexHomeUser, pin: String?) {
        val current = token ?: return
        val base = TokenStore.loadHome(context) ?: current
        val newToken = tv.switchUser(user.uuid, pin, base)
        if (TokenStore.loadHome(context) == null) TokenStore.saveHome(context, current)
        TokenStore.save(context, newToken)
        token = newToken
        clients.clear()
        val account = tv.account(newToken)
        prefs.set("account", json.encodeToString(PlexAccount.serializer(), account))
        update { it.copy(account = account, client = null, sections = emptyList()) }
        AppLog.info("Switched to the Plex Home profile ${user.title}")
        refresh(force = true)
    }

    /** "lan" when the connection is on the home network (also plex.direct names that carry a private address). */
    fun location(client: PlexServerClient): String {
        val host = runCatching { java.net.URI(client.base).host }.getOrNull() ?: return "wan"
        if (NetworkPolicy.isPrivate(host)) return "lan"
        if (host.endsWith(".plex.direct")) {
            val ip = host.substringBefore('.').replace('-', '.')
            if (NetworkPolicy.isPrivate(ip)) return "lan"
        }
        return "wan"
    }

    fun imageUrl(path: String?, width: Int, height: Int): String? {
        if (path.isNullOrEmpty()) return null
        if (path.startsWith("http")) return path
        return _state.value.client?.imageUrl(path, width, height)
    }

    val imageToken: String? get() = _state.value.client?.token
}
