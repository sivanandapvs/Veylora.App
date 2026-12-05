package com.tmplayer.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlin.math.abs

data class Bookmark(
    val chatId: Long,
    val messageId: Long,
    val id: Long,
    val positionMs: Long,
    val note: String,
    val identity: MediaIdentity? = null,
) {
    val key: String get() = identity?.key ?: ProgressKeys.of(chatId, messageId)
}

object BookmarkCodec {
    const val MAX_PER_VIDEO = 200
    const val MAX_NOTE = 120
    const val SAME_MOMENT_MS = 1_000L
    const val PREFIX = "b_"

    private const val RECORD = '\u001E'
    private const val FIELD = '\u001F'

    fun cleanNote(note: String): String = note
        .map { if (it == RECORD || it == FIELD || it.isISOControl()) ' ' else it }
        .joinToString("")
        .replace(SPACES, " ")
        .trim()
        .take(MAX_NOTE)
        .trim()

    private val SPACES = Regex("\\s+")

    fun encode(list: List<Bookmark>): String = list.joinToString(RECORD.toString()) {
        listOf(it.id.toString(), it.positionMs.toString(), it.note).joinToString(FIELD.toString())
    }

    fun decode(chatId: Long, messageId: Long, encoded: String?, identity: MediaIdentity? = null): List<Bookmark> {
        if (encoded.isNullOrEmpty()) return emptyList()
        return encoded.split(RECORD).mapNotNull { record ->
            val parts = record.split(FIELD)
            if (parts.size < 3) return@mapNotNull null
            Bookmark(
                chatId = chatId,
                messageId = messageId,
                id = parts[0].toLongOrNull() ?: return@mapNotNull null,
                positionMs = parts[1].toLongOrNull() ?: return@mapNotNull null,
                note = parts[2],
                identity = identity,
            )
        }.sortedWith(compareBy({ it.positionMs }, { it.id }))
    }

    fun decode(videoKey: String, encoded: String?): List<Bookmark> {
        val parsedTorBox = if (videoKey.startsWith("torbox:")) MediaIdentity.parse(videoKey) as? MediaIdentity.TorBox else null
        if (parsedTorBox != null) return decode(0L, 0L, encoded, parsedTorBox)
        val parts = videoKey.split('_')
        val chatId = parts.getOrNull(0)?.toLongOrNull() ?: return emptyList()
        val messageId = parts.getOrNull(1)?.toLongOrNull() ?: return emptyList()
        return decode(chatId, messageId, encoded, null)
    }

    fun keyOf(chatId: Long, messageId: Long): String = PREFIX + ProgressKeys.of(chatId, messageId)

    fun keyOf(videoKey: String): String = PREFIX + videoKey
}

class BookmarkBook(private val kv: KeyValueStore) {

    fun bookmarks(chatId: Long, messageId: Long): Flow<List<Bookmark>> =
        bookmarks(ProgressKeys.of(chatId, messageId))

    fun bookmarks(videoKey: String): Flow<List<Bookmark>> = kv.data
        .map { e -> BookmarkCodec.decode(videoKey, e[BookmarkCodec.keyOf(videoKey)] as? String) }
        .distinctUntilChanged()

    suspend fun bookmarksNow(chatId: Long, messageId: Long): List<Bookmark> = bookmarks(chatId, messageId).first()

    suspend fun bookmarksNow(videoKey: String): List<Bookmark> = bookmarks(videoKey).first()

    suspend fun add(chatId: Long, messageId: Long, positionMs: Long, note: String = "", now: Long = com.tmplayer.platform.nowMillis()): Bookmark =
        add(ProgressKeys.of(chatId, messageId), positionMs, note, now)

    suspend fun add(videoKey: String, positionMs: Long, note: String = "", now: Long = com.tmplayer.platform.nowMillis()): Bookmark {
        val clean = BookmarkCodec.cleanNote(note)
        val torBox = if (videoKey.startsWith("torbox:")) MediaIdentity.parse(videoKey) as? MediaIdentity.TorBox else null
        val ids = if (torBox == null) videoKey.split('_') else emptyList()
        val chatId = ids.getOrNull(0)?.toLongOrNull() ?: 0L
        val messageId = ids.getOrNull(1)?.toLongOrNull() ?: 0L
        var saved: Bookmark? = null
        kv.edit { e ->
            val key = BookmarkCodec.keyOf(videoKey)
            val list = BookmarkCodec.decode(videoKey, e[key] as? String).toMutableList()
            val near = list.indexOfFirst { abs(it.positionMs - positionMs) < BookmarkCodec.SAME_MOMENT_MS }
            if (near >= 0) {
                if (clean.isNotEmpty()) list[near] = list[near].copy(note = clean)
                saved = list[near]
            } else {
                val id = maxOf(now, (list.maxOfOrNull { it.id } ?: 0L) + 1)
                val made = Bookmark(chatId, messageId, id, positionMs.coerceAtLeast(0L), clean, torBox)
                list += made
                saved = made
                if (list.size > BookmarkCodec.MAX_PER_VIDEO) list.remove(list.minBy { it.id })
            }
            write(e, videoKey, list)
        }
        return saved!!
    }

    suspend fun rename(chatId: Long, messageId: Long, id: Long, note: String) =
        rename(ProgressKeys.of(chatId, messageId), id, note)

    suspend fun rename(videoKey: String, id: Long, note: String) {
        val clean = BookmarkCodec.cleanNote(note)
        kv.edit { e ->
            val list = BookmarkCodec.decode(videoKey, e[BookmarkCodec.keyOf(videoKey)] as? String)
            write(e, videoKey, list.map { if (it.id == id) it.copy(note = clean) else it })
        }
    }

    suspend fun delete(chatId: Long, messageId: Long, id: Long) =
        delete(ProgressKeys.of(chatId, messageId), id)

    suspend fun delete(videoKey: String, id: Long) {
        kv.edit { e ->
            val list = BookmarkCodec.decode(videoKey, e[BookmarkCodec.keyOf(videoKey)] as? String)
            write(e, videoKey, list.filterNot { it.id == id })
        }
    }

    suspend fun clear() {
        kv.edit { e -> e.keys.filter { it.startsWith(BookmarkCodec.PREFIX) }.forEach(e::remove) }
    }

    private fun write(e: MutableMap<String, Any>, videoKey: String, list: List<Bookmark>) {
        val key = BookmarkCodec.keyOf(videoKey)
        if (list.isEmpty()) e.remove(key) else e[key] = BookmarkCodec.encode(list)
    }
}
