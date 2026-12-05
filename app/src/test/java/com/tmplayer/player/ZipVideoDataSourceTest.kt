package com.tmplayer.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.tmplayer.data.ZipVideoEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ZipVideoDataSourceTest {
    private val archive = byteArrayOf(9, 9, 1, 2, 3, 4, 5, 8, 8)

    @Test fun externalEntryReadsAcrossAVolumeSeamAboveFourGiB() {
        val seam = (1L shl 32) + 1_000
        val reader = ZipEntryReader(ZipVideoEntry("film.mp4", 0, 10, seam, seam), listOf(seam, 10))
        val out = ByteArray(6)
        val reads = mutableListOf<Pair<Int, Long>>()
        val read = reader.read(seam - 12, out.size, out) { index, position, target ->
            reads += index to position
            val count = target.remaining()
            repeat(count) { target.put((index + 1).toByte()) }
            count
        }
        assertEquals(6, read)
        assertEquals(listOf(0 to seam - 2, 1 to 0L), reads)
        assertArrayEquals(byteArrayOf(1, 1, 2, 2, 2, 2), out)
        assertEquals(0, reader.read(seam, out.size, out) { _, _, _ -> error("Read past entry") })
    }

    @Test fun seekBeyondFourGiBKeepsTheFullOffset() {
        val dataOffset = (1L shl 32) + 17
        val seek = (1L shl 32) + 23
        val size = seek + 1
        val source = ZipVideoDataSource(DataSource.Factory {
            object : DataSource by ByteArrayDataSource(byteArrayOf(42)) {
                override fun open(dataSpec: DataSpec): Long {
                    assertEquals(dataOffset + seek, dataSpec.position)
                    assertEquals(1L, dataSpec.length)
                    return 1L
                }
            }
        })
        val uri = zipVideoUri(Uri.parse("memory://archive"), ZipVideoEntry("film.mkv", 0, dataOffset, size, size))
        assertEquals(1L, source.open(DataSpec.Builder().setUri(uri).setPosition(seek).build()))
        source.close()
        val invalid = zipVideoUri(Uri.parse("memory://archive"), ZipVideoEntry("film.mkv", 0, Long.MAX_VALUE, 2, 2))
        assertThrows(IOException::class.java) { source.open(DataSpec(invalid)) }
    }

    @Test fun `entry ranges stop at video end and seek across seam`() {
        // The piece factory uses the joined URI's requested part in the real implementation.
        val direct = ZipVideoDataSource(DataSource.Factory { ByteArrayDataSource(archive) })
        val flat = zipVideoUri(Uri.parse("memory://archive"), ZipVideoEntry("film.mkv", 0, 2, 5, 5))
        assertEquals(5L, direct.open(DataSpec(flat)))
        val bytes = ByteArray(20)
        assertEquals(5, direct.read(bytes, 0, bytes.size))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), bytes.copyOf(5))
        assertEquals(C.RESULT_END_OF_INPUT, direct.read(bytes, 0, bytes.size))
        direct.close()
        assertEquals(2L, direct.open(DataSpec.Builder().setUri(flat).setPosition(2).setLength(2).build()))
        assertEquals(2, direct.read(bytes, 0, bytes.size))
        assertArrayEquals(byteArrayOf(3, 4), bytes.copyOf(2))
        direct.close()
    }

    @Test fun `video bytes cross two ZIP volumes without exposing their padding`() {
        val first = Uri.parse("tdfile://1")
        val second = Uri.parse("tdfile://2")
        val joined = joinedUri(listOf(first to 4L, second to 5L))
        val pieceFactory = DataSource.Factory {
            object : DataSource {
                private var inner: ByteArrayDataSource? = null
                override fun open(dataSpec: DataSpec): Long {
                    val bytes = if (dataSpec.uri == first) archive.copyOfRange(0, 4) else archive.copyOfRange(4, 9)
                    return ByteArrayDataSource(bytes).also { inner = it }.open(dataSpec)
                }
                override fun read(buffer: ByteArray, offset: Int, length: Int) = inner!!.read(buffer, offset, length)
                override fun getUri(): Uri? = inner?.uri
                override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
                override fun addTransferListener(listener: TransferListener) = Unit
                override fun close() { inner?.close(); inner = null }
            }
        }
        val factory = JoinedDataSource.Factory(DataSource.Factory { ByteArrayDataSource(byteArrayOf(0)) }, pieceFactory)
        val source = ZipVideoDataSource(factory)
        val uri = zipVideoUri(joined, ZipVideoEntry("film.mkv", 0, 2, 5, 5))
        assertEquals(5L, source.open(DataSpec(uri)))
        val bytes = ByteArray(10)
        assertEquals(2, source.read(bytes, 0, 2))
        assertEquals(3, source.read(bytes, 2, 8))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), bytes.copyOf(5))
        assertEquals(0, source.read(bytes, 0, 0))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(bytes, 0, bytes.size))
        source.close()
    }

    @Test fun `failed archive open closes its source`() {
        var closed = false
        val source = ZipVideoDataSource(DataSource.Factory {
            object : DataSource {
                override fun open(dataSpec: DataSpec): Long = throw IOException("broken volume")
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int = -1
                override fun getUri(): Uri? = null
                override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
                override fun addTransferListener(listener: TransferListener) = Unit
                override fun close() { closed = true }
            }
        })
        val uri = zipVideoUri(Uri.parse("memory://archive"), ZipVideoEntry("film.mkv", 0, 0, 5, 5))
        assertThrows(IOException::class.java) { source.open(DataSpec(uri)) }
        assertEquals(true, closed)
    }

    @Test fun `seek to entry end returns empty range without opening archive`() {
        val source = ZipVideoDataSource(DataSource.Factory { throw AssertionError("Unexpected archive open") })
        val uri = zipVideoUri(Uri.parse("memory://archive"), ZipVideoEntry("film.mkv", 0, 2, 5, 5))
        assertEquals(0L, source.open(DataSpec.Builder().setUri(uri).setPosition(5).build()))
        assertEquals(uri, source.uri)
        assertEquals(0, source.read(ByteArray(1), 0, 0))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))
        source.close()
        assertEquals(null, source.uri)
    }
}
