package com.au12.siphon.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

// Watch-history sync with Trakt, Simkl, AniList and MyAnimeList. Siphon talks to each service directly with the
// person's own account; nothing goes through a server of ours. Client IDs are build settings (empty: not set up).

enum class TrackerKind(val title: String, val isAnime: Boolean) { TRAKT("Trakt", false), SIMKL("Simkl", false), ANILIST("AniList", true), MAL("MyAnimeList", true) }

/** Where each service lives; the end-to-end runs point these at the mock server. */
data class TrackerEndpoints(
    val trakt: String = "https://api.trakt.tv",
    val simkl: String = "https://api.simkl.com",
    val anilist: String = "https://graphql.anilist.co",
    val malApi: String = "https://api.myanimelist.net/v2",
    val malAuth: String = "https://myanimelist.net/v1/oauth2",
) {
    companion object {
        fun mock(base: String) = TrackerEndpoints("$base/trakt", "$base/simkl", "$base/anilist/graphql", "$base/mal/v2", "$base/mal/oauth2")
    }
}

data class TrackerCredentials(val traktClientId: String = "", val traktClientSecret: String = "", val simklClientId: String = "",
                              val anilistClientId: String = "", val malClientId: String = "") {
    fun available(kind: TrackerKind) = when (kind) {
        TrackerKind.TRAKT -> traktClientId.isNotEmpty() && traktClientSecret.isNotEmpty()
        TrackerKind.SIMKL -> simklClientId.isNotEmpty()
        TrackerKind.ANILIST -> anilistClientId.isNotEmpty()
        TrackerKind.MAL -> malClientId.isNotEmpty()
    }
}

@Serializable
data class TrackerToken(val access: String, val refresh: String? = null, val expiresAt: Long? = null)

/** A code the person enters on the service's site (Trakt, Simkl). */
data class DeviceCode(val userCode: String, val verificationUrl: String, val deviceCode: String, val interval: Int, val expiresIn: Int)

/** Something watched, as the trackers need it. */
@Serializable
data class WatchedItem(val type: String, val title: String, val year: Int? = null, val showTitle: String? = null, val season: Int? = null,
                       val episode: Int? = null, val ids: Map<String, String> = emptyMap(), val showIds: Map<String, String> = emptyMap(),
                       val watchedAt: Long) {
    companion object {
        fun of(item: PlexMetadata, show: PlexMetadata?, watchedAt: Long) = WatchedItem(
            if (item.type == "episode") "episode" else "movie", item.title, item.year ?: show?.year, item.grandparentTitle ?: show?.title,
            item.parentIndex, item.index, item.externalIds, show?.externalIds ?: emptyMap(), watchedAt)
    }
}

/** The JSON bodies each service expects. Pure, so the tests can check them. */
object TrackerPayloads {
    fun iso(seconds: Long): String = Instant.ofEpochSecond(seconds).toString()

    private fun ids(ids: Map<String, String>) = buildJsonObject {
        for (key in listOf("imdb", "tmdb", "tvdb")) {
            val v = ids[key]?.takeIf { it.isNotEmpty() } ?: continue
            if (key == "imdb") put(key, v) else v.toLongOrNull()?.let { put(key, it) } ?: put(key, v)
        }
    }

    private fun showBody(w: WatchedItem, at: String) = buildJsonObject {
        put("title", w.showTitle ?: w.title)
        put("ids", ids(w.showIds))
        put("seasons", buildJsonArray {
            add(buildJsonObject {
                put("number", w.season ?: 1)
                put("episodes", buildJsonArray { add(buildJsonObject { put("number", w.episode ?: 1); put("watched_at", at) }) })
            })
        })
    }

    private fun movieBody(w: WatchedItem, at: String) = buildJsonObject {
        put("watched_at", at); put("title", w.title); w.year?.let { put("year", it) }; put("ids", ids(w.ids))
    }

    /** Trakt's /sync/history: a film by its IDs; an episode by its own IDs, or by its show's IDs and numbers. */
    fun trakt(w: WatchedItem): JsonObject {
        val at = iso(w.watchedAt)
        if (w.type == "movie") return buildJsonObject { put("movies", buildJsonArray { add(movieBody(w, at)) }) }
        val own = ids(w.ids)
        if (own.isNotEmpty()) return buildJsonObject { put("episodes", buildJsonArray { add(buildJsonObject { put("watched_at", at); put("ids", own) }) }) }
        return buildJsonObject { put("shows", buildJsonArray { add(showBody(w, at)) }) }
    }

    /** Simkl's /sync/history: a film by its IDs; an episode by its show and numbers. */
    fun simkl(w: WatchedItem): JsonObject {
        val at = iso(w.watchedAt)
        return if (w.type == "movie") buildJsonObject { put("movies", buildJsonArray { add(movieBody(w, at)) }) }
        else buildJsonObject { put("shows", buildJsonArray { add(showBody(w, at)) }) }
    }

    /** What the anime services are searched for: the show (with "Season N" past the first) or the film. */
    fun animeSearch(w: WatchedItem): String {
        if (w.type != "episode") return w.title
        val show = w.showTitle ?: w.title
        return if ((w.season ?: 1) > 1) "$show Season ${w.season}" else show
    }

    /** The episode count to save, and whether that finishes it. */
    fun animeProgress(w: WatchedItem, episodes: Int?): Pair<Int, Boolean> {
        val progress = if (w.type == "movie") 1 else maxOf(1, w.episode ?: 1)
        return progress to (episodes?.let { it > 0 && progress >= it } ?: (w.type == "movie"))
    }

    const val ANILIST_SEARCH = "query (\$search: String) { Media(search: \$search, type: ANIME) { id episodes mediaListEntry { progress } } }"
    const val ANILIST_SAVE = "mutation (\$mediaId: Int, \$progress: Int, \$status: MediaListStatus) { SaveMediaListEntry(mediaId: \$mediaId, progress: \$progress, status: \$status) { id progress status } }"
}

sealed class TrackerException(message: String) : Exception(message) {
    object NotSetUp : TrackerException("This build of Siphon has no key for this service.")
    object Pending : TrackerException("Waiting for you to approve Siphon.")
    object Expired : TrackerException("The code expired. Try again.")
    object Denied : TrackerException("The service turned the sign-in down.")
    object NotFound : TrackerException("The service doesn't know this title.")
    class Http(code: Int) : TrackerException("The service answered with an error ($code).")
    object Unreachable : TrackerException("Couldn't reach the service.")
}

/** Signs in and sends watched items to one service at a time. */
class TrackerClient(val credentials: TrackerCredentials, val endpoints: TrackerEndpoints = TrackerEndpoints(),
                    private val ok: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun call(method: String, url: HttpUrl, body: JsonElement? = null, form: Map<String, String>? = null,
                             headers: Map<String, String> = emptyMap(), accept: Set<Int> = emptySet()): Pair<JsonElement?, Int> = withContext(Dispatchers.IO) {
        val rb = when {
            body != null -> body.toString().toRequestBody("application/json".toMediaType())
            form != null -> FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
            method == "POST" || method == "PATCH" -> ByteArray(0).toRequestBody(null)
            else -> null
        }
        val req = Request.Builder().url(url).method(method, rb).header("Accept", "application/json").header("User-Agent", "Siphon")
            .apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        val resp = try { ok.newCall(req).execute() } catch (e: IOException) { throw TrackerException.Unreachable }
        resp.use { r ->
            val text = r.body?.string().orEmpty()
            val parsed = if (text.isBlank()) null else runCatching { json.parseToJsonElement(text) }.getOrNull()
            if (!(r.isSuccessful || r.code in accept)) throw when (r.code) {
                401, 403 -> TrackerException.Denied
                404 -> TrackerException.NotFound
                else -> TrackerException.Http(r.code)
            }
            parsed to r.code
        }
    }

    private fun JsonElement?.obj(): JsonObject? = this as? JsonObject
    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull

    /** Trakt and Simkl: a code to enter on their site. */
    suspend fun startDevice(kind: TrackerKind): DeviceCode {
        if (!credentials.available(kind)) throw TrackerException.NotSetUp
        return when (kind) {
            TrackerKind.TRAKT -> {
                val (b, s) = call("POST", "${endpoints.trakt}/oauth/device/code".toHttpUrl(), buildJsonObject { put("client_id", credentials.traktClientId) })
                val o = b.obj() ?: throw TrackerException.Http(s)
                DeviceCode(o.str("user_code") ?: throw TrackerException.Http(s), o.str("verification_url") ?: "https://trakt.tv/activate",
                    o.str("device_code") ?: throw TrackerException.Http(s), o.int("interval") ?: 5, o.int("expires_in") ?: 600)
            }
            TrackerKind.SIMKL -> {
                val url = "${endpoints.simkl}/oauth/pin".toHttpUrl().newBuilder().addQueryParameter("client_id", credentials.simklClientId).build()
                val (b, s) = call("GET", url)
                val o = b.obj() ?: throw TrackerException.Http(s)
                val user = o.str("user_code") ?: throw TrackerException.Http(s)
                DeviceCode(user, o.str("verification_url") ?: "https://simkl.com/pin/", o.str("device_code") ?: user, o.int("interval") ?: 5, o.int("expires_in") ?: 900)
            }
            else -> throw TrackerException.NotSetUp
        }
    }

    /** One check whether the person has approved the code; [TrackerException.Pending] until they have. */
    suspend fun pollDevice(kind: TrackerKind, code: DeviceCode): TrackerToken = when (kind) {
        TrackerKind.TRAKT -> {
            val (b, s) = call("POST", "${endpoints.trakt}/oauth/device/token".toHttpUrl(), buildJsonObject {
                put("code", code.deviceCode); put("client_id", credentials.traktClientId); put("client_secret", credentials.traktClientSecret)
            }, accept = setOf(400, 404, 409, 410, 418, 429))
            when (s) {
                400, 429 -> throw TrackerException.Pending
                404, 410 -> throw TrackerException.Expired
                409, 418 -> throw TrackerException.Denied
            }
            val o = b.obj() ?: throw TrackerException.Http(s)
            val created = o.long("created_at") ?: (System.currentTimeMillis() / 1000)
            TrackerToken(o.str("access_token") ?: throw TrackerException.Http(s), o.str("refresh_token"), o.long("expires_in")?.let { created + it })
        }
        TrackerKind.SIMKL -> {
            val url = "${endpoints.simkl}/oauth/pin/${code.userCode}".toHttpUrl().newBuilder().addQueryParameter("client_id", credentials.simklClientId).build()
            val o = call("GET", url).first.obj()
            val access = o?.str("access_token")
            if (o?.str("result") != "OK" || access == null) throw TrackerException.Pending
            TrackerToken(access)
        }
        else -> throw TrackerException.NotSetUp
    }

    /** AniList: the page that shows a token to paste back into Siphon. */
    fun anilistAuthorizeUrl(): String? =
        if (!credentials.available(TrackerKind.ANILIST)) null else "https://anilist.co/api/v2/oauth/authorize?client_id=${credentials.anilistClientId}&response_type=token"

    /** MyAnimeList: the sign-in page (PKCE, plain), which returns to siphon://mal with a code. */
    fun malAuthorizeUrl(verifier: String): String? {
        if (!credentials.available(TrackerKind.MAL)) return null
        return "${endpoints.malAuth}/authorize".toHttpUrl().newBuilder().addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", credentials.malClientId).addQueryParameter("code_challenge", verifier)
            .addQueryParameter("code_challenge_method", "plain").addQueryParameter("redirect_uri", "siphon://mal").build().toString()
    }

    suspend fun malExchange(code: String, verifier: String): TrackerToken {
        val (b, _) = call("POST", "${endpoints.malAuth}/token".toHttpUrl(), form = mapOf("client_id" to credentials.malClientId, "code" to code,
            "code_verifier" to verifier, "grant_type" to "authorization_code", "redirect_uri" to "siphon://mal"))
        val o = b.obj() ?: throw TrackerException.Denied
        return TrackerToken(o.str("access_token") ?: throw TrackerException.Denied, o.str("refresh_token"),
            o.long("expires_in")?.let { System.currentTimeMillis() / 1000 + it })
    }

    /** Sends one watched item to one service. */
    suspend fun send(w: WatchedItem, kind: TrackerKind, token: TrackerToken) {
        val bearer = mapOf("Authorization" to "Bearer ${token.access}")
        when (kind) {
            TrackerKind.TRAKT -> call("POST", "${endpoints.trakt}/sync/history".toHttpUrl(), TrackerPayloads.trakt(w),
                headers = bearer + mapOf("trakt-api-version" to "2", "trakt-api-key" to credentials.traktClientId))
            TrackerKind.SIMKL -> call("POST", "${endpoints.simkl}/sync/history".toHttpUrl(), TrackerPayloads.simkl(w),
                headers = bearer + mapOf("simkl-api-key" to credentials.simklClientId))
            TrackerKind.ANILIST -> {
                val found = call("POST", endpoints.anilist.toHttpUrl(), buildJsonObject {
                    put("query", TrackerPayloads.ANILIST_SEARCH); put("variables", buildJsonObject { put("search", TrackerPayloads.animeSearch(w)) })
                }, headers = bearer).first.obj()
                val media = found?.get("data")?.obj()?.get("Media")?.obj() ?: throw TrackerException.NotFound
                val id = media.int("id") ?: throw TrackerException.NotFound
                val (progress, done) = TrackerPayloads.animeProgress(w, media.int("episodes"))
                val already = media["mediaListEntry"]?.obj()?.int("progress") ?: 0
                if (progress <= already) return
                call("POST", endpoints.anilist.toHttpUrl(), buildJsonObject {
                    put("query", TrackerPayloads.ANILIST_SAVE)
                    put("variables", buildJsonObject { put("mediaId", id); put("progress", progress); put("status", if (done) "COMPLETED" else "CURRENT") })
                }, headers = bearer)
            }
            TrackerKind.MAL -> {
                val url = "${endpoints.malApi}/anime".toHttpUrl().newBuilder().addQueryParameter("q", TrackerPayloads.animeSearch(w).take(64))
                    .addQueryParameter("limit", "5").addQueryParameter("fields", "num_episodes").build()
                val node = (call("GET", url, headers = bearer).first.obj()?.get("data") as? JsonArray)?.firstOrNull()?.obj()?.get("node")?.obj()
                    ?: throw TrackerException.NotFound
                val id = node.int("id") ?: throw TrackerException.NotFound
                val (progress, done) = TrackerPayloads.animeProgress(w, node.int("num_episodes"))
                call("PATCH", "${endpoints.malApi}/anime/$id/my_list_status".toHttpUrl(),
                    form = mapOf("num_watched_episodes" to "$progress", "status" to if (done) "completed" else "watching"), headers = bearer)
            }
        }
    }
}
