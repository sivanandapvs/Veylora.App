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

class WatchLaterStore internal constructor(private val store: DataStore<Preferences>) {

    private fun <T> read(transform: (Preferences) -> T): Flow<T> = store.data
        .map(transform)
        .distinctUntilChanged()
        .flowOn(Dispatchers.Default)

    val items: Flow<List<WatchLaterRecord>> = read { prefs ->
        decodeAll(prefs).sortedByDescending { it.addedAt }
    }.combine(ChatGate.allowed) { records, allowed ->
        KidsLock.filter(records, allowed) { if (it.identity is MediaIdentity.TorBox) null else it.chatId }
    }

    val keys: Flow<Set<String>> = read { prefs ->
        prefs.asMap().keys.mapNotNullTo(HashSet()) { key ->
            key.name.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { WatchLaterRecord.SHOW_SEP !in it }
        }
    }

    val showIds: Flow<Set<String>> = read { prefs ->
        prefs.asMap().keys.mapNotNullTo(HashSet()) { key ->
            key.name.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { WatchLaterRecord.SHOW_SEP in it }
        }
    }

    suspend fun contains(chatId: Long, messageId: Long): Boolean = containsKey(ProgressKeys.of(chatId, messageId))

    suspend fun containsKey(videoKey: String): Boolean = store.data.first()[keyOf(videoKey)] != null

    suspend fun add(record: WatchLaterRecord) {
        store.edit { prefs ->
            prefs[keyOf(record)] = record.encode()
            SyncRemovals.forgetLater(prefs, record.id)
            evictOldest(prefs)
        }
    }

    suspend fun remove(chatId: Long, messageId: Long) = removeKey(SettingsStore.progressKey(chatId, messageId))

    suspend fun removeKey(videoKey: String) {
        store.edit { removeNoted(it, videoKey); SyncRemovals.prune(it) }
    }

    suspend fun remove(record: WatchLaterRecord) {
        store.edit { removeNoted(it, record.id); SyncRemovals.prune(it) }
    }

    suspend fun removeShow(chatId: Long, seriesKey: String) {
        store.edit { removeNoted(it, WatchLaterRecord.showId(chatId, seriesKey)); SyncRemovals.prune(it) }
    }

    suspend fun take(ids: Collection<String>): List<WatchLaterRecord> {
        if (ids.isEmpty()) return emptyList()
        val taken = ArrayList<WatchLaterRecord>()
        store.edit { prefs ->
            for (id in ids.toSet()) {
                val key = stringPreferencesKey(PREFIX + id)
                val record = WatchLaterRecord.decode(id, prefs[key])
                if (prefs[key] != null) removeNoted(prefs, id)
                if (record != null) taken += record
            }
            SyncRemovals.prune(prefs)
        }
        return taken
    }

    suspend fun putBack(records: List<WatchLaterRecord>) {
        if (records.isEmpty()) return
        store.edit { prefs ->
            for (record in records) {
                val key = keyOf(record)
                if (prefs[key] == null) prefs[key] = record.encode()
                SyncRemovals.forgetLater(prefs, record.id)
            }
            evictOldest(prefs)
        }
    }

    suspend fun clear() {
        store.edit { prefs ->
            val doomed = prefs.asMap().keys.filter { it.name.startsWith(PREFIX) }
            val at = System.currentTimeMillis()
            for (key in doomed) {
                prefs.remove(key)
                SyncRemovals.later(prefs, key.name.removePrefix(PREFIX), at)
            }
            SyncRemovals.prune(prefs, at)
        }
    }

    private fun removeNoted(prefs: MutablePreferences, id: String) {
        val key = stringPreferencesKey(PREFIX + id)
        if (prefs[key] == null) return
        prefs.remove(key)
        SyncRemovals.later(prefs, id)
    }

    internal fun applySync(prefs: MutablePreferences, apply: SyncApply): Int {
        var changed = 0
        for (record in apply.laterIn) {
            val key = keyOf(record)
            val mine = WatchLaterRecord.decode(record.id, prefs[key])
            if (mine != null && mine.addedAt >= record.addedAt) continue
            prefs[key] = record.encode()
            SyncRemovals.forgetLater(prefs, record.id)
            changed++
        }
        for ((id, at) in apply.laterOut) {
            val key = stringPreferencesKey(PREFIX + id)
            val mine = WatchLaterRecord.decode(id, prefs[key]) ?: continue
            if (mine.addedAt > at) continue
            prefs.remove(key)
            changed++
        }
        return changed
    }

    internal fun withoutFile(prefs: Preferences): List<Pair<Long, Long>> =
        decodeAll(prefs).filter { it.identity !is MediaIdentity.TorBox && it.fileId <= 0 }
            .sortedByDescending { it.addedAt }.map { it.chatId to it.messageId }

    internal fun healFiles(prefs: MutablePreferences, found: Map<String, Pair<MediaItem, String>>) {
        for ((key, value) in prefs.asMap().toList()) {
            val name = key.name
            if (!name.startsWith(PREFIX)) continue
            val record = WatchLaterRecord.decode(name.removePrefix(PREFIX), value as? String) ?: continue
            if (record.identity is MediaIdentity.TorBox || record.fileId > 0) continue
            val (item, chatTitle) = found[record.key] ?: continue
            if (item.fileId <= 0) continue
            prefs[stringPreferencesKey(name)] = record.copy(
                fileId = item.fileId,
                title = record.title.ifBlank { item.title },
                fileName = record.fileName.ifBlank { item.fileName },
                chatTitle = record.chatTitle.ifBlank { chatTitle },
                mimeType = record.mimeType.ifBlank { item.mimeType },
            ).encode()
        }
    }

    private fun decodeAll(prefs: Preferences): List<WatchLaterRecord> = buildList {
        for ((key, value) in prefs.asMap()) {
            val name = key.name
            if (!name.startsWith(PREFIX)) continue
            WatchLaterRecord.decode(name.removePrefix(PREFIX), value as? String)?.let(::add)
        }
    }

    internal fun evictOldest(prefs: MutablePreferences) {
        val all = decodeAll(prefs)
        if (all.size <= MAX_WATCH_LATER) return
        all.sortedBy { it.addedAt }
            .take(all.size - MAX_WATCH_LATER)
            .forEach { prefs.remove(keyOf(it)) }
    }

    companion object {
        const val MAX_WATCH_LATER = 1_000
        private const val PREFIX = "l_"

        internal fun keyOf(chatId: Long, messageId: Long) = keyOf(SettingsStore.progressKey(chatId, messageId))
        internal fun keyOf(videoKey: String) = stringPreferencesKey(PREFIX + videoKey)
        private fun keyOf(record: WatchLaterRecord) = stringPreferencesKey(PREFIX + record.id)
    }
}
