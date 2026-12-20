package com.au12.siphon.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

// Keep-downloaded rules, the storage limit and download conditions. These follow spec/reference.py
// exactly (rule_plan, storage_plan, transfer_gate); spec/library-cases.json holds the shared cases.

// MARK: Keep-downloaded rules

@Serializable
enum class RemoveWatched {
    /** Remove a watched download straight away. */
    @SerialName("now") NOW,
    /** Keep it a day after it was watched, then remove it. */
    @SerialName("day") DAY,
    /** Never remove it automatically. */
    @SerialName("never") NEVER,
}

/** A show that Siphon keeps downloaded: the next [limit] unwatched episodes, refreshed automatically. */
@Serializable
data class KeepRule(
    val id: String = UUID.randomUUID().toString(),
    val serverId: String,
    val serverName: String,
    /** The show's rating key. */
    val ratingKey: String,
    val title: String,
    val thumb: String? = null,
    /** How many unwatched episodes to keep; 0 keeps all of them. */
    val limit: Int,
    val presetId: String,
    val removeWatched: RemoveWatched,
    val includeSpecials: Boolean = false,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastChecked: Long? = null,
    /** Why the rule couldn't do everything last time (storage, server unreachable), shown under it. */
    val note: String? = null,
) {
    val spec: RuleSpec get() = RuleSpec(id, limit, removeWatched, includeSpecials)
}

/** The parts of a rule the planner uses. */
@Serializable
data class RuleSpec(
    val id: String,
    val limit: Int = 0,
    val removeWatched: RemoveWatched = RemoveWatched.NOW,
    val includeSpecials: Boolean = false,
)

/** An episode as the server lists it. */
@Serializable
data class RuleEpisode(val ratingKey: String, val season: Int, val episode: Int, val watched: Boolean)

/** A download of one of the show's episodes, as the planner sees it. */
@Serializable
data class RuleRecord(
    val id: String,
    val ratingKey: String,
    /** The rule that added it, or null for a download the person made. */
    val ruleId: String? = null,
    val state: String,
    val watched: Boolean,
    /** When it became watched, in seconds since 1970. */
    val watchedAt: Long? = null,
    val playing: Boolean = false,
)

data class RulePlan(
    /** Episodes to download, in viewing order. */
    val add: List<String>,
    /** Download ids to remove. */
    val remove: List<String>,
)

object RulePlanner {
    const val DAY = 86_400L

    private val order = compareBy<RuleEpisode>({ it.season }, { it.episode }).thenComparator { a, b -> codePointCompare(a.ratingKey, b.ratingKey) }

    /**
     * The next unwatched episodes in order, minus what is already downloaded; the rule's own watched downloads to
     * remove; and its unfinished downloads that are no longer wanted. Ready, unwatched downloads always stay.
     */
    fun plan(rule: RuleSpec, episodes: List<RuleEpisode>, records: List<RuleRecord>, now: Long): RulePlan {
        var eps = episodes.sortedWith(order)
        if (!rule.includeSpecials) eps = eps.filter { it.season != 0 }
        val byKey = HashMap<String, RuleRecord>()
        for (r in records) byKey[r.ratingKey] = r
        val unwatched = eps.filter { !(byKey[it.ratingKey]?.watched ?: it.watched) }
        val wanted = if (rule.limit > 0) unwatched.take(rule.limit) else unwatched
        val wantedKeys = wanted.map { it.ratingKey }.toSet()
        val add = wanted.filter { byKey[it.ratingKey] == null }.map { it.ratingKey }
        val remove = mutableListOf<String>()
        for (r in records.sortedWith { a, b -> codePointCompare(a.id, b.id) }) {
            if (r.ruleId != rule.id || r.playing) continue
            if (r.watched) {
                when (rule.removeWatched) {
                    RemoveWatched.NOW -> remove += r.id
                    RemoveWatched.DAY -> if (r.watchedAt != null && now - r.watchedAt >= DAY) remove += r.id
                    RemoveWatched.NEVER -> {}
                }
            } else if (r.ratingKey !in wantedKeys && r.state != "ready") {
                remove += r.id
            }
        }
        return RulePlan(add, remove)
    }
}

/** String order by Unicode code point, the same as Python and Swift for the keys used here. */
internal fun codePointCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a.codePointAt(i)
        val cb = b.codePointAt(j)
        if (ca != cb) return ca.compareTo(cb)
        i += Character.charCount(ca)
        j += Character.charCount(cb)
    }
    return (a.length - i).compareTo(b.length - j)
}

// MARK: Storage limit

@Serializable
data class StorageSettings(
    /** Most Siphon's downloads may take, or null for no limit. */
    val limitBytes: Long? = null,
    /** Space always left free on the device. */
    val keepFreeBytes: Long,
    /** Remove watched downloads (oldest first) to make room for new ones. */
    val makeRoom: Boolean = false,
)

@Serializable
data class DiskState(
    val freeBytes: Long,
    /** What Siphon's downloads already take on disk. */
    val usedBytes: Long,
    /** What queued and running downloads still have to bring. */
    val pendingBytes: Long,
)

@Serializable
data class StorageAdd(
    val id: String,
    val bytes: Long,
    /** The person chose to download past the limit (the device's free-space reserve still holds). */
    val ignoreLimit: Boolean = false,
)

/** A watched download that may be removed to make room. */
@Serializable
data class Evictable(val id: String, val bytes: Long, val watchedAt: Long? = null)

data class StoragePlan(val accept: List<String>, val evict: List<String>, val blocked: Blocked?) {
    /** [reason] is "disk" (the device would run out) or "limit" (Siphon's limit). */
    data class Blocked(val id: String, val shortBytes: Long, val reason: String)
}

object StoragePlanner {
    fun plan(settings: StorageSettings, disk: DiskState, adds: List<StorageAdd>, evictable: List<Evictable>): StoragePlan {
        var free = disk.freeBytes - disk.pendingBytes
        var used = disk.usedBytes + disk.pendingBytes
        val pool = if (settings.makeRoom) {
            evictable.sortedWith(compareBy<Evictable> { it.watchedAt ?: 0L }.thenComparator { a, b -> codePointCompare(a.id, b.id) }).toMutableList()
        } else mutableListOf()
        val accept = mutableListOf<String>()
        val evict = mutableListOf<String>()
        for (a in adds) {
            val shortDisk = maxOf(0L, settings.keepFreeBytes + a.bytes - free)
            val limit = settings.limitBytes
            val shortLimit = if (limit != null && !a.ignoreLimit) maxOf(0L, used + a.bytes - limit) else 0L
            val short = maxOf(shortDisk, shortLimit)
            var chosen = 0
            var freed = 0L
            while (chosen < pool.size && freed < short) {
                freed += pool[chosen].bytes
                chosen++
            }
            if (freed < short) {
                return StoragePlan(accept, evict, StoragePlan.Blocked(a.id, short - freed, if (shortDisk >= shortLimit) "disk" else "limit"))
            }
            repeat(chosen) {
                val e = pool.removeAt(0)
                evict += e.id
                free += e.bytes
                used -= e.bytes
            }
            accept += a.id
            free -= a.bytes
            used += a.bytes
        }
        return StoragePlan(accept, evict, null)
    }
}

// MARK: Download conditions

@Serializable
data class DownloadConditions(val wifiOnly: Boolean = false, val chargingOnly: Boolean = false)

/** What the device is doing right now. */
@Serializable
data class DeviceConditions(
    val online: Boolean,
    /** Cellular, a hotspot, or a Wi-Fi network marked metered. */
    val metered: Boolean = false,
    /** Data Saver is restricting this app. */
    val constrained: Boolean = false,
    val charging: Boolean = false,
)

object TransferGate {
    enum class Reason(val wire: String) { OFFLINE("offline"), METERED("metered"), LOW_DATA("low-data"), CHARGING("charging") }

    /** null when bytes may move; otherwise why they wait. [override] is the person's "download now" for one item. */
    fun check(settings: DownloadConditions, env: DeviceConditions, override: Boolean = false): Reason? {
        if (!env.online) return Reason.OFFLINE
        if (override) return null
        if (settings.wifiOnly) {
            if (env.metered) return Reason.METERED
            if (env.constrained) return Reason.LOW_DATA
        }
        if (settings.chargingOnly && !env.charging) return Reason.CHARGING
        return null
    }

    /** What the person sees while a download waits. */
    fun message(reason: Reason): String = when (reason) {
        Reason.OFFLINE -> "Waiting for a connection"
        Reason.METERED -> "Waiting for Wi-Fi"
        Reason.LOW_DATA -> "Waiting: Data Saver is on"
        Reason.CHARGING -> "Waiting for a charger"
    }
}
