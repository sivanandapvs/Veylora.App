package com.tmplayer.cast

import com.tmplayer.platform.Logger
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.net.BindException
import java.net.InetAddress
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A video served to a player on this device over HTTP (`127.0.0.1` loopback) with full 64-bit
 * `Range` seeking so files over 4 GB and streamed TDLib/ZIP/split sources seek cleanly in
 * external players (VLC, MX Player, mpv, Just Player) without sparse-hole black screens.
 */
class LoopbackStream private constructor(
    private val server: CastServer,
    private val arbiter: ReadArbiter?,
    private val config: Config,
    private val name: String,
) : Closeable {

    class Config(
        val port: Int = 0,
        val readerIdleMs: Long = ReadArbiter.IDLE_MS,
        val sessionIdleMs: Long = SESSION_IDLE_MS,
        val handoverMs: Long = ReadArbiter.HANDOVER_MS,
        val maxWaitMs: Long = ReadArbiter.MAX_WAIT_MS,
        val recovery: CastRecovery? = CastRecovery(),
        val sweepEveryMs: Long = SWEEP_MS,
        val clock: () -> Long = { System.nanoTime() / 1_000_000 },
        val onFailure: (IOException) -> Unit = {},
    )

    private val closed = AtomicBoolean(false)
    private var timer: ScheduledExecutorService? = null

    val url: String = server.urlFor(name)
    val token: String get() = server.token
    val port: Int get() = server.boundPort
    val running: Boolean get() = server.running && !closed.get()
    val holdsWindow: Boolean get() = arbiter?.holdsInner == true
    val windowOpens: Int get() = arbiter?.innerOpens?.get() ?: 0

    private fun startTimer() {
        if (config.sweepEveryMs <= 0) return
        timer = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "loopback-sweep").apply { isDaemon = true }
        }.also {
            it.scheduleWithFixedDelay({ runCatching { sweep() } }, config.sweepEveryMs, config.sweepEveryMs, TimeUnit.MILLISECONDS)
        }
    }

    fun sweep(): Boolean {
        if (closed.get()) return true
        arbiter?.sweep()
        if (server.idleMs() >= config.sessionIdleMs) {
            Logger.i(TAG, "Nothing asked for ${config.sessionIdleMs}ms; closing the session")
            close()
            return true
        }
        return false
    }

    internal fun takeDown() = server.unpublish(name)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        timer?.shutdownNow()
        timer = null
        server.stop()
        arbiter?.close()
    }

    companion object {
        private const val TAG = "LoopbackStream"
        private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9._-]")
        const val SESSION_IDLE_MS = 2L * 60 * 60 * 1000
        const val SWEEP_MS = 5_000L

        /** File size threshold past which FileProvider streams via HTTP Range rather than direct fd. */
        const val LARGE_FILE_HANDOFF_BYTES = 4L * 1024 * 1024 * 1024

        val loopback: InetAddress = InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))

        fun isLoopbackClient(address: InetAddress): Boolean = address.isLoopbackAddress

        fun start(
            streaming: CastSource?,
            downloaded: File?,
            mime: String,
            name: String = "video",
            config: Config = Config(),
        ): LoopbackStream {
            val complete = downloaded?.takeIf { it.isFile && it.length() > 0 }
            if (streaming == null && complete == null) throw IOException("Nothing to serve")
            val arbiter = streaming?.let { source ->
                val riding = if (config.recovery == null || source is RecoveringCastSource) source
                else RecoveringCastSource(source, config.recovery)
                ReadArbiter(riding, config.handoverMs, config.maxWaitMs, config.readerIdleMs, clock = config.clock)
            }
            val server = bind(config)
            val holder = arrayOfNulls<LoopbackStream>(1)
            val source = LoopbackSource(
                file = complete,
                length = streaming?.length ?: complete?.length() ?: 0L,
                stream = arbiter,
                onGone = { e ->
                    Logger.w(TAG, "The video is gone: ${e.message}")
                    holder[0]?.takeDown()
                    config.onFailure(e)
                },
                onFailure = config.onFailure,
            )
            val clean = name.replace(UNSAFE_NAME_CHARS, "_").ifBlank { "video" }
            server.publish(clean, CastResource.Ranged(source, mime))
            val stream = LoopbackStream(server, arbiter, config, clean)
            holder[0] = stream
            stream.startTimer()
            Logger.i(TAG, "Serving ${if (complete != null) "a downloaded file" else "a stream"} on port ${stream.port}")
            return stream
        }

        private fun bind(config: Config): CastServer {
            if (config.port != 0) {
                val wanted = CastServer(loopback, config.port, ::isLoopbackClient, config.clock)
                try {
                    wanted.start()
                    return wanted
                } catch (e: BindException) {
                    Logger.i(TAG, "Port ${config.port} is taken (${e.message}); using another")
                } catch (e: IOException) {
                    Logger.i(TAG, "Port ${config.port} failed (${e.message}); using another")
                }
            }
            return CastServer(loopback, 0, ::isLoopbackClient, config.clock).apply { start() }
        }
    }
}

internal class LoopbackSource(
    private val file: File?,
    override val length: Long,
    private val stream: CastSource?,
    private val onGone: (IOException) -> Unit,
    private val onFailure: (IOException) -> Unit,
) : CastSource {

    @Volatile
    private var fileGone = file == null

    override fun askAgain(position: Long) {
        stream?.askAgain(position)
    }

    override fun open(position: Long): CastReader {
        if (!fileGone && file != null) {
            val direct = openFile(file, position)
            if (direct != null) return direct
            fileGone = true
            Logger.i(TAG, "The downloaded file is gone; ${if (stream != null) "streaming instead" else "nothing to fall back on"}")
        }
        val s = stream ?: FileNotFoundException("The video's file is gone").let { onGone(it); throw it }
        return guarded(s.open(position))
    }

    private fun openFile(file: File, position: Long): CastReader? {
        val raf = try {
            RandomAccessFile(file, "r")
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        try {
            if (raf.length() < length) {
                raf.close()
                return null
            }
            raf.seek(position)
        } catch (_: IOException) {
            runCatching { raf.close() }
            return null
        }
        return guarded(object : CastReader {
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = raf.read(buffer, offset, length)
            override fun close() = raf.close()
        })
    }

    private fun guarded(reader: CastReader): CastReader = object : CastReader {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = try {
            reader.read(buffer, offset, length)
        } catch (e: IOException) {
            if (e !is ReadArbiter.ReaderClosedException) runCatching { onFailure(e) }
            throw e
        }

        override fun close() = reader.close()
    }

    private companion object {
        const val TAG = "LoopbackStream"
    }
}
