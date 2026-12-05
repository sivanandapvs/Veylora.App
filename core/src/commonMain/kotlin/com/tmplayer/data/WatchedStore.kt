package com.tmplayer.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.File

class WatchedStore(private val store: DataStore<Preferences>) {

    val watchLater: WatchLaterStore = WatchLaterStore(store)
    val lists: ListsStore = ListsStore(store)

    private fun <T> read(transform: (Preferences) -> T): Flow<T> = store.data
        .map(transform)
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    val watched: Flow<Map<String, WatchedRecord>> = read { prefs ->
        decodeAll(prefs).associateBy { it.key }
    }

    val history: Flow<List<WatchedRecord>> = read { prefs ->
        decodeAll(prefs).sortedByDescending { it.watchedAt }
    }.combine(ChatGate.allowed) { records, allowed ->
        KidsLock.filter(records, allowed) { if (it.identity is MediaIdentity.TorBox) null else it.chatId }
    }

    suspend fun isWatched(chatId: Long, messageId: Long): Boolean = isWatchedKey(ProgressKeys.of(chatId, messageId))

    suspend fun isWatchedKey(videoKey: String): Boolean = store.data.first()[keyOf(videoKey)] != null

    suspend fun markWatched(record: WatchedRecord, copies: List<MediaItem> = emptyList()) {
        var fresh = false
        store.edit { prefs ->
            val key = keyOf(record.key)
            val before = WatchedRecord.decode(record.key, prefs[key])
            fresh = before == null
            val kept = if (before?.manual == true && !record.manual) record.copy(manual = true) else record
            prefs[key] = kept.encode()
            SyncRemovals.forgetWatched(prefs, record.key)
            prefs.remove(WatchLaterStore.keyOf(record.key))
            for (copy in copies) prefs.remove(WatchLaterStore.keyOf(copy.progressKey))
            evictOldest(prefs)
        }
        if (fresh) noteMarked(setOf(record.key))
        if (!record.manual) SupportReminder.watchFinished(record.key)
    }

    suspend fun markUnwatched(chatId: Long, messageId: Long, copies: List<MediaItem> = emptyList()) =
        markUnwatchedKey(ProgressKeys.of(chatId, messageId), copies)

    suspend fun markUnwatchedKey(videoKey: String, copies: List<MediaItem> = emptyList()) {
        store.edit { prefs ->
            for (targetKey in (listOf(videoKey) + copies.map { it.progressKey }).distinct()) {
                if (prefs[keyOf(targetKey)] != null) SyncRemovals.watched(prefs, targetKey)
                prefs.remove(keyOf(targetKey))
            }
            SyncRemovals.prune(prefs)
        }
    }

    suspend fun markAllWatched(records: List<WatchedRecord>, copies: List<MediaItem> = emptyList()) {
        if (records.isEmpty()) return
        val fresh = HashSet<String>()
        store.edit { prefs ->
            fresh.clear()
            for (record in records) {
                val key = keyOf(record.key)
                val before = WatchedRecord.decode(record.key, prefs[key])
                if (before == null) {
                    prefs[key] = record.encode()
                    SyncRemovals.forgetWatched(prefs, record.key)
                    fresh += record.key
                }
                prefs.remove(WatchLaterStore.keyOf(record.key))
            }
            for (copy in copies) prefs.remove(WatchLaterStore.keyOf(copy.progressKey))
            evictOldest(prefs)
        }
        noteMarked(fresh)
    }

    private suspend fun noteMarked(keys: Set<String>) {
        val owner = kotlinx.coroutines.currentCoroutineContext()[AccountOwner]?.stamp ?: Accounts.stamp
        if (owner == Accounts.stamp) WatchedMarks.marked(keys.toSet(), owner)
    }

    suspend fun clear() {
        store.edit { prefs ->
            val doomed = prefs.asMap().keys.filter { it.name.startsWith(PREFIX) }
            val at = System.currentTimeMillis()
            for (key in doomed) {
                prefs.remove(key)
                SyncRemovals.watched(prefs, key.name.removePrefix(PREFIX), at)
            }
            SyncRemovals.prune(prefs, at)
        }
    }

    suspend fun takeMarks(ids: Collection<String>): List<WatchedRecord> {
        if (ids.isEmpty()) return emptyList()
        val taken = ArrayList<WatchedRecord>()
        store.edit { prefs ->
            for (id in ids.toSet()) {
                val key = keyOf(id)
                val record = WatchedRecord.decode(id, prefs[key])
                if (prefs[key] != null) {
                    prefs.remove(key)
                    SyncRemovals.watched(prefs, id)
                }
                if (record != null) taken += record
            }
            SyncRemovals.prune(prefs)
        }
        return taken
    }

    suspend fun putBackMarks(records: List<WatchedRecord>) {
        if (records.isEmpty()) return
        store.edit { prefs ->
            for (record in records) {
                val key = keyOf(record.key)
                if (prefs[key] == null) prefs[key] = record.encode()
                SyncRemovals.forgetWatched(prefs, record.key)
            }
            evictOldest(prefs)
        }
    }

    suspend fun rawEntries(): Map<String, Any> = store.data.first().asMap().mapKeys { it.key.name }

    suspend fun restoreEntries(writes: (Map<String, Any>) -> Map<String, Any>) {
        store.edit { prefs ->
            val now = prefs.asMap().mapKeys { it.key.name }
            for ((name, value) in writes(now)) prefs.putRaw(name, value)
            evictOldest(prefs)
            watchLater.evictOldest(prefs)
        }
    }

    suspend fun applySync(apply: SyncApply): Int {
        var changed = 0
        store.edit { prefs ->
            for (record in apply.watchedIn) {
                val key = keyOf(record.key)
                val mine = WatchedRecord.decode(record.key, prefs[key])
                if (mine != null && mine.watchedAt > record.watchedAt) continue
                if (mine != null && mine.watchedAt == record.watchedAt && (mine.manual || !record.manual)) continue
                prefs[key] = (if (mine?.manual == true) record.copy(manual = true) else record).encode()
                SyncRemovals.forgetWatched(prefs, record.key)
                changed++
            }
            for ((id, at) in apply.watchedOut) {
                val key = keyOf(id)
                val mine = WatchedRecord.decode(id, prefs[key]) ?: continue
                if (mine.watchedAt >= at) continue
                prefs.remove(key)
                changed++
            }
            changed += watchLater.applySync(prefs, apply)
            evictOldest(prefs)
            watchLater.evictOldest(prefs)
        }
        return changed
    }

    suspend fun withoutFile(limit: Int): List<Pair<Long, Long>> {
        val prefs = store.data.first()
        val marks = decodeAll(prefs).filter { it.identity !is MediaIdentity.TorBox && it.fileId <= 0 }
            .sortedByDescending { it.watchedAt }.map { it.chatId to it.messageId }
        val later = watchLater.withoutFile(prefs)
        return (later + marks).distinct().take(limit)
    }

    suspend fun healFiles(found: Map<String, Pair<MediaItem, String>>) {
        if (found.isEmpty()) return
        store.edit { prefs ->
            for ((id, pair) in found) {
                val (item, chatTitle) = pair
                val key = keyOf(id)
                val mine = WatchedRecord.decode(id, prefs[key]) ?: continue
                if (mine.identity is MediaIdentity.TorBox || mine.fileId > 0 || item.fileId <= 0) continue
                prefs[key] = mine.copy(
                    fileId = item.fileId,
                    title = mine.title.ifBlank { item.title },
                    chatTitle = mine.chatTitle.ifBlank { chatTitle },
                    fileName = mine.fileName ?: item.fileName.ifBlank { null },
                ).encode()
            }
            watchLater.healFiles(prefs, found)
        }
    }

    private fun decodeAll(prefs: Preferences): List<WatchedRecord> = buildList {
        for ((key, value) in prefs.asMap()) {
            val name = key.name
            if (!name.startsWith(PREFIX)) continue
            WatchedRecord.decode(name.removePrefix(PREFIX), value as? String)?.let(::add)
        }
    }

    private fun evictOldest(prefs: MutablePreferences) {
        val all = decodeAll(prefs)
        if (all.size <= MAX_WATCHED) return
        all.sortedBy { it.watchedAt }
            .take(all.size - MAX_WATCHED)
            .forEach { prefs.remove(keyOf(it.key)) }
    }

    companion object {
        const val FILE_NAME = "watched.preferences_pb"
        const val MAX_WATCHED = 5_000
        private const val PREFIX = "w_"

        private fun keyOf(videoKey: String) = stringPreferencesKey(PREFIX + videoKey)

        fun openDataStore(file: File): DataStore<Preferences> =
            AccountScopedDataStore.opened(openSafeDataStore(file), AccountScopedDataStore.ALL_ACCOUNT)
    }
}
