package com.tmplayer.player

import android.content.Intent
import android.net.Uri
import com.tmplayer.cast.CastReader
import com.tmplayer.cast.CastSource
import com.tmplayer.data.ZipVideoEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

@RunWith(RobolectricTestRunner::class)
class ExternalLoopbackAndZipHandoffTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `loopback server serves 64-bit byte ranges past 4 GB cleanly over HTTP`() {
        val fiveGiB = 5L * 1024L * 1024L * 1024L
        val source = object : CastSource {
            override val length: Long = fiveGiB
            override fun open(position: Long): CastReader = object : CastReader {
                private var at = position
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (at >= fiveGiB) return -1
                    val n = minOf(length.toLong(), fiveGiB - at).toInt()
                    for (i in 0 until n) buffer[offset + i] = ((at + i) and 0xFF).toByte()
                    at += n
                    return n
                }

                override fun close() = Unit
            }
        }
        val server = ExternalLoopbackServer()
        try {
            val url = server.publish("Feature.4K.mkv", "video/x-matroska", source)
            assertTrue(url.startsWith("http://127.0.0.1:"))

            val offsetPast4GiB = 4L * 1024L * 1024L * 1024L + 123_456L
            val end = offsetPast4GiB + 63L
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Range", "bytes=$offsetPast4GiB-$end")
            }
            assertEquals(206, conn.responseCode)
            assertEquals("64", conn.getHeaderField("Content-Length"))
            assertEquals("bytes $offsetPast4GiB-$end/$fiveGiB", conn.getHeaderField("Content-Range"))
            val body = conn.inputStream.readBytes()
            val expected = ByteArray(64) { ((offsetPast4GiB + it) and 0xFF).toByte() }
            assertArrayEquals(expected, body)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `ZipEntryReader spans split volume boundaries cleanly`() {
        val vol1 = File(folder.root, "part1.bin").apply { writeBytes(ByteArray(100) { it.toByte() }) }
        val vol2 = File(folder.root, "part2.bin").apply { writeBytes(ByteArray(120) { (100 + it).toByte() }) }
        val entry = ZipVideoEntry(name = "SplitMovie.mkv", method = 0, dataOffset = 80L, compressedSize = 60L, size = 60L)
        val reader = ZipEntryReader(entry, listOf(vol1.length(), vol2.length()))
        val out = ByteArray(60)
        val files = listOf(vol1.inputStream().channel, vol2.inputStream().channel)
        try {
            val read = reader.read(0L, 60, out) { index, pos, buf -> files[index].read(buf, pos) }
            assertEquals(60, read)
            assertArrayEquals(ByteArray(60) { (80 + it).toByte() }, out)
        } finally {
            files.forEach { it.close() }
        }
    }

    @Test
    fun `handOverZipStream starts chooser for loopback URL without local export fallback`() {
        val context = shadowOf(RuntimeEnvironment.getApplication())
        val app = RuntimeEnvironment.getApplication()
        val outcome = ExternalPlayer.handOverZipStream(
            context = app,
            streamUrl = "http://127.0.0.1:42424/token/Film.mkv",
            mimeType = "video/x-matroska",
            export = null,
            title = "Film",
        )
        assertTrue(outcome is ExternalPlayer.Handoff.Started)
        val launched = context.nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, launched.action)
        @Suppress("DEPRECATION")
        val target = launched.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals(Uri.parse("http://127.0.0.1:42424/token/Film.mkv"), target.data)
        assertEquals("video/x-matroska", target.type)
    }

    @Test
    fun `ZipHandoffProvider query exposes full 64-bit size for entries larger than 4 GB and hides inactive sessions`() {
        val app = RuntimeEnvironment.getApplication()
        val fiveGiB = 5_368_709_120L
        var active = true
        val export = ZipHandoffProvider.Export(
            entry = ZipVideoEntry("BigMovie.mkv", 0, 128L, fiveGiB, fiveGiB),
            volumes = listOf(Uri.fromFile(File(folder.root, "a.zip")) to (fiveGiB + 256L)),
            isActive = { active },
        )
        val uri = ZipHandoffProvider.register(app, export)
        val provider = ZipHandoffProvider().apply { attachInfo(app, null) }
        provider.query(uri, null, null, null, null)!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            val sizeIdx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
            assertEquals(fiveGiB, cursor.getLong(sizeIdx))
        }
        active = false
        assertNull(provider.query(uri, null, null, null, null))
    }
}
