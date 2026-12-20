package com.au12.siphon.trackers

import com.au12.siphon.AppLog
import com.au12.siphon.BuildConfig
import com.au12.siphon.Demo
import com.au12.siphon.SiphonApp
import com.au12.siphon.TokenStore
import com.au12.siphon.core.DeviceCode
import com.au12.siphon.core.TrackerClient
import com.au12.siphon.core.TrackerCredentials
import com.au12.siphon.core.TrackerEndpoints
import com.au12.siphon.core.TrackerException
import com.au12.siphon.core.TrackerKind
import com.au12.siphon.core.TrackerToken
import com.au12.siphon.core.WatchedItem
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Sends what you watch in Siphon (downloads and streams, offline watches once back online) to the trackers you
 * connect: Trakt, Simkl, AniList and MyAnimeList. Only watches made in Siphon; never anything from other apps.
 */
object TrackerSync {
    @Serializable
    data class Pending(val serverId: String, val ratingKey: String, val watchedAt: Long, val kinds: List<TrackerKind>)

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val app get() = SiphonApp.instance

    val client: TrackerClient by lazy {
        val demo = Demo.server
        if (demo != null) TrackerClient(TrackerCredentials("demo", "demo", "demo", "demo", "demo"), TrackerEndpoints.mock(demo))
        else TrackerClient(TrackerCredentials(BuildConfig.TRAKT_CLIENT_ID, BuildConfig.TRAKT_CLIENT_SECRET, BuildConfig.SIMKL_CLIENT_ID,
            BuildConfig.ANILIST_CLIENT_ID, BuildConfig.MAL_CLIENT_ID))
    }

    val tokens = MutableStateFlow<Map<TrackerKind, TrackerToken>>(emptyMap())
    /** The last thing that happened with each tracker, for Settings. */
    val status = MutableStateFlow<Map<TrackerKind, String>>(emptyMap())
    private var pending: List<Pending> = emptyList()
    private var loaded = false
    private var malVerifier: String? = null
    private val queueFile get() = File(app.filesDir, "tracker-queue.json")

    private fun load() {
        if (loaded) return
        loaded = true
        tokens.value = TrackerKind.entries.mapNotNull { k ->
            TokenStore.loadNamed(app, "tracker-${k.name}")?.let { runCatching { json.decodeFromString(TrackerToken.serializer(), it) }.getOrNull() }?.let { k to it }
        }.toMap()
        pending = runCatching { json.decodeFromString(ListSerializer(Pending.serializer()), queueFile.readText()) }.getOrDefault(emptyList())
    }

    fun available(kind: TrackerKind) = client.credentials.available(kind)
    fun connected(kind: TrackerKind): Boolean { load(); return tokens.value.containsKey(kind) }

    fun save(token: TrackerToken, kind: TrackerKind) {
        load()
        tokens.value = tokens.value + (kind to token)
        TokenStore.saveNamed(app, "tracker-${kind.name}", json.encodeToString(TrackerToken.serializer(), token))
        status.value = status.value + (kind to "Connected")
        AppLog.info("Trackers: connected ${kind.title}")
    }

    fun disconnect(kind: TrackerKind) {
        load()
        tokens.value = tokens.value - kind
        TokenStore.saveNamed(app, "tracker-${kind.name}", null)
        status.value = status.value - kind
        pending = pending.mapNotNull { p -> p.copy(kinds = p.kinds - kind).takeIf { it.kinds.isNotEmpty() } }
        persist()
    }

    /** Trakt and Simkl: polls until the person approves the code or it expires. */
    suspend fun waitForApproval(kind: TrackerKind, code: DeviceCode) {
        val deadline = System.currentTimeMillis() + code.expiresIn * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(maxOf(1, code.interval) * 1000L)
            try { save(client.pollDevice(kind, code), kind); return } catch (e: TrackerException.Pending) { continue }
        }
        throw TrackerException.Expired
    }

    /** MyAnimeList: the sign-in page; [handleCallback] finishes it when siphon://mal comes back. */
    fun malSignInUrl(): String? {
        val chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        val verifier = (1..64).map { chars.random() }.joinToString("")
        malVerifier = verifier
        return client.malAuthorizeUrl(verifier)
    }

    suspend fun handleCallback(url: String) {
        val uri = android.net.Uri.parse(url)
        if (uri.scheme != "siphon" || uri.host != "mal") return
        val code = uri.getQueryParameter("code") ?: return
        val verifier = malVerifier ?: return
        malVerifier = null
        try { save(client.malExchange(code, verifier), TrackerKind.MAL) } catch (e: Exception) { status.value = status.value + (TrackerKind.MAL to (e.message ?: "Sign-in failed")) }
    }

    /** Something was finished in Siphon. Sent now if the trackers and the server are reachable, otherwise later. */
    fun watched(serverId: String, ratingKey: String, atMillis: Long = System.currentTimeMillis()) {
        load()
        val kinds = TrackerKind.entries.filter { tokens.value.containsKey(it) }
        if (kinds.isEmpty() || pending.any { it.serverId == serverId && it.ratingKey == ratingKey }) return
        pending = pending + Pending(serverId, ratingKey, atMillis / 1000, kinds)
        persist()
        app.scope.launch { flush() }
    }

    suspend fun flush() = lock.withLock {
        load()
        for (p in pending.toList()) {
            val server = app.session.client(p.serverId) ?: continue
            val item = runCatching { server.metadata(p.ratingKey) }.getOrNull() ?: continue
            val show = item.grandparentRatingKey?.let { k -> runCatching { server.metadata(k) }.getOrNull() }
            val w = WatchedItem.of(item, show, p.watchedAt)
            var left = p.kinds
            for (kind in p.kinds) {
                val token = tokens.value[kind] ?: run { left = left - kind; null } ?: continue
                try {
                    client.send(w, kind, token)
                    left = left - kind
                    status.value = status.value + (kind to "Sent ${listOfNotNull(w.showTitle, w.title).joinToString(" · ")}")
                    AppLog.info("Trackers: ${kind.title} has ${item.title}")
                } catch (e: TrackerException.NotFound) {
                    left = left - kind
                    status.value = status.value + (kind to "${kind.title} doesn't know ${w.showTitle ?: w.title}")
                    AppLog.info("Trackers: ${kind.title} doesn't know ${w.showTitle ?: w.title}")
                } catch (e: TrackerException.Denied) {
                    status.value = status.value + (kind to "Sign in to ${kind.title} again")
                    AppLog.error("Trackers: ${kind.title} refused the sign-in")
                } catch (e: Exception) {
                    status.value = status.value + (kind to "Waiting to send: ${e.message}")
                }
            }
            pending = pending.mapNotNull { q -> if (q == p) p.copy(kinds = left).takeIf { left.isNotEmpty() } else q }
        }
        persist()
    }

    private fun persist() {
        runCatching {
            val tmp = File(queueFile.parentFile, "tracker-queue.json.tmp")
            tmp.writeText(json.encodeToString(ListSerializer(Pending.serializer()), pending))
            if (!tmp.renameTo(queueFile)) { queueFile.delete(); tmp.renameTo(queueFile) }
        }
    }

    // Last, so every property above is set: the saved sign-ins and queue load on first use.
    init { load() }
}
