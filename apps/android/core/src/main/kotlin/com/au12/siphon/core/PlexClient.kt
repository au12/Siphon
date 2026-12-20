package com.au12.siphon.core

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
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

    fun request(method: String, url: String, token: String?, headers: Map<String, String> = emptyMap()): Request {
        val secured = NetworkPolicy.secured(url)
        val b = Request.Builder().url(secured)
        client.headers.forEach { (k, v) -> b.header(k, v) }
        token?.let { b.header("X-Plex-Token", it) }
        headers.forEach { (k, v) -> b.header(k, v) }
        when (method) {
            "GET" -> b.get()
            "DELETE" -> b.delete()
            else -> b.method(method, ByteArray(0).toRequestBody(null))
        }
        return b.build()
    }

    /** Runs on the IO dispatcher: reading a body is network work, which Android refuses on the main thread. */
    suspend fun send(method: String, url: String, token: String?, headers: Map<String, String> = emptyMap(),
                     timeoutSeconds: Long = 20, accept: Set<Int> = emptySet()): Pair<ByteArray, Response> = withContext(Dispatchers.IO) {
        val call = try {
            ok.newBuilder().callTimeout(timeoutSeconds, TimeUnit.SECONDS).build().newCall(request(method, url, token, headers))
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

    suspend fun servers(token: String): List<PlexServer> {
        val url = PlexHttp.url(clientsBase, "/api/v2/resources", listOf("includeHttps" to "1", "includeRelay" to "1", "includeIPv6" to "1"))
        val arr = http.json("GET", url, token)
        return PlexServer.from(arr.asObjectList().map(PlexResource::from), token)
    }
}

object ConnectionPicker {
    /** Tries every connection at once and returns the best-ranked one that answers. */
    suspend fun pick(server: PlexServer, http: PlexHttp, timeoutMs: Long = 8000): String? = coroutineScope {
        val urls = server.connections
        if (urls.isEmpty()) return@coroutineScope null
        val jobs = urls.map { u ->
            async {
                val host = u.toHttpUrlOrNull()?.host ?: ""
                withTimeoutOrNull(if (NetworkPolicy.isPrivate(host)) minOf(4000, timeoutMs) else timeoutMs) {
                    runCatching { http.send("GET", PlexHttp.url(u, "/identity"), server.accessToken, timeoutSeconds = timeoutMs / 1000 + 1) }.isSuccess
                } ?: false
            }
        }
        var answer: String? = null
        for ((i, job) in jobs.withIndex()) {
            if (job.await()) { answer = urls[i]; break }
        }
        jobs.forEach { it.cancel() }
        answer
    }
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

class PlexServerClient(val base: String, val token: String, val http: PlexHttp) {
    fun url(path: String, query: List<Pair<String, String>> = emptyList()) = PlexHttp.url(base, path, query)

    private suspend fun container(path: String, query: List<Pair<String, String>> = emptyList(), headers: Map<String, String> = emptyMap()): PlexMediaContainer {
        val (body, _) = http.send("GET", url(path, query), token, headers)
        return try { PlexMediaContainer.parse(String(body)) } catch (e: Exception) { throw PlexException.BadResponse }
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

    suspend fun items(section: String, start: Int, size: Int, sort: String = "titleSort", unwatched: Boolean = false): Pair<List<PlexMetadata>, Int> {
        val q = mutableListOf("sort" to sort, "includeGuids" to "1")
        if (unwatched) q += "unwatched" to "1"
        val c = container("/library/sections/$section/all", q, mapOf("X-Plex-Container-Start" to "$start", "X-Plex-Container-Size" to "$size"))
        val items = c.metadata
        return items to (c.totalSize ?: items.size)
    }

    suspend fun metadata(ratingKey: String): PlexMetadata =
        container("/library/metadata/$ratingKey", listOf("includeMarkers" to "1", "includeChapters" to "1")).metadata.firstOrNull() ?: throw PlexException.NotFound

    /** Several items in one request, in batches of 40, with markers and chapters so skip intro works offline. */
    suspend fun metadata(ratingKeys: List<String>): List<PlexMetadata> =
        ratingKeys.chunked(40).flatMap {
            container("/library/metadata/${it.joinToString(",")}", listOf("includeMarkers" to "1", "includeChapters" to "1")).metadata
        }

    suspend fun children(ratingKey: String): List<PlexMetadata> = container("/library/metadata/$ratingKey/children").metadata

    suspend fun allLeaves(ratingKey: String): List<PlexMetadata> = container("/library/metadata/$ratingKey/allLeaves").metadata

    suspend fun hubs(): List<PlexHub> = container("/hubs", listOf("count" to "16")).hubs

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

    suspend fun timeline(ratingKey: String, state: String, timeMs: Long, durationMs: Long) {
        http.send("GET", url("/:/timeline", listOf("ratingKey" to ratingKey, "key" to "/library/metadata/$ratingKey", "state" to state,
            "time" to "$timeMs", "duration" to "$durationMs")), token, timeoutSeconds = 10)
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
