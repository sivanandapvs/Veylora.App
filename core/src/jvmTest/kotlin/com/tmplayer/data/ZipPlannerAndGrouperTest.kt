package com.tmplayer.data

import com.tmplayer.torbox.TorBoxSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ZipPlannerAndGrouperTest {

    @Test
    fun `classifies episode pack inside zip archive`() {
        val entries = listOf(
            ZipVideoEntry("Show.S01E02.1080p.mkv", method = 0, dataOffset = 2_000L, compressedSize = 500L, size = 500L),
            ZipVideoEntry("Show.S01E01.1080p.mkv", method = 0, dataOffset = 100L, compressedSize = 500L, size = 500L),
            ZipVideoEntry("Show.S01E03.1080p.mkv", method = 0, dataOffset = 4_000L, compressedSize = 500L, size = 500L),
        )
        val plan = ZipLibraryPlanner.classify(entries)
        assertTrue(plan is ZipLibraryPlan.EpisodePack)
        val pack = plan as ZipLibraryPlan.EpisodePack
        assertEquals(listOf("Show.S01E01.1080p.mkv", "Show.S01E02.1080p.mkv", "Show.S01E03.1080p.mkv"), pack.entries.map { it.name })
    }

    @Test
    fun `classifies multiple versions and multipart and selects preferred entry`() {
        val versions = listOf(
            ZipVideoEntry("Dune.2021.720p.mkv", method = 0, dataOffset = 100L, compressedSize = 400L, size = 400L),
            ZipVideoEntry("Dune.2021.2160p.HDR.mkv", method = 0, dataOffset = 600L, compressedSize = 900L, size = 900L),
        )
        val versionPlan = ZipLibraryPlanner.classify(versions)
        assertTrue(versionPlan is ZipLibraryPlan.MultipleVersions)
        assertEquals(
            "Dune.2021.2160p.HDR.mkv",
            ZipLibraryPlanner.selectEntry(versionPlan!!, preferredName = "Dune.2021.2160p.HDR.mkv").name,
        )

        val parts = listOf(
            ZipVideoEntry("Lagaan.2001.CD2.mp4", method = 0, dataOffset = 500L, compressedSize = 400L, size = 400L),
            ZipVideoEntry("Lagaan.2001.CD1.mp4", method = 0, dataOffset = 100L, compressedSize = 400L, size = 400L),
        )
        val multiPlan = ZipLibraryPlanner.classify(parts)
        assertTrue(multiPlan is ZipLibraryPlan.MultipartVideo)
        assertEquals(listOf("Lagaan.2001.CD1.mp4", "Lagaan.2001.CD2.mp4"), multiPlan!!.entries.map { it.name })
    }

    @Test
    fun `logical media grouper merges mkv zip and torbox under one playable title`() {
        val mkv = MediaItem(
            chatId = 1L, messageId = 10L, fileId = 10,
            title = "Interstellar", sizeBytes = 4_000_000_000L, durationSec = 10_000,
            mimeType = "video/x-matroska", thumbnailFileId = 0, miniThumbnail = null, date = 10,
            fileName = "Interstellar.2014.1080p.BluRay.x265.mkv",
            identity = MediaIdentity.Telegram(1L, 10L),
        )
        val zip = MediaItem(
            chatId = 1L, messageId = 11L, fileId = 11,
            title = "Interstellar", sizeBytes = 8_000_000_000L, durationSec = 10_000,
            mimeType = "application/zip", thumbnailFileId = 0, miniThumbnail = null, date = 11,
            fileName = "Interstellar.2014.2160p.zip",
            zipEntryName = "Interstellar.2014.2160p.HDR.mkv",
            identity = MediaIdentity.Telegram(1L, 11L),
        )
        val torbox = MediaItem(
            chatId = 0L, messageId = 0L, fileId = 12,
            title = "Interstellar", sizeBytes = 2_000_000_000L, durationSec = 10_000,
            mimeType = "video/mp4", thumbnailFileId = 0, miniThumbnail = null, date = 12,
            fileName = "Interstellar.2014.720p.WEB-DL.mp4",
            identity = MediaIdentity.TorBox(TorBoxSource.Torrents, 200L, 12L),
        )
        val grouped = LogicalMediaGrouper.unify(listOf(mkv, zip, torbox)) { "tmdb:movie:157336" }
        assertEquals(1, grouped.size)
        assertEquals(3, grouped.first().versions.size)
        val zipInfo = LogicalMediaGrouper.describeVersion(zip)
        assertEquals("ZIP", zipInfo.container)
        val torboxInfo = LogicalMediaGrouper.describeVersion(torbox)
        assertEquals("TorBox", torboxInfo.sourceLabel)
    }
}
