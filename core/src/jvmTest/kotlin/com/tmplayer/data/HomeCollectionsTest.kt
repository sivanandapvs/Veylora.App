package com.tmplayer.data

import com.tmplayer.online.DiscoveryFeed
import com.tmplayer.online.DiscoveryTitle
import com.tmplayer.online.MetaCandidate
import com.tmplayer.online.MetaKind
import com.tmplayer.torbox.TorBoxSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeCollectionsTest {

    private fun telegramFilm(id: Long, name: String) = MediaItem(
        chatId = 100L,
        messageId = id,
        fileId = id.toInt(),
        title = name,
        sizeBytes = 1_400_000_000L,
        durationSec = 6_400,
        mimeType = "video/x-matroska",
        thumbnailFileId = 1,
        miniThumbnail = null,
        date = 1_800_000_000 + id.toInt(),
        fileName = name,
        identity = MediaIdentity.Telegram(100L, id),
    )

    private fun torBoxFilm(transferId: Long, name: String) = MediaItem(
        chatId = 0L,
        messageId = 0L,
        fileId = 0,
        title = name,
        sizeBytes = 2_000_000_000L,
        durationSec = 7_200,
        mimeType = "video/mp4",
        thumbnailFileId = 0,
        miniThumbnail = null,
        date = 1_800_000_500,
        fileName = name,
        identity = MediaIdentity.TorBox(TorBoxSource.Torrents, transferId, 1L),
    )

    private fun discoveryItem(kind: MetaKind, id: String, title: String) = DiscoveryTitle(
        kind = kind,
        candidate = MetaCandidate(
            id = id,
            names = listOf(title),
            year = 2025,
            overview = "Real overview",
            posterUrl = "/$id.jpg",
            backdropUrl = "/$id-bg.jpg",
        ),
        rating = 8.1,
    )

    @Test
    fun `my content aggregates real provider-separated counts and covers`() {
        val tgMovie = telegramFilm(1L, "Silent.Harbour.2024.1080p.mkv")
        val tbMovie = torBoxFilm(9L, "Deep.Orbit.2025.2160p.mp4")
        val ep1 = telegramFilm(2L, "North.Sea.S01E01.1080p.mkv")
        val ep2 = telegramFilm(3L, "North.Sea.S01E02.1080p.mkv")
        val arranged = SeriesShelf.arrange(listOf(tgMovie, ep1, ep2))
        val recentRow = HomeRow.Recent(entries = arranged, loaded = true)
        val downloadRecord = ResumeRecord(
            chatId = 100L,
            messageId = 1L,
            fileId = 1,
            title = tgMovie.title,
            chatTitle = "Movies Chat",
            sizeBytes = tgMovie.sizeBytes,
            durationSec = 6_400,
            positionMs = 0L,
            durationMs = 6_400_000L,
            updatedAt = 10L,
            localPath = "/downloads/Silent.Harbour.mkv",
        )
        val continueRecord = ResumeRecord(
            chatId = 0L,
            messageId = 0L,
            fileId = 0,
            title = tbMovie.title,
            chatTitle = "TorBox",
            sizeBytes = tbMovie.sizeBytes,
            durationSec = 7_200,
            positionMs = 1_800_000L,
            durationMs = 7_200_000L,
            updatedAt = 20L,
            identity = tbMovie.identity,
        )

        val result = HomeCollections.buildMyContent(
            recentRow = recentRow,
            chatRows = emptyList(),
            torBoxItems = listOf(tbMovie),
            continueWatching = listOf(continueRecord),
            watchLater = listOf(
                WatchLaterRecord.of(ep1, "Channel A", 30L),
            ),
            downloads = listOf(downloadRecord),
            art = emptyMap(),
            telegramChatCount = 4,
            activeDownloads = 1,
        ).associateBy { it.kind }

        assertEquals(2, result[CollectionKind.Movies]?.count)
        assertEquals(CollectionProvider.Unified, result[CollectionKind.Movies]?.provider)
        assertEquals(1, result[CollectionKind.Series]?.count)
        assertEquals(1, result[CollectionKind.TorBoxLibrary]?.count)
        assertEquals(CollectionProvider.TorBox, result[CollectionKind.TorBoxLibrary]?.provider)
        assertEquals(1, result[CollectionKind.ContinueWatching]?.count)
        assertEquals(CollectionProvider.TorBox, result[CollectionKind.ContinueWatching]?.provider)
        assertEquals(1, result[CollectionKind.Downloads]?.count)
        assertEquals(CollectionProvider.Device, result[CollectionKind.Downloads]?.provider)
        assertEquals(1, result[CollectionKind.WatchLater]?.count)
        assertNotNull(result[CollectionKind.Movies]?.cover)
    }

    @Test
    fun `top ten filter maps to weekly trending feeds and recommendations exclude duplicates`() {
        assertEquals(DiscoveryFeed.Weekly, HomeCollections.topTenFeed(TopTenFilter.All))
        assertEquals(DiscoveryFeed.TrendingMovies, HomeCollections.topTenFeed(TopTenFilter.Movies))
        assertEquals(DiscoveryFeed.TrendingShows, HomeCollections.topTenFeed(TopTenFilter.Shows))

        val weekly = listOf(
            discoveryItem(MetaKind.Film, "101", "Already Shown"),
        )
        val candidates = listOf(
            discoveryItem(MetaKind.Film, "101", "Already Shown"),
            discoveryItem(MetaKind.Film, "102", "Fresh Film"),
            discoveryItem(MetaKind.Show, "201", "Fresh Series"),
        )

        val recs = HomeCollections.recommendations(candidates, excluding = weekly, limit = 12)
        assertEquals(listOf("102", "201"), recs.map { it.candidate.id })
        assertTrue(recs.none { it.candidate.id == "101" })
    }
}
