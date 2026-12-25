package com.au12.siphon.downloads

import android.content.Context
import android.content.Intent
import android.os.StatFs
import androidx.core.content.ContextCompat
import com.au12.siphon.AppLog
import com.au12.siphon.Prefs
import com.au12.siphon.Session
import com.au12.siphon.SiphonApp
import com.au12.siphon.core.ByteRange
import com.au12.siphon.core.ContentRange
import com.au12.siphon.core.DiskState
import com.au12.siphon.core.Evictable
import com.au12.siphon.core.StorageAdd
import com.au12.siphon.core.StoragePlan
import com.au12.siphon.core.StoragePlanner
import com.au12.siphon.core.TransferGate
import com.au12.siphon.ui.statusLine
import com.au12.siphon.core.DownloadPlan
import com.au12.siphon.core.DownloadRecord
import com.au12.siphon.core.DownloadState
import com.au12.siphon.core.Format
import com.au12.siphon.core.LibraryStore
import com.au12.siphon.core.LocalSubtitle
import com.au12.siphon.core.PlexException
import com.au12.siphon.core.PlexMetadata
import com.au12.siphon.core.PlexQueueItem
import com.au12.siphon.core.PlexServer
import com.au12.siphon.core.PlexServerClient
import com.au12.siphon.core.QueueOrder
import com.au12.siphon.core.SourceMedia
import com.au12.siphon.core.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs every download: asks Plex to convert when needed, moves the bytes in chunks (each written at its
 * offset and synced before it counts), checks the result, and keeps the offline library and watch state.
 */
/** What the download engine tells the rest of the app. */
sealed class DownloadEvent {
    data class Ready(val record: DownloadRecord) : DownloadEvent()
    data class Failed(val record: DownloadRecord) : DownloadEvent()
    /** The watched state changed (here, on another device, or on the server). */
    data class Watched(val record: DownloadRecord) : DownloadEvent()
}

class DownloadEngine(private val app: SiphonApp, private val session: Session, private val prefs: Prefs, val conditions: ConditionsMonitor) {
    val root: File = File(app.getExternalFilesDir(null) ?: app.filesDir, "Downloads")
    val store = LibraryStore(root)
    private val _records = MutableStateFlow<List<DownloadRecord>>(emptyList())
    val records: StateFlow<List<DownloadRecord>> = _records.asStateFlow()
    private val _live = MutableStateFlow<Map<String, Long>>(emptyMap())
    val live: StateFlow<Map<String, Long>> = _live.asStateFlow()
    private val _unreadable = MutableStateFlow<List<String>>(emptyList())
    val unreadable: StateFlow<List<String>> = _unreadable.asStateFlow()
    private val _holds = MutableStateFlow<Map<String, TransferGate.Reason>>(emptyMap())
    /** Why a download is waiting instead of moving bytes (Wi-Fi only, charging only, offline). */
    val holds: StateFlow<Map<String, TransferGate.Reason>> = _holds.asStateFlow()
    private val _events = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 32)
    /** Ready, failed and watched changes: notifications and keep-downloaded rules listen. */
    val events: SharedFlow<DownloadEvent> = _events.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val jobs = ConcurrentHashMap<String, Job>()
    private val verifying = ConcurrentHashMap.newKeySet<String>()
    private val verifyAttempts = ConcurrentHashMap<String, Int>()
    private val requeues = ConcurrentHashMap<String, Int>()
    private val inFlightBytes = ConcurrentHashMap<String, Long>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var loaded = false
    @Volatile var appVisible = true

    fun start() {
        scope.launch {
            val (recs, bad) = store.load()
            _records.value = recs
            _unreadable.value = bad
            loaded = true
            AppLog.info("Library: ${recs.size} downloads${if (bad.isEmpty()) "" else ", unreadable: $bad"}")
            // Anything mid-transfer when the app last stopped carries on.
            while (isActive) {
                runCatching { schedule() }.onFailure { AppLog.error("Scheduler: ${it.message}") }
                withTimeoutOrNull(3000) { wake.receive() }
            }
        }
    }

    fun pump() { wake.trySend(Unit) }

    // MARK: Queries

    fun record(id: String) = _records.value.firstOrNull { it.id == id }
    fun record(serverId: String, ratingKey: String) = record(DownloadRecord.makeId(serverId, ratingKey))
    fun bytesDone(r: DownloadRecord) = minOf(r.bytesTotal, r.bytesDone + (_live.value[r.id] ?: 0))
    fun fraction(r: DownloadRecord): Double = if (r.bytesTotal > 0) minOf(1.0, bytesDone(r).toDouble() / r.bytesTotal) else 0.0
    fun file(r: DownloadRecord, part: Int = 0) = store.file(r, part)
    fun dir(r: DownloadRecord) = store.directory(r.id)
    val usedBytes: Long get() = _records.value.sumOf { it.bytesDone }

    // MARK: Storage

    /** Free space, what downloads take, and what queued downloads still have to bring. */
    fun diskState(): DiskState {
        val pending = _records.value.filter { it.state != DownloadState.READY && it.state != DownloadState.FAILED }
            .sumOf { maxOf(0L, it.bytesTotal - it.bytesDone) }
        return DiskState(freeBytes(), usedBytes, pending)
    }

    /** Watched downloads that a keep-downloaded rule added: the only ones removed automatically to make room. */
    fun evictable(except: String?): List<Evictable> = _records.value
        .filter { it.state == DownloadState.READY && it.watched && it.ruleId != null && it.id != except }
        .map { Evictable(it.id, it.bytesTotal, it.watchedAt?.let { at -> at / 1000 }) }

    /** Which of [adds] fit under the storage settings, and what to remove to make room for them. */
    fun storagePlan(adds: List<StorageAdd>, playing: String?): StoragePlan =
        StoragePlanner.plan(prefs.storage, diskState(), adds, evictable(playing))

    // MARK: Conditions

    /** Why this download may not move bytes right now, or null. */
    fun gate(r: DownloadRecord): TransferGate.Reason? = TransferGate.check(prefs.conditions, conditions.current.value, r.downloadNow)

    /** "Download now": this one ignores Wi-Fi only and charging only from here on. */
    fun downloadNow(id: String) {
        update(id) { if (it.state == DownloadState.PAUSED) it.copy(downloadNow = true, state = DownloadState.QUEUED, error = null) else it.copy(downloadNow = true) }
        _holds.update { it - id }
        ensureService()
        pump()
    }

    private fun hold(id: String, reason: TransferGate.Reason) {
        if (_holds.value[id] == reason) return
        _holds.update { it + (id to reason) }
        jobs.remove(id)?.cancel()
        clearLive(id)
        AppLog.info("${record(id)?.displayTitle ?: id}: ${TransferGate.message(reason)}")
    }

    private fun release(id: String) {
        if (id in _holds.value) _holds.update { it - id }
    }

    /** The line under a download: why it waits, or where it stands. */
    fun status(r: DownloadRecord): String {
        val reason = _holds.value[r.id]
        if (reason != null && (r.state == DownloadState.DOWNLOADING || r.state == DownloadState.QUEUED)) {
            return TransferGate.message(reason) + if (r.bytesDone > 0) " · ${(fraction(r) * 100).toInt()} %" else ""
        }
        return statusLine(r, fraction(r), bytesDone(r))
    }

    /** A rule stopped keeping this download: it becomes an ordinary one the person manages. */
    fun adopt(id: String) { update(id) { it.copy(ruleId = null) } }
    fun freeBytes(): Long = runCatching { root.mkdirs(); StatFs(root.path).availableBytes }.getOrDefault(0)

    fun nextEpisode(after: DownloadRecord): DownloadRecord? {
        val show = after.showRatingKey ?: return null
        val key = (after.seasonIndex ?: 0) * 10_000 + (after.episodeIndex ?: 0)
        return _records.value.filter { it.state == DownloadState.READY && it.showRatingKey == show && it.serverId == after.serverId }
            .filter { (it.seasonIndex ?: 0) * 10_000 + (it.episodeIndex ?: 0) > key }
            .minByOrNull { (it.seasonIndex ?: 0) * 10_000 + (it.episodeIndex ?: 0) }
    }

    // MARK: Changing records

    private fun update(id: String, change: (DownloadRecord) -> DownloadRecord): DownloadRecord? {
        val updated: DownloadRecord
        synchronized(lock) {
            val list = _records.value
            val i = list.indexOfFirst { it.id == id }
            if (i < 0) return null
            val r = change(list[i])
            if (r == list[i]) return r
            _records.value = list.toMutableList().also { it[i] = r }
            updated = r
        }
        saveLatest(id)
        return updated
    }

    private val saving = Any()

    /**
     * Writes a record as it is now. Chunks finish side by side, so what one of them changed may already be out of date
     * by the time it's written, and a download removed meanwhile mustn't come back as a file.
     */
    private fun saveLatest(id: String) = synchronized(saving) {
        val r = record(id) ?: return@synchronized
        runCatching { store.save(r) }.onFailure { AppLog.error("Couldn't save ${r.displayTitle}: ${it.message}") }
        Unit
    }

    suspend fun add(item: PlexMetadata, presetId: String, plan: DownloadPlan, source: SourceMedia, mediaIndex: Int, server: PlexServer,
                    ruleId: String? = null): DownloadRecord? =
        withContext(Dispatchers.IO) {
            record(server.id, item.ratingKey)?.let { existing ->
                if (existing.state != DownloadState.FAILED && existing.state != DownloadState.PAUSED) return@withContext existing
                remove(existing.id)
            }
            val order = (_records.value.maxOfOrNull { it.order } ?: 0.0) + 1
            val r = DownloadRecord.create(server.id, server.name, item, presetId, plan, source, mediaIndex, order)
                .copy(ruleId = ruleId, accountId = session.state.value.account?.id)
            try { store.save(r) } catch (e: Exception) { AppLog.error("Couldn't save the new download: ${e.message}"); return@withContext null }
            synchronized(lock) { _records.value = _records.value + r }
            AppLog.info("Queued ${r.displayTitle} [$presetId, ${plan.kind}, engine ${r.engine}, ${Format.size(plan)}${if (ruleId != null) ", kept by a rule" else ""}]")
            scope.launch { fetchExtras(r, item) }
            ensureService()
            pump()
            r
        }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        val r = record(id) ?: return@withContext
        jobs.remove(id)?.cancel()
        synchronized(lock) { _records.value = _records.value.filter { it.id != id } }
        clearLive(id)
        release(id)
        synchronized(saving) { store.remove(id) }
        cleanupServer(r)
        pump()
    }

    fun pause(id: String) {
        jobs.remove(id)?.cancel()
        clearLive(id)
        update(id) { it.copy(state = DownloadState.PAUSED) }
        pump()
    }

    fun resume(id: String) {
        update(id) { it.copy(state = DownloadState.QUEUED, error = null) }
        ensureService()
        pump()
    }

    fun retry(id: String) {
        verifyAttempts.remove(id)
        requeues.keys.removeAll { it.startsWith(id) }
        record(id)?.let { r ->
            if (r.needsServer && !r.parts.all { it.isComplete }) {
                // A conversion that failed on the server is asked for again from scratch.
                scope.launch { cleanupServer(r) }
                update(id) { rec -> rec.copy(parts = rec.parts.map { if (!it.isComplete && it.total == null) it.copy(queueItem = null) else it }) }
            }
        }
        update(id) { r -> r.copy(error = null, state = if (r.parts.all { it.isComplete }) DownloadState.VERIFYING else DownloadState.QUEUED) }
        ensureService()
        pump()
    }

    fun move(queue: List<DownloadRecord>, from: Int, to: Int) {
        for ((id, order) in QueueOrder.move(queue.map { it.id }, from, to)) update(id) { it.copy(order = order) }
        synchronized(lock) { _records.value = _records.value.sortedBy { it.order } }
        pump()
    }

    // MARK: Watch state

    fun saveProgress(id: String, ms: Long, durationMs: Long) {
        val was = record(id)?.watched
        val changed = update(id) { r ->
            val watched = durationMs > 0 && ms >= durationMs * 0.9
            (if (watched) r.markWatched(true) else r).copy(viewOffsetMs = if (watched) 0 else maxOf(0, ms), watchDirty = true,
                watchChangedAt = System.currentTimeMillis(), lastPlayedAt = System.currentTimeMillis())
        }
        if (changed != null && was == false && changed.watched) {
            _events.tryEmit(DownloadEvent.Watched(changed))
            com.au12.siphon.trackers.TrackerSync.watched(changed.serverId, changed.ratingKey)
        }
    }

    fun setWatched(id: String, watched: Boolean) {
        val changed = update(id) { it.markWatched(watched).copy(viewOffsetMs = 0, watchDirty = true, watchChangedAt = System.currentTimeMillis()) }
        if (changed != null) {
            _events.tryEmit(DownloadEvent.Watched(changed))
            if (watched) com.au12.siphon.trackers.TrackerSync.watched(changed.serverId, changed.ratingKey)
        }
        scope.launch { syncWatchState() }
    }

    /** Downloads made by the profile in use (or before profiles were tracked): the ones whose watch state syncs now. */
    private fun mine(): List<DownloadRecord> {
        val me = session.state.value.account?.id
        return _records.value.filter { it.accountId == null || it.accountId == me }
    }

    suspend fun syncWatchState() {
        for (r in mine().filter { it.watchDirty }) {
            val client = session.client(r.serverId) ?: continue
            try {
                if (r.watched) client.scrobble(r.ratingKey) else {
                    client.unscrobble(r.ratingKey)
                    if (r.viewOffsetMs > 0) client.setProgress(r.ratingKey, r.viewOffsetMs)
                }
                update(r.id) { if (it.watchChangedAt == r.watchChangedAt) it.copy(watchDirty = false) else it }
            } catch (e: Exception) {
                AppLog.info("Watch state sync waits: ${e.message}")
            }
        }
        for ((serverId, recs) in mine().filter { it.state == DownloadState.READY && !it.watchDirty }.groupBy { it.serverId }) {
            val client = session.client(serverId) ?: continue
            val items = runCatching { client.metadata(recs.map { it.ratingKey }) }.getOrNull() ?: continue
            for (item in items) {
                val id = DownloadRecord.makeId(serverId, item.ratingKey)
                val before = record(id)
                val seen = item.lastViewedAt?.let { it * 1000 } ?: System.currentTimeMillis()
                val after = update(id) { r -> if (r.watchDirty) r else r.markWatched(item.isWatched, seen).copy(viewOffsetMs = item.viewOffset ?: 0) }
                if (before != null && after != null && before.watched != after.watched) _events.tryEmit(DownloadEvent.Watched(after))
            }
        }
    }

    // MARK: Scheduling

    private suspend fun schedule() {
        if (!loaded) return
        val list = _records.value.sortedBy { it.order }
        val slots = prefs.simultaneous.value
        // Downloads held back by Wi-Fi only or charging only don't take a slot from one the person said to download now.
        var transferring = list.count { it.state == DownloadState.DOWNLOADING && jobs[it.id]?.isActive == true && gate(it) == null }
        var atServer = list.count { it.state == DownloadState.WAITING_FOR_SERVER || it.state == DownloadState.CONVERTING }
        for (r in list) {
            val current = record(r.id) ?: continue
            when (current.state) {
                DownloadState.QUEUED -> when {
                    current.plan.kind == DownloadPlan.Kind.UNAVAILABLE -> fail(current.id, "Converting downloads needs Plex Pass.")
                    current.needsServer -> when {
                        current.parts.all { it.queueItem != null } -> update(current.id) { it.copy(state = DownloadState.WAITING_FOR_SERVER) }
                        atServer < slots + 1 -> { atServer++; beginConversion(current) }
                    }
                    transferring < slots -> {
                        val reason = gate(current)
                        if (reason != null) hold(current.id, reason) else { release(current.id); transferring++; startTransfer(current) }
                    }
                }
                DownloadState.DOWNLOADING -> {
                    val reason = gate(current)
                    if (reason != null) {
                        hold(current.id, reason)
                    } else if (jobs[current.id]?.isActive != true && (transferring < slots || current.needsServer)) {
                        release(current.id)
                        transferring++
                        startTransfer(current)
                    }
                }
                DownloadState.VERIFYING -> verify(current.id)
                else -> {}
            }
        }
        pollConversions()
        ensureService()
    }

    /** Keeps the process working while downloads are active: a transfer job, the foreground service, or a background job. */
    fun ensureService() {
        if (_records.value.none { it.state.isActive }) return
        runCatching { TransferJobs.ensure(app, this, AppVisibility.visible) }
            .onFailure { AppLog.info("Couldn't arrange background downloading: ${it.message}") }
    }

    private fun startTransfer(r: DownloadRecord) {
        if (jobs[r.id]?.isActive == true) return
        update(r.id) { it.copy(state = DownloadState.DOWNLOADING, error = null) }
        jobs[r.id] = scope.launch {
            try {
                transfer(r.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.error("${r.displayTitle}: ${e.message}")
            } finally {
                clearLive(r.id)
                pump()
            }
        }
    }

    private suspend fun transfer(id: String) {
        val client = session.client(record(id)?.serverId ?: return) ?: run {
            update(id) { it.copy(error = "Waiting for ${it.serverName} to be reachable.") }
            delay(20_000)
            return
        }
        update(id) { it.copy(error = null) }
        val start = record(id) ?: return
        val remaining = _records.value.filter { it.state == DownloadState.DOWNLOADING }.sumOf { maxOf(0, it.bytesTotal - it.bytesDone) }
        if (freeBytes() - remaining < LibraryStore.RESERVE) {
            fail(id, "Not enough free space: ${Format.bytes(remaining)} still to download and ${Format.bytes(freeBytes())} free. Free some space, then tap Retry.")
            return
        }
        for (index in start.parts.indices) {
            var part = record(id)?.parts?.getOrNull(index) ?: return
            if (part.isComplete) continue
            if (part.total == null) {
                // A conversion: ask for one byte to learn its size, or hear that it isn't done.
                val total = probe(client, record(id) ?: return, index) ?: return
                update(id) { r -> r.copy(parts = r.parts.toMutableList().also { it[index] = it[index].reset(total) }) }
                part = record(id)?.parts?.getOrNull(index) ?: return
            }
            val url = urlFor(client, record(id) ?: return, index) ?: run { update(id) { it.copy(state = DownloadState.QUEUED) }; return }
            val dest = file(record(id) ?: return, index)
            dest.parentFile?.mkdirs()
            val total = part.total ?: return
            val ranges = part.ranges
            RandomAccessFile(dest, "rw").use { raf ->
                val channel = raf.channel
                val gate = Semaphore(3)
                coroutineScope {
                    part.missing.map { chunk ->
                        async {
                            gate.withPermit {
                                fetchChunk(client, url, id, index, chunk, ranges[chunk], total, channel)
                            }
                        }
                    }.awaitAll()
                }
            }
            if (record(id)?.parts?.getOrNull(index)?.isComplete != true) return
        }
        val done = record(id) ?: return
        if (done.parts.all { it.isComplete }) {
            update(id) { it.copy(state = DownloadState.VERIFYING) }
            AppLog.info("${done.displayTitle}: all ${Format.bytes(done.bytesTotal)} downloaded; checking it plays")
            verify(id)
        }
    }

    private fun urlFor(client: PlexServerClient, r: DownloadRecord, index: Int): String? {
        val part = r.parts[index]
        part.remotePath?.let { return client.partUrl(it) }
        val item = part.queueItem ?: return null
        val queue = queueId(r.serverId) ?: return null
        return client.queueMediaUrl(queue, item)
    }

    private class ChunkFailure(message: String, val fatal: Boolean = false, val newTotal: Long? = null, val notReady: Boolean = false) : Exception(message)

    private suspend fun fetchChunk(client: PlexServerClient, url: String, id: String, part: Int, chunk: Int, range: ByteRange, total: Long,
                                   channel: java.nio.channels.FileChannel) {
        val key = "$id|$part|$chunk"
        var attempt = 0
        var client = client
        var url = url
        while (true) {
            record(id)?.let { r -> gate(r)?.let { reason -> hold(id, reason); throw CancellationException("waiting: ${reason.wire}") } }
            try {
                val request = client.authorized(url, mapOf("Range" to range.header))
                session.http.ok.newCall(request).await().use { resp ->
                    when (resp.code) {
                        206 -> {}
                        200 -> if (!(range.start == 0L && resp.body?.contentLength() == total)) throw ChunkFailure("The server ignored the byte range.")
                        401, 403 -> throw ChunkFailure("Plex refused the download. The server's owner may have turned off downloads for your account, or your sign-in expired.", fatal = true)
                        404, 410 -> throw ChunkFailure("gone", fatal = true)
                        503 -> throw ChunkFailure("not ready", notReady = true)
                        else -> throw IOException("the server answered ${resp.code}")
                    }
                    if (resp.code == 206) {
                        val cr = ContentRange.parse(resp.header("Content-Range")) ?: throw IOException("No Content-Range in the answer.")
                        if (cr.total != null && cr.total != total) throw ChunkFailure("The file on the server changed.", newTotal = cr.total)
                        if (cr.start != range.start || cr.end != range.end) throw IOException("Got bytes ${cr.start}-${cr.end} for ${range.start}-${range.end}.")
                    }
                    val body = resp.body ?: throw IOException("No data.")
                    val source = body.byteStream()
                    val buffer = ByteArray(256 * 1024)
                    var position = range.start
                    var written = 0L
                    while (written < range.length) {
                        val n = source.read(buffer, 0, minOf(buffer.size.toLong(), range.length - written).toInt())
                        if (n < 0) break
                        val bb = ByteBuffer.wrap(buffer, 0, n)
                        while (bb.hasRemaining()) position += channel.write(bb, position)
                        written += n
                        inFlightBytes[key] = written
                        publishLive(id)
                    }
                    if (written != range.length) throw IOException("The connection ended early (${written} of ${range.length} bytes).")
                    channel.force(false)
                }
                inFlightBytes.remove(key)
                update(id) { r -> r.copy(parts = r.parts.toMutableList().also { it[part] = it[part].markDone(chunk) }) }
                publishLive(id)
                return
            } catch (e: CancellationException) {
                inFlightBytes.remove(key)
                throw e
            } catch (e: ChunkFailure) {
                inFlightBytes.remove(key)
                val r = record(id) ?: throw CancellationException()
                when {
                    e.newTotal != null -> {
                        AppLog.info("${r.displayTitle}: the file on the server changed size; starting that part over")
                        runCatching { file(r, part).delete() }
                        update(id) { rec -> rec.copy(parts = rec.parts.toMutableList().also { it[part] = it[part].reset(e.newTotal) }) }
                        throw CancellationException("restart")
                    }
                    e.notReady -> {
                        update(id) { it.copy(state = DownloadState.CONVERTING) }
                        throw CancellationException("not ready")
                    }
                    e.message == "gone" && r.needsServer && (requeues["$id|$part"] ?: 0) < 2 -> {
                        requeues["$id|$part"] = (requeues["$id|$part"] ?: 0) + 1
                        update(id) { rec -> rec.copy(state = DownloadState.QUEUED, parts = rec.parts.toMutableList().also { it[part] = it[part].copy(queueItem = null).reset(null) }) }
                        throw CancellationException("requeue")
                    }
                    e.fatal -> { fail(id, if (e.message == "gone") "The file is no longer on the server." else e.message ?: "Failed"); throw CancellationException("failed") }
                    else -> attempt = retryOrFail(id, chunk, attempt, e.message ?: "error")
                }
            } catch (e: IOException) {
                inFlightBytes.remove(key)
                // Wi-Fi went away (or the charger) and the person asked to wait for it: not a failure, just a pause.
                conditions.refresh()
                record(id)?.let { r -> gate(r)?.let { reason -> hold(id, reason); throw CancellationException("waiting: ${reason.wire}") } }
                // The connection may have changed (left home): pick a fresh one for the retry.
                record(id)?.let { session.forget(it.serverId) }
                attempt = retryOrFail(id, chunk, attempt, e.message ?: "network error")
                client = reconnect(id)
                url = urlFor(client, record(id) ?: throw CancellationException(), part) ?: throw CancellationException("no address")
            } catch (e: PlexException) {
                inFlightBytes.remove(key)
                attempt = retryOrFail(id, chunk, attempt, e.message ?: "error")
            }
        }
    }

    /** The server at whatever address works now. While none does, the download waits; that isn't a failed attempt. */
    private suspend fun reconnect(id: String): PlexServerClient {
        while (true) {
            val r = record(id) ?: throw CancellationException()
            session.client(r.serverId)?.let { found ->
                update(id) { if (it.error != null && it.state == DownloadState.DOWNLOADING) it.copy(error = null) else it }
                return found
            }
            update(id) { it.copy(error = "Waiting for ${it.serverName} to be reachable.") }
            delay(20_000)
            record(id)?.let { now -> gate(now)?.let { reason -> hold(id, reason); throw CancellationException("waiting: ${reason.wire}") } }
        }
    }

    private suspend fun retryOrFail(id: String, chunk: Int, attempt: Int, why: String): Int {
        val n = attempt + 1
        AppLog.info("${record(id)?.displayTitle} chunk $chunk failed ($why), attempt $n")
        if (n > 8) {
            fail(id, "The download keeps failing ($why). Tap Retry to try again.")
            throw CancellationException("failed")
        }
        delay(minOf(300_000L, 4000L shl (n - 1)))
        return n
    }

    private fun publishLive(id: String) {
        val sum = inFlightBytes.filterKeys { it.startsWith("$id|") }.values.sum()
        _live.update { it + (id to sum) }
    }

    private fun clearLive(id: String) {
        inFlightBytes.keys.removeAll { it.startsWith("$id|") }
        _live.update { it - id }
    }

    private fun fail(id: String, message: String) {
        jobs.remove(id)?.cancel()
        clearLive(id)
        val failed = update(id) { it.copy(state = DownloadState.FAILED, error = message) }
        AppLog.error("${record(id)?.displayTitle ?: id}: $message")
        if (failed != null) _events.tryEmit(DownloadEvent.Failed(failed))
    }

    // MARK: Conversions

    private fun queueId(serverId: String): Long? = prefs.long("queue-$serverId").takeIf { it > 0 }

    private suspend fun ensureQueue(serverId: String, client: PlexServerClient): Long {
        queueId(serverId)?.let { return it }
        val q = client.createDownloadQueue()
        prefs.set("queue-$serverId", q)
        return q
    }

    private fun forgetQueue(serverId: String) {
        prefs.remove("queue-$serverId")
        for (r in _records.value.filter { it.serverId == serverId && it.needsServer && it.state != DownloadState.READY }) {
            update(r.id) { rec ->
                rec.copy(parts = rec.parts.map { if (it.isComplete) it else it.copy(queueItem = null) },
                    state = if (rec.state == DownloadState.WAITING_FOR_SERVER || rec.state == DownloadState.CONVERTING) DownloadState.QUEUED else rec.state)
            }
        }
    }

    private suspend fun beginConversion(r: DownloadRecord) {
        if (!session.state.value.canConvert) {
            fail(r.id, "Converting downloads needs Plex Pass on your Plex account. Choose Original to download the file as it is.")
            return
        }
        val client = session.client(r.serverId) ?: run { update(r.id) { it.copy(error = "Waiting for ${it.serverName} to be reachable.") }; return }
        try {
            val queue = ensureQueue(r.serverId, client)
            for (part in r.parts.filter { it.queueItem == null }) {
                val item = client.addToQueue(queue, r.plan, r.ratingKey, r.mediaIndex, if (r.parts.size > 1) part.index else null,
                    session.location(client), prefs.clientIdentifier)
                update(r.id) { rec -> rec.copy(parts = rec.parts.toMutableList().also { it[part.index] = it[part.index].copy(queueItem = item) }) }
            }
            update(r.id) { it.copy(state = DownloadState.WAITING_FOR_SERVER, error = null) }
            AppLog.info("Asked ${r.serverName} to convert ${r.displayTitle}")
        } catch (e: PlexException.NotFound) {
            val k = "queue-${r.serverId}"
            if ((requeues[k] ?: 0) < 2) { requeues[k] = (requeues[k] ?: 0) + 1; forgetQueue(r.serverId) }
            else fail(r.id, "${r.serverName} doesn't offer Plex's Downloads feature.")
        } catch (e: PlexException.Unauthorized) {
            fail(r.id, "${r.serverName} didn't allow this conversion. Converting needs Plex Pass, and the server's owner must allow downloads for your account.")
        } catch (e: PlexException.Forbidden) {
            fail(r.id, "${r.serverName} didn't allow this conversion. Converting needs Plex Pass, and the server's owner must allow downloads for your account.")
        } catch (e: Exception) {
            update(r.id) { it.copy(error = "Couldn't ask ${it.serverName} to convert: ${e.message} Trying again shortly.") }
        }
    }

    private suspend fun probe(client: PlexServerClient, r: DownloadRecord, index: Int): Long? {
        val url = urlFor(client, r, index) ?: return null
        return try {
            session.http.ok.newCall(client.authorized(url, mapOf("Range" to "bytes=0-0"))).await().use { resp ->
                when (resp.code) {
                    206 -> ContentRange.parse(resp.header("Content-Range"))?.total
                    200 -> resp.body?.contentLength()?.takeIf { it > 0 }
                    503 -> { update(r.id) { it.copy(state = DownloadState.CONVERTING) }; null }
                    404, 410 -> { update(r.id) { rec -> rec.copy(state = DownloadState.QUEUED, parts = rec.parts.toMutableList().also { it[index] = it[index].copy(queueItem = null) }) }; null }
                    else -> null
                }
            }
        } catch (e: IOException) { null }
    }

    private suspend fun pollConversions() {
        val waiting = _records.value.filter { it.state == DownloadState.WAITING_FOR_SERVER || it.state == DownloadState.CONVERTING }
        for ((serverId, recs) in waiting.groupBy { it.serverId }) {
            val client = session.client(serverId) ?: continue
            val queue = queueId(serverId) ?: continue
            val items: List<PlexQueueItem> = try { client.queueItems(queue) } catch (e: PlexException.NotFound) { forgetQueue(serverId); continue } catch (e: Exception) { continue }
            for (r in recs) {
                for (part in r.parts) {
                    val qid = part.queueItem ?: continue
                    if (part.isComplete) continue
                    val item = items.firstOrNull { it.id == qid }
                    if (item == null) {
                        update(r.id) { rec -> rec.copy(state = DownloadState.QUEUED, parts = rec.parts.toMutableList().also { it[part.index] = it[part.index].copy(queueItem = null) }) }
                        continue
                    }
                    when (item.status) {
                        PlexQueueItem.Status.DECIDING, PlexQueueItem.Status.WAITING -> update(r.id) { it.copy(state = DownloadState.WAITING_FOR_SERVER) }
                        PlexQueueItem.Status.PROCESSING -> update(r.id) { it.copy(state = DownloadState.CONVERTING, serverProgress = item.progress, hardwareConversion = item.hardware ?: it.hardwareConversion) }
                        PlexQueueItem.Status.AVAILABLE -> update(r.id) { it.copy(state = DownloadState.DOWNLOADING, serverProgress = 100.0) }
                        PlexQueueItem.Status.ERROR -> fail(r.id, "Plex couldn't convert this${item.error?.let { ": $it" } ?: "."} Try another quality, or Original.")
                        PlexQueueItem.Status.EXPIRED -> runCatching { client.restartQueueItem(queue, qid) }
                        PlexQueueItem.Status.UNKNOWN -> {}
                    }
                }
            }
        }
    }

    private suspend fun cleanupServer(r: DownloadRecord) {
        if (!r.needsServer) return
        val queue = queueId(r.serverId) ?: return
        val client = session.client(r.serverId) ?: return
        for (p in r.parts) p.queueItem?.let { runCatching { client.removeQueueItem(queue, it) } }
    }

    // MARK: Verification

    fun verify(id: String) {
        val r = record(id) ?: return
        if (!r.parts.all { it.isComplete } || !verifying.add(id)) return
        scope.launch {
            try {
                val result = Verifier.verify(app, r, (0 until r.parts.size).map { file(r, it) })
                if (record(id) == null) return@launch
                if (result.ok) {
                    // The check may have found that only mpv plays it: the player follows the check.
                    val ready = update(id) { it.copy(state = DownloadState.READY, verify = result, engine = result.engine, completedAt = it.completedAt ?: System.currentTimeMillis(), error = null, serverProgress = null) }
                    AppLog.info("${r.displayTitle} is ready: ${result.detail}")
                    if (ready != null) _events.tryEmit(DownloadEvent.Ready(ready))
                    cleanupServer(r)
                } else {
                    val attempts = (verifyAttempts[id] ?: 0) + 1
                    verifyAttempts[id] = attempts
                    AppLog.error("${r.displayTitle} failed its check: ${result.detail}")
                    if (attempts <= 1) {
                        r.parts.indices.forEach { runCatching { file(r, it).delete() } }
                        update(id) { rec -> rec.copy(parts = rec.parts.map { it.reset(it.total) }, state = if (rec.needsServer) DownloadState.DOWNLOADING else DownloadState.QUEUED,
                            verify = result, error = "Downloading again: ${result.detail}") }
                    } else {
                        val failed = update(id) { it.copy(state = DownloadState.FAILED, verify = result,
                            error = "Downloaded, but it won't play: ${result.detail}" + if (it.plan.kind == DownloadPlan.Kind.ORIGINAL) " Try a converted quality." else "") }
                        if (failed != null) _events.tryEmit(DownloadEvent.Failed(failed))
                    }
                }
            } finally {
                verifying.remove(id)
                pump()
            }
        }
    }

    /** Re-checks everything marked Ready (size only, fast) before a trip. */
    suspend fun preflight(): List<Pair<DownloadRecord, String>> = withContext(Dispatchers.IO) {
        val problems = mutableListOf<Pair<DownloadRecord, String>>()
        for (r in _records.value.filter { it.state == DownloadState.READY }) {
            for (p in r.parts) {
                val f = file(r, p.index)
                if (!f.exists()) { problems += r to "The file is missing."; break }
                if (p.total != null && f.length() != p.total) { problems += r to "The file is the wrong size."; break }
            }
        }
        for ((r, why) in problems) update(r.id) { it.copy(state = DownloadState.FAILED, error = "$why Tap Retry to download it again.") }
        problems
    }

    // MARK: Artwork and subtitles

    /**
     * Artwork and subtitle files for a download. Each piece is saved to the record as soon as it arrives, a subtitle
     * file is tried three times, and [repairExtras] fetches whatever is still missing later (the app closed mid-way,
     * the connection dropped), so a ready download doesn't quietly lack its subtitles.
     */
    private suspend fun fetchExtras(r: DownloadRecord, item: PlexMetadata) {
        val client = session.client(r.serverId) ?: return
        val dir = dir(r)
        suspend fun save(path: String?, w: Int, h: Int, name: String) {
            path ?: return
            if (File(dir, name).exists()) return
            runCatching {
                session.http.ok.newCall(client.authorized(client.imageUrl(path, w, h))).await().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val bytes = resp.body?.bytes() ?: return@use
                    if (bytes.isNotEmpty()) File(dir, name).writeBytes(bytes)
                }
            }
        }
        save(if (item.type == "episode") item.grandparentThumb ?: item.parentThumb ?: item.thumb else item.thumb, 400, 600, "poster.jpg")
        if (File(dir, "poster.jpg").exists()) update(r.id) { it.copy(posterFile = "poster.jpg") }
        save(if (item.type == "episode") item.thumb ?: item.grandparentArt else item.art, 1280, 720, "backdrop.jpg")
        if (File(dir, "backdrop.jpg").exists()) update(r.id) { it.copy(backdropFile = "backdrop.jpg") }
        for (s in r.source.subtitles.filter { it.external && it.isText }) {
            // Removed meanwhile (a keep-downloaded rule removing a watched episode, say): nothing left to save into.
            if (record(r.id) == null) return
            val key = s.key ?: continue
            val name = "sub-${s.id}.${if (s.codec == "webvtt") "vtt" else s.codec}"
            val file = File(dir, name)
            if (!file.exists()) {
                for (attempt in 0 until 3) {
                    if (attempt > 0) delay(attempt * 2000L)
                    try {
                        val (bytes, _) = client.http.send("GET", client.absolute(key), client.token, timeoutSeconds = 30)
                        if (bytes.isNotEmpty()) { file.writeBytes(bytes); break }
                    } catch (e: PlexException.NotFound) {
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        continue
                    }
                }
            }
            if (record(r.id) == null) return
            if (!file.exists()) {
                AppLog.error("${r.displayTitle}: couldn't save the subtitle file \"${s.title ?: s.language ?: "subtitles"}\"; trying again later")
                continue
            }
            val sub = LocalSubtitle(s.id, name, s.codec, s.language, s.title, s.forced)
            update(r.id) { rec -> if (rec.subtitles.any { it.streamId == s.id }) rec else rec.copy(subtitles = rec.subtitles + sub) }
        }
        savePreviews(r, item, client)
    }

    private val savingPreviews = java.util.Collections.synchronizedSet(HashSet<String>())

    /**
     * The pictures shown while dragging the timeline, when the server has made them: a few MB, so only when this download
     * may move bytes now. Nice to have, so a miss is no fault; playing the title tries again.
     */
    private suspend fun savePreviews(r: DownloadRecord, item: PlexMetadata, client: PlexServerClient) {
        val file = File(dir(r), PREVIEWS)
        val part = item.media.getOrNull(r.mediaIndex)?.parts?.singleOrNull() ?: return
        if (!part.hasPreviews || file.exists() || record(r.id) == null || gate(r) != null || !savingPreviews.add(r.id)) return
        try {
            val (bytes, _) = client.http.send("GET", client.previewsUrl(part.id), client.token, timeoutSeconds = 120)
            if (com.au12.siphon.core.Bif.open(java.nio.ByteBuffer.wrap(bytes)) == null || record(r.id) == null) return
            withContext(Dispatchers.IO) {
                val tmp = File(file.path + ".tmp")
                tmp.writeBytes(bytes)
                tmp.renameTo(file)
            }
            AppLog.info("${r.displayTitle}: saved preview pictures (${com.au12.siphon.core.Format.bytes(bytes.size.toLong())})")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.info("${r.displayTitle}: no preview pictures: ${e.message}")
        } finally {
            savingPreviews.remove(r.id)
        }
    }

    /** Fetches the preview pictures of a download made before they were saved, as it starts to play. */
    suspend fun savePreviews(r: DownloadRecord) {
        if (gate(r) != null || File(dir(r), PREVIEWS).exists()) return
        val client = session.client(r.serverId) ?: return
        val item = runCatching { client.metadata(r.ratingKey) }.getOrNull() ?: return
        savePreviews(r, item, client)
    }

    companion object {
        /** The timeline's preview pictures, beside the download's file. */
        const val PREVIEWS = "previews.bif"
    }

    private val extrasTried = java.util.Collections.synchronizedSet(HashSet<String>())

    /** A download still without its poster, or without a subtitle file the server has. */
    private fun missingExtras(r: DownloadRecord): Boolean {
        val dir = dir(r)
        fun has(name: String?) = name != null && File(dir, name).exists()
        if (!has(r.posterFile)) return true
        val wanted = r.source.subtitles.filter { it.external && it.isText && it.key != null }.map { it.id }.toSet()
        val saved = r.subtitles.filter { has(it.fileName) }.map { it.streamId }.toSet()
        return !saved.containsAll(wanted)
    }

    /** Fetches artwork and subtitle files that an earlier attempt missed. Once per download per launch, at most 30. */
    /** Saves a subtitle file found while watching (subtitle search) next to a download, and adds it to the record. */
    suspend fun addSubtitle(id: String, sub: LocalSubtitle, bytes: ByteArray): java.io.File? = withContext(Dispatchers.IO) {
        val r = record(id) ?: return@withContext null
        val file = java.io.File(dir(r), sub.fileName)
        if (runCatching { file.writeBytes(bytes) }.isFailure) return@withContext null
        update(id) { rec -> if (rec.subtitles.any { it.streamId == sub.streamId }) rec else rec.copy(subtitles = rec.subtitles + sub) }
        file
    }

    suspend fun repairExtras() = withContext(Dispatchers.IO) {
        val todo = _records.value.filter { it.id !in extrasTried && missingExtras(it) }.take(30)
        for (r in todo) {
            extrasTried += r.id
            val client = session.client(r.serverId) ?: continue
            val item = runCatching { client.metadata(r.ratingKey) }.getOrNull() ?: continue
            AppLog.info("${r.displayTitle}: fetching artwork or subtitles that were missing")
            fetchExtras(r, item)
        }
    }
}
