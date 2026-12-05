package com.tmplayer.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

enum class SyncList(val code: String) {
    Resume("resume"),
    Watched("watched"),
    WatchLater("later"),
    Favourite("favourite"),
    Bookmark("bookmark"),
    Correction("correction"),
    ;

    companion object {
        fun ofCode(code: String?): SyncList? = entries.firstOrNull { it.code == code }
    }
}

data class SyncBookmark(val bookmark: Bookmark, val at: Long) {
    val key: String get() = keyOf(bookmark)
    val videoKey: String get() = bookmark.key

    companion object {
        fun keyOf(b: Bookmark): String = "${b.key}_${b.id}"
    }
}

data class SyncCorrection(
    val chatId: Long,
    val messageId: Long,
    val text: String,
    val at: Long,
    val identity: MediaIdentity? = null,
) {
    val key: String get() = identity?.key ?: ProgressKeys.of(chatId, messageId)
    val correctionId: String get() = identity?.key ?: "$chatId:$messageId"
    val storedKeyName: String get() = VideoCorrections.PREFIX + key
}

data class SyncRemoval(val list: SyncList, val key: String, val at: Long)

data class SyncDocument(
    val account: Long = 0L,
    val updatedAt: Long = 0L,
    val appVersion: String = "",
    val resume: List<ResumeRecord> = emptyList(),
    val watched: List<WatchedRecord> = emptyList(),
    val watchLater: List<WatchLaterRecord> = emptyList(),
    val favourites: Map<Long, Long> = emptyMap(),
    val removed: List<SyncRemoval> = emptyList(),
    val lists: NamedLists = NamedLists(),
    val bookmarks: List<SyncBookmark> = emptyList(),
    val corrections: List<SyncCorrection> = emptyList(),
    val version: Int = SyncDocuments.VERSION,
)

sealed interface SyncRead {
    data class Ok(val doc: SyncDocument) : SyncRead
    data class TooNew(val version: Int) : SyncRead
    data class OtherAccount(val account: Long) : SyncRead
    data object NotASyncFile : SyncRead
}

data class SyncDropped(
    val resume: Int = 0,
    val watched: Int = 0,
    val watchLater: Int = 0,
    val removals: Int = 0,
    val listEntries: Int = 0,
    val bookmarks: Int = 0,
    val corrections: Int = 0,
) {
    val total: Int get() = resume + watched + watchLater + removals + listEntries + bookmarks + corrections

    operator fun plus(other: SyncDropped) = SyncDropped(
        resume + other.resume,
        watched + other.watched,
        watchLater + other.watchLater,
        removals + other.removals,
        listEntries + other.listEntries,
        bookmarks + other.bookmarks,
        corrections + other.corrections,
    )
}

class SyncEncoded(val bytes: ByteArray, val doc: SyncDocument, val dropped: SyncDropped)

data class SyncApply(
    val resumeIn: List<ResumeRecord> = emptyList(),
    val resumeOut: Map<String, Long> = emptyMap(),
    val watchedIn: List<WatchedRecord> = emptyList(),
    val watchedOut: Map<String, Long> = emptyMap(),
    val laterIn: List<WatchLaterRecord> = emptyList(),
    val laterOut: Map<String, Long> = emptyMap(),
    val favouritesIn: Set<Long> = emptySet(),
    val favouritesOut: Set<Long> = emptySet(),
    val bookmarksIn: List<SyncBookmark> = emptyList(),
    val bookmarksOut: Map<String, Long> = emptyMap(),
    val correctionsIn: List<SyncCorrection> = emptyList(),
    val correctionsOut: Map<String, Long> = emptyMap(),
) {
    val received: Int get() = resumeIn.size + watchedIn.size + laterIn.size + favouritesIn.size + bookmarksIn.size + correctionsIn.size
    val removing: Int get() = resumeOut.size + watchedOut.size + laterOut.size + favouritesOut.size + bookmarksOut.size + correctionsOut.size
    val nothing: Boolean get() = received + removing == 0
}

data class SyncBase(
    val resumeKeys: Set<String> = emptySet(),
    val favourites: Set<Long> = emptySet(),
    val at: Long = 0L,
)

object SyncDocuments {

    const val VERSION = 3
    const val LISTLESS_VERSION = 1
    const val LISTS_VERSION = 2
    const val MAX_BOOKMARKS = 2_000
    const val MAX_CORRECTIONS = 1_000
    const val MAX_SKEW_MS = 24 * 60 * 60 * 1000L

    const val CORRECTION_AT_PREFIX = "fixat_"
    const val CORRECTION_REMOVAL_PREFIX = "xfix_"
    const val BOOKMARK_AT_PREFIX = "bt_"
    const val BOOKMARK_REMOVAL_PREFIX = "xb_"

    const val FORMAT = "tmplayer-sync"
    const val VEYLORA_FORMAT = "veylora-sync"
    const val TITLE_MAX = 60

    const val MAX_RESUME = SettingsStore.MAX_HISTORY
    const val MAX_WATCHED = WatchedStore.MAX_WATCHED
    const val MAX_WATCH_LATER = WatchLaterStore.MAX_WATCH_LATER
    const val MAX_FAVOURITES = 1_000
    const val MAX_REMOVALS = 5_000
    const val REMOVAL_DAYS = 90L
    const val MAX_BYTES = 1024 * 1024
    const val MAX_READ_BYTES = 2 * 1024 * 1024
    const val MAX_TEXT_BYTES = 16 * 1024 * 1024

    const val WATCHED_REMOVAL_PREFIX = "xw_"
    const val LATER_REMOVAL_PREFIX = "xl_"

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /**
     * Collects this device's local sync state. If [torBoxConnected] is false, TorBox removals are
     * suppressed for previously synced TorBox base keys so disconnecting TorBox on one device
     * does not tombstone TorBox progress on connected devices.
     */
    fun collect(
        settings: Map<String, Any>,
        watched: Map<String, Any>,
        base: SyncBase,
        remoteFavourites: Map<Long, Long>,
        account: Long,
        now: Long,
        appVersion: String,
        bookmarks: Map<String, Any> = emptyMap(),
        torBoxConnected: Boolean = true,
    ): SyncDocument {
        val resume = Backups.resumeOf(settings).mapNotNull(::strip)
        val resumeKeys = resume.mapTo(HashSet()) { it.progressKey }
        val favouriteIds = Backups.favouritesOf(settings)
        val favourites = favouriteIds.associateWith { id ->
            remoteFavourites[id] ?: if (id in base.favourites && base.at > 0) base.at else now
        }
        val removed = buildList {
            for (key in base.resumeKeys) {
                if (key !in resumeKeys && (torBoxConnected || !key.startsWith("torbox:"))) {
                    add(SyncRemoval(SyncList.Resume, key, now))
                }
            }
            for (id in base.favourites) if (id !in favouriteIds) add(SyncRemoval(SyncList.Favourite, id.toString(), now))
            addAll(storedRemovals(watched))
            addAll(extraRemovals(settings, bookmarks))
        }
        return SyncDocument(
            account = account,
            updatedAt = now,
            appVersion = appVersion,
            resume = resume,
            watched = Backups.watchedOf(watched).map(::strip),
            watchLater = Backups.watchLaterOf(watched).map(::strip),
            favourites = favourites,
            removed = removed,
            lists = strip(NamedListKeys.read(watched)),
            bookmarks = bookmarksOf(bookmarks),
            corrections = correctionsOf(settings),
        )
    }

    fun bookmarksOf(raw: Map<String, Any>): List<SyncBookmark> = buildList {
        for ((name, value) in raw) {
            val videoKey = name.removePrefixOrNull(BookmarkCodec.PREFIX) ?: continue
            for (mark in BookmarkCodec.decode(videoKey, value as? String)) {
                val stripped = strip(mark) ?: continue
                val edited = (raw[BOOKMARK_AT_PREFIX + SyncBookmark.keyOf(mark)] as? Long) ?: 0L
                add(SyncBookmark(stripped, maxOf(edited, mark.id)))
            }
        }
    }.sortedWith(compareByDescending<SyncBookmark> { it.at }.thenBy { it.key }).take(MAX_BOOKMARKS * 2)

    fun correctionsOf(raw: Map<String, Any>): List<SyncCorrection> = buildList {
        for ((name, value) in raw) {
            val id = VideoCorrections.idOf(name) ?: continue
            val correction = stripCorrection(VideoCorrection.decode(value as? String)) ?: continue
            val rawSuffix = name.removePrefix(VideoCorrections.PREFIX)
            val at = (raw[CORRECTION_AT_PREFIX + rawSuffix] as? Long) ?: 0L
            val torBox = if (id.startsWith("torbox:")) MediaIdentity.parse(id) as? MediaIdentity.TorBox else null
            if (torBox != null) {
                add(SyncCorrection(0L, 0L, correction.encode(), maxOf(at, 1L), torBox))
            } else {
                val ids = id.split(':')
                add(SyncCorrection(ids[0].toLongOrNull() ?: continue, ids[1].toLongOrNull() ?: continue, correction.encode(), maxOf(at, 1L)))
            }
        }
    }.sortedWith(compareByDescending<SyncCorrection> { it.at }.thenBy { it.key }).take(MAX_CORRECTIONS * 2)

    fun extraRemovals(settings: Map<String, Any>, bookmarks: Map<String, Any>): List<SyncRemoval> = buildList {
        for ((name, value) in bookmarks) {
            val at = (value as? Long)?.takeIf { it > 0 } ?: continue
            val key = name.removePrefixOrNull(BOOKMARK_REMOVAL_PREFIX) ?: continue
            if (validKey(SyncList.Bookmark, key)) add(SyncRemoval(SyncList.Bookmark, key, at))
        }
        for ((name, value) in settings) {
            val at = (value as? Long)?.takeIf { it > 0 } ?: continue
            val key = name.removePrefixOrNull(CORRECTION_REMOVAL_PREFIX) ?: continue
            if (validKey(SyncList.Correction, key)) add(SyncRemoval(SyncList.Correction, key, at))
        }
    }

    private fun String.removePrefixOrNull(prefix: String): String? = if (startsWith(prefix)) removePrefix(prefix) else null

    private fun strip(mark: Bookmark): Bookmark? {
        if (mark.id <= 0 || mark.positionMs < 0) return null
        return mark.copy(note = BookmarkCodec.cleanNote(mark.note))
    }

    private fun stripCorrection(c: VideoCorrection): VideoCorrection? =
        c.copy(title = c.title?.trim()?.take(TITLE_MAX)?.trim()?.ifEmpty { null }).takeIf { !it.isEmpty }

    internal fun strip(lists: NamedLists): NamedLists =
        if (lists.isEmpty) lists else lists.copy(entries = lists.entries.map { it.copy(record = strip(it.record)) })

    fun storedRemovals(watched: Map<String, Any>): List<SyncRemoval> = watched.mapNotNull { (name, value) ->
        val at = (value as? Long)?.takeIf { it > 0 } ?: return@mapNotNull null
        when {
            name.startsWith(WATCHED_REMOVAL_PREFIX) -> SyncRemoval(SyncList.Watched, name.removePrefix(WATCHED_REMOVAL_PREFIX), at)
            name.startsWith(LATER_REMOVAL_PREFIX) -> SyncRemoval(SyncList.WatchLater, name.removePrefix(LATER_REMOVAL_PREFIX), at)
            else -> null
        }?.takeIf { validKey(it.list, it.key) }
    }

    /** Preserves TorBox records (whose Telegram fileId is legitimately 0) while stripping local paths and captions. */
    private fun strip(r: ResumeRecord): ResumeRecord? {
        val title = r.title.trim().take(TITLE_MAX).trim()
        if (title.isEmpty()) return null
        if (r.identity !is MediaIdentity.TorBox && r.fileId <= 0) return null
        val safeChatTitle = if (r.identity is MediaIdentity.TorBox) "TorBox" else ""
        return r.copy(title = title, chatTitle = safeChatTitle, localPath = null, fileName = null, caption = null)
    }

    private fun strip(w: WatchedRecord): WatchedRecord = w.copy(
        fileId = 0,
        title = w.title.trim().take(TITLE_MAX).trim(),
        chatTitle = if (w.identity is MediaIdentity.TorBox) "TorBox" else "",
        fileName = null,
        caption = null,
    )

    private fun strip(w: WatchLaterRecord): WatchLaterRecord = w.copy(
        fileId = 0,
        title = w.title.trim().take(TITLE_MAX).trim(),
        fileName = "",
        chatTitle = if (w.identity is MediaIdentity.TorBox) "TorBox" else "",
        series = w.series.take(TITLE_MAX * 2),
    )

    private fun validVideoKey(key: String): Boolean {
        if (key.startsWith("torbox:")) return MediaIdentity.parse(key) is MediaIdentity.TorBox
        return key.split('_').let { it.size == 2 && it[0].toLongOrNull() != null && it[1].toLongOrNull() != null }
    }

    private fun validKey(list: SyncList, key: String): Boolean = when (list) {
        SyncList.Favourite -> key.toLongOrNull() != null
        SyncList.WatchLater -> key.length in 3..300 && ('_' in key || key.startsWith("torbox:"))
        SyncList.Resume, SyncList.Watched, SyncList.Correction -> validVideoKey(key)
        SyncList.Bookmark -> {
            val markId = key.substringAfterLast('_').toLongOrNull()
            val videoKey = key.substringBeforeLast('_', "")
            markId != null && videoKey.isNotEmpty() && validVideoKey(videoKey)
        }
    }

    internal fun clamped(doc: SyncDocument, now: Long): SyncDocument {
        val limit = now + MAX_SKEW_MS
        fun t(at: Long) = if (at > limit) now else at
        return doc.copy(
            resume = doc.resume.map { if (it.updatedAt > limit) it.copy(updatedAt = now) else it },
            watched = doc.watched.map { if (it.watchedAt > limit) it.copy(watchedAt = now) else it },
            watchLater = doc.watchLater.map { if (it.addedAt > limit) it.copy(addedAt = now) else it },
            favourites = doc.favourites.mapValues { t(it.value) },
            removed = doc.removed.map { if (it.at > limit) it.copy(at = now) else it },
            bookmarks = doc.bookmarks.map { if (it.at > limit) it.copy(at = now) else it },
            corrections = doc.corrections.map { if (it.at > limit) it.copy(at = now) else it },
        )
    }

    fun merge(a: SyncDocument, b: SyncDocument, now: Long): SyncDocument = mergeCounting(a, b, now).first

    fun mergeCounting(left: SyncDocument, right: SyncDocument, now: Long): Pair<SyncDocument, SyncDropped> {
        val a = clamped(left, now)
        val b = clamped(right, now)
        val oldest = now - REMOVAL_DAYS * DAY_MS
        val removalAt = (a.removed + b.removed)
            .filter { it.at >= oldest && validKey(it.list, it.key) }
            .groupBy { it.list to it.key }
            .mapValues { (_, all) -> all.maxOf { it.at } }
        fun removedAt(list: SyncList, key: String) = removalAt[list to key] ?: Long.MIN_VALUE

        val resumeAll = (a.resume + b.resume)
            .groupBy { it.progressKey }
            .mapNotNull { (key, all) ->
                all.filter { it.updatedAt >= removedAt(SyncList.Resume, key) }
                    .maxWithOrNull(compareBy<ResumeRecord>({ it.updatedAt }, { it.positionMs }).thenBy { it.toString() })
            }
            .sortedWith(compareByDescending<ResumeRecord> { it.updatedAt }.thenBy { it.progressKey })
        val resume = resumeAll.take(MAX_RESUME)

        val watchedAll = (a.watched + b.watched)
            .groupBy { it.key }
            .mapNotNull { (key, all) ->
                all.filter { it.watchedAt >= removedAt(SyncList.Watched, key) }
                    .maxWithOrNull(compareBy<WatchedRecord>({ it.watchedAt }, { it.manual }).thenBy { it.toString() })
            }
            .sortedWith(compareByDescending<WatchedRecord> { it.watchedAt }.thenBy { it.key })
        val watched = watchedAll.take(MAX_WATCHED)

        val laterAll = (a.watchLater + b.watchLater)
            .groupBy { it.id }
            .mapNotNull { (id, all) ->
                all.filter { it.addedAt >= removedAt(SyncList.WatchLater, id) }
                    .maxWithOrNull(compareBy<WatchLaterRecord> { it.addedAt }.thenBy { it.toString() })
            }
            .sortedWith(compareByDescending<WatchLaterRecord> { it.addedAt }.thenBy { it.id })
        val later = laterAll.take(MAX_WATCH_LATER)

        val favourites = (a.favourites.entries + b.favourites.entries)
            .groupBy { it.key }
            .mapNotNull { (id, all) ->
                val at = all.maxOf { it.value }
                if (at >= removedAt(SyncList.Favourite, id.toString())) id to at else null
            }
            .sortedWith(compareByDescending<Pair<Long, Long>> { it.second }.thenBy { it.first })
            .take(MAX_FAVOURITES)
            .toMap()

        val bookmarksAll = (a.bookmarks + b.bookmarks)
            .groupBy { it.key }
            .mapNotNull { (key, all) ->
                all.filter { it.at >= removedAt(SyncList.Bookmark, key) }
                    .maxWithOrNull(compareBy<SyncBookmark>({ it.at }, { it.bookmark.note.length }).thenBy { it.toString() })
            }
            .sortedWith(compareByDescending<SyncBookmark> { it.at }.thenBy { it.key })
        val bookmarks = bookmarksAll.take(MAX_BOOKMARKS)

        val correctionsAll = (a.corrections + b.corrections)
            .groupBy { it.key }
            .mapNotNull { (key, all) ->
                all.filter { it.at >= removedAt(SyncList.Correction, key) }
                    .maxWithOrNull(compareBy<SyncCorrection> { it.at }.thenBy { it.text })
            }
            .sortedWith(compareByDescending<SyncCorrection> { it.at }.thenBy { it.key })
        val corrections = correctionsAll.take(MAX_CORRECTIONS)

        val live: Map<Pair<SyncList, String>, Long> = buildMap {
            bookmarks.forEach { put(SyncList.Bookmark to it.key, it.at) }
            corrections.forEach { put(SyncList.Correction to it.key, it.at) }
            resume.forEach { put(SyncList.Resume to it.progressKey, it.updatedAt) }
            watched.forEach { put(SyncList.Watched to it.key, it.watchedAt) }
            later.forEach { put(SyncList.WatchLater to it.id, it.addedAt) }
            favourites.forEach { (id, at) -> put(SyncList.Favourite to id.toString(), at) }
        }
        val removalsAll = removalAt
            .filter { (id, at) -> (live[id] ?: Long.MIN_VALUE) < at }
            .map { (id, at) -> SyncRemoval(id.first, id.second, at) }
            .sortedWith(compareByDescending<SyncRemoval> { it.at }.thenBy { it.list.ordinal }.thenBy { it.key })
        val removed = removalsAll.take(MAX_REMOVALS)

        val lists = NamedListRules.merge(a.lists, b.lists, now)
        val newest = listOf(a, b).maxWith(compareBy<SyncDocument>({ it.updatedAt }, { it.appVersion }))
        val doc = SyncDocument(
            account = maxOf(a.account, b.account),
            updatedAt = newest.updatedAt,
            appVersion = newest.appVersion,
            resume = resume,
            watched = watched,
            watchLater = later,
            favourites = favourites,
            removed = removed,
            lists = lists,
            bookmarks = bookmarks,
            corrections = corrections,
        )
        val dropped = SyncDropped(
            resume = resumeAll.size - resume.size,
            watched = watchedAll.size - watched.size,
            watchLater = laterAll.size - later.size,
            removals = removalsAll.size - removed.size,
            bookmarks = bookmarksAll.size - bookmarks.size,
            corrections = correctionsAll.size - corrections.size,
        )
        return doc to dropped
    }

    fun apply(local: SyncDocument, merged: SyncDocument): SyncApply {
        val removalAt = merged.removed.associate { (it.list to it.key) to it.at }
        fun removedAt(list: SyncList, key: String) = removalAt[list to key]

        val localResume = local.resume.associateBy { it.progressKey }
        val mergedResume = merged.resume.associateBy { it.progressKey }
        val resumeIn = merged.resume.filter { m ->
            val mine = localResume[m.progressKey]
            mine == null || mine.updatedAt < m.updatedAt
        }
        val resumeOut = localResume.mapNotNull { (key, mine) ->
            if (key in mergedResume) return@mapNotNull null
            val at = removedAt(SyncList.Resume, key) ?: return@mapNotNull null
            if (at > mine.updatedAt) key to at else null
        }.toMap()

        val localWatched = local.watched.associateBy { it.key }
        val mergedWatched = merged.watched.associateBy { it.key }
        val watchedIn = merged.watched.mapNotNull { m ->
            val mine = localWatched[m.key]
            when {
                mine == null -> m.copy(fileId = 0)
                m.watchedAt > mine.watchedAt -> mine.copy(watchedAt = m.watchedAt, manual = mine.manual || m.manual)
                m.manual && !mine.manual -> mine.copy(manual = true)
                else -> null
            }
        }
        val watchedOut = localWatched.mapNotNull { (key, mine) ->
            if (key in mergedWatched) return@mapNotNull null
            val at = removedAt(SyncList.Watched, key) ?: return@mapNotNull null
            if (at > mine.watchedAt) key to at else null
        }.toMap()

        fun watchedAt(key: String): Long? {
            if (key in watchedOut) return null
            return listOfNotNull(localWatched[key]?.watchedAt, mergedWatched[key]?.watchedAt).maxOrNull()
        }
        fun covered(line: WatchLaterRecord): Boolean = !line.isShow && (watchedAt(line.key) ?: Long.MIN_VALUE) >= line.addedAt

        val localLater = local.watchLater.associateBy { it.id }
        val mergedLater = merged.watchLater.associateBy { it.id }
        val laterIn = merged.watchLater.mapNotNull { m ->
            if (covered(m)) return@mapNotNull null
            val mine = localLater[m.id]
            when {
                mine == null -> m.copy(fileId = 0)
                m.addedAt > mine.addedAt -> mine.copy(addedAt = m.addedAt)
                else -> null
            }
        }
        val laterOut = localLater.mapNotNull { (id, mine) ->
            val removed = removedAt(SyncList.WatchLater, id)?.takeIf { id !in mergedLater && it > mine.addedAt }
            val coveredBy = mergedWatched[mine.key]?.watchedAt?.takeIf {
                !mine.isShow && it >= mine.addedAt && mine.key !in watchedOut
            }
            (removed ?: coveredBy)?.let { id to it }
        }.toMap()

        val favouritesIn = merged.favourites.keys - local.favourites.keys
        val favouritesOut = local.favourites.mapNotNullTo(HashSet()) { (id, at) ->
            if (id in merged.favourites) return@mapNotNullTo null
            val removed = removedAt(SyncList.Favourite, id.toString()) ?: return@mapNotNullTo null
            if (removed > at) id else null
        }

        val localBookmarks = local.bookmarks.associateBy { it.key }
        val mergedBookmarks = merged.bookmarks.associateBy { it.key }
        val bookmarksIn = merged.bookmarks.filter { m ->
            val mine = localBookmarks[m.key]
            mine == null || mine.at < m.at
        }
        val bookmarksOut = localBookmarks.mapNotNull { (key, mine) ->
            if (key in mergedBookmarks) return@mapNotNull null
            val at = removedAt(SyncList.Bookmark, key) ?: return@mapNotNull null
            if (at > mine.at) key to at else null
        }.toMap()

        val localCorrections = local.corrections.associateBy { it.key }
        val mergedCorrections = merged.corrections.associateBy { it.key }
        val correctionsIn = merged.corrections.filter { m ->
            val mine = localCorrections[m.key]
            mine == null || mine.at < m.at
        }
        val correctionsOut = localCorrections.mapNotNull { (key, mine) ->
            if (key in mergedCorrections) return@mapNotNull null
            val at = removedAt(SyncList.Correction, key) ?: return@mapNotNull null
            if (at > mine.at) key to at else null
        }.toMap()

        return SyncApply(
            resumeIn, resumeOut, watchedIn, watchedOut, laterIn, laterOut, favouritesIn, favouritesOut,
            bookmarksIn, bookmarksOut, correctionsIn, correctionsOut,
        )
    }

    fun encode(doc: SyncDocument, maxBytes: Int = MAX_BYTES): SyncEncoded {
        var current = doc
        var dropped = SyncDropped()
        repeat(MAX_CUTS) {
            val bytes = gzip(json(current).toString().encodeToByteArray())
            if (bytes.size <= maxBytes) return SyncEncoded(bytes, current, dropped)
            val (next, cut) = cut(current) ?: return SyncEncoded(bytes, current, dropped)
            current = next
            dropped += cut
        }
        return SyncEncoded(gzip(json(current).toString().encodeToByteArray()), current, dropped)
    }

    private const val MAX_CUTS = 64

    private fun cut(doc: SyncDocument): Pair<SyncDocument, SyncDropped>? {
        fun quarter(size: Int) = (size / 4).coerceAtLeast(1)
        return when {
            doc.resume.isNotEmpty() -> {
                val n = quarter(doc.resume.size)
                doc.copy(resume = doc.resume.sortedByDescending { it.updatedAt }.dropLast(n)) to SyncDropped(resume = n)
            }
            doc.removed.isNotEmpty() -> {
                val n = quarter(doc.removed.size)
                doc.copy(removed = doc.removed.sortedByDescending { it.at }.dropLast(n)) to SyncDropped(removals = n)
            }
            doc.watchLater.isNotEmpty() -> {
                val n = quarter(doc.watchLater.size)
                doc.copy(watchLater = doc.watchLater.sortedByDescending { it.addedAt }.dropLast(n)) to SyncDropped(watchLater = n)
            }
            doc.watched.isNotEmpty() -> {
                val n = quarter(doc.watched.size)
                doc.copy(watched = doc.watched.sortedByDescending { it.watchedAt }.dropLast(n)) to SyncDropped(watched = n)
            }
            doc.corrections.isNotEmpty() -> {
                val n = quarter(doc.corrections.size)
                doc.copy(corrections = doc.corrections.sortedByDescending { it.at }.dropLast(n)) to SyncDropped(corrections = n)
            }
            doc.bookmarks.isNotEmpty() -> {
                val n = quarter(doc.bookmarks.size)
                doc.copy(bookmarks = doc.bookmarks.sortedByDescending { it.at }.dropLast(n)) to SyncDropped(bookmarks = n)
            }
            doc.lists.entries.isNotEmpty() -> {
                val n = quarter(doc.lists.entries.size)
                val kept = doc.lists.entries.sortedWith(compareByDescending<ListEntry> { it.at }.thenBy { it.listId }.thenBy { it.id }).dropLast(n)
                doc.copy(lists = doc.lists.copy(entries = kept)) to SyncDropped(listEntries = n)
            }
            doc.lists.removed.isNotEmpty() -> {
                val n = quarter(doc.lists.removed.size)
                doc.copy(lists = doc.lists.copy(removed = doc.lists.removed.sortedByDescending { it.at }.dropLast(n))) to SyncDropped(removals = n)
            }
            else -> null
        }
    }

    internal fun json(doc: SyncDocument): JSONObject = JSONObject().apply {
        put("format", FORMAT)
        val extras = doc.bookmarks.isNotEmpty() || doc.corrections.isNotEmpty() ||
            doc.removed.any { it.list == SyncList.Bookmark || it.list == SyncList.Correction }
        put("version", if (extras) VERSION else if (doc.lists.isEmpty) LISTLESS_VERSION else LISTS_VERSION)
        put("account", doc.account)
        put("updatedAt", doc.updatedAt)
        put("app", doc.appVersion)
        put("resume", JSONArray(doc.resume.map(Backups::resumeJson)))
        put("watched", JSONArray(doc.watched.map(Backups::watchedJson)))
        put("watchLater", JSONArray(doc.watchLater.map(Backups::watchLaterJson)))
        put(
            "favourites",
            JSONArray(doc.favourites.entries.sortedBy { it.key }.map { (id, at) -> JSONObject().put("chat", id).put("at", at) }),
        )
        put(
            "removed",
            JSONArray(doc.removed.map { JSONObject().put("list", it.list.code).put("key", it.key).put("at", it.at) }),
        )
        if (!doc.lists.isEmpty) put("lists", NamedListsJson.json(doc.lists))
        if (doc.bookmarks.isNotEmpty()) {
            put(
                "bookmarks",
                JSONArray(
                    doc.bookmarks.map {
                        JSONObject().put("chat", it.bookmark.chatId).put("msg", it.bookmark.messageId).put("id", it.bookmark.id)
                            .put("pos", it.bookmark.positionMs).put("note", it.bookmark.note).put("at", it.at).apply {
                                it.bookmark.identity?.let { id -> put("video", id.key) }
                            }
                    },
                ),
            )
        }
        if (doc.corrections.isNotEmpty()) {
            put(
                "corrections",
                JSONArray(
                    doc.corrections.map {
                        JSONObject().put("chat", it.chatId).put("msg", it.messageId).put("fix", it.text).put("at", it.at).apply {
                            it.identity?.let { id -> put("video", id.key) }
                        }
                    },
                ),
            )
        }
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size / 4 + 64)
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray, account: Long): SyncRead {
        if (bytes.size > MAX_READ_BYTES) return SyncRead.NotASyncFile
        val text = (if (isGzip(bytes)) gunzip(bytes) else bytes)?.decodeToString() ?: return SyncRead.NotASyncFile
        val root = try {
            JSONObject(text)
        } catch (_: JSONException) {
            return SyncRead.NotASyncFile
        } catch (_: StackOverflowError) {
            return SyncRead.NotASyncFile
        }
        val fmt = root.optString("format")
        if (fmt != FORMAT && fmt != VEYLORA_FORMAT) return SyncRead.NotASyncFile
        val version = (root.opt("version") as? Number)?.toDouble() ?: return SyncRead.NotASyncFile
        if (version.isNaN() || version < 1) return SyncRead.NotASyncFile
        if (version > VERSION) return SyncRead.TooNew(version.coerceAtMost(Int.MAX_VALUE.toDouble()).toInt())
        val owner = (root.opt("account") as? Number)?.toLong() ?: 0L
        if (owner != 0L && account != 0L && owner != account) return SyncRead.OtherAccount(owner)
        return SyncRead.Ok(
            SyncDocument(
                account = owner,
                updatedAt = (root.opt("updatedAt") as? Number)?.toLong() ?: 0L,
                appVersion = (root.opt("app") as? String).orEmpty().take(40),
                resume = Backups.objects(root.optJSONArray("resume")).take(MAX_RESUME * 2).mapNotNull { json ->
                    Backups.resumeOf(json)?.let(::strip)
                },
                watched = Backups.objects(root.optJSONArray("watched")).take(MAX_WATCHED * 2).mapNotNull { json ->
                    Backups.watchedOf(json)?.let(::strip)
                },
                watchLater = Backups.objects(root.optJSONArray("watchLater")).take(MAX_WATCH_LATER * 2).mapNotNull { json ->
                    Backups.watchLaterOf(json)?.let(::strip)
                },
                favourites = Backups.objects(root.optJSONArray("favourites")).take(MAX_FAVOURITES * 2).mapNotNull { json ->
                    val id = (json.opt("chat") as? Number)?.toLong() ?: return@mapNotNull null
                    val at = (json.opt("at") as? Number)?.toLong() ?: 0L
                    id to at
                }.groupBy({ it.first }, { it.second }).mapValues { (_, ats) -> ats.max() },
                removed = Backups.objects(root.optJSONArray("removed")).take(MAX_REMOVALS * 2).mapNotNull { json ->
                    val list = SyncList.ofCode(json.opt("list") as? String) ?: return@mapNotNull null
                    val key = json.opt("key") as? String ?: return@mapNotNull null
                    val at = (json.opt("at") as? Number)?.toLong() ?: return@mapNotNull null
                    SyncRemoval(list, key, at).takeIf { validKey(list, key) }
                },
                lists = strip(NamedListsJson.of(root.optJSONObject("lists"))),
                bookmarks = Backups.objects(root.optJSONArray("bookmarks")).take(MAX_BOOKMARKS * 2).mapNotNull { json ->
                    val videoKey = json.optString("video").takeIf { it.isNotBlank() }
                    val torBox = videoKey?.let(MediaIdentity::parse) as? MediaIdentity.TorBox
                    val chat = if (torBox != null) 0L else (json.opt("chat") as? Number)?.toLong() ?: return@mapNotNull null
                    val msg = if (torBox != null) 0L else (json.opt("msg") as? Number)?.toLong() ?: return@mapNotNull null
                    val id = (json.opt("id") as? Number)?.toLong() ?: return@mapNotNull null
                    val pos = (json.opt("pos") as? Number)?.toLong() ?: return@mapNotNull null
                    val note = (json.opt("note") as? String).orEmpty()
                    val at = (json.opt("at") as? Number)?.toLong() ?: id
                    strip(Bookmark(chat, msg, id, pos, note, torBox))?.let { SyncBookmark(it, at) }
                },
                corrections = Backups.objects(root.optJSONArray("corrections")).take(MAX_CORRECTIONS * 2).mapNotNull { json ->
                    val videoKey = json.optString("video").takeIf { it.isNotBlank() }
                    val torBox = videoKey?.let(MediaIdentity::parse) as? MediaIdentity.TorBox
                    val chat = if (torBox != null) 0L else (json.opt("chat") as? Number)?.toLong() ?: return@mapNotNull null
                    val msg = if (torBox != null) 0L else (json.opt("msg") as? Number)?.toLong() ?: return@mapNotNull null
                    val fix = (json.opt("fix") as? String)?.take(1_000) ?: return@mapNotNull null
                    val at = (json.opt("at") as? Number)?.toLong() ?: 0L
                    stripCorrection(VideoCorrection.decode(fix))?.let { SyncCorrection(chat, msg, it.encode(), at, torBox) }
                },
                version = VERSION,
            ),
        )
    }

    private fun isGzip(bytes: ByteArray): Boolean =
        bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()

    private fun gunzip(bytes: ByteArray): ByteArray? = try {
        GZIPInputStream(ByteArrayInputStream(bytes)).use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_TEXT_BYTES) return null
            }
            out.toByteArray()
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
