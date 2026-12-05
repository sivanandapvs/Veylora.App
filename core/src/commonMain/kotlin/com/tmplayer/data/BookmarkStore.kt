package com.tmplayer.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

class BookmarkStore(private val store: DataStore<Preferences>) {

    fun bookmarks(chatId: Long, messageId: Long): Flow<List<Bookmark>> =
        bookmarks(ProgressKeys.of(chatId, messageId))

    fun bookmarks(videoKey: String): Flow<List<Bookmark>> = store.data
        .map { prefs -> BookmarkCodec.decode(videoKey, prefs[keyOf(videoKey)]) }
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    suspend fun bookmarksNow(chatId: Long, messageId: Long): List<Bookmark> = bookmarks(chatId, messageId).first()

    suspend fun bookmarksNow(videoKey: String): List<Bookmark> = bookmarks(videoKey).first()

    suspend fun add(
        chatId: Long,
        messageId: Long,
        positionMs: Long,
        note: String = "",
        now: Long = System.currentTimeMillis(),
    ): Bookmark = add(ProgressKeys.of(chatId, messageId), positionMs, note, now)

    suspend fun add(
        videoKey: String,
        positionMs: Long,
        note: String = "",
        now: Long = System.currentTimeMillis(),
    ): Bookmark {
        val clean = cleanNote(note)
        val torBox = if (videoKey.startsWith("torbox:")) MediaIdentity.parse(videoKey) as? MediaIdentity.TorBox else null
        val ids = if (torBox == null) videoKey.split('_') else emptyList()
        val chatId = ids.getOrNull(0)?.toLongOrNull() ?: 0L
        val messageId = ids.getOrNull(1)?.toLongOrNull() ?: 0L
        var saved: Bookmark? = null
        store.edit { prefs ->
            val key = keyOf(videoKey)
            val list = BookmarkCodec.decode(videoKey, prefs[key]).toMutableList()
            val near = list.indexOfFirst { abs(it.positionMs - positionMs) < SAME_MOMENT_MS }
            if (near >= 0) {
                if (clean.isNotEmpty()) {
                    list[near] = list[near].copy(note = clean)
                    prefs[stampKey(list[near])] = now
                }
                saved = list[near]
            } else {
                val id = maxOf(now, (list.maxOfOrNull { it.id } ?: 0L) + 1)
                val made = Bookmark(chatId, messageId, id, positionMs.coerceAtLeast(0L), clean, torBox)
                list += made
                saved = made
                if (list.size > MAX_PER_VIDEO) evict(prefs, list, now)
            }
            write(prefs, videoKey, list)
        }
        return saved!!
    }

    suspend fun rename(chatId: Long, messageId: Long, id: Long, note: String, now: Long = System.currentTimeMillis()) =
        rename(ProgressKeys.of(chatId, messageId), id, note, now)

    suspend fun rename(videoKey: String, id: Long, note: String, now: Long = System.currentTimeMillis()) {
        val clean = cleanNote(note)
        store.edit { prefs ->
            val list = BookmarkCodec.decode(videoKey, prefs[keyOf(videoKey)])
            val mark = list.firstOrNull { it.id == id } ?: return@edit
            prefs[stampKey(mark)] = now
            write(prefs, videoKey, list.map { if (it.id == id) it.copy(note = clean) else it })
        }
    }

    suspend fun delete(chatId: Long, messageId: Long, id: Long, now: Long = System.currentTimeMillis()) =
        delete(ProgressKeys.of(chatId, messageId), id, now)

    suspend fun delete(videoKey: String, id: Long, now: Long = System.currentTimeMillis()) {
        store.edit { prefs ->
            val list = BookmarkCodec.decode(videoKey, prefs[keyOf(videoKey)])
            val mark = list.firstOrNull { it.id == id } ?: return@edit
            prefs.remove(stampKey(mark))
            prefs[goneKey(mark)] = now
            val stale = now - SyncDocuments.REMOVAL_DAYS * 24 * 60 * 60 * 1000L
            prefs.asMap().filter { (k, v) -> k.name.startsWith(SyncDocuments.BOOKMARK_REMOVAL_PREFIX) && (v as? Long ?: 0L) < stale }
                .keys.forEach { prefs.remove(it) }
            write(prefs, videoKey, list.filterNot { it.id == id })
        }
    }

    suspend fun rawEntries(): Map<String, Any> = store.data.first().asMap().mapKeys { it.key.name }

    suspend fun applySync(add: List<SyncBookmark>, remove: Map<String, Long>): Int {
        if (add.isEmpty() && remove.isEmpty()) return 0
        var changed = 0
        store.edit { prefs ->
            for ((videoKey, marks) in add.groupBy { it.videoKey }) {
                val list = BookmarkCodec.decode(videoKey, prefs[keyOf(videoKey)]).toMutableList()
                for (incoming in marks) {
                    val mark = incoming.bookmark
                    val index = list.indexOfFirst { it.id == mark.id }
                    val mine = list.getOrNull(index)
                    val mineAt = mine?.let { prefs[stampKey(it)] ?: it.id } ?: 0L
                    val gone = prefs[goneKey(mark)] ?: 0L
                    if (gone > incoming.at || (mine != null && mineAt >= incoming.at)) continue
                    if (mine == null) list += mark else list[index] = mark
                    prefs[stampKey(mark)] = incoming.at
                    prefs.remove(goneKey(mark))
                    changed++
                }
                while (list.size > MAX_PER_VIDEO) evict(prefs, list, System.currentTimeMillis())
                write(prefs, videoKey, list)
            }
            for ((key, at) in remove) {
                val id = key.substringAfterLast('_').toLongOrNull() ?: continue
                val videoKey = key.substringBeforeLast('_', "")
                if (videoKey.isEmpty()) continue
                val list = BookmarkCodec.decode(videoKey, prefs[keyOf(videoKey)])
                val mine = list.firstOrNull { it.id == id } ?: continue
                if ((prefs[stampKey(mine)] ?: mine.id) >= at) continue
                prefs.remove(stampKey(mine))
                prefs[goneKey(mine)] = at
                write(prefs, videoKey, list.filterNot { it.id == id })
                changed++
            }
        }
        return changed
    }

    suspend fun all(): List<Bookmark> = buildList {
        for ((key, value) in store.data.first().asMap()) {
            val videoKey = key.name.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX) ?: continue
            addAll(BookmarkCodec.decode(videoKey, value as? String))
        }
    }

    suspend fun restore(marks: List<Bookmark>) {
        if (marks.isEmpty()) return
        store.edit { prefs ->
            for ((videoKey, adds) in marks.groupBy { it.key }) {
                val list = BookmarkCodec.decode(videoKey, prefs[keyOf(videoKey)]).toMutableList()
                for (mark in adds) {
                    val taken = list.any { it.id == mark.id }
                    val id = if (taken) (list.maxOf { it.id } + 1) else mark.id
                    val restored = mark.copy(id = id, note = cleanNote(mark.note))
                    list += restored
                    if (prefs[goneKey(restored)] != null) {
                        prefs.remove(goneKey(restored))
                        prefs[stampKey(restored)] = System.currentTimeMillis()
                    }
                }
                while (list.size > MAX_PER_VIDEO) evict(prefs, list, System.currentTimeMillis())
                write(prefs, videoKey, list)
            }
        }
    }

    private fun evict(prefs: MutablePreferences, list: MutableList<Bookmark>, now: Long) {
        val oldest = list.minBy { it.id }
        list.remove(oldest)
        val stamp = prefs[stampKey(oldest)] ?: 0L
        prefs.remove(stampKey(oldest))
        prefs[goneKey(oldest)] = maxOf(now, stamp + 1, oldest.id + 1)
    }

    suspend fun clear() {
        store.edit { prefs ->
            val doomed = prefs.asMap().keys.filter {
                it.name.startsWith(PREFIX) || it.name.startsWith(SyncDocuments.BOOKMARK_AT_PREFIX) ||
                    it.name.startsWith(SyncDocuments.BOOKMARK_REMOVAL_PREFIX)
            }
            for (key in doomed) prefs.remove(key)
        }
    }

    private fun write(prefs: MutablePreferences, videoKey: String, list: List<Bookmark>) {
        val key = keyOf(videoKey)
        if (list.isEmpty()) prefs.remove(key) else prefs[key] = encode(list)
    }

    companion object {
        const val FILE_NAME = "bookmarks.preferences_pb"
        const val MAX_PER_VIDEO = BookmarkCodec.MAX_PER_VIDEO
        const val MAX_NOTE = BookmarkCodec.MAX_NOTE
        const val SAME_MOMENT_MS = BookmarkCodec.SAME_MOMENT_MS
        private const val PREFIX = BookmarkCodec.PREFIX

        private fun keyOf(videoKey: String) = stringPreferencesKey(PREFIX + videoKey)
        private fun stampKey(mark: Bookmark) = longPreferencesKey(SyncDocuments.BOOKMARK_AT_PREFIX + SyncBookmark.keyOf(mark))
        private fun goneKey(mark: Bookmark) = longPreferencesKey(SyncDocuments.BOOKMARK_REMOVAL_PREFIX + SyncBookmark.keyOf(mark))

        fun cleanNote(note: String): String = BookmarkCodec.cleanNote(note)
        internal fun encode(list: List<Bookmark>): String = BookmarkCodec.encode(list)
        internal fun decode(chatId: Long, messageId: Long, encoded: String?): List<Bookmark> =
            BookmarkCodec.decode(chatId, messageId, encoded)

        fun openDataStore(file: File): DataStore<Preferences> =
            AccountScopedDataStore.opened(openSafeDataStore(file), AccountScopedDataStore.ALL_ACCOUNT)
    }
}

object BookmarkJump {
    private val pending = ConcurrentHashMap<String, Long>()

    fun request(chatId: Long, messageId: Long, positionMs: Long) {
        request(ProgressKeys.of(chatId, messageId), positionMs)
    }

    fun request(videoKey: String, positionMs: Long) {
        pending[videoKey] = positionMs.coerceAtLeast(0L)
    }

    fun take(chatId: Long, messageId: Long): Long? = take(ProgressKeys.of(chatId, messageId))

    fun take(videoKey: String): Long? = pending.remove(videoKey)
}
