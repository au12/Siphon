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
import com.au12.siphon.core.PlexCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Sign-in, the account's servers and the connection to the chosen one.
 *
 * Screens read through [State.library], which is there as soon as someone is signed in: with a connection it asks the
 * server, without one it answers from what's saved on the device. [State.client] is only there while the server answers.
 * Connecting and refreshing run in the session's own scope, never a screen's, so a screen closing can't cancel them.
 */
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
        /** Movie, TV and music libraries of the chosen server, from the device first. */
        val sections: List<PlexDirectory> = emptyList(),
        /** The people in the account's Plex Home; empty when there's no Home. */
        val homeUsers: List<PlexHomeUser> = emptyList(),
        /** plex.tv no longer accepts the saved sign-in. Everything saved still works. */
        val needsSignIn: Boolean = false,
        /** For reading the library: the server when it answers, otherwise what's saved on the device. */
        val library: PlexServerClient? = null,
    ) {
        val server: PlexServer? get() = servers.firstOrNull { it.id == serverId } ?: servers.firstOrNull()
        val isOnline: Boolean get() = client != null
        val downloadsAllowed: Boolean get() = server?.owned == true || info?.allowSync != false
        val canConvert: Boolean get() = (account?.hasPlexPass ?: false) && downloadsAllowed
        val serverCaps: ServerCaps get() = ServerCaps(canConvert, hevcEncoding)

        /** Keeps each server's and each profile's saved library apart. */
        fun scope(serverId: String) = "$serverId|${account?.id ?: 0}"
        val scope: String get() = scope(server?.id ?: "")

        /** Changes when a screen should read the library again: another server or profile, or the connection coming or going. */
        val readKey: String get() = "${if (phase == Phase.SIGNED_IN) scope else ""}|$isOnline"
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    val http by lazy { PlexHttp(DeviceInfo.clientInfo(context, prefs)) }
    val tv get() = Demo.server?.let { PlexTv(http, it, it) } ?: PlexTv(http)
    /** Called each time a server connection comes up (after being down, or to a different server). */
    var onConnect: () -> Unit = {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var token: String? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val clients = java.util.concurrent.ConcurrentHashMap<String, Pair<PlexServerClient, Long>>()
    private val connecting = java.util.concurrent.ConcurrentHashMap<String, Deferred<PlexServerClient?>>()
    private val mutex = Mutex()

    /** Goes up on sign-out, a change of profile and a change of server, so work under way for the old one is dropped. */
    @Volatile private var epoch = 0
    private var refreshing: Deferred<Unit>? = null
    private var connectingNow: Deferred<Unit>? = null
    private var refreshedAt = 0L
    private var failedAt = 0L

    @Synchronized
    private fun update(change: (State) -> State) {
        val s = change(_state.value)
        val server = s.server
        val library = when {
            s.phase != Phase.SIGNED_IN || server == null -> null
            s.client != null -> s.client
            // The address that worked last time names artwork saved on the device; nothing is asked of it.
            else -> s.library?.takeIf { it.offline && it.cacheScope == s.scope && it.token == server.accessToken }
                ?: PlexServerClient(address(server.id) ?: server.connections.firstOrNull() ?: "http://127.0.0.1:32400", server.accessToken, http,
                    cacheScope = s.scope, offline = true)
        }
        _state.value = s.copy(library = library)
    }

    private fun address(serverId: String) = prefs.string("address.$serverId")

    suspend fun start() {
        // UI runs of the sign-in screen start signed out, whatever an earlier run left behind.
        if (Demo.signInForm) TokenStore.clear(context)
        token = TokenStore.load(context)
        if (token == null) { update { it.copy(phase = Phase.SIGNED_OUT) }; return }
        val account = prefs.string("account")?.let { runCatching { json.decodeFromString(PlexAccount.serializer(), it) }.getOrNull() }
        val servers = prefs.string("servers")?.let { runCatching { json.decodeFromString(ListSerializer(PlexServer.serializer()), it) }.getOrNull() } ?: emptyList()
        update { it.copy(phase = Phase.SIGNED_IN, account = account, servers = servers, serverId = prefs.string("serverId")) }
        loadSavedSections()
        refreshSoon()
    }

    /** Screenshots and end-to-end runs against mock/server.py sign in by themselves. */
    suspend fun ensureDemoSignIn() {
        if (token != null || Demo.signInForm) return
        // The emulator can take a moment to reach the mock server on the first launch.
        repeat(10) { attempt ->
            if (runCatching { complete("mock-token") }.onFailure { if (attempt == 9) AppLog.error("Demo sign-in failed: ${it.message}") }.isSuccess) return
            delay(1500)
        }
    }

    // Sign-in

    suspend fun createPin(strong: Boolean): PlexPin = tv.createPin(strong)

    /**
     * Native sign-in: email or username and password, plus the authenticator code when Plex asks for one. It runs in the
     * session's scope: once Plex has said yes, a screen going away can't leave it half done.
     */
    suspend fun signIn(login: String, password: String, code: String?) =
        scope.async { complete(tv.signIn(login.trim(), password, code)) }.await()

    suspend fun waitForToken(pin: PlexPin) = tv.waitForToken(pin)

    /** Signed in: keeps the token, opens the app, and finds the servers on the session's own time. */
    suspend fun complete(token: String) = scope.async {
        val account = accountPatiently(token)
        TokenStore.save(context, token)
        drop()
        this@Session.token = token
        val same = _state.value.account?.id == account.id
        if (!same) prefs.remove("serverId")
        update {
            it.copy(account = account, phase = Phase.SIGNED_IN, needsSignIn = false, link = Link.Connecting,
                servers = if (same) it.servers else emptyList(), serverId = if (same) it.serverId else null, sections = if (same) it.sections else emptyList())
        }
        save()
        AppLog.info("Signed in, Plex Pass: ${account.hasPlexPass}")
        refreshSoon()
    }.await()

    /** Plex has already accepted the sign-in, so a hiccup now is worth a few more tries before giving up. */
    private suspend fun accountPatiently(token: String): PlexAccount {
        for (wait in listOf(1000L, 3000L)) {
            try {
                return tv.account(token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PlexException.Unauthorized) {
                throw e
            } catch (e: Exception) {
                AppLog.info("Reading the account failed, trying again: ${e.message}")
                delay(wait)
            }
        }
        return tv.account(token)
    }

    /** Asks plex.tv whether the saved sign-in still works; null when there's none. */
    suspend fun checkAccount(): PlexAccount? = token?.let { tv.account(it) }

    private fun save() {
        val s = _state.value
        s.account?.let { prefs.set("account", json.encodeToString(PlexAccount.serializer(), it)) }
        prefs.set("servers", json.encodeToString(ListSerializer(PlexServer.serializer()), s.servers))
        s.serverId?.let { prefs.set("serverId", it) }
    }

    fun signOut() {
        drop()
        TokenStore.clear(context)
        TokenStore.saveHome(context, null)
        token = null
        _state.value.servers.forEach { prefs.remove("address.${it.id}") }
        prefs.remove("account"); prefs.remove("servers"); prefs.remove("serverId")
        // The next account shouldn't see this one's library: drop saved library answers, screens and artwork.
        com.au12.siphon.core.PlexCache.store?.removeAll()
        com.au12.siphon.ui.ScreenMemory.clear()
        runCatching { coil3.SingletonImageLoader.get(context).let { it.memoryCache?.clear(); it.diskCache?.clear() } }
        update { State(phase = Phase.SIGNED_OUT) }
    }

    /** Lets go of the connection and anything still under way for it. */
    private fun drop() {
        epoch++
        refreshing = null; connectingNow = null; refreshedAt = 0
        clients.clear()
        connecting.clear()
        update { it.copy(client = null, info = null, hevcEncoding = null) }
    }

    // Servers

    /** Starts a refresh without waiting for it. */
    fun refreshSoon() { scope.launch { refresh(force = true) } }

    /**
     * Re-reads the account and server list and checks the connection. The saved server is tried at once, without waiting
     * for plex.tv, so home still opens when plex.tv is slow or down. Callers share one refresh.
     */
    suspend fun refresh(force: Boolean = false) {
        if (token == null) return
        refreshing?.takeIf { it.isActive }?.let { it.join(); return }
        // The app's start and its first ON_START both ask; one refresh is enough.
        if (!force && _state.value.isOnline && System.currentTimeMillis() - refreshedAt < 20_000) return
        refreshedAt = System.currentTimeMillis()
        val task = scope.async { refreshNow() }
        refreshing = task
        task.join()
    }

    private suspend fun refreshNow() {
        val token = token ?: return
        val mine = epoch
        val before = _state.value.server
        val early = if (before == null) null else scope.launch { connect() }
        try {
            val (account, servers) = coroutineScope {
                val a = async { tv.account(token) }
                val s = async { tv.servers(token) }
                a.await() to s.await()
            }
            if (epoch != mine) return
            var serverId = _state.value.serverId
            if (serverId == null || servers.none { it.id == serverId }) serverId = servers.firstOrNull { it.owned }?.id ?: servers.firstOrNull()?.id
            update { it.copy(account = account, servers = servers, serverId = serverId, needsSignIn = false) }
            save()
            early?.join()
            if (epoch != mine) return
            // New addresses or a new access token for the server: connect again. Otherwise what's up stays up.
            val now = _state.value.server
            if (!_state.value.isOnline || now?.id != before?.id || now?.accessToken != before?.accessToken) connect()
        } catch (e: CancellationException) {
            throw e
        } catch (e: PlexException.Unauthorized) {
            if (epoch != mine) return
            AppLog.error("plex.tv no longer accepts the sign-in")
            update { it.copy(needsSignIn = true) }
            early?.join()
            if (_state.value.servers.isEmpty()) update { it.copy(link = Link.Offline("Your Plex sign-in has expired. Sign in again.")) }
        } catch (e: Exception) {
            AppLog.info("Couldn't refresh servers: ${e.message}")
            early?.join()
            if (epoch == mine && _state.value.servers.isEmpty()) update { it.copy(link = Link.Offline("Couldn't get your servers from plex.tv. ${e.message ?: ""}")) }
        }
    }

    suspend fun select(id: String) = scope.async {
        epoch++
        refreshing = null; connectingNow = null
        prefs.set("serverId", id)
        update { it.copy(serverId = id, client = null, info = null, hevcEncoding = null, sections = emptyList(), link = Link.Connecting) }
        loadSavedSections()
        connect()
    }.await()

    /** Someone asked: show that Siphon is trying. */
    fun retry() {
        update { it.copy(link = if (it.isOnline) it.link else Link.Connecting) }
        refreshSoon()
    }

    /** Finds the server, or checks it's still there. A working connection stays in use while it's checked. */
    suspend fun connect() {
        connectingNow?.takeIf { it.isActive }?.let { it.join(); return }
        val task = scope.async { connectNow() }
        connectingNow = task
        task.join()
    }

    private suspend fun connectNow() {
        val server = _state.value.server ?: run { update { it.copy(link = Link.Offline("There's no Plex server on this account.")) }; return }
        val mine = epoch
        val was = _state.value.client
        if (_state.value.link == Link.Idle) update { it.copy(link = Link.Connecting) }
        val found = client(server.id, fresh = true)
        if (epoch != mine) return
        if (found == null) {
            update { it.copy(client = null, link = Link.Offline("${server.name} isn't reachable from this network right now.")) }
            return
        }
        val same = was?.base == found.base && was.token == found.token
        update { it.copy(client = if (same) it.client else found, link = Link.Online) }
        if (same) return
        prefs.set("address.${server.id}", found.base)
        runCatching { found.sections() }.onSuccess { list -> if (epoch == mine) update { it.copy(sections = list.filter(::shown)) } }
        val info = runCatching { found.info() }.getOrNull()
        val hevc = if (server.owned) found.hevcEncoding() else null
        if (epoch != mine) return
        update { it.copy(info = info, hevcEncoding = hevc) }
        AppLog.info("Connected to the server ${if (ConnectionPicker.isLocal(found.base)) "at home" else "remotely"} (downloads allowed: ${info?.allowSync})")
        onConnect()
    }

    /** A library read failed: the connection may be gone. Checks it, at most every ten seconds. */
    fun readFailed(e: Throwable) {
        if (e !is PlexException.Unreachable || System.currentTimeMillis() - failedAt < 10_000) return
        failedAt = System.currentTimeMillis()
        scope.launch { connect() }
    }

    private fun shown(d: PlexDirectory) = d.type == "movie" || d.type == "show" || (com.au12.siphon.ui.Features.music && d.type == "artist")

    /** The libraries as they were last time, so the app opens complete without waiting. */
    private suspend fun loadSavedSections() {
        val library = _state.value.library ?: return
        val saved = runCatching { withContext(Dispatchers.IO + PlexCache.CacheOnly) { library.sections() } }.getOrNull() ?: return
        update { if (it.sections.isEmpty()) it.copy(sections = saved.filter(::shown)) else it }
    }

    /** A working connection to any of the account's servers, reused for ten minutes. */
    suspend fun client(serverId: String, fresh: Boolean = false): PlexServerClient? {
        val task = mutex.withLock {
            val cached = clients[serverId]
            if (!fresh && cached != null && System.currentTimeMillis() - cached.second < 600_000) return cached.first
            connecting[serverId]?.takeIf { it.isActive } ?: run {
                val s = _state.value
                val server = s.servers.firstOrNull { it.id == serverId } ?: return null
                val last = address(serverId)
                val mine = epoch
                scope.async {
                    val found = ConnectionPicker.pick(server, http, preferred = last)?.let { PlexServerClient(it, server.accessToken, http, cacheScope = s.scope(serverId)) }
                    if (epoch != mine) return@async null
                    if (found != null) clients[serverId] = found to System.currentTimeMillis() else clients.remove(serverId)
                    found
                }.also { connecting[serverId] = it }
            }
        }
        return task.await()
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
        val account = tv.account(newToken)
        if (TokenStore.loadHome(context) == null) TokenStore.saveHome(context, current)
        TokenStore.save(context, newToken)
        drop()
        token = newToken
        // Each profile has its own access to the server; the old one's mustn't be used for it.
        update { it.copy(account = account, servers = emptyList(), sections = emptyList(), link = Link.Connecting) }
        save()
        AppLog.info("Switched to another Plex Home profile")
        refreshSoon()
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

    /** Artwork by its path on the server. Without a connection it's found among what's saved on the device. */
    fun imageUrl(path: String?, width: Int, height: Int): String? {
        if (path.isNullOrEmpty()) return null
        if (path.startsWith("http")) return path
        return _state.value.library?.imageUrl(path, width, height)
    }

    fun poster(path: String?) = imageUrl(path, 360, 540)
    fun still(path: String?) = imageUrl(path, 640, 360)
    fun backdrop(path: String?) = imageUrl(path, 1280, 720)
    fun cover(path: String?) = imageUrl(path, 500, 500)

    val imageToken: String? get() = _state.value.library?.token
}
