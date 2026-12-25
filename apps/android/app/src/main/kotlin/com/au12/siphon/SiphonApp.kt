package com.au12.siphon

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.media.MediaCodecList
import android.os.Build
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import android.view.WindowManager
import com.au12.siphon.core.ClientInfo
import com.au12.siphon.core.DeviceCaps
import com.au12.siphon.core.DownloadConditions
import com.au12.siphon.core.EngineCaps
import com.au12.siphon.core.PlaybackPolicy
import com.au12.siphon.core.Spec
import com.au12.siphon.core.StorageSettings
import com.au12.siphon.core.SubtitleStyle
import com.au12.siphon.core.ThemePalette
import com.au12.siphon.core.VideoDecoder
import com.au12.siphon.downloads.AppVisibility
import com.au12.siphon.downloads.ConditionsMonitor
import com.au12.siphon.downloads.DownloadEngine
import com.au12.siphon.downloads.DownloadEvent
import com.au12.siphon.downloads.DownloadNotifications
import com.au12.siphon.downloads.RuleEngine
import kotlinx.coroutines.CompletableDeferred
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import okio.Path.Companion.toOkioPath
import java.io.File
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SiphonApp : Application(), coil3.SingletonImageLoader.Factory {
    lateinit var prefs: Prefs
    lateinit var session: Session
    lateinit var conditions: ConditionsMonitor
    lateinit var downloads: DownloadEngine
    lateinit var rules: RuleEngine
    lateinit var library: LibraryModel
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val started = CompletableDeferred<Unit>()

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        // Library answers saved on the device, so screens show at once and work offline (150 MB, oldest pruned). In the
        // app's files, not its cache: the system may empty the cache, and browsing offline depends on them.
        com.au12.siphon.core.PlexCache.store = com.au12.siphon.core.FileResponseStore(File(filesDir, "responses"))
        scope.launch(Dispatchers.IO) { File(cacheDir, "plex-responses").deleteRecursively(); File(cacheDir, "image_cache").deleteRecursively() }
        AppLog.init(this, prefs)
        com.au12.siphon.player.PlayQueue.init(this)
        Demo.load(prefs)
        if (Demo.server != null) prefs.set("debugLog", true)
        DownloadNotifications.channels(this)
        session = Session(this, prefs)
        conditions = ConditionsMonitor(this)
        downloads = DownloadEngine(this, session, prefs, conditions)
        rules = RuleEngine(this, session, downloads, prefs)
        library = LibraryModel(this, scope)
        conditions.onChange = { downloads.pump(); downloads.ensureService(); networkChanged() }
        session.onConnect = { connected() }
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> {
                    AppVisibility.visible = true
                    downloads.appVisible = true
                    downloads.pump()
                    downloads.ensureService()
                    scope.launch {
                        session.refresh()
                        downloads.syncWatchState()
                        rules.refresh(reason = "app opened")
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    AppVisibility.visible = false
                    downloads.appVisible = false
                }
                else -> {}
            }
        })
        // The home screen widget follows the library, at most every couple of seconds.
        scope.launch {
            downloads.records.collectLatest {
                kotlinx.coroutines.delay(2000)
                runCatching { com.au12.siphon.widget.KeepWatchingWidget.refresh(this@SiphonApp) }
            }
        }
        scope.launch {
            downloads.events.collect { event ->
                DownloadNotifications.finished(this@SiphonApp, event, AppVisibility.visible, prefs.notify.value)
                if (event is DownloadEvent.Ready && event.record.isEpisode) launch { library.keepShows() }
                if (event is DownloadEvent.Watched) {
                    val r = event.record
                    if (r.ruleId != null || rules.rule(r.serverId, r.showRatingKey ?: "") != null) {
                        launch { rules.refresh(force = true, reason = "${r.displayTitle} ${if (r.watched) "watched" else "unwatched"}") }
                    }
                }
            }
        }
        scope.launch {
            conditions.start()
            // Downloads first: they're what works everywhere. Neither waits for a server.
            downloads.start()
            session.start()
            launch { library.open() }
            keepTrying()
            rules.start()
            started.complete(Unit)
            if (waitForConnection()) {
                rules.refresh(force = true, reason = "launch")
                downloads.repairExtras()
                com.au12.siphon.trackers.TrackerSync.flush()
            } else {
                rules.tidyOffline()
            }
        }
    }

    /** A server answered: bring what's saved up to date, most useful first. */
    private fun connected() {
        scope.launch {
            library.loadHome()
            library.open(maxAgeMs = 300_000)
            library.keepShows()
            library.saveArtwork()
            library.saveShows()
        }
    }

    private var lastNetwork: com.au12.siphon.core.DeviceConditions? = null

    /** Home to away, or signal gone: find out now which address works, if any. */
    private fun networkChanged() {
        val now = conditions.current.value
        val last = lastNetwork
        lastNetwork = now
        if (last == null || (last.online == now.online && last.metered == now.metered)) return
        scope.launch { kotlinx.coroutines.delay(500); session.connect() }
    }

    /** While the app is open without a connection, tries the server again every 20 seconds. */
    private fun keepTrying() {
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(20_000)
                val s = session.state.value
                if (!downloads.appVisible || s.phase != Session.Phase.SIGNED_IN || s.isOnline || !conditions.current.value.online) continue
                if (s.servers.isEmpty()) session.refresh(force = true) else session.connect()
            }
        }
    }

    fun signOut() {
        session.signOut()
        com.au12.siphon.player.PlayQueue.clear()
        library.signedOut()
    }

    /** Artwork kept in the app's files (600 MB, oldest pruned), so posters are there offline. */
    override fun newImageLoader(context: coil3.PlatformContext): coil3.ImageLoader =
        coil3.ImageLoader.Builder(context)
            .diskCache { coil3.disk.DiskCache.Builder().directory(File(filesDir, "artwork").toOkioPath()).maxSizeBytes(600L shl 20).build() }
            .build()

    /** True once a server answers, waiting up to [seconds]. */
    suspend fun waitForConnection(seconds: Int = 20): Boolean {
        repeat(seconds * 2) { if (session.state.value.client == null) kotlinx.coroutines.delay(500) }
        return session.state.value.client != null
    }

    /** Background refresh: sync watch state, check keep-downloaded rules, let downloads move. */
    suspend fun backgroundWork() {
        started.await()
        downloads.pump()
        if (waitForConnection(10)) {
            downloads.syncWatchState()
            rules.refresh(force = true, reason = "background")
        }
        downloads.ensureService()
    }

    companion object {
        lateinit var instance: SiphonApp
            private set
    }
}

/**
 * Hooks for screenshots and end-to-end runs against mock/server.py. Debug builds only: started with
 * `am start ... --es demoServer http://10.0.2.2:32400 [--es screen downloads] [--ez demoQueue true]`.
 */
object Demo {
    @Volatile var server: String? = null
    @Volatile var screen: String? = null
    @Volatile var queue = false
    @Volatile var play: String? = null
    @Volatile var rule = false
    @Volatile var watch = false
    @Volatile var subs = false
    /** End-to-end runs: in the player, go on to the next episode after a few seconds. */
    @Volatile var next = false
    /** End-to-end runs: start Search with this query, or stream this mock movie (at demoStreamQuality). */
    @Volatile var search: String? = null
    @Volatile var stream: String? = null
    @Volatile var streamQuality: String? = null
    /** End-to-end runs: play and download the first album of the mock music library. */
    @Volatile var music = false
    /** End-to-end runs: connect every tracker to the mock. */
    @Volatile var trackers = false
    /** End-to-end runs: host Watch Together from the player and join it from a second session over loopback. */
    @Volatile var together = false
    /** End-to-end runs: fill the playback queue and play it. */
    @Volatile var playQueue = false

    /** UI runs: stay signed out, to try the sign-in screen. */
    @Volatile var signInForm = false

    fun load(prefs: Prefs) { if (BuildConfig.DEBUG) server = prefs.string("demoServer") }

    fun fromIntent(intent: android.content.Intent?, prefs: Prefs): Boolean {
        if (!BuildConfig.DEBUG || intent == null) return false
        intent.getStringExtra("demoServer")?.let { server = it; prefs.set("demoServer", it) }
        screen = intent.getStringExtra("screen")
        signInForm = intent.getBooleanExtra("demoSignInForm", false)
        queue = intent.getBooleanExtra("demoQueue", false)
        play = intent.getStringExtra("demoPlay")
        rule = intent.getBooleanExtra("demoRule", false)
        watch = intent.getBooleanExtra("demoWatch", false)
        subs = intent.getBooleanExtra("demoSubs", false)
        next = intent.getBooleanExtra("demoNext", false)
        search = intent.getStringExtra("demoSearch")
        stream = intent.getStringExtra("demoStream")
        streamQuality = intent.getStringExtra("demoStreamQuality")
        music = intent.getBooleanExtra("demoMusic", false)
        trackers = intent.getBooleanExtra("demoTrackers", false)
        together = intent.getBooleanExtra("demoTogether", false)
        playQueue = intent.getBooleanExtra("demoPlayQueue", false)
        return server != null
    }

    /**
     * Keeps the next three unwatched episodes of a mock show downloaded, then marks the first one watched once it's
     * ready, so the run shows a rule adding, removing and adding the next episode.
     */
    suspend fun keepShow(app: SiphonApp) {
        if (!app.waitForConnection()) { AppLog.error("Demo: no show to keep"); return }
        val state = app.session.state.value
        val client = state.client ?: return
        val server = state.server ?: return
        val show = runCatching { client.items("2", 0, 20).first }.getOrNull()?.firstOrNull { it.title == "Kitchen Physics" }
            ?: run { AppLog.error("Demo: no show to keep"); return }
        if (app.rules.rule(server.id, show.ratingKey) == null) {
            app.rules.save(com.au12.siphon.core.KeepRule(serverId = server.id, serverName = server.name, ratingKey = show.ratingKey,
                title = show.title, thumb = show.thumb, limit = 3, presetId = "original", removeWatched = com.au12.siphon.core.RemoveWatched.NOW))
        }
        if (!watch) return
        repeat(120) {
            val first = app.downloads.records.value.filter { it.ruleId != null && it.state == com.au12.siphon.core.DownloadState.READY && !it.watched }
                .minByOrNull { (it.seasonIndex ?: 0) * 10_000 + (it.episodeIndex ?: 0) }
            if (first != null) {
                AppLog.info("Demo: marking ${first.displayTitle} watched")
                app.downloads.setWatched(first.id, true)
                return
            }
            kotlinx.coroutines.delay(1000)
        }
    }

    suspend fun queueSamples(app: SiphonApp) {
        repeat(40) { if (app.session.state.value.client == null) kotlinx.coroutines.delay(500) }
        val state = app.session.state.value
        val client = state.client ?: run { AppLog.error("Demo: no connection to queue samples"); return }
        val server = state.server ?: return
        val movies = runCatching { client.items("1", 0, 20).first }.onFailure { AppLog.error("Demo: couldn't list movies: $it") }.getOrNull() ?: return
        val caps = DeviceInfo.profile(app)
        for ((title, preset) in listOf("Field Notes" to "original", "Low Tide Radio" to "original", "The Quiet Meridian" to "720",
            "Northbound" to "1080", "Paper Comets" to "480")) {
            val m = movies.firstOrNull { it.title == title } ?: continue
            val full = runCatching { client.metadata(m.ratingKey) }.onFailure { AppLog.error("Demo: metadata failed: $it") }.getOrNull() ?: continue
            val source = full.sourceMedia(full.bestMediaIndex) ?: continue
            val plan = com.au12.siphon.core.Planner.plan(source, preset, caps, state.serverCaps, app.prefs.policy) ?: continue
            app.downloads.add(full, preset, plan, source, full.bestMediaIndex, server)
        }
    }
}

/** Settings people change. Every theme and option is free. */
class Prefs(context: Context) {
    private val sp: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun <T> flow(initial: T) = MutableStateFlow(initial)

    val defaultPreset = flow(sp.getString("defaultPreset", "original")!!)
    val allowCellular = flow(sp.getBoolean("allowCellular", false))
    val simultaneous = flow(sp.getInt("simultaneous", 2).coerceIn(1, 4))
    val engine = flow(sp.getString("engine", "auto")!!)
    val preferNativeContainer = flow(sp.getBoolean("preferNativeContainer", false))
    val avoidSoftwareDecode = flow(sp.getBoolean("avoidSoftwareDecode", false))
    val autoplayNext = flow(sp.getBoolean("autoplayNext", true))
    /** How the picture sits on screen: "fit", "fill" or "stretch". */
    val videoScaling = flow(sp.getString("videoScaling", "fit")!!)
    val showSkipButtons = flow(sp.getBoolean("showSkipButtons", true))
    /** Skip intros and credits without a tap. */
    val autoSkipIntro = flow(sp.getBoolean("autoSkipIntro", false))
    val autoSkipCredits = flow(sp.getBoolean("autoSkipCredits", false))
    val themeId = flow(sp.getString("themeId", "forest")!!)
    val accentHex = flow(sp.getString("accentHex", "")!!)
    /** Debug mode: a detailed log on this device, off again by itself after a week. */
    val debugLog = flow(sp.getBoolean("debugLog", false) && System.currentTimeMillis() - sp.getLong("debugSince", System.currentTimeMillis()) < 7 * 86_400_000L)
    /** Only download while charging. */
    val chargingOnly = flow(sp.getBoolean("chargingOnly", false))
    /** Most Siphon's downloads may take, in GB; 0 is no limit. */
    val storageLimitGB = flow(sp.getInt("storageLimitGB", 0).coerceAtLeast(0))
    /** Space always left free on the device, in GB. */
    val keepFreeGB = flow(sp.getInt("keepFreeGB", 2).coerceAtLeast(1))
    /** Remove watched episodes that a keep-downloaded rule added when a new download needs the room. */
    val makeRoom = flow(sp.getBoolean("makeRoom", true))
    /** Tell me when a download is ready or needs attention. */
    val notify = flow(sp.getBoolean("notify", true))
    /** "small", "medium" or "large" posters in library grids. */
    val posterSize = flow(sp.getString("posterSize", "medium")!!)
    /** Keep the posters of the whole library on this device (fetched on Wi-Fi), so it looks complete offline. */
    val saveArtwork = flow(sp.getBoolean("saveArtwork", true))
    val showContinueWatching = flow(sp.getBoolean("showContinueWatching", true))
    /** Streaming quality on the server's home network, away from it, and on mobile data. */
    val streamQualityHome = flow(sp.getString("streamQualityHome", "original")!!)
    val streamQualityAway = flow(sp.getString("streamQualityAway", "12m")!!)
    val streamQualityCellular = flow(sp.getString("streamQualityCellular", "4m")!!)
    /** Remember the audio and subtitle languages picked for each show and movie. */
    val rememberTracks = flow(sp.getBoolean("rememberTracks", true))
    /** How subtitles look on every player. */
    val subtitleStyle = flow(sp.getString("subtitleStyle", null)?.let { runCatching { json.decodeFromString<SubtitleStyle>(it) }.getOrNull() }
        ?: SubtitleStyle(size = (sp.getFloat("subtitleScale", 1f) * 100).toInt()))
    /** The theme made in the theme editor; used when [themeId] is "custom". */
    val customTheme = flow(sp.getString("customTheme", null)?.let { runCatching { json.decodeFromString<ThemePalette>(it) }.getOrNull() })

    fun set(key: String, value: Any) {
        sp.edit().apply {
            when (value) {
                is String -> putString(key, value)
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is Float -> putFloat(key, value)
                is Long -> putLong(key, value)
            }
        }.apply()
        when (key) {
            "defaultPreset" -> defaultPreset.value = value as String
            "allowCellular" -> allowCellular.value = value as Boolean
            "simultaneous" -> simultaneous.value = (value as Int).coerceIn(1, 4)
            "engine" -> engine.value = value as String
            "preferNativeContainer" -> preferNativeContainer.value = value as Boolean
            "avoidSoftwareDecode" -> avoidSoftwareDecode.value = value as Boolean
            "autoplayNext" -> autoplayNext.value = value as Boolean
            "videoScaling" -> videoScaling.value = value as String
            "showSkipButtons" -> showSkipButtons.value = value as Boolean
            "autoSkipIntro" -> autoSkipIntro.value = value as Boolean
            "autoSkipCredits" -> autoSkipCredits.value = value as Boolean
            "themeId" -> themeId.value = value as String
            "accentHex" -> accentHex.value = value as String
            "debugLog" -> {
                sp.edit().putLong("debugSince", System.currentTimeMillis()).apply()
                debugLog.value = value as Boolean
            }
            "chargingOnly" -> chargingOnly.value = value as Boolean
            "storageLimitGB" -> storageLimitGB.value = (value as Int).coerceAtLeast(0)
            "keepFreeGB" -> keepFreeGB.value = (value as Int).coerceAtLeast(1)
            "makeRoom" -> makeRoom.value = value as Boolean
            "notify" -> notify.value = value as Boolean
            "posterSize" -> posterSize.value = value as String
            "saveArtwork" -> saveArtwork.value = value as Boolean
            "showContinueWatching" -> showContinueWatching.value = value as Boolean
            "streamQualityHome" -> streamQualityHome.value = value as String
            "streamQualityAway" -> streamQualityAway.value = value as String
            "streamQualityCellular" -> streamQualityCellular.value = value as String
            "rememberTracks" -> rememberTracks.value = value as Boolean
        }
    }

    fun setSubtitleStyle(style: SubtitleStyle) {
        sp.edit().putString("subtitleStyle", json.encodeToString(SubtitleStyle.serializer(), style)).apply()
        subtitleStyle.value = style
    }

    fun setCustomTheme(theme: ThemePalette?) {
        sp.edit().apply { if (theme == null) remove("customTheme") else putString("customTheme", json.encodeToString(ThemePalette.serializer(), theme)) }.apply()
        customTheme.value = theme
    }

    val conditions: DownloadConditions get() = DownloadConditions(wifiOnly = !allowCellular.value, chargingOnly = chargingOnly.value)

    val storage: StorageSettings
        get() = StorageSettings(limitBytes = storageLimitGB.value.takeIf { it > 0 }?.let { it * 1_000_000_000L },
            keepFreeBytes = keepFreeGB.value * 1_000_000_000L, makeRoom = makeRoom.value)

    fun string(key: String): String? = sp.getString(key, null)
    fun long(key: String): Long = sp.getLong(key, 0)
    fun remove(key: String) = sp.edit().remove(key).apply()

    val policy: PlaybackPolicy
        get() = PlaybackPolicy(avoidSoftwareDecode.value, preferNativeContainer.value, engine.value)

    /** The streaming quality chosen for a network: "lan", "remote" or "cellular". */
    fun streamQuality(network: String): String = when (network) {
        "lan" -> streamQualityHome.value
        "cellular" -> streamQualityCellular.value
        else -> streamQualityAway.value
    }

    val clientIdentifier: String
        get() = sp.getString("clientIdentifier", null) ?: UUID.randomUUID().toString().lowercase().also { set("clientIdentifier", it) }
}

/** The Plex token, encrypted with a key that never leaves the Android Keystore. */
object TokenStore {
    private const val ALIAS = "siphon-token-key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }

    fun save(context: Context, token: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val blob = Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(token.toByteArray()), Base64.NO_WRAP)
        context.getSharedPreferences("auth", Context.MODE_PRIVATE).edit().putString("token", blob).apply()
    }

    fun load(context: Context): String? = runCatching {
        val blob = context.getSharedPreferences("auth", Context.MODE_PRIVATE).getString("token", null) ?: return null
        val (iv, data) = blob.split(":", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        }
        String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)))
    }.getOrNull()

    fun clear(context: Context) = context.getSharedPreferences("auth", Context.MODE_PRIVATE).edit().clear().apply()

    /** Another secret (a tracker's sign-in), encrypted the same way, under [name]. Null removes it. */
    fun saveNamed(context: Context, name: String, value: String?) {
        val sp = context.getSharedPreferences("auth", Context.MODE_PRIVATE)
        if (value == null) { sp.edit().remove("n-$name").apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        sp.edit().putString("n-$name", Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(value.toByteArray()), Base64.NO_WRAP)).apply()
    }

    fun loadNamed(context: Context, name: String): String? = runCatching {
        val blob = context.getSharedPreferences("auth", Context.MODE_PRIVATE).getString("n-$name", null) ?: return null
        val (iv, data) = blob.split(":", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP))) }
        String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)))
    }.getOrNull()

    /** The token of the account that signed in, kept while another Plex Home profile is in use. */
    fun saveHome(context: Context, token: String?) {
        val sp = context.getSharedPreferences("auth", Context.MODE_PRIVATE)
        if (token == null) { sp.edit().remove("home").apply(); return }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        sp.edit().putString("home", Base64.encodeToString(c.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(c.doFinal(token.toByteArray()), Base64.NO_WRAP)).apply()
    }

    fun loadHome(context: Context): String? = runCatching {
        val blob = context.getSharedPreferences("auth", Context.MODE_PRIVATE).getString("home", null) ?: return null
        val (iv, data) = blob.split(":", limit = 2)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        }
        String(c.doFinal(Base64.decode(data, Base64.NO_WRAP)))
    }.getOrNull()
}

/** A plain-text debug log people can switch on and share. Tokens never reach it. */
object AppLog {
    private lateinit var file: File
    private lateinit var prefs: Prefs
    private val recent = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val private_ = listOf(
        Regex("(X-Plex-Token=|token=|\"authToken\":\")[A-Za-z0-9_\\-]+", RegexOption.IGNORE_CASE) to "$1•••",
        Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}") to "•email•",
        Regex("[A-Za-z0-9.\\-]+\\.plex\\.direct") to "•server•",
        Regex("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b") to "•address•",
    )

    /** Sign-ins, email addresses and server addresses never reach the log. */
    fun redact(s: String): String = private_.fold(s) { text, (pattern, to) -> pattern.replace(text, to) }

    fun init(context: Context, prefs: Prefs) {
        this.prefs = prefs
        file = File(context.filesDir, "logs/siphon-log.txt").apply { parentFile?.mkdirs() }
    }

    fun info(msg: String) = write("INFO", msg)
    fun error(msg: String) = write("ERROR", msg)

    @Synchronized
    private fun write(level: String, msg: String) {
        val line = "${fmt.format(Date())} $level ${redact(msg)}"
        Log.i("Siphon", line)
        recent.addLast(line)
        while (recent.size > 400) recent.removeFirst()
        if (::prefs.isInitialized && prefs.debugLog.value) {
            runCatching {
                if (file.length() > 4_000_000) file.writeText("")
                file.appendText(line + "\n")
            }
        }
    }

    /** What's been recorded: the file in debug mode, otherwise the newest lines. */
    @Synchronized
    fun text(): String = if (file.exists() && file.length() > 0) file.readText() else recent.joinToString("\n")

    @Synchronized
    fun clear() { recent.clear(); runCatching { file.delete() } }
}

object DeviceInfo {
    fun clientInfo(context: Context, prefs: Prefs): ClientInfo {
        val name = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?: "${Build.MANUFACTURER} ${Build.MODEL}"
        return ClientInfo(BuildConfig.VERSION_NAME, prefs.clientIdentifier, "Android", Build.VERSION.RELEASE,
            if (isTablet(context)) "Android Tablet" else "Android Phone", name)
    }

    fun isTablet(context: Context) = context.resources.configuration.smallestScreenWidthDp >= 600

    fun deviceClass(context: Context) = if (isTablet(context)) "tablet" else "phone"

    @Suppress("DEPRECATION")
    fun hdrDisplay(context: Context): Boolean {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val display = wm.defaultDisplay ?: return false
        return if (Build.VERSION.SDK_INT >= 26) display.isHdr else display.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
    }

    /** What ExoPlayer and mpv can play here, read from the device's decoders. */
    fun profile(context: Context): DeviceCaps {
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        fun hardwareVideo(mime: String, name: String): VideoDecoder? {
            for (info in codecs) {
                if (mime !in info.supportedTypes.map { it.lowercase() }) continue
                val hw = if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else !info.name.startsWith("OMX.google") && !info.name.startsWith("c2.android")
                if (!hw) continue
                val caps = info.getCapabilitiesForType(mime)
                val v = caps.videoCapabilities ?: continue
                val tenBit = caps.profileLevels.any { pl ->
                    when (name) {
                        "hevc" -> pl.profile == android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                            pl.profile == android.media.MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
                        "av1" -> pl.profile == android.media.MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10
                        "vp9" -> pl.profile == android.media.MediaCodecInfo.CodecProfileLevel.VP9Profile2
                        else -> false
                    }
                }
                return VideoDecoder(name, true, v.supportedWidths.upper, v.supportedHeights.upper, if (tenBit) 10 else 8)
            }
            return null
        }
        val hw = listOfNotNull(hardwareVideo("video/avc", "h264"), hardwareVideo("video/hevc", "hevc"),
            hardwareVideo("video/av01", "av1"), hardwareVideo("video/x-vnd.on2.vp9", "vp9"))
        fun hasAudio(mime: String) = codecs.any { c -> mime in c.supportedTypes.map { it.lowercase() } }
        val audio = mutableListOf("aac", "mp3", "opus", "flac", "vorbis", "pcm", "alac")
        if (hasAudio("audio/ac3")) audio += "ac3"
        if (hasAudio("audio/eac3")) audio += "eac3"
        if (hasAudio("audio/vnd.dts")) audio += "dts"
        if (hasAudio("audio/true-hd")) audio += "truehd"
        val dv = if (codecs.any { c -> "video/dolby-vision" in c.supportedTypes.map { it.lowercase() } }) listOf(5, 8) else emptyList()
        val hdr = hdrDisplay(context)
        val native = EngineCaps("native", listOf("mp4", "m4v", "mov", "mkv", "webm", "ts"), hw, emptyList(), audio,
            listOf("srt", "webvtt", "ass", "pgs", "mov_text", "ttml"), dv, false)
        val mpv = EngineCaps("mpv", listOf("*"), hw, listOf("*"), listOf("*"), listOf("*"), emptyList(), true)
        val cls = deviceClass(context)
        return DeviceCaps(cls, hdr, Spec.softwareBudget[cls] ?: 62_208_000L, listOf(native, mpv))
    }
}
