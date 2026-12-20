package com.au12.siphon.core

import java.io.File
import java.util.concurrent.Executors
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Library responses kept on the device, so a screen shows what it showed last time at once and refreshes behind it
 * (stale-while-revalidate). Only library reads go through it (`PlexServerClient.container`). The same as SiphonCore's
 * `PlexCache`.
 */
interface ResponseStore {
    fun get(key: String): ByteArray?
    fun put(key: String, data: ByteArray)
    fun removeAll()
}

object PlexCache {
    @Volatile var store: ResponseStore? = null

    /** Wrap a read in `withContext(PlexCache.CacheOnly)` to take it only from the device (or get `CacheMiss`). */
    object CacheOnly : AbstractCoroutineContextElement(Key) {
        object Key : CoroutineContext.Key<CacheOnly>
    }

    suspend fun cacheOnly(): Boolean = coroutineContext[CacheOnly.Key] != null

    /** A short stable key: FNV-1a over the parts, so the token in a scope is never written out. */
    fun key(parts: List<String>): String {
        var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        val prime = 0x100000001b3L
        for (part in parts) {
            for (b in part.toByteArray(Charsets.UTF_8)) { hash = hash xor (b.toLong() and 0xff); hash *= prime }
            hash = hash xor 0x1f; hash *= prime
        }
        return "%016x".format(hash)
    }
}

/** A store in a folder (the app's cache folder), newest answers also in memory, pruned oldest first past a limit. */
class FileResponseStore(private val dir: File, private val limitBytes: Long = 150L shl 20) : ResponseStore {
    private val memory = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 300
    }
    private val io = Executors.newSingleThreadExecutor()

    init {
        dir.mkdirs()
        io.execute { prune() }
    }

    override fun get(key: String): ByteArray? {
        synchronized(memory) { memory[key] }?.let { return it }
        val f = File(dir, key)
        if (!f.exists()) return null
        val data = runCatching { f.readBytes() }.getOrNull() ?: return null
        synchronized(memory) { memory[key] = data }
        return data
    }

    override fun put(key: String, data: ByteArray) {
        synchronized(memory) { memory[key] = data }
        io.execute {
            runCatching {
                val tmp = File(dir, "$key.tmp")
                tmp.writeBytes(data)
                tmp.renameTo(File(dir, key))
            }
        }
    }

    override fun removeAll() {
        synchronized(memory) { memory.clear() }
        io.submit { dir.listFiles()?.forEach { it.delete() } }.get()
    }

    private fun prune() {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        var total = files.sumOf { it.length() }
        if (total <= limitBytes) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= limitBytes * 3 / 4) break
            total -= f.length()
            f.delete()
        }
    }
}
