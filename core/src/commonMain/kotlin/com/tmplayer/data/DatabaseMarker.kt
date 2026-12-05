package com.tmplayer.data

import java.io.File
import kotlin.random.Random

/**
 * Which TDLib database a file id belongs to. TDLib's file ids are per database, so a paused
 * download or a stored download queue taken from one database and resumed on another would fetch
 * another file under the old video's row. A random marker is kept in the profile's database
 * folder; whatever stores file ids for later stores the marker with them, and anything whose
 * marker is not the current database's is dropped, never resumed.
 */
object DatabaseMarker {
    const val FILE_NAME = "tmplayer-db-id"
    const val BEFORE_MARKERS_NAME = "tmplayer-db-before-markers"
    private val VALID = Regex("[a-z0-9]{8,32}")

    fun ensure(dir: File): String? = synchronized(this) {
        runCatching {
            if (!dir.isDirectory) return@runCatching null
            read(dir) ?: run {
                val before = dir.list().orEmpty().any { it != FILE_NAME && it != "$FILE_NAME.tmp" && it != BEFORE_MARKERS_NAME }
                write(dir)
                val marker = read(dir)
                val note = File(dir, BEFORE_MARKERS_NAME)
                if (before && marker != null) note.writeText(marker) else note.delete()
                marker
            }
        }.getOrNull()
    }

    fun renew(dir: File): String? = synchronized(this) {
        runCatching {
            if (!dir.isDirectory) return@runCatching null
            File(dir, BEFORE_MARKERS_NAME).delete()
            write(dir)
            read(dir)
        }.getOrNull()
    }

    fun fromBeforeMarkers(dir: File, marker: String): Boolean = synchronized(this) {
        runCatching { File(dir, BEFORE_MARKERS_NAME).takeIf { it.isFile && it.length() in 1..64 }?.readText()?.trim() == marker }.getOrDefault(false)
    }

    fun matches(stored: String?, current: String, beforeMarkers: Boolean): Boolean =
        stored == current || (stored == null && beforeMarkers)

    private fun read(dir: File): String? =
        File(dir, FILE_NAME).takeIf { it.isFile && it.length() in 1..64 }?.readText()?.trim()?.takeIf { VALID.matches(it) }

    private fun write(dir: File): String {
        val marker = (1..16).map { "abcdefghijklmnopqrstuvwxyz0123456789"[Random.nextInt(36)] }.joinToString("")
        val temp = File(dir, "$FILE_NAME.tmp")
        temp.writeText(marker)
        val target = File(dir, FILE_NAME)
        if (!temp.renameTo(target)) {
            target.delete()
            temp.renameTo(target)
        }
        return marker
    }
}
