package com.au12.siphon.player

import com.au12.siphon.AppLog
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.Languages
import com.au12.siphon.core.LocalSubtitle
import com.au12.siphon.core.PlexException
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.core.SourceMedia
import com.au12.siphon.core.StreamPlan
import com.au12.siphon.core.Streaming
import com.au12.siphon.core.TrackMemory
import com.au12.siphon.core.TrackOptionInfo
import com.au12.siphon.core.TrackPicker
import com.au12.siphon.downloads.DownloadEngine
import com.au12.siphon.DeviceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/** What the player plays: a download's files, or a stream from the server. */
data class PlaybackItem(
    val key: String,
    val serverId: String,
    val ratingKey: String,
    /** Remembered audio and subtitle choices are kept per show (episodes) or per title. */
    val showKey: String,
    val type: String,
    val title: String,
    val showTitle: String?,
    val episodeLabel: String?,
    val source: SourceMedia,
    val files: List<File> = emptyList(),
    /** A stream's address; Plex's sign-in rides in it, so it never goes to the log. */
    val url: String? = null,
    val subtitles: List<Pair<LocalSubtitle, File>> = emptyList(),
    val offsetMs: Long = 0,
    val record: DownloadRecord? = null,
    val stream: StreamContext? = null,
    /** Saved with a download: the poster for headsets and watches, and the pictures shown while dragging the timeline. */
    val artwork: File? = null,
    val previews: File? = null,
) {
    val isEpisode: Boolean get() = type == "episode"
    val displayTitle: String get() = if (isEpisode) listOfNotNull(showTitle, episodeLabel).joinToString(" · ") else title

    companion object {
        fun of(r: DownloadRecord, files: List<File>, subtitles: List<Pair<LocalSubtitle, File>>, dir: File) = PlaybackItem(
            key = r.id, serverId = r.serverId, ratingKey = r.ratingKey, showKey = r.showRatingKey ?: r.ratingKey, type = r.type,
            title = r.title, showTitle = r.showTitle, episodeLabel = r.episodeLabel, source = r.source, files = files,
            subtitles = subtitles, offsetMs = r.viewOffsetMs, record = r,
            artwork = r.posterFile?.let { File(dir, it) }, previews = File(dir, DownloadEngine.PREVIEWS))
    }
}

/** A stream in progress: how it plays, and where its timeline starts (a conversion starts at the resume point). */
class StreamContext(val client: PlexServerClient, val ratingKey: String, val mediaIndex: Int, val plan: StreamPlan, val network: String,
                    val quality: String, val session: String?, val timeBaseMs: Long,
                    /** The file on the server, for its preview pictures and for picking tracks. */
                    val partId: Int? = null, val hasPreviews: Boolean = false,
                    /** The tracks a conversion was asked for. */
                    val tracks: ServerTracks = ServerTracks()) {
    val isTranscode: Boolean get() = plan.kind == StreamPlan.Kind.TRANSCODE
}

/** A title to stream, and what to play after it. */
data class StreamRequest(val serverId: String, val ratingKey: String, val queue: List<String> = emptyList())

/** Turns a stream request into something the player can open. */
object StreamPreparer {
    /** "lan" on the server's home network, "cellular" on mobile data, otherwise "remote". */
    fun network(client: PlexServerClient): String {
        val app = SiphonApp.instance
        if (app.session.location(client) == "lan") return "lan"
        return if (app.conditions.current.value.metered) "cellular" else "remote"
    }

    /** Plex's resume point, unless it's in the first 20 seconds or past 95 %. */
    fun resumePoint(m: PlexMetadata): Long {
        val offset = m.viewOffset ?: return 0
        val d = m.duration ?: return 0
        return if (offset > 20_000 && offset < d * 0.95) offset else 0
    }

    class Prepared(val item: PlaybackItem, val engine: String, val meta: PlexMetadata)

    suspend fun prepare(request: StreamRequest, quality: String?, offsetMs: Long?, asked: ServerTracks? = null, stage: (String) -> Unit): Prepared {
        val app = SiphonApp.instance
        val prefs = app.prefs
        val server = app.session.state.value.servers.firstOrNull { it.id == request.serverId } ?: throw PlexException.NotFound
        stage("Connecting to ${server.name}…")
        val client = app.session.client(request.serverId) ?: throw PlexException.Unreachable("${server.name} isn't reachable right now.")
        val meta = client.metadata(request.ratingKey)
        val mediaIndex = meta.bestMediaIndex
        val source = meta.sourceMedia(mediaIndex)
        if (!meta.isPlayable || source == null) throw PlexException.BadResponse
        val network = network(client)
        val chosen = quality ?: prefs.streamQuality(network)
        val plan = Streaming.plan(source, DeviceInfo.profile(app), prefs.policy, chosen, network, if (prefs.engine.value == "mpv") "mpv" else "native")
        val offset = offsetMs ?: resumePoint(meta)
        val url: String
        var engine: String
        var session: String? = null
        val part = meta.media.getOrNull(mediaIndex)?.parts?.firstOrNull()
        val parts = meta.media.getOrNull(mediaIndex)?.parts?.mapNotNull { it.key } ?: emptyList()
        var tracks = ServerTracks()
        if (plan.kind == StreamPlan.Kind.DIRECT) {
            if (parts.isEmpty()) throw PlexException.BadResponse
            url = client.directPlayUrl(parts[0])
            // Several parts join only in mpv (as on downloads); a stream plays the first part on the built-in player.
            engine = if (parts.size > 1) "mpv" else plan.engine
        } else {
            stage("Asking ${server.name} to convert it…")
            val id = UUID.randomUUID().toString().lowercase()
            // A conversion carries the tracks picked on the server: what was asked for now, else this show's remembered languages.
            tracks = asked ?: remembered(meta, source, request.serverId)
            if (part != null && tracks != ServerTracks()) {
                try {
                    client.selectStreams(part.id, tracks.audio, tracks.burn)
                } catch (e: PlexException) {
                    AppLog.error("Streaming: the server didn't take the chosen tracks: ${e.message}")
                    tracks = ServerTracks()
                }
            }
            val burn = tracks.burn != null
            client.streamDecision(plan, meta.ratingKey, mediaIndex, network, id, offset, burn)
            url = client.streamUrl(plan, meta.ratingKey, mediaIndex, network, id, offset, burn)
            engine = plan.engine
            session = id
        }
        stage("Starting…")
        val subtitles = fetchSubtitles(source, meta.ratingKey, client)
        val context = StreamContext(client, meta.ratingKey, mediaIndex, plan, network, chosen, session,
            if (plan.kind == StreamPlan.Kind.TRANSCODE) offset else 0, part?.id, part?.hasPreviews == true, tracks)
        val item = PlaybackItem(key = "stream-${request.serverId}-${meta.ratingKey}", serverId = request.serverId, ratingKey = meta.ratingKey,
            showKey = meta.grandparentRatingKey ?: meta.ratingKey, type = meta.type, title = meta.title, showTitle = meta.grandparentTitle,
            episodeLabel = meta.episodeLabel, source = source, url = url, subtitles = subtitles, offsetMs = offset, stream = context)
        AppLog.info("Streaming ${item.displayTitle}: ${plan.kind.name.lowercase()} at $chosen on $network, $engine")
        return Prepared(item, engine, meta)
    }

    /**
     * The tracks to ask a conversion for from the languages remembered for this show; nothing when they're what the server
     * would use anyway. Subtitle files aren't asked for: the player draws those itself.
     */
    private fun remembered(meta: PlexMetadata, source: SourceMedia, serverId: String): ServerTracks {
        if (!SiphonApp.instance.prefs.rememberTracks.value) return ServerTracks()
        val memory = TrackMemoryStore.memory(serverId, meta.grandparentRatingKey ?: meta.ratingKey) ?: return ServerTracks()
        val audio = source.audio.map { TrackOptionInfo(it.id, it.language, it.channels, default = it.isDefault, selected = it.isDefault) }
        val subs = source.subtitles.map { TrackOptionInfo(it.id, it.language, forced = it.forced, text = it.isText && it.external) }
        val (a, s) = TrackPicker.pick(audio, subs, memory)
        return ServerTracks(
            audio = a?.takeIf { id -> source.audio.firstOrNull { it.id == id }?.isDefault != true },
            burn = s?.takeIf { id -> memory.subtitleMode == "language" && source.subtitles.firstOrNull { it.id == id }?.external == false })
    }

    /** Text subtitle files the server keeps next to the title, saved so both players can load them. */
    suspend fun fetchSubtitles(source: SourceMedia, ratingKey: String, client: PlexServerClient): List<Pair<LocalSubtitle, File>> =
        withContext(Dispatchers.IO) {
            val dir = File(SiphonApp.instance.cacheDir, "stream-subtitles/$ratingKey").apply { mkdirs() }
            source.subtitles.filter { it.external && it.isText && it.key != null }.mapNotNull { s ->
                val file = File(dir, "sub-${s.id}.${if (s.codec == "webvtt") "vtt" else s.codec}")
                val data = runCatching { client.http.send("GET", client.absolute(s.key!!), client.token, timeoutSeconds = 20).first }.getOrNull()
                if (data == null || data.isEmpty()) null
                else {
                    file.writeBytes(data)
                    LocalSubtitle(s.id, file.name, s.codec, s.language, s.title, s.forced) to file
                }
            }
        }

    /** The episode after this one on the server: the next in the season, or the first of the next season. */
    suspend fun nextEpisode(item: PlexMetadata, client: PlexServerClient): PlexMetadata? {
        if (item.type != "episode") return null
        val show = item.grandparentRatingKey ?: return null
        val leaves = runCatching { client.allLeaves(show) }.getOrNull() ?: return null
        val key = (item.parentIndex ?: 0) * 100_000 + (item.index ?: 0)
        return leaves.filter { (it.parentIndex ?: 0) * 100_000 + (it.index ?: 0) > key }.minByOrNull { (it.parentIndex ?: 0) * 100_000 + (it.index ?: 0) }
    }
}

/** Tells the server how a stream is going (so its resume point and "now playing" stay right) and ends conversions. */
class StreamReporter(private val context: StreamContext) {
    @Volatile private var stopped = false
    private var lastSent = 0L
    private var lastPaused: Boolean? = null
    private var lastPing = System.currentTimeMillis()

    fun progress(ms: Long, durationMs: Long, paused: Boolean) {
        if (stopped) return
        val now = System.currentTimeMillis()
        if (now - lastSent < 10_000 && paused == lastPaused) return
        lastSent = now
        lastPaused = paused
        val c = context
        // The server ends a conversion nobody has asked for in a few minutes; this keeps it through a pause.
        val ping = c.session?.takeIf { now - lastPing > 30_000 }?.also { lastPing = now }
        SiphonApp.instance.scope.launch {
            ping?.let { c.client.pingStream(it) }
            runCatching { c.client.timeline(c.ratingKey, if (paused) "paused" else "playing", ms, durationMs, c.session) }
        }
    }

    fun stop(ms: Long, durationMs: Long) {
        if (stopped) return
        stopped = true
        val c = context
        SiphonApp.instance.scope.launch {
            runCatching { c.client.timeline(c.ratingKey, "stopped", ms, durationMs, c.session) }
            c.session?.let { c.client.stopStream(it) }
        }
    }
}

/** The audio and subtitle languages picked for each show and movie, kept on this device. */
object TrackMemoryStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), TrackMemory.serializer())
    private var cache: MutableMap<String, TrackMemory>? = null
    private val file: File get() = File(SiphonApp.instance.filesDir, "track-memory.json")

    @Synchronized
    private fun all(): MutableMap<String, TrackMemory> {
        cache?.let { return it }
        val loaded = runCatching { json.decodeFromString(serializer, file.readText()) }.getOrNull()?.toMutableMap() ?: mutableMapOf()
        cache = loaded
        return loaded
    }

    @Synchronized
    fun memory(serverId: String, showKey: String): TrackMemory? = all()["$serverId-$showKey"]

    @Synchronized
    fun rememberAudio(serverId: String, showKey: String, language: String?) {
        val lang = Languages.key(language) ?: return
        val key = "$serverId-$showKey"
        all()[key] = (all()[key] ?: TrackMemory()).copy(audioLanguage = lang)
        save()
    }

    @Synchronized
    fun rememberSubtitles(serverId: String, showKey: String, language: String?) {
        val key = "$serverId-$showKey"
        val lang = Languages.key(language)
        val current = all()[key] ?: TrackMemory()
        all()[key] = if (language == null) current.copy(subtitleMode = "off", subtitleLanguage = null)
                     else current.copy(subtitleMode = "language", subtitleLanguage = lang ?: language)
        save()
    }

    private fun save() {
        val data = all()
        runCatching {
            val tmp = File(file.parentFile, "track-memory.json.tmp")
            tmp.writeText(json.encodeToString(serializer, data))
            if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
        }
    }
}
