package com.tmplayer.player

import com.tmplayer.cast.CastResource
import com.tmplayer.cast.CastServer
import com.tmplayer.cast.CastSource
import java.net.InetAddress

/**
 * Loopback-only (`127.0.0.1`) HTTP `Range` server for handing off >4 GB ZIP entries, split ZIP
 * archives, and streamed split videos to external players (VLC, mpv, MX Player) that either fail
 * 64-bit `ProxyFileDescriptorCallback` seeks or require an HTTP seekable URL with `Content-Length`.
 */
internal class ExternalLoopbackServer {
    private var server: CastServer? = null

    @Synchronized
    fun publish(
        fileName: String,
        mimeType: String,
        source: CastSource,
    ): String {
        val active = server?.takeIf { it.running } ?: CastServer(
            bind = InetAddress.getLoopbackAddress(),
            allowed = { it.isLoopbackAddress },
        ).also {
            it.start()
            server = it
        }
        return active.publish(
            name = fileName.ifBlank { "video.mkv" },
            resource = CastResource.Ranged(source = source, mime = mimeType.ifBlank { "video/*" }),
        )
    }

    @Synchronized
    fun stop() {
        server?.stop()
        server = null
    }
}
