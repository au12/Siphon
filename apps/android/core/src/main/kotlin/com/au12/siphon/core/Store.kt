package com.au12.siphon.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** The offline library on disk: one folder per download with its media and an atomic record.json. */
class LibraryStore(val root: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val lock = Any()

    fun load(): Pair<List<DownloadRecord>, List<String>> = synchronized(lock) {
        root.mkdirs()
        val records = ArrayList<DownloadRecord>()
        val bad = ArrayList<String>()
        root.listFiles()?.filter { it.isDirectory }?.forEach { dir ->
            val f = File(dir, "record.json")
            if (!f.exists()) return@forEach
            try { records += json.decodeFromString<DownloadRecord>(f.readText()) } catch (e: Exception) { bad += dir.name }
        }
        records.sortedBy { it.order } to bad.sorted()
    }

    fun save(record: DownloadRecord) = synchronized(lock) {
        val dir = directory(record.id)
        dir.mkdirs()
        val tmp = File(dir, "record.json.tmp")
        tmp.outputStream().use { out ->
            out.write(json.encodeToString(record).toByteArray())
            out.fd.sync()
        }
        Files.move(tmp.toPath(), File(dir, "record.json").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    fun remove(id: String) = synchronized(lock) { directory(id).deleteRecursively() }

    fun directory(id: String) = File(root, id)
    fun file(record: DownloadRecord, part: Int) = File(directory(record.id), record.parts[part].fileName)

    companion object {
        /** Leave this much free after a download so the device keeps working. */
        const val RESERVE: Long = 1_000_000_000
    }
}

/** Keep-downloaded rules, one JSON file written atomically. */
class RuleStore(val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val lock = Any()

    fun load(): List<KeepRule> = synchronized(lock) {
        if (!file.exists()) return emptyList()
        runCatching { json.decodeFromString<List<KeepRule>>(file.readText()) }.getOrDefault(emptyList())
    }

    fun save(rules: List<KeepRule>) = synchronized(lock) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { out ->
            out.write(json.encodeToString(rules).toByteArray())
            out.fd.sync()
        }
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
