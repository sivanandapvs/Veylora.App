package com.tmplayer.data

import com.tmplayer.online.MetaKind
import com.tmplayer.online.MetaProvider
import com.tmplayer.online.MetaRef
import com.tmplayer.torbox.TorBoxSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class StageBUpgradeSyncAndIdentityTest {

    private fun store() = SettingsStore(
        SettingsStore.openDataStore(Files.createTempDirectory("tm-stage-b").resolve(SettingsStore.FILE_NAME).toFile()),
    )

    @Test
    fun `sync document v4 preserves catalog preferences custom catalogs and tombstones`() {
        val prefs = CatalogPreferences(
            enabled = setOf("featured", "top-rated", "netflix", "telugu"),
            hidden = setOf("popular/Series"),
            order = listOf("featured/Movies", "telugu/Movies", "netflix/Series"),
            sorts = mapOf("telugu/Movies" to CatalogSort.Rating),
            region = "IN",
            minimumRating = 7.5,
        )
        val custom = listOf(
            CatalogCustom(
                id = "custom-sci-fi",
                owner = "1:42",
                name = "Sci-Fi Classics",
                description = "Portable shelf",
                artwork = "https://image.tmdb.org/t/p/w500/abc.jpg",
                type = CatalogType.Movies,
                visibility = CatalogVisibility.Public,
                members = setOf("100:200", "torbox:tb-1"),
                updatedAt = 2_000L,
            ),
        )
        val removed = listOf(SyncRemoval(SyncList.Catalog, "deleted-cat", 3_000L))
        val doc = SyncDocument(
            account = 42L,
            updatedAt = 4_000L,
            appVersion = "1.28.1",
            catalogPreferences = prefs,
            catalogPrefsAt = 2_500L,
            customCatalogs = custom,
            removed = removed,
            version = SyncDocuments.VERSION,
        )

        val encoded = SyncDocuments.json(doc).toString().encodeToByteArray()
        val decoded = SyncDocuments.decode(encoded, account = 42L)
        assertTrue(decoded is SyncRead.Ok)
        val read = (decoded as SyncRead.Ok).doc
        assertEquals(SyncDocuments.VERSION, read.version)
        assertEquals("IN", read.catalogPreferences?.region)
        assertEquals(7.5, read.catalogPreferences?.minimumRating ?: 0.0, 0.001)
        assertEquals(listOf("featured/Movies", "telugu/Movies", "netflix/Series"), read.catalogPreferences?.order)
        assertEquals(1, read.customCatalogs.size)
        assertEquals("custom-sci-fi", read.customCatalogs.first().id)
        assertEquals(1, read.removed.count { it.list == SyncList.Catalog && it.key == "deleted-cat" })
    }

    @Test
    fun `torbox items sharing zero chat and message ids keep distinct progress and copies`() = runBlocking {
        val settings = store()
        val tbOne = MediaItem(
            chatId = 0L,
            messageId = 0L,
            fileId = 101,
            title = "Inception (2010) 1080p.mkv",
            sizeBytes = 2_000_000_000L,
            durationSec = 8_880,
            mimeType = "video/x-matroska",
            thumbnailFileId = 0,
            miniThumbnail = null,
            date = 100,
            fileName = "Inception.2010.1080p.mkv",
            identity = MediaIdentity.TorBox(TorBoxSource.Torrents, 100L, 1L),
        )
        val tbTwo = MediaItem(
            chatId = 0L,
            messageId = 0L,
            fileId = 102,
            title = "Inception (2010) 2160p.mkv",
            sizeBytes = 6_000_000_000L,
            durationSec = 8_880,
            mimeType = "video/x-matroska",
            thumbnailFileId = 0,
            miniThumbnail = null,
            date = 101,
            fileName = "Inception.2010.2160p.mkv",
            identity = MediaIdentity.TorBox(TorBoxSource.Torrents, 200L, 2L),
        )
        assertEquals("torbox:torrents:100:1", tbOne.progressKey)
        assertEquals("torbox:torrents:200:2", tbTwo.progressKey)

        val desc = ResumeRecord.encode(
            fileId = tbOne.fileId,
            title = tbOne.title,
            chatTitle = "TorBox",
            sizeBytes = tbOne.sizeBytes,
            durationSec = tbOne.durationSec,
            updatedAt = 5_000L,
            fileName = tbOne.fileName,
        )
        settings.saveResumePosition(tbOne.progressKey, 1_500_000L, 8_880_000L, desc)

        val records = settings.continueWatching.first()
        val matched = VideoCopies.resumeOf(tbTwo.copy(versions = listOf(tbOne, tbTwo)), records)
        assertNotNull(matched)
        assertEquals(tbOne.progressKey, matched?.progressKey)

        val chosen = settings.copyToPlay(tbTwo.copy(versions = listOf(tbOne, tbTwo)))
        assertEquals(tbOne.progressKey, chosen.progressKey)
    }

    @Test
    fun `verified tmdb work key links releases across mismatched filenames for resume`() {
        val tgIdentity = MediaIdentity.Telegram(10L, 200L, fileId = 5)
        val tbIdentity = MediaIdentity.TorBox(TorBoxSource.Torrents, 300L, 6L)
        val tmdbWork = MetaRef.matchKey(MetaProvider.Tmdb, MetaKind.Film, "550")
        val workMap = mapOf(tgIdentity.key to tmdbWork, tbIdentity.key to tmdbWork)
        val previousLookup = VideoCopies.workKeyOf
        VideoCopies.workKeyOf = { key -> workMap[key] }

        try {
            val tgItem = MediaItem(
                chatId = 10L, messageId = 200L, fileId = 5,
                title = "Fight Club 1999 1080p", sizeBytes = 1_500L, durationSec = 8_000,
                mimeType = "video/x-matroska", thumbnailFileId = 0, miniThumbnail = null, date = 1,
                fileName = "Fight.Club.1999.1080p.mkv",
                identity = tgIdentity,
            )
            val tbRecord = ResumeRecord(
                chatId = 0L,
                messageId = 0L,
                fileId = 6,
                title = "Project Mayhem Release",
                chatTitle = "TorBox",
                sizeBytes = 3_500L,
                durationSec = 8_000,
                positionMs = 900_000L,
                durationMs = 8_000_000L,
                updatedAt = 5_000L,
                fileName = "Project.Mayhem.Release.mp4",
                identity = tbIdentity,
            )
            assertTrue(VideoCopies.sameVideo(tgItem, tbRecord))
        } finally {
            VideoCopies.workKeyOf = previousLookup
        }
        assertNull(VideoCopies.workKeyOf(tgIdentity.key))
    }
}
