package com.tmplayer.player

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import com.tmplayer.data.TdSession
import com.tmplayer.data.ZipVideoEntry
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.UUID

/** Read-only, seekable handoff for a stored entry in a complete local ZIP. */
class ZipHandoffProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String? = find(uri)?.mimeType

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? {
        val export = find(uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map {
                when (it) {
                    OpenableColumns.DISPLAY_NAME -> export.name
                    OpenableColumns.SIZE -> export.entry.size
                    else -> null
                }
            })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val export = find(uri) ?: throw FileNotFoundException()
        if (mode != "r" || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) throw FileNotFoundException()
        return openProxy(requireNotNull(context), export)
    }

    /** Declares the exact 64-bit entry length so external players can seek past 4 GB cleanly. */
    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        val export = find(uri) ?: throw FileNotFoundException()
        if (mode != "r" || Build.VERSION.SDK_INT < Build.VERSION_CODES.O || export.entry.size <= 0L) {
            throw FileNotFoundException()
        }
        return AssetFileDescriptor(openFile(uri, mode), 0L, export.entry.size)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    internal data class Export(
        val entry: ZipVideoEntry,
        val volumes: List<Pair<Uri, Long>>,
        val session: TdSession? = null,
        val isActive: () -> Boolean = { session?.isCurrent() == true },
    ) {
        val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
        val mimeType = streamType("", name) ?: "video/*"
    }

    companion object {
        private val exports = LinkedHashMap<String, Export>()

        @Synchronized
        internal fun register(context: Context, export: Export): Uri {
            val key = UUID.randomUUID().toString()
            exports[key] = export
            if (exports.size > 32) exports.remove(exports.keys.first())
            return Uri.Builder().scheme("content").authority(context.packageName + ".zipvideo")
                .appendPath(key).appendPath(export.name).build()
        }

        @Synchronized
        private fun find(uri: Uri): Export? {
            val token = uri.pathSegments.firstOrNull() ?: return null
            return exports[token]?.takeIf { it.isActive() && uri.pathSegments.getOrNull(1) == it.name }
        }

        private val worker by lazy {
            Handler(HandlerThread("ZIP handoff").apply { start() }.looper)
        }

        @RequiresApi(Build.VERSION_CODES.O)
        private fun openProxy(context: Context, export: Export): ParcelFileDescriptor {
            val sources = ArrayList<FileChannel>()
            try {
                for ((uri, length) in export.volumes) {
                    val descriptor = when (uri.scheme) {
                        "file" -> ParcelFileDescriptor.open(File(requireNotNull(uri.path)), ParcelFileDescriptor.MODE_READ_ONLY)
                        "content" -> context.contentResolver.openFileDescriptor(uri, "r")
                        else -> null
                    } ?: throw IOException()
                    val channel = ParcelFileDescriptor.AutoCloseInputStream(descriptor).channel
                    sources += channel
                    if (channel.size() != length) throw IOException()
                }
                val reader = ZipEntryReader(export.entry, export.volumes.map { it.second })
                val callback = object : ProxyFileDescriptorCallback() {
                    override fun onGetSize(): Long = export.entry.size

                    override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
                        reader.read(offset, size, data) { index, position, buffer ->
                            sources[index].read(buffer, position)
                        }
                    } catch (_: IOException) {
                        throw ErrnoException("read", OsConstants.EIO)
                    }

                    override fun onRelease() = closeChannels(sources)
                }
                return context.getSystemService(StorageManager::class.java)
                    ?.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, worker)
                    ?: throw IOException()
            } catch (failure: Exception) {
                closeChannels(sources)
                throw FileNotFoundException("The ZIP volumes are no longer available").apply { initCause(failure) }
            }
        }

        private fun closeChannels(channels: List<FileChannel>) {
            channels.forEach { runCatching { it.close() } }
        }
    }
}

internal class ZipEntryReader(private val entry: ZipVideoEntry, sizes: List<Long>) {
    private val pieces = PieceMap(sizes)

    init {
        require(entry.method == 0 && entry.dataOffset >= 0 && entry.size > 0 &&
            entry.dataOffset <= pieces.total && entry.size <= pieces.total - entry.dataOffset)
    }

    fun read(
        offset: Long,
        size: Int,
        data: ByteArray,
        readPiece: (index: Int, position: Long, buffer: ByteBuffer) -> Int,
    ): Int {
        if (offset < 0 || size !in 0..data.size) throw IOException("Invalid read")
        var left = minOf(size.toLong(), (entry.size - offset).coerceAtLeast(0L)).toInt()
        var written = 0
        while (left > 0) {
            val position = entry.dataOffset + offset + written
            val spot = pieces.locate(position) ?: throw IOException("Missing volume")
            val count = minOf(left.toLong(), pieces.sizes[spot.index] - spot.offset).toInt()
            val copied = readPiece(spot.index, spot.offset, ByteBuffer.wrap(data, written, count))
            if (copied !in 1..count) throw IOException("Truncated volume")
            left -= copied
            written += copied
        }
        return written
    }
}
