package com.au12.siphon.tour

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * A walk through the whole app the way a person would, by tapping: every tab (or sidebar item on a tablet), a show, a
 * movie, a download, the queue, search and every settings page, then the same library with no connection. Runs against
 * mock/server.py; every stop leaves a screenshot, which screens.yml publishes. It looks at the screen from outside
 * (as TalkBack does), so an animation that never rests can't hold it up, and from a process of its own, so the app can
 * be stopped and started like a person does.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class TourTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val ui = instrumentation.uiAutomation
    private val context = instrumentation.context
    private val server = InstrumentationRegistry.getArguments().getString("server") ?: "http://10.0.2.2:32400"
    private val prefix = InstrumentationRegistry.getArguments().getString("prefix") ?: "tour"
    private val metrics get() = context.resources.displayMetrics
    private val wide get() = metrics.widthPixels / metrics.density >= 720

    @Before fun setUp() {
        ui.serviceInfo = ui.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
        mock("online")
        shell("pm grant com.au12.siphon android.permission.POST_NOTIFICATIONS")
    }

    @After fun tearDown() = mock("online")

    // Helpers

    private fun mock(path: String) {
        runCatching { (URL("$server/mock/$path").openConnection() as HttpURLConnection).run { connectTimeout = 5000; readTimeout = 5000; inputStream.readBytes(); disconnect() } }
    }

    private fun shell(command: String) = ui.executeShellCommand(command).use { fd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).readBytes().decodeToString() }

    private fun launch(vararg extras: String) {
        shell("am start -S -W --activity-clear-task -n com.au12.siphon/.ui.MainActivity --es demoServer $server ${extras.joinToString(" ")}")
    }

    private fun shot(name: String) {
        val dir = File(context.getExternalFilesDir(null), "Tour").apply { mkdirs() }
        val picture = ui.takeScreenshot() ?: return
        File(dir, "$prefix-$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The app's own windows: the system's Home button isn't the app's Home tab. */
    private fun windows() = ui.windows.filter { it.root?.packageName == "com.au12.siphon" }

    private fun walk(node: AccessibilityNodeInfo?, visit: (AccessibilityNodeInfo) -> Unit) {
        node ?: return
        visit(node)
        for (i in 0 until node.childCount) walk(node.getChild(i), visit)
    }

    private fun find(label: String, exact: Boolean = false): AccessibilityNodeInfo? {
        // Without this the test sees a remembered copy of the screen, sometimes a whole page behind.
        ui.clearCache()
        val found = mutableListOf<AccessibilityNodeInfo>()
        windows().sortedByDescending { it.layer }.forEach { w ->
            walk(w.root) { n ->
                val texts = listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
                if (n.isVisibleToUser && texts.any { if (exact) it == label else it.startsWith(label) }) found += n
            }
        }
        return found.firstOrNull { it.isEnabled } ?: found.firstOrNull()
    }

    private fun see(label: String, timeout: Long = 15_000, exact: Boolean = false): AccessibilityNodeInfo {
        val until = System.currentTimeMillis() + timeout
        while (true) {
            find(label, exact)?.let { return it }
            if (System.currentTimeMillis() > until) break
            Thread.sleep(200)
        }
        shot("missing-${label.replace(' ', '-')}")
        val texts = mutableListOf<String>()
        windows().forEach { w -> walk(w.root) { n -> (n.text ?: n.contentDescription)?.let { if (n.isVisibleToUser) texts += it.toString() } } }
        throw AssertionError("No \"$label\" on the screen, which shows: ${texts.distinct().joinToString(" | ").take(1500)}")
    }

    private fun tap(node: AccessibilityNodeInfo) {
        val r = Rect().also { node.getBoundsInScreen(it) }
        shell("input tap ${r.centerX()} ${r.centerY()}")
        Thread.sleep(700)
    }

    private fun tap(label: String, exact: Boolean = false, timeout: Long = 15_000) = tap(see(label, timeout, exact))

    private fun scrollTo(label: String) {
        repeat(6) {
            if (find(label) != null) return
            swipeUp()
        }
    }

    private fun swipeUp() {
        shell("input swipe ${metrics.widthPixels * 2 / 3} ${metrics.heightPixels * 3 / 4} ${metrics.widthPixels * 2 / 3} ${metrics.heightPixels / 3} 300")
        Thread.sleep(700)
    }

    private fun back() { shell("input keyevent 4"); Thread.sleep(700) }

    /** Empties a field and types into it. */
    private fun retype(label: String, text: String) {
        tap(label)
        shell("input keyevent 123" + " 67".repeat(20))
        shell("input text $text")
        Thread.sleep(500)
    }

    private fun hideKeyboard() { if ("mInputShown=true" in shell("dumpsys input_method")) back() }

    /** Opens one of the app's places: a tab on a phone, a sidebar row on a tablet. */
    private fun go(place: String) {
        if (wide) return tap(place)
        when (place) {
            "Movies", "TV Shows", "Music", "Collections", "Playlists" -> {
                tapTab("Library")
                if (find(place, exact = true) == null) tapTab("Library")
                // The row of places goes on past the edge of a small phone.
                if (find(place, exact = true) == null) find("Movies", exact = true)?.let {
                    val y = Rect().also(it::getBoundsInScreen).centerY()
                    shell("input swipe ${metrics.widthPixels * 4 / 5} $y ${metrics.widthPixels / 5} $y 300")
                    Thread.sleep(700)
                }
                tap(place, exact = true)
            }
            "Settings" -> { tapTab("Home"); tap("Settings and profile") }
            else -> tapTab(place)
        }
    }

    /** A tab's label can also be a title on the page; the tab is the lowest one on the screen. */
    private fun tapTab(name: String) {
        see(name)
        ui.clearCache()
        val tabs = mutableListOf<Pair<Int, AccessibilityNodeInfo>>()
        windows().forEach { w -> walk(w.root) { n ->
            if (n.isVisibleToUser && (n.text?.toString()?.startsWith(name) == true || n.contentDescription?.toString()?.startsWith(name) == true)) tabs += Rect().also { n.getBoundsInScreen(it) }.centerY() to n
        } }
        val tab = tabs.maxByOrNull { it.first }?.second
        assertNotNull("No $name tab", tab)
        tap(tab!!)
    }

    private fun wait(seconds: Int) = Thread.sleep(seconds * 1000L)

    // The walk

    @Test fun t1_onlineTour() {
        launch()
        see("Paper Comets", 60_000); wait(3)
        shot("01-home")
        go("Movies")
        see("Brass Garden"); wait(2)
        shot("02-movies")
        scrollTo("Northbound")
        tap("Northbound")
        see("Queue"); wait(2)
        shot("03-movie")
        go("TV Shows")
        see("Kitchen Physics"); wait(1)
        shot("05-tv-shows")
        tap("Harbor Lights")
        wait(2)
        shot("07-show")
        scrollTo("1. ")
        see("1. ")
        tap("Season 2")
        shot("08-show-season-2")
        scrollTo("Download Chapter 1")
        tap("Download Chapter 1")
        see("Recommended"); wait(1)
        shot("09-quality")
        tap("Download ·")
        wait(2)
        shot("10-show-downloading")
        scrollTo("2. ")
        tap("2. ")
        see("Harbor Lights"); wait(2)
        shot("11-episode")
        go("Collections"); wait(2)
        shot("12-collections")
        go("Playlists")
        see("Road Trip")
        shot("13-playlists")
        go("Downloads")
        see("Harbor Lights"); wait(1)
        shot("15-downloads")
    }

    @Test fun t2_search() {
        launch("--es screen search", "--es demoSearch light")
        see("Harbor Lights", 60_000); wait(2)
        shot("14-search")
    }

    @Test fun t3_queue() {
        launch()
        see("Paper Comets", 60_000)
        go("Movies")
        see("Brass Garden")
        scrollTo("Paper Comets")
        tap("Paper Comets")
        see("Play"); wait(1)
        // On the page, not the tab: the page's button is the higher of the two.
        tap(highest("Queue"))
        shot("20-queue-menu")
        tap("Add to queue")
        go("TV Shows")
        tap("Harbor Lights")
        see("Season 2"); wait(1)
        tap(highest("Queue"))
        tap("Add season to queue")
        wait(1)
        go("Queue")
        see("Paper Comets"); wait(1)
        shot("21-queue")
        launch()
        see("Paper Comets", 60_000)
        go("Queue")
        see("Paper Comets")
    }

    /** The button called [label] on the page itself, above the tab bar and right of the sidebar. */
    private fun highest(label: String): AccessibilityNodeInfo {
        see(label)
        ui.clearCache()
        val all = mutableListOf<Pair<Rect, AccessibilityNodeInfo>>()
        windows().forEach { w -> walk(w.root) { n -> if (n.isVisibleToUser && n.text?.toString()?.startsWith(label) == true) all += Rect().also { n.getBoundsInScreen(it) } to n } }
        return all.filter { !wide || it.first.left > 250 * metrics.density }.minBy { it.first.top }.second
    }

    @Test fun t4_settings() {
        launch()
        see("Paper Comets", 60_000)
        go("Settings")
        see("Plex account"); wait(1)
        shot("30-settings")
        listOf("Plex account", "Server", "Trackers", "Streaming quality", "Player", "Subtitles", "Downloads", "Storage", "Look", "Help and support", "About").forEachIndexed { i, page ->
            repeat(6) { if (onPage(page) == null) swipeUp() }
            tap(onPage(page) ?: throw AssertionError("No $page row in Settings"))
            wait(1)
            shot("%02d-settings-%s".format(31 + i, page.lowercase().replace(' ', '-')))
            back()
            see("Settings")
        }
    }

    private fun onPage(label: String): AccessibilityNodeInfo? {
        ui.clearCache()
        val all = mutableListOf<Pair<Rect, AccessibilityNodeInfo>>()
        windows().forEach { w -> walk(w.root) { n -> if (n.isVisibleToUser && n.text?.toString()?.startsWith(label) == true) all += Rect().also { n.getBoundsInScreen(it) } to n } }
        val bar = metrics.heightPixels - 80 * metrics.density
        return all.filter { if (wide) it.first.left > 250 * metrics.density else it.first.centerY() < bar }.minByOrNull { it.first.top }?.second
    }

    /** No connection at all: the same library, at once, with what isn't on the device greyed out. */
    @Test fun t5_offline() {
        launch()
        see("Paper Comets", 60_000)
        wait(20) // The library and its shows are saved in the background; a download from the tour finishes.
        mock("offline")
        launch()
        see("Paper Comets", 6_000)
        shot("40-offline-home-at-once")
        see("Offline", 60_000); wait(1)
        shot("41-offline-home")
        go("Movies")
        see("8 movies", 5_000); wait(1)
        shot("42-offline-movies")
        go("TV Shows")
        // A show never opened while online, so it can only come from the copy made in the background.
        tap("Kitchen Physics")
        wait(1); scrollTo("1. ")
        see("1. ", 5_000); wait(1)
        shot("43-offline-show-not-downloaded")
        back()
        tap("Harbor Lights")
        see("Season 2", 5_000)
        tap("Season 2"); wait(1)
        shot("44-offline-show")
        go("Queue"); wait(1)
        shot("45-offline-queue")
        go("Downloads"); wait(1)
        shot("46-offline-downloads")
        // The connection comes back by itself.
        mock("online")
        go("Home")
        val until = System.currentTimeMillis() + 60_000
        while (find("Offline", exact = true) != null && System.currentTimeMillis() < until) wait(1)
        assertTrue("still offline a minute after the server came back", find("Offline", exact = true) == null)
        shot("47-back-online")
    }

    /** Signing in with a password: a wrong one says so, the code is asked for, and the library opens by itself. */
    @Test fun t6_signIn() {
        mock("latency?seconds=0.8")
        try {
            launch("--ez demoSignInForm true")
            tap("Email or username")
            shell("input text twostep")
            tap("Password")
            shell("input text wrong")
            shot("50-sign-in")
            hideKeyboard()
            tap("Sign in", exact = true)
            see("That email, username or password isn't right.")
            shot("51-sign-in-wrong")
            // With the password showing, so a key the emulator dropped can be told from a wrong answer.
            tap("Show", exact = true)
            for (attempt in 1..4) {
                retype("Password", "siphon-demo")
                if (find("siphon-demo", exact = true) != null) break
            }
            see("siphon-demo", 1000, exact = true)
            hideKeyboard()
            tap("Sign in", exact = true)
            see("6-digit code")
            for (attempt in 1..3) {
                retype("6-digit code", "123456")
                if (attempt == 1) shot("52-sign-in-code")
                // The sixth digit signs in by itself.
                val until = System.currentTimeMillis() + 60_000
                while (find("Paper Comets") == null && find("That code isn't right") == null && System.currentTimeMillis() < until) wait(1)
                if (find("Paper Comets") != null) break
            }
            see("Paper Comets", 1000)
            shot("53-signed-in")
        } finally { mock("latency?seconds=0") }
    }

    /** Shows the player's controls if they have faded, and pauses so that they stay. */
    private fun pausePlayer() {
        val until = System.currentTimeMillis() + 30_000
        while (find("Play", exact = true) == null || find("Timeline") == null) {
            if (System.currentTimeMillis() > until) { shot("missing-player"); throw AssertionError("The player doesn't pause") }
            find("Pause", exact = true)?.let { tap(it) } ?: run {
                if (find("Play", exact = true) == null) shell("input tap ${metrics.widthPixels / 2} ${metrics.heightPixels / 3}")
                Thread.sleep(700)
            }
        }
    }

    /** Play on a title's page, which says Resume once it has been started. */
    private fun startPlaying() {
        see("Queue")
        tap(highest(if (find("Resume") != null) "Resume" else "Play"))
    }

    /** Whether a window holds the screen on, as the power manager sees it. */
    private fun screenHeld() = "WindowManager" in shell("dumpsys power").lines().filter { "SCREEN_BRIGHT_WAKE_LOCK" in it }.joinToString()

    private fun count(what: String) = Regex("$what:\\s+(\\d+)").find(shell("dumpsys meminfo com.au12.siphon"))?.groupValues?.get(1)?.toInt() ?: -1

    /** The player: every menu, the chapters, the lock, the screen staying on, and nothing left behind after closing it. */
    @Test fun t7_player() {
        launch()
        see("Paper Comets", 60_000)
        go("Movies")
        see("Brass Garden")
        scrollTo("Northbound")
        tap("Northbound") // An mkv; whichever player suits it.
        see("Queue"); wait(1)
        startPlaying()
        wait(4)
        assertTrue("the screen may sleep while a video plays", screenHeld())
        pausePlayer()
        shot("60-player")
        wait(12)
        assertTrue("the screen is still held on long after a pause", !screenHeld())
        tap("Chapters", exact = true)
        tap("The Letter"); wait(2)
        shot("61-player-chapter")
        tap("Audio, subtitles"); wait(1)
        shot("62-player-tracks")
        back()
        tap("More", exact = true); wait(1)
        shot("63-player-more")
        tap("Playback info"); wait(2)
        shot("64-player-info")
        tap("Close playback info")
        tap("More", exact = true)
        tap("Lock the controls")
        tap("Unlock the controls")
        pausePlayer()
        tap("More", exact = true)
        // It takes over paused, with the picture where it was. (The emulator has no decoder for this file, so the
        // built-in player hands it straight back to mpv: two changes of player.)
        tap("Switch to"); wait(10)
        pausePlayer()
        shot("65-player-other-engine")
        tap("Close", exact = true)
        see("Queue"); wait(1)
        // Opened and closed again and again: the closed players must be gone.
        repeat(8) {
            startPlaying(); wait(if (it % 2 == 0) 0 else 3)
            back(); wait(1)
        }
        see("Queue")
        shell("am send-trim-memory com.au12.siphon RUNNING_CRITICAL"); wait(8)
        val activities = count("Activities")
        println("PLAYER-TEST: after closing ten players: $activities activities, ${count("Views")} views")
        assertTrue("$activities activities are alive after closing the player", activities in 1..3)
        assertTrue("the screen is held on after the player closed", !screenHeld())
    }
}
