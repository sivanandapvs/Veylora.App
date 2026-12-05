package com.tmplayer.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SplitZipTest {
    private fun file(chat: Long, id: Long, name: String) = ArchiveFile(chat, id, id.toInt(), name, 100, 0, ArchiveKind.Zip, true)

    @Test fun `parsing is ZIP specific and grouping stays within chat and exact base`() {
        assertNull(SplitZip.parse(file(1, 1, "Movie.mkv.001")))
        assertNull(SplitZip.parse(file(1, 1, "Movie.zip.01")))
        val first = SplitZip.parse(file(1, 1, " Movie.ZIP.001 "))!!
        assertEquals(1L to "movie.zip", first.key)
        val group = SplitZip.group(first, listOf(file(1, 10, "Movie.zip.010"), file(1, 2, "movie.zip.002"), file(2, 3, "movie.zip.003"), file(1, 4, "Movie 2.zip.003")))
        assertEquals(listOf(1, 2, 10), group.volumes.map { it.number })
        assertEquals((3..9).toList(), group.missing)
        assertFalse(group.complete)
    }

    @Test fun `duplicate and absent first are reported`() {
        val second = SplitZip.parse(file(1, 2, "a.zip.002"))!!
        val group = SplitZip.group(second, listOf(file(1, 3, "a.zip.002")))
        assertEquals(listOf(1), group.missing)
        assertEquals(listOf(2), group.duplicates)
        assertTrue(SplitZip.group(SplitZip.parse(file(1, 1, "a.zip.001"))!!, listOf(file(1, 2, "a.zip.002"))).complete)
    }

    @Test fun `multi-disk z01 z02 zip volumes parse, pair in order, and compute disk starts`() {
        val z01 = ArchiveFile(1, 10, 10, "Film.z01", 1_000, 0, ArchiveKind.Zip, true)
        val z02 = ArchiveFile(1, 11, 11, "Film.z02", 800, 0, ArchiveKind.Zip, true)
        val tail = ArchiveFile(1, 12, 12, "Film.zip", 450, 0, ArchiveKind.Zip, true)

        val parsed = SplitZip.parse(z01)!!
        assertTrue(parsed.multiDisk)
        assertEquals(1, parsed.number)
        assertEquals(SplitZip.groupKey(z01), SplitZip.groupKey(tail))

        val archive = SplitZip.resolve(tail, listOf(z02, z01))!!
        assertTrue(archive.multiDisk)
        assertTrue(archive.complete)
        assertEquals(listOf("Film.z01", "Film.z02", "Film.zip"), archive.volumes.map { it.file.fileName })
        assertEquals(listOf(0L, 1_000L, 1_800L), archive.diskStarts(archive.volumes.map { it.file.sizeBytes }))

        val missingPart = SplitZip.group(parsed, listOf(tail))
        assertTrue(missingPart.complete)
        val missingSecond = SplitZip.group(parsed, listOf(z02.copy(fileName = "Film.z03"), tail))
        assertEquals(listOf(2), missingSecond.missing)
        assertFalse(missingSecond.complete)

        val missingTail = SplitZip.group(parsed, listOf(z02))
        assertTrue(missingTail.missingTail)
        assertFalse(missingTail.complete)

        val standalone = SplitZip.resolve(tail, emptyList())!!
        assertFalse(standalone.multiDisk)
        assertTrue(standalone.complete)
        assertEquals(listOf("Film.zip"), standalone.volumes.map { it.file.fileName })
    }
}
