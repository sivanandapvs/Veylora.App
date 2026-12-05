package com.tmplayer.data

import com.tmplayer.online.DiscoveryFeed
import com.tmplayer.online.DiscoveryTitle

enum class CollectionKind {
    NewlyAdded,
    Movies,
    Series,
    TelegramLibrary,
    TorBoxLibrary,
    ContinueWatching,
    Downloads,
    WatchLater,
}

enum class CollectionProvider {
    Telegram,
    TorBox,
    Unified,
    Device,
}

enum class TopTenFilter {
    All,
    Movies,
    Shows,
}

data class MyContentCollection(
    val kind: CollectionKind,
    val count: Int,
    val cover: MediaItem?,
    val provider: CollectionProvider,
    val entries: List<ShelfEntry> = emptyList(),
)

/**
 * Pure aggregation rules for Home's "My Content" collections, Top 10 feed switching,
 * and deduplicated recommendations across Telegram, TorBox cloud, and offline downloads.
 */
object HomeCollections {

    fun topTenFeed(filter: TopTenFilter): DiscoveryFeed = when (filter) {
        TopTenFilter.All -> DiscoveryFeed.Weekly
        TopTenFilter.Movies -> DiscoveryFeed.TrendingMovies
        TopTenFilter.Shows -> DiscoveryFeed.TrendingShows
    }

    /**
     * Merges popular/trending candidates into a deduplicated "Recommended for You" list,
     * excluding titles already standing in [excluding] (e.g. Top 10) while keeping real TMDB metadata.
     */
    fun recommendations(
        candidates: List<DiscoveryTitle>,
        excluding: List<DiscoveryTitle>,
        limit: Int = 12,
    ): List<DiscoveryTitle> {
        val seen = excluding.mapTo(HashSet()) { "${it.kind}:${it.candidate.id}" }
        val result = ArrayList<DiscoveryTitle>(minOf(candidates.size, limit))
        for (title in candidates) {
            val key = "${title.kind}:${title.candidate.id}"
            if (seen.add(key)) {
                result += title
                if (result.size >= limit) break
            }
        }
        return result
    }

    fun buildMyContent(
        recentRow: HomeRow.Recent?,
        chatRows: List<HomeRow.Chat>,
        torBoxItems: List<MediaItem>,
        continueWatching: List<ResumeRecord>,
        watchLater: List<WatchLaterRecord>,
        downloads: List<ResumeRecord>,
        art: Map<String, MediaItem>,
        telegramChatCount: Int = 0,
        activeDownloads: Int = 0,
    ): List<MyContentCollection> {
        val recentEntries = recentRow?.entries.orEmpty() + recentRow?.extraEntries.orEmpty()
        val torBoxEntries = if (torBoxItems.isEmpty()) {
            emptyList()
        } else {
            SameTitle.dedupe(SeriesShelf.arrange(torBoxItems))
        }
        val telegramEntries = LinkedHashMap<String, ShelfEntry>()
        for (entry in recentEntries + chatRows.flatMap { it.entries }) {
            if (!isTorBoxEntry(entry)) {
                telegramEntries.putIfAbsent(entry.key, entry)
            }
        }

        val combinedPool = LinkedHashMap<String, ShelfEntry>()
        for (entry in recentEntries + chatRows.flatMap { it.entries } + torBoxEntries) {
            combinedPool.putIfAbsent(entry.key, entry)
        }

        val movies = combinedPool.values.filter { entry ->
            entry is ShelfEntry.File && !entry.item.isSampleOrExtra() && !entry.item.isStandaloneEpisode()
        }
        val series = combinedPool.values.filterIsInstance<ShelfEntry.Show>()

        val foldedContinue = HomeRows.foldCopies(continueWatching.distinctBy { it.progressKey })
        val continueCover = foldedContinue.firstOrNull()?.let { record ->
            art[record.progressKey] ?: record.toMediaItem()
        }
        val distinctWatchLater = watchLater.distinctBy { it.id }
        val watchLaterCover = distinctWatchLater.firstOrNull()?.let { record ->
            art[record.key] ?: record.toMediaItem()
        }
        val distinctDownloads = downloads.distinctBy { it.progressKey }
        val downloadsCount = maxOf(distinctDownloads.size, activeDownloads)
        val downloadCover = distinctDownloads.firstOrNull()?.toMediaItem()

        return listOf(
            MyContentCollection(
                kind = CollectionKind.NewlyAdded,
                count = recentEntries.size,
                cover = recentEntries.firstOrNull()?.leadMedia(),
                provider = when {
                    recentEntries.any(::isTorBoxEntry) && recentEntries.any { !isTorBoxEntry(it) } -> CollectionProvider.Unified
                    recentEntries.isNotEmpty() && recentEntries.all(::isTorBoxEntry) -> CollectionProvider.TorBox
                    else -> CollectionProvider.Telegram
                },
                entries = recentEntries,
            ),
            MyContentCollection(
                kind = CollectionKind.Movies,
                count = movies.size,
                cover = movies.firstOrNull()?.leadMedia(),
                provider = providerForEntries(movies),
                entries = movies,
            ),
            MyContentCollection(
                kind = CollectionKind.Series,
                count = series.size,
                cover = series.firstOrNull()?.leadMedia(),
                provider = providerForEntries(series),
                entries = series,
            ),
            MyContentCollection(
                kind = CollectionKind.TelegramLibrary,
                count = if (telegramEntries.isNotEmpty()) telegramEntries.size else telegramChatCount,
                cover = telegramEntries.values.firstOrNull()?.leadMedia(),
                provider = CollectionProvider.Telegram,
                entries = telegramEntries.values.toList(),
            ),
            MyContentCollection(
                kind = CollectionKind.TorBoxLibrary,
                count = torBoxEntries.size,
                cover = torBoxEntries.firstOrNull()?.leadMedia() ?: torBoxItems.firstOrNull(),
                provider = CollectionProvider.TorBox,
                entries = torBoxEntries,
            ),
            MyContentCollection(
                kind = CollectionKind.ContinueWatching,
                count = foldedContinue.size,
                cover = continueCover,
                provider = providerForContinue(foldedContinue),
            ),
            MyContentCollection(
                kind = CollectionKind.Downloads,
                count = downloadsCount,
                cover = downloadCover,
                provider = CollectionProvider.Device,
            ),
            MyContentCollection(
                kind = CollectionKind.WatchLater,
                count = distinctWatchLater.size,
                cover = watchLaterCover,
                provider = providerForWatchLater(distinctWatchLater),
            ),
        )
    }

    private fun providerForEntries(entries: List<ShelfEntry>): CollectionProvider = when {
        entries.isEmpty() -> CollectionProvider.Unified
        entries.all(::isTorBoxEntry) -> CollectionProvider.TorBox
        entries.none(::isTorBoxEntry) -> CollectionProvider.Telegram
        else -> CollectionProvider.Unified
    }

    private fun providerForContinue(records: List<ResumeRecord>): CollectionProvider = when {
        records.isEmpty() -> CollectionProvider.Unified
        records.all { it.identity is MediaIdentity.TorBox } -> CollectionProvider.TorBox
        records.none { it.identity is MediaIdentity.TorBox } -> CollectionProvider.Telegram
        else -> CollectionProvider.Unified
    }

    private fun providerForWatchLater(records: List<WatchLaterRecord>): CollectionProvider = when {
        records.isEmpty() -> CollectionProvider.Unified
        records.all { it.chatId == 0L && it.chatTitle.equals("TorBox", ignoreCase = true) } -> CollectionProvider.TorBox
        records.none { it.chatId == 0L && it.chatTitle.equals("TorBox", ignoreCase = true) } -> CollectionProvider.Telegram
        else -> CollectionProvider.Unified
    }

    private fun isTorBoxEntry(entry: ShelfEntry): Boolean = entry.leadMedia().identity is MediaIdentity.TorBox

    private fun ShelfEntry.leadMedia(): MediaItem = when (this) {
        is ShelfEntry.File -> item
        is ShelfEntry.Show -> series.cover
    }

    private fun MediaItem.isSampleOrExtra(): Boolean = SeriesShelf.episodeOf(this).extra != null

    private fun MediaItem.isStandaloneEpisode(): Boolean {
        val parsed = SeriesShelf.episodeOf(this)
        return parsed.isEpisode && parsed.extra == null
    }
}
