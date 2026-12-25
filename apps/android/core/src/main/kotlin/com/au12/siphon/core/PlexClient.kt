package com.au12.siphon.core

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Who we are to Plex, sent on every request as X-Plex-* headers. */
data class ClientInfo(
    val version: String, val identifier: String, val platform: String, val platformVersion: String,
    val device: String, val deviceName: String, val product: String = "Siphon",
) {
    val headers: Map<String, String>
        get() = mapOf(
            "X-Plex-Product" to product, "X-Plex-Version" to version, "X-Plex-Client-Identifier" to identifier,
            "X-Plex-Platform" to platform, "X-Plex-Platform-Version" to platformVersion, "X-Plex-Device" to device,
            "X-Plex-Device-Name" to deviceName, "X-Plex-Model" to device, "X-Plex-Provides" to "player", "Accept" to "application/json",
        )
}

sealed class PlexException(message: String) : Exception(message) {
    object Unauthorized : PlexException("Plex didn't accept the sign-in. Sign in again in Settings.")
    object Forbidden : PlexException("This Plex account isn't allowed to do that on this server.")
    object NotFound : PlexException("Plex couldn't find that item. It may have been removed from the library.")
    class Http(val code: Int) : PlexException("Plex answered with an error ($code).")
    class Unreachable(why: String) : PlexException("Couldn't reach Plex: $why")
    object BadResponse : PlexException("Plex sent an answer Siphon couldn't read.")
    object PinExpired : PlexException("The sign-in code expired. Try again.")
    /** A protected Plex Home profile refused the PIN. */
    object WrongPin : PlexException("That PIN isn't right for this profile.")
    /** Sign-in: the account uses two-step verification and needs the code from its authenticator app. */
    object VerificationRequired : PlexException("Enter the 6-digit code from your authenticator app.")
    /** Sign-in: the email, username, password or code wasn't right. */
    class BadCredentials(why: String) : PlexException(why)
    /** Plex is refusing for a while after too many tries. */
    object TooManyTries : PlexException("Plex has paused sign-ins after too many tries. Wait a few minutes and try again.")
    /** The server won't stream this (for example remote streaming without the owner's Plex Pass or Remote Watch Pass). */
    class StreamRefused(why: String) : PlexException("The server won't stream this: $why")
    /** A device-only read found nothing saved (see `PlexCache`). */
    object CacheMiss : PlexException("This isn't saved on this device yet.")
}

suspend fun Call.await(): Response = suspendCancellableCoroutine { cont: CancellableContinuation<Response> ->
    cont.invokeOnCancellation { runCatching { cancel() } }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(e) }
        override fun onResponse(call: Call, response: Response) { cont.resume(response) }
    })
}

/** OkHttp with Plex headers, the plain-http policy and plain-words errors. */
class PlexHttp(val client: ClientInfo, val ok: OkHttpClient = defaultClient()) {
    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true).build()

        fun url(base: String, path: String, query: List<Pair<String, String>> = emptyList()): String {
            val b = base.trimEnd('/')
            val p = if (path.startsWith("/")) path else "/$path"
            if (query.isEmpty()) return b + p
            val q = query.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
            return b + p + (if ('?' in p) "&" else "?") + q
        }

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }

    fun request(method: String, url: String, token: String?, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): Request {
        val secured = NetworkPolicy.secured(url)
        val b = Request.Builder().url(secured)
        client.headers.forEach { (k, v) -> b.header(k, v) }
        token?.let { b.header("X-Plex-Token", it) }
        headers.forEach { (k, v) -> b.header(k, v) }
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            else -> b.method(method, (body ?: ByteArray(0)).toRequestBody(null))
        }
        return b.build()
    }

    /** Runs on the IO dispatcher: reading a body is network work, which Android refuses on the main thread. */
    suspend fun send(method: String, url: String, token: String?, headers: Map<String, String> = emptyMap(),
                     timeoutSeconds: Long = 20, accept: Set<Int> = emptySet(), body: ByteArray? = null): Pair<ByteArray, Response> = withContext(Dispatchers.IO) {
        val call = try {
            ok.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build().newCall(request(method, url, token, headers, body))
        } catch (e: IllegalArgumentException) {
            throw PlexException.Unreachable("the address isn't valid.")
        }
        val response = try { call.await() } catch (e: IOException) { throw PlexException.Unreachable(e.message ?: "network error") }
        response.use { r ->
            val body = try { r.body?.bytes() ?: ByteArray(0) } catch (e: IOException) { throw PlexException.Unreachable(e.message ?: "the connection dropped.") }
            if (r.isSuccessful || r.code in accept) return@withContext body to r
            throw when (r.code) {
                401 -> PlexException.Unauthorized
                403 -> PlexException.Forbidden
                404 -> PlexException.NotFound
                else -> PlexException.Http(r.code)
            }
        }
    }

    suspend fun json(method: String, url: String, token: String?, headers: Map<String, String> = emptyMap(), timeoutSeconds: Long = 20): kotlinx.serialization.json.JsonElement {
        val body = send(method, url, token, headers, timeoutSeconds).first
        return try { plexJson.parseToJsonElement(String(body)) } catch (e: Exception) { throw PlexException.BadResponse }
    }
}

@Serializable
data class PlexPin(val id: Long, val code: String, val authToken: String? = null, val expiresIn: Int? = null)

@Serializable
data class PlexAccount(val id: Long, val uuid: String? = null, val username: String, val title: String? = null,
                       val email: String? = null, val thumb: String? = null, val hasPlexPass: Boolean)

class PlexTv(val http: PlexHttp, val base: String = "https://plex.tv", val clientsBase: String = "https://clients.plex.tv") {
    private fun pin(o: JsonObject) = PlexPin(o.long("id") ?: 0, o.str("code") ?: "", o.str("authToken")?.ifEmpty { null }, o.int("expiresIn"))

    suspend fun createPin(strong: Boolean): PlexPin =
        pin(http.json("POST", PlexHttp.url(base, "/api/v2/pins", listOf("strong" to strong.toString())), null) as JsonObject)

    /**
     * Signs in with the account's email or username and password (and the authenticator code when the account uses
     * two-step verification), as SiphonCore's `PlexTV.signIn`. Returns the token; nothing else is kept.
     */
    suspend fun signIn(login: String, password: String, code: String? = null): String {
        val form = mutableListOf("login" to login, "password" to password, "rememberMe" to "true")
        if (!code.isNullOrEmpty()) form += "verificationCode" to code
        val body = form.joinToString("&") { "${formEncode(it.first)}=${formEncode(it.second)}" }.toByteArray()
        val (data, response) = http.send("POST", PlexHttp.url(base, "/api/v2/users/signin"), null,
            mapOf("Content-Type" to "application/x-www-form-urlencoded"), accept = setOf(400, 401, 422, 429), body = body)
        val text = String(data)
        when {
            response.code in 200..299 -> {
                val token = (runCatching { plexJson.parseToJsonElement(text) as? JsonObject }.getOrNull())?.str("authToken")
                return token?.ifEmpty { null } ?: throw PlexException.BadResponse
            }
            response.code == 429 -> throw PlexException.TooManyTries
            text.lowercase().contains("verification code") ->
                throw if (code.isNullOrEmpty()) PlexException.VerificationRequired
                else PlexException.BadCredentials("That code isn't right, or it expired. Enter the newest one from your authenticator app.")
            else -> throw PlexException.BadCredentials(signInMessage(text) ?: "That email, username or password isn't right.")
        }
    }

    suspend fun checkPin(id: Long): PlexPin = pin(http.json("GET", PlexHttp.url(base, "/api/v2/pins/$id"), null) as JsonObject)

    fun authUrl(pin: PlexPin, forward: String? = null): String {
        var fragment = "?clientID=${PlexHttp.enc(http.client.identifier)}&code=${PlexHttp.enc(pin.code)}" +
            "&context%5Bdevice%5D%5Bproduct%5D=${PlexHttp.enc(http.client.product)}"
        if (forward != null) fragment += "&forwardUrl=${PlexHttp.enc(forward)}"
        return "https://app.plex.tv/auth#$fragment"
    }

    /** Polls until the PIN is approved. Cancel the coroutine to stop. */
    suspend fun waitForToken(pin: PlexPin, everyMs: Long = 1500, timeoutMs: Long = 900_000): String {
        val deadline = System.currentTimeMillis() + minOf(timeoutMs, (pin.expiresIn ?: 900) * 1000L)
        while (System.currentTimeMillis() < deadline) {
            try {
                checkPin(pin.id).authToken?.let { return it }
            } catch (e: PlexException.NotFound) {
                throw PlexException.PinExpired
            } catch (e: PlexException.Unreachable) {
                // keep trying through a network blip
            }
            delay(everyMs)
        }
        throw PlexException.PinExpired
    }

    suspend fun account(token: String): PlexAccount {
        val o = http.json("GET", PlexHttp.url(base, "/api/v2/user"), token) as? JsonObject ?: throw PlexException.BadResponse
        val sub = o["subscription"] as? JsonObject
        val roles = (o["roles"] as? JsonArray)?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: emptyList()
        return PlexAccount(o.long("id") ?: 0, o.str("uuid"), o.str("username") ?: o.str("title") ?: "Plex user", o.str("title"),
            o.str("email"), o.str("thumb"), sub?.bool("active") == true || "plexpass" in roles)
    }

    /** The people in the account's Plex Home (just the account itself when there is no Home). */
    suspend fun homeUsers(token: String): List<PlexHomeUser> {
        val o = http.json("GET", PlexHttp.url(base, "/api/v2/home/users"), token) as? JsonObject ?: throw PlexException.BadResponse
        return o.objects("users").map(PlexHomeUser::from)
    }

    /** Switches to another Home member and returns their token. A protected profile needs its PIN. */
    suspend fun switchUser(uuid: String, pin: String?, token: String): String {
        val q = if (pin.isNullOrEmpty()) emptyList() else listOf("pin" to pin)
        val o = try {
            http.json("POST", PlexHttp.url(base, "/api/v2/home/users/$uuid/switch", q), token) as? JsonObject ?: throw PlexException.BadResponse
        } catch (e: PlexException.Forbidden) {
            throw PlexException.WrongPin
        } catch (e: PlexException.Unauthorized) {
            if (pin != null) throw PlexException.WrongPin else throw e
        }
        return o.str("authToken")?.takeIf { it.isNotEmpty() } ?: throw PlexException.BadResponse
    }

    suspend fun servers(token: String): List<PlexServer> {
        val url = PlexHttp.url(clientsBase, "/api/v2/resources", listOf("includeHttps" to "1", "includeRelay" to "1", "includeIPv6" to "1"))
        val arr = http.json("GET", url, token)
        return PlexServer.from(arr.asObjectList().map(PlexResource::from), token)
    }
}

/** One person in the account's Plex Home. */
@Serializable
data class PlexHomeUser(val id: Long, val uuid: String, val title: String, val username: String? = null, val thumb: String? = null,
                        val admin: Boolean = false, val restricted: Boolean = false, val protected: Boolean = false, val authToken: String? = null) {
    companion object {
        fun from(o: JsonObject) = PlexHomeUser(o.long("id") ?: 0, o.str("uuid") ?: "", o.str("title") ?: o.str("username") ?: "Plex user",
            o.str("username"), o.str("thumb"), o.bool("admin") ?: false, o.bool("restricted") ?: false, o.bool("protected") ?: false,
            o.str("authToken"))
    }
}

/** What the server will do with a stream. Plex's codes: 1000 plays directly, 1001 converts, 2000 and up won't play. */
data class PlexStreamDecision(val generalDecisionCode: Int?, val generalDecisionText: String?, val transcodeDecisionCode: Int?,
                              val transcodeDecisionText: String?, val metadata: List<PlexMetadata>) {
    val allowed: Boolean get() = (generalDecisionCode ?: 1000) < 2000
}

object ConnectionPicker {
    /**
     * Tries every connection at once. Connections are sorted best first; once one answers, the better ones get only
     * [graceMs] more, so an address that never answers (home, while away) can't hold everything up. The one that worked
     * last time ([preferred]) wins at once when it's on the home network.
     */
    suspend fun pick(server: PlexServer, http: PlexHttp, preferred: String? = null, timeoutMs: Long = 8000, graceMs: Long = 600): String? = coroutineScope {
        val urls = server.connections
        if (urls.isEmpty()) return@coroutineScope null
        val results = Channel<Pair<Int, Boolean>>(urls.size)
        val probes = urls.mapIndexed { i, u -> launch { results.send(i to answers(u, server, http, timeoutMs)) } }
        val state = IntArray(urls.size) // 0 pending, 1 ok, -1 failed
        var deadline = Long.MAX_VALUE
        var picked: String? = null
        while (picked == null && 0 in state) {
            val left = if (deadline == Long.MAX_VALUE) timeoutMs * 2 else deadline - System.nanoTime() / 1_000_000
            val (i, ok) = (if (left > 0) withTimeoutOrNull(left) { results.receive() } else null) ?: break
            state[i] = if (ok) 1 else -1
            if (ok && urls[i] == preferred && isLocal(urls[i])) picked = urls[i]
            val first = state.indexOfFirst { it != -1 }
            if (picked == null && first >= 0 && state[first] == 1) picked = urls[first]
            if (ok && deadline == Long.MAX_VALUE) deadline = System.nanoTime() / 1_000_000 + graceMs
        }
        probes.forEach { it.cancel() }
        picked ?: state.indexOf(1).takeIf { it >= 0 }?.let { urls[it] }
    }

    /** On the home network, including Plex's names for a home address (192-168-1-20.….plex.direct). */
    fun isLocal(url: String): Boolean {
        val host = url.toHttpUrlOrNull()?.host ?: return false
        return NetworkPolicy.isPrivate(if (host.endsWith(".plex.direct")) host.substringBefore('.').replace('-', '.') else host)
    }

    /** Answers, and is this server: at someone else's house the same home address can belong to a different one. */
    private suspend fun answers(url: String, server: PlexServer, http: PlexHttp, timeoutMs: Long): Boolean =
        withTimeoutOrNull(if (isLocal(url)) minOf(4000, timeoutMs) else timeoutMs) {
            try {
                val o = http.json("GET", PlexHttp.url(url, "/identity"), null) as? JsonObject
                val id = (o?.get("MediaContainer") as? JsonObject)?.str("machineIdentifier")
                id == null || id == server.id
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        } ?: false
}

data class PlexServerInfo(val friendlyName: String?, val machineIdentifier: String?, val version: String?,
                          val myPlexSubscription: Boolean?, val allowSync: Boolean?)

data class PlexQueueItem(val id: Long, val key: String?, val status: Status, val progress: Double?, val bytesSoFar: Long?,
                         val fileSize: Long?, val speed: Double?, val hardware: Boolean?, val error: String?) {
    enum class Status { DECIDING, WAITING, PROCESSING, AVAILABLE, ERROR, EXPIRED, UNKNOWN }

    companion object {
        fun from(o: JsonObject): PlexQueueItem {
            val t = o["TranscodeSession"] as? JsonObject
            val status = when (o.str("status")?.lowercase()) {
                "deciding" -> Status.DECIDING; "waiting" -> Status.WAITING; "processing" -> Status.PROCESSING
                "available" -> Status.AVAILABLE; "error" -> Status.ERROR; "expired" -> Status.EXPIRED; else -> Status.UNKNOWN
            }
            return PlexQueueItem(o.long("id") ?: 0, o.str("key"), status, t?.double("progress"), t?.long("size"), o.long("fileSize"),
                t?.double("speed"), t?.bool("transcodeHwFullPipeline") ?: t?.bool("transcodeHwEncoding") ?: t?.bool("transcodeHwRequested"),
                o.str("error"))
        }
    }
}

/** [cacheScope] keeps saved responses apart per server (its id) and is the same on every connection to it. */
class PlexServerClient(val base: String, val token: String, val http: PlexHttp, val cacheScope: String = "",
                       /** No connection: library reads come only from what's saved on the device. */
                       val offline: Boolean = false) {
    fun url(path: String, query: List<Pair<String, String>> = emptyList()) = PlexHttp.url(base, path, query)

    /** Library reads: from the server (saving the answer), or under `PlexCache.CacheOnly` only from the device. */
    private suspend fun container(path: String, query: List<Pair<String, String>> = emptyList(), headers: Map<String, String> = emptyMap()): PlexMediaContainer {
        val key = PlexCache.key((if (cacheScope.isEmpty()) listOf(base, token) else listOf(cacheScope)) + path + query.map { "${it.first}=${it.second}" } +
            headers.entries.sortedBy { it.key }.map { "${it.key}:${it.value}" })
        if (offline || PlexCache.cacheOnly()) {
            val data = PlexCache.store?.get(key) ?: throw PlexException.CacheMiss
            return try { PlexMediaContainer.parse(String(data)) } catch (e: Exception) { throw PlexException.CacheMiss }
        }
        val (body, _) = http.send("GET", url(path, query), token, headers)
        val c = try { PlexMediaContainer.parse(String(body)) } catch (e: Exception) { throw PlexException.BadResponse }
        PlexCache.store?.put(key, body)
        return c
    }

    private suspend fun mc(method: String, path: String, query: List<Pair<String, String>> = emptyList(), headers: Map<String, String> = emptyMap()): JsonObject {
        val root = http.json(method, url(path, query), token, headers) as? JsonObject ?: throw PlexException.BadResponse
        return root["MediaContainer"] as? JsonObject ?: JsonObject(emptyMap())
    }

    suspend fun info(): PlexServerInfo {
        val c = mc("GET", "/")
        return PlexServerInfo(c.str("friendlyName"), c.str("machineIdentifier"), c.str("version"), c.bool("myPlexSubscription"), c.bool("allowSync"))
    }

    suspend fun hevcEncoding(): Boolean? = runCatching {
        val setting = mc("GET", "/:/prefs").objects("Setting")
            .firstOrNull { (it.str("id") ?: "").lowercase().let { id -> "hevc" in id && "encod" in id } } ?: return@runCatching null
        val v = (setting.str("value") ?: "").lowercase()
        !(v == "0" || v == "false" || v == "never" || v.isEmpty())
    }.getOrNull()

    suspend fun sections(): List<PlexDirectory> = container("/library/sections").directories

    /**
     * A page of everything in a library with only what lists need, for the copy kept on the device ([LibraryIndex]),
     * which has its own place on disk.
     */
    suspend fun libraryPage(section: String, start: Int, size: Int): Pair<List<PlexMetadata>, Int> {
        val q = listOf("sort" to "titleSort",
            "excludeElements" to "Media,Role,Director,Writer,Producer,Country,Collection,Guid,Rating,Image,UltraBlurColors,Label",
            "excludeFields" to "tagline,file")
        val (body, _) = http.send("GET", url("/library/sections/$section/all", q), token,
            mapOf("X-Plex-Container-Start" to "$start", "X-Plex-Container-Size" to "$size"), timeoutSeconds = 60)
        val c = try { PlexMediaContainer.parse(String(body)) } catch (e: Exception) { throw PlexException.BadResponse }
        val items = c.metadata.map { it.forList() }
        return items to (c.totalSize ?: items.size)
    }

    /** A page of a library, optionally only titles containing [title] (Plex's own filter, on the server). */
    suspend fun items(section: String, start: Int, size: Int, sort: String = "titleSort", unwatched: Boolean = false,
                      title: String? = null): Pair<List<PlexMetadata>, Int> {
        val q = mutableListOf("sort" to sort, "includeGuids" to "1")
        if (unwatched) q += "unwatched" to "1"
        if (!title.isNullOrEmpty()) q += "title" to title
        val c = container("/library/sections/$section/all", q, mapOf("X-Plex-Container-Start" to "$start", "X-Plex-Container-Size" to "$size"))
        val items = c.metadata
        return items to (c.totalSize ?: items.size)
    }

    suspend fun metadata(ratingKey: String): PlexMetadata =
        container("/library/metadata/$ratingKey", listOf("includeMarkers" to "1", "includeChapters" to "1", "includeGuids" to "1")).metadata.firstOrNull() ?: throw PlexException.NotFound

    /** Several items in one request, in batches of 40, with markers and chapters so skip intro works offline. */
    suspend fun metadata(ratingKeys: List<String>): List<PlexMetadata> =
        ratingKeys.chunked(40).flatMap {
            container("/library/metadata/${it.joinToString(",")}", listOf("includeMarkers" to "1", "includeChapters" to "1", "includeGuids" to "1")).metadata
        }

    suspend fun children(ratingKey: String): List<PlexMetadata> = container("/library/metadata/$ratingKey/children").metadata

    suspend fun allLeaves(ratingKey: String): List<PlexMetadata> = container("/library/metadata/$ratingKey/allLeaves").metadata

    suspend fun hubs(): List<PlexHub> = container("/hubs", listOf("count" to "16")).hubs

    /** A library's own rows (recently added, unwatched, and so on). */
    suspend fun sectionHubs(section: String): List<PlexHub> = container("/hubs/sections/$section", listOf("count" to "16")).hubs

    /** Everything in a row that shows only its first few ("See all"), by the row's own key. */
    suspend fun hubItems(key: String): List<PlexMetadata> {
        fun plain(s: String) = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
        val query = key.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.map { plain(it.substringBefore('=')) to plain(it.substringAfter('=', "")) }
        return container(key.substringBefore('?'), query, mapOf("X-Plex-Container-Start" to "0", "X-Plex-Container-Size" to "200")).metadata
    }

    /** Search across the server: one row per kind (movies, shows, episodes, collections, artists, albums, tracks). */
    suspend fun searchHubs(query: String, limit: Int = 12): List<PlexHub> =
        container("/hubs/search", listOf("query" to query, "limit" to "$limit", "includeCollections" to "1")).hubs.filter { it.metadata.isNotEmpty() }

    suspend fun collections(section: String): List<PlexMetadata> = container("/library/sections/$section/collections").metadata

    suspend fun collectionItems(ratingKey: String): List<PlexMetadata> = container("/library/collections/$ratingKey/children").metadata

    /** Playlists: "video", "audio", or null for both. */
    suspend fun playlists(type: String? = null): List<PlexMetadata> =
        container("/playlists", if (type == null) emptyList() else listOf("playlistType" to type)).metadata

    suspend fun playlistItems(ratingKey: String): List<PlexMetadata> = container("/playlists/$ratingKey/items").metadata

    /** A music library's albums (type 9) or tracks (type 10); artists are the default listing. */
    suspend fun music(section: String, type: Int, start: Int, size: Int): Pair<List<PlexMetadata>, Int> {
        val c = container("/library/sections/$section/all", listOf("type" to "$type", "sort" to "titleSort"),
            mapOf("X-Plex-Container-Start" to "$start", "X-Plex-Container-Size" to "$size"))
        val items = c.metadata
        return items to (c.totalSize ?: items.size)
    }

    /** A track's lyrics as text (LRC or plain). */
    suspend fun lyrics(key: String): String = String(http.send("GET", url(key), token, timeoutSeconds = 20).first, Charsets.UTF_8)

    // Subtitle search

    /** Subtitles Plex can fetch for this title (from OpenSubtitles and the like), best match first. */
    suspend fun searchSubtitles(ratingKey: String, language: String, hearingImpaired: Boolean = false, forced: Boolean = false): List<PlexStream> =
        container("/library/metadata/$ratingKey/subtitles", listOf("language" to language, "hearingImpaired" to if (hearingImpaired) "1" else "0",
            "forced" to if (forced) "1" else "0")).streams.sortedByDescending { it.score ?: 0.0 }

    /** Has the server fetch one result and add it to the title's subtitles. */
    suspend fun addSubtitle(ratingKey: String, key: String) {
        http.send("PUT", url("/library/metadata/$ratingKey/subtitles", listOf("key" to key)), token, timeoutSeconds = 60)
    }

    // Streaming

    /** The file itself, for direct play. The token rides in the URL because the player fetches it, not Siphon. */
    fun directPlayUrl(partKey: String) = url(partKey, listOf("X-Plex-Token" to token))

    private fun transcodeQuery(q: List<Pair<String, String>>, session: String, offsetMs: Long, profile: String): List<Pair<String, String>> {
        val out = q.toMutableList()
        out += listOf("offset" to String.format(java.util.Locale.US, "%.3f", offsetMs / 1000.0), "session" to session,
            "X-Plex-Session-Identifier" to session, "X-Plex-Client-Profile-Name" to "Generic", "X-Plex-Client-Profile-Extra" to profile)
        for ((k, v) in http.client.headers) if (k.startsWith("X-Plex-") && k != "X-Plex-Session-Identifier") out += k to v
        out += "X-Plex-Token" to token
        return out
    }

    /** Asks the server what it will do with this stream (and whether it's allowed), before playing it. */
    suspend fun streamDecision(sp: StreamPlan, ratingKey: String, mediaIndex: Int, network: String, session: String, offsetMs: Long, burn: Boolean = false): PlexStreamDecision {
        val q = transcodeQuery(Streaming.query(sp, ratingKey, mediaIndex, network, burn), session, offsetMs, Streaming.profileExtra(sp))
        val c = try {
            container("/video/:/transcode/universal/decision", q)
        } catch (e: PlexException.Forbidden) {
            throw PlexException.StreamRefused("this account isn't allowed to stream from the server.")
        } catch (e: PlexException.Http) {
            if (e.code == 400) throw PlexException.StreamRefused("it turned the request down.") else throw e
        }
        val d = PlexStreamDecision(c.root.int("generalDecisionCode"), c.root.str("generalDecisionText"), c.root.int("transcodeDecisionCode"),
            c.root.str("transcodeDecisionText"), c.metadata)
        if (!d.allowed) throw PlexException.StreamRefused(d.generalDecisionText ?: d.transcodeDecisionText ?: "no reason given.")
        return d
    }

    /** The HLS playlist of a transcoded stream, starting at [offsetMs]. */
    fun streamUrl(sp: StreamPlan, ratingKey: String, mediaIndex: Int, network: String, session: String, offsetMs: Long, burn: Boolean = false): String =
        url("/video/:/transcode/universal/start.m3u8",
            transcodeQuery(Streaming.query(sp, ratingKey, mediaIndex, network, burn), session, offsetMs, Streaming.profileExtra(sp)))

    /**
     * Tells the server a conversion is still being watched: it ends one that nobody has asked for in a few minutes, which
     * a long pause would otherwise do.
     */
    suspend fun pingStream(session: String) {
        runCatching { http.send("GET", url("/video/:/transcode/universal/ping", listOf("session" to session)), token, timeoutSeconds = 8, accept = setOf(400, 404)) }
    }

    /**
     * Picks the audio or subtitle track of a file on the server (0 turns subtitles off), as Plex's own apps do: a
     * conversion uses the tracks picked there.
     */
    suspend fun selectStreams(partId: Int, audio: Int? = null, subtitle: Int? = null) {
        if (audio == null && subtitle == null) return
        http.send("PUT", url("/library/parts/$partId", listOfNotNull("allParts" to "1", audio?.let { "audioStreamID" to "$it" },
            subtitle?.let { "subtitleStreamID" to "$it" })), token, timeoutSeconds = 10)
    }

    /** The preview picture nearest [ms] (Plex's video preview thumbnails, when the server has made them). */
    fun previewUrl(partId: Int, ms: Long) = url("/library/parts/$partId/indexes/sd/$ms")
    /** Every preview picture of a file in one ([Bif]), saved with a download. */
    fun previewsUrl(partId: Int) = url("/library/parts/$partId/indexes/sd")

    /** Ends a transcode session so the server stops converting. */
    suspend fun stopStream(session: String) {
        runCatching { http.send("GET", url("/video/:/transcode/universal/stop", listOf("session" to session)), token, timeoutSeconds = 8, accept = setOf(404)) }
    }

    // Ratings

    /** The person's rating, 0 to 10 (five stars are 10), or null to clear it. */
    suspend fun rate(ratingKey: String, rating: Double?) {
        http.send("PUT", url("/:/rate", listOf("key" to ratingKey, "identifier" to "com.plexapp.plugins.library",
            "rating" to (rating?.let { String.format(java.util.Locale.US, "%.1f", it) } ?: "-1"))), token, timeoutSeconds = 10)
    }

    suspend fun search(query: String): List<PlexMetadata> {
        val seen = HashSet<String>()
        return container("/hubs/search", listOf("query" to query, "limit" to "20")).hubs.flatMap { it.metadata }
            .filter { it.type in setOf("movie", "show", "episode", "season") && seen.add(it.ratingKey) }
    }

    fun imageUrl(path: String, width: Int, height: Int) =
        url("/photo/:/transcode", listOf("url" to path, "width" to "$width", "height" to "$height", "minSize" to "1", "upscale" to "1"))

    fun partUrl(key: String) = url(key, listOf("download" to "1"))

    fun absolute(path: String) = url(path)

    fun authorized(url: String, headers: Map<String, String> = emptyMap()): Request = http.request("GET", url, token, headers)

    // Downloads queue (Plex Pass)

    suspend fun createDownloadQueue(): Long =
        mc("POST", "/downloadQueue").objects("DownloadQueue").firstOrNull()?.long("id")?.takeIf { it > 0 } ?: throw PlexException.BadResponse

    suspend fun addToQueue(queue: Long, plan: DownloadPlan, ratingKey: String, mediaIndex: Int, partIndex: Int?, location: String, session: String): Long {
        val q = PlexDownloadRequest.query(plan, ratingKey, mediaIndex, location).toMutableList()
        if (partIndex != null) q += "partIndex" to "$partIndex"
        val headers = mapOf("X-Plex-Client-Profile-Extra" to PlexDownloadRequest.profileExtra(plan),
            "X-Plex-Client-Profile-Name" to "Generic", "X-Plex-Session-Identifier" to session)
        return mc("POST", "/downloadQueue/$queue/add", q, headers).objects("AddedQueueItems").firstOrNull()?.long("id")?.takeIf { it > 0 }
            ?: throw PlexException.BadResponse
    }

    suspend fun queueItems(queue: Long): List<PlexQueueItem> {
        val c = mc("GET", "/downloadQueue/$queue/items")
        val list = c.objects("DownloadQueueItem").ifEmpty { c.objects("Item") }
        return list.map(PlexQueueItem::from)
    }

    fun queueMediaUrl(queue: Long, item: Long) = url("/downloadQueue/$queue/item/$item/media")

    suspend fun removeQueueItem(queue: Long, item: Long) { http.send("DELETE", url("/downloadQueue/$queue/items/$item"), token, accept = setOf(404)) }

    suspend fun restartQueueItem(queue: Long, item: Long) { http.send("POST", url("/downloadQueue/$queue/items/$item/restart"), token) }

    // Watch state

    suspend fun timeline(ratingKey: String, state: String, timeMs: Long, durationMs: Long, session: String? = null) {
        http.send("GET", url("/:/timeline", listOf("ratingKey" to ratingKey, "key" to "/library/metadata/$ratingKey", "state" to state,
            "time" to "$timeMs", "duration" to "$durationMs")), token,
            if (session != null) mapOf("X-Plex-Session-Identifier" to session) else emptyMap(), timeoutSeconds = 10)
    }

    suspend fun setProgress(ratingKey: String, timeMs: Long) {
        http.send("GET", url("/:/progress", listOf("key" to ratingKey, "identifier" to "com.plexapp.plugins.library", "time" to "$timeMs",
            "state" to "stopped")), token, timeoutSeconds = 10)
    }

    suspend fun scrobble(ratingKey: String) {
        http.send("GET", url("/:/scrobble", listOf("key" to ratingKey, "identifier" to "com.plexapp.plugins.library")), token, timeoutSeconds = 10)
    }

    suspend fun unscrobble(ratingKey: String) {
        http.send("GET", url("/:/unscrobble", listOf("key" to ratingKey, "identifier" to "com.plexapp.plugins.library")), token, timeoutSeconds = 10)
    }
}


/** Plex's own reason for a refused sign-in ({"errors":[{"code":..,"message":..}]}), in plain words. */
internal fun signInMessage(text: String): String? {
    val first = runCatching { ((plexJson.parseToJsonElement(text) as? JsonObject)?.get("errors") as? kotlinx.serialization.json.JsonArray)?.firstOrNull() as? JsonObject }.getOrNull() ?: return null
    if (first.int("code") == 1001) return "That email, username or password isn't right."
    return first.str("message")?.let { if (it.endsWith(".")) it else "$it." }
}

/** Form encoding that keeps only unreserved characters, the same as SiphonCore's `PlexTV.formEncode`. */
fun formEncode(s: String): String {
    val sb = StringBuilder()
    for (b in s.toByteArray(Charsets.UTF_8)) {
        val c = b.toInt() and 0xff
        if ((c in 'a'.code..'z'.code) || (c in 'A'.code..'Z'.code) || (c in '0'.code..'9'.code) || c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code) sb.append(c.toChar())
        else sb.append('%').append("%02X".format(c))
    }
    return sb.toString()
}
