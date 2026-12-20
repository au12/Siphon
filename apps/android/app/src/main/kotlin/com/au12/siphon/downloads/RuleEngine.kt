package com.au12.siphon.downloads

import com.au12.siphon.AppLog
import com.au12.siphon.DeviceInfo
import com.au12.siphon.Prefs
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.DownloadPlan
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.Format
import com.au12.siphon.core.KeepRule
import com.au12.siphon.core.Planner
import com.au12.siphon.core.PlexException
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.core.RulePlanner
import com.au12.siphon.core.RuleStore
import com.au12.siphon.core.ServerCaps
import com.au12.siphon.core.SourceMedia
import com.au12.siphon.core.StorageAdd
import com.au12.siphon.core.RuleEpisode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Keep-downloaded rules: keeps the next unwatched episodes of chosen shows on the device and removes watched ones.
 * The decisions come from :core's RulePlanner and StoragePlanner (spec/reference.py), shared with the Apple apps.
 */
class RuleEngine(private val app: SiphonApp, private val session: Session, private val downloads: DownloadEngine, private val prefs: Prefs) {
    private val store = RuleStore(File(app.filesDir, "rules.json"))
    private val _rules = MutableStateFlow<List<KeepRule>>(emptyList())
    val rules: StateFlow<List<KeepRule>> = _rules.asStateFlow()
    private val _checking = MutableStateFlow<Set<String>>(emptySet())
    /** Rules being checked right now, for a spinner. */
    val checking: StateFlow<Set<String>> = _checking.asStateFlow()
    /** The download playing now, which is never removed. */
    @Volatile var playingId: String? = null
    private val busy = Mutex()
    @Volatile private var again = false
    @Volatile private var lastRun = 0L

    suspend fun start() = withContext(Dispatchers.IO) {
        _rules.value = store.load()
        if (_rules.value.isNotEmpty()) AppLog.info("Keep downloaded: ${_rules.value.size} show${if (_rules.value.size == 1) "" else "s"}")
        TransferJobs.scheduleRefresh(app, _rules.value.isNotEmpty())
    }

    fun rule(serverId: String, showKey: String): KeepRule? = _rules.value.firstOrNull { it.serverId == serverId && it.ratingKey == showKey }

    fun rule(id: String?): KeepRule? = id?.let { i -> _rules.value.firstOrNull { it.id == i } }

    /** Downloads a rule made, for its summary line. */
    fun downloadsOf(rule: KeepRule): List<DownloadRecord> = downloads.records.value.filter { it.ruleId == rule.id }

    /** Adds or changes a rule and checks it straight away. */
    suspend fun save(rule: KeepRule) {
        _rules.value = _rules.value.filter { it.id != rule.id } + rule
        persist()
        TransferJobs.scheduleRefresh(app, true)
        AppLog.info("Keep downloaded: ${rule.title}, next ${if (rule.limit == 0) "all" else rule.limit.toString()} unwatched at ${rule.presetId}")
        refresh(force = true, reason = "rule saved")
    }

    /** Stops keeping a show. Its downloads stay (as ordinary downloads) unless [removeDownloads]. */
    suspend fun stop(rule: KeepRule, removeDownloads: Boolean) {
        _rules.value = _rules.value.filter { it.id != rule.id }
        persist()
        TransferJobs.scheduleRefresh(app, _rules.value.isNotEmpty())
        for (r in downloads.records.value.filter { it.ruleId == rule.id }) {
            if (removeDownloads && r.id != playingId) downloads.remove(r.id) else downloads.adopt(r.id)
        }
        AppLog.info("Keep downloaded: stopped for ${rule.title}${if (removeDownloads) ", downloads removed" else ""}")
    }

    /** Checks every rule against the server. Throttled to once every two minutes unless forced; one run at a time. */
    suspend fun refresh(force: Boolean = false, reason: String) {
        if (_rules.value.isEmpty()) return
        if (!busy.tryLock()) { again = again || force; return }
        try {
            if (!force && System.currentTimeMillis() - lastRun < 120_000) return
            lastRun = System.currentTimeMillis()
            for (rule in _rules.value.filter { it.enabled }) check(rule.id, reason)
        } finally {
            busy.unlock()
        }
        if (again) {
            again = false
            refresh(force = true, reason = "changed while checking")
        }
    }

    /** Without a connection, watched downloads can still be removed as their rules say; nothing is added. */
    suspend fun tidyOffline() {
        val now = System.currentTimeMillis() / 1000
        for (rule in _rules.value.filter { it.enabled }) {
            val mine = downloads.records.value.filter { it.ruleId == rule.id }
            val plan = RulePlanner.plan(rule.spec, emptyList(), mine.map { it.ruleRecord(it.id == playingId) }, now)
            for (id in plan.remove) {
                val r = downloads.record(id) ?: continue
                if (!r.watched) continue
                AppLog.info("Keep downloaded: removing watched ${r.displayTitle}")
                downloads.remove(id)
            }
        }
    }

    private suspend fun check(id: String, reason: String) {
        val rule = rule(id) ?: return
        _checking.value = _checking.value + id
        try {
            val client = session.client(rule.serverId)
            if (client == null) {
                tidyOffline()
                setNote(id, "Waiting for ${rule.serverName} to be reachable")
                return
            }
            val leaves = try {
                client.allLeaves(rule.ratingKey)
            } catch (e: PlexException.NotFound) {
                setNote(id, "This show is no longer on ${rule.serverName}.")
                return
            } catch (e: Exception) {
                setNote(id, "Couldn't check ${rule.serverName}: ${e.message}")
                return
            }
            val episodes = leaves.filter { it.type == "episode" }.map { RuleEpisode(it.ratingKey, it.parentIndex ?: 1, it.index ?: 0, it.isWatched) }
            val playing = playingId
            val mine = downloads.records.value.filter { it.serverId == rule.serverId && it.showRatingKey == rule.ratingKey }
            val plan = RulePlanner.plan(rule.spec, episodes, mine.map { it.ruleRecord(it.id == playing) }, System.currentTimeMillis() / 1000)
            for (rid in plan.remove) {
                downloads.record(rid)?.let { AppLog.info("Keep downloaded: removing ${it.displayTitle} (${if (it.watched) "watched" else "no longer wanted"})") }
                downloads.remove(rid)
            }
            val note = if (plan.add.isNotEmpty()) add(plan.add, rule, client) else null
            _rules.value = _rules.value.map { if (it.id == id) it.copy(lastChecked = System.currentTimeMillis(), note = note) else it }
            persist()
            AppLog.info("Keep downloaded: checked ${rule.title} ($reason): ${plan.add.size} to add, ${plan.remove.size} removed${note?.let { "; $it" } ?: ""}")
        } finally {
            _checking.value = _checking.value - id
        }
    }

    /** Plans each new episode at the rule's quality, makes room if allowed, and adds what fits, in order. */
    private suspend fun add(keys: List<String>, rule: KeepRule, client: PlexServerClient): String? {
        val state = session.state.value
        val server = state.servers.firstOrNull { it.id == rule.serverId } ?: return "${rule.serverName} isn't on your account any more."
        val items = try { client.metadata(keys) } catch (e: Exception) { return "Couldn't read the new episodes: ${e.message}" }
        val byKey = items.associateBy { it.ratingKey }
        val caps = DeviceInfo.profile(app)
        val serverCaps = if (rule.serverId == state.server?.id) state.serverCaps else ServerCaps(state.account?.hasPlexPass ?: false, null)
        val planned = mutableListOf<Planned>()
        for (key in keys) {
            val m = byKey[key] ?: continue
            if (!m.isPlayable) continue
            val source = m.sourceMedia(m.bestMediaIndex) ?: continue
            val plan = Planner.plan(source, rule.presetId, caps, serverCaps, prefs.policy) ?: continue
            if (plan.kind == DownloadPlan.Kind.UNAVAILABLE) return "Converting needs Plex Pass. Choose Original for this show."
            planned += Planned(m, m.bestMediaIndex, source, plan)
        }
        val storage = downloads.storagePlan(planned.map { StorageAdd(it.item.ratingKey, it.plan.bytes) }, playingId)
        for (rid in storage.evict) {
            downloads.record(rid)?.let { AppLog.info("Keep downloaded: making room by removing watched ${it.displayTitle}") }
            downloads.remove(rid)
        }
        val accepted = storage.accept.toSet()
        for (p in planned.filter { it.item.ratingKey in accepted }) {
            downloads.add(p.item, rule.presetId, p.plan, p.source, p.mediaIndex, server, ruleId = rule.id)
        }
        val blocked = storage.blocked ?: return null
        return if (blocked.reason == "limit") "Paused: your storage limit needs ${Format.bytes(blocked.shortBytes)} more room."
        else "Paused: this device needs ${Format.bytes(blocked.shortBytes)} more free space."
    }

    private data class Planned(val item: PlexMetadata, val mediaIndex: Int, val source: SourceMedia, val plan: DownloadPlan)

    private fun setNote(id: String, note: String?) {
        _rules.value = _rules.value.map { if (it.id == id) it.copy(note = note, lastChecked = System.currentTimeMillis()) else it }
        runCatching { store.save(_rules.value) }
    }

    private suspend fun persist() = withContext(Dispatchers.IO) {
        runCatching { store.save(_rules.value) }.onFailure { AppLog.error("Couldn't save keep-downloaded rules: ${it.message}") }
    }
}
