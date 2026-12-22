package com.au12.siphon.ui

import android.os.Build
import androidx.compose.foundation.layout.size
import com.au12.siphon.AppLog
import com.au12.siphon.BuildConfig
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.ConnectionPicker
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.PlexException
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Check everything" and the one-file report, for when something doesn't work. */
object Checkup {
    class Fix(val label: String, val run: (SiphonApp, Nav) -> Unit)
    class Result(val title: String, val ok: Boolean, val detail: String, val fix: Fix? = null)

    /** In the order Siphon depends on them. */
    val steps: List<suspend (SiphonApp) -> Result> = listOf(::network, ::plex, ::server, ::library, ::downloads, ::room)

    private suspend fun network(app: SiphonApp): Result {
        val c = app.conditions.current.value
        return Result(if (c.online) "This device is online" else "This device has no connection", c.online,
            if (!c.online) "Downloads play and the saved library opens. Everything else waits for a connection." else if (c.metered) "On mobile data or a metered network." else "On Wi-Fi or a cable.")
    }

    private suspend fun plex(app: SiphonApp): Result {
        val again = Fix("Sign in again") { _, nav -> nav.push(Screen.SignInAgain) }
        return try {
            val a = app.session.checkAccount() ?: return Result("Not signed in", false, "Sign in to Plex to see your library.", again)
            Result("Plex accepts your sign-in", true, if (a.hasPlexPass) "Plex Pass is active." else "No Plex Pass, so downloads are original files.")
        } catch (e: CancellationException) { throw e } catch (e: PlexException.Unauthorized) {
            Result("Plex wants you to sign in again", false, "The saved sign-in has run out or was removed.", again)
        } catch (e: Exception) {
            Result("plex.tv didn't answer", false, "${e.message} At home, your server can still work without it.")
        }
    }

    private suspend fun server(app: SiphonApp): Result {
        val s = app.session.state.value.server
            ?: return Result("No Plex server found", false, "This account has no server of its own and none is shared with it.", Fix("Look again") { a, _ -> a.session.retry() })
        app.session.connect()
        app.session.state.value.client?.let { return Result("Your server answers", true, "${s.name}, ${if (ConnectionPicker.isLocal(it.base)) "over your home network" else "over the internet"}.") }
        return Result("${s.name} doesn't answer", false, "Tried ${s.connections.size} address${if (s.connections.size == 1) "" else "es"}. Check that the server is on, and for use away from home, that Remote Access is on in its settings.",
            Fix("Try again") { a, _ -> a.session.retry() })
    }

    private suspend fun library(app: SiphonApp): Result {
        val n = app.library.state.value.lists.values.sumOf { it.size }
        return if (n > 0) Result("Your library is saved here", true, "${"%,d".format(n)} movies and shows open without a connection.")
            else Result("No library saved yet", false, "Open Siphon with a connection to your server and give it a minute.", Fix("Read it now") { a, _ -> a.scope.launch { a.library.open(0) } })
    }

    private suspend fun downloads(app: SiphonApp): Result {
        val records = app.downloads.records.value
        val bad = app.downloads.preflight()
        val failed = records.filter { it.state == DownloadState.FAILED }
        val ready = records.count { it.state == DownloadState.READY }
        val n = bad.size + failed.size
        if (n == 0) return Result(if (ready == 0) "No downloads yet" else "Downloads are complete", true, if (ready == 0) "Nothing to check." else "All $ready are whole and were checked to play.")
        return Result("$n download${if (n == 1) " needs" else "s need"} attention", false,
            (bad.map { "${it.first.displayTitle}: ${it.second}" } + failed.map { "${it.displayTitle}: ${it.error ?: "failed"}" }).take(5).joinToString("\n"), Fix("Open Downloads") { _, nav -> nav.select("downloads") })
    }

    private suspend fun room(app: SiphonApp): Result {
        val free = app.downloads.freeBytes()
        val keep = app.prefs.storage.keepFreeBytes
        return Result(if (free > keep) "There's room for downloads" else "Storage is nearly full", free > keep, "${Format.bytes(free)} free. Siphon always leaves ${Format.bytes(keep)}.")
    }

    /** Diagnosis first, then how downloads stand, then the log. */
    suspend fun report(app: SiphonApp): File {
        val out = mutableListOf("# Siphon report", "", "Siphon ${BuildConfig.VERSION_NAME} on Android ${Build.VERSION.RELEASE} (${Build.MANUFACTURER} ${Build.MODEL})", "")
        for (step in steps) step(app).let { out += "- ${if (it.ok) "OK" else "PROBLEM"}: ${it.title}. ${it.detail.replace("\n", "; ")}" }
        val p = app.prefs
        out += listOf("", "## Settings", "Quality ${p.defaultPreset.value}, player ${p.engine.value}, mobile data ${p.allowCellular.value}, charging only ${p.chargingOnly.value}, at once ${p.simultaneous.value}, limit ${p.storageLimitGB.value} GB", "", "## Downloads")
        app.downloads.records.value.take(200).forEach { r ->
            out += "- ${r.displayTitle}: ${r.state}, ${r.presetId}, ${r.plan.kind}, ${r.engine}, ${Format.bytes(app.downloads.bytesDone(r))} of ${Format.bytes(r.bytesTotal)}${r.error?.let { ", $it" } ?: ""}${r.verify?.let { ", check: ${it.detail}" } ?: ""}"
        }
        val log = AppLog.text()
        out += listOf("", "## Newest trouble") + log.lines().filter { " ERROR " in it }.takeLast(30).ifEmpty { listOf("None") } + listOf("", "## Log", log)
        // Server and account names can turn up in messages.
        val s = app.session.state.value
        val names = s.servers.map { it.name } + listOfNotNull(s.account?.username, s.account?.title, s.account?.email) + s.homeUsers.map { it.title }
        val text = names.filter { it.length > 2 }.fold(AppLog.redact(out.joinToString("\n"))) { all, name -> all.replace(name, "•••") }
        return withContext(Dispatchers.IO) {
            // The folder FileProvider may share from.
            File(app.cacheDir, "siphon-report-${java.time.LocalDate.now()}.md").apply { writeText(text) }
        }
    }
}
