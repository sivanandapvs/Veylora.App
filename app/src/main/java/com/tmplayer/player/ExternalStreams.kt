package com.tmplayer.player

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import com.tmplayer.R
import com.tmplayer.cast.CastSource
import com.tmplayer.cast.LoopbackStream
import com.tmplayer.data.Td
import com.tmplayer.data.notificationBuilder
import com.tmplayer.data.stopForegroundRemoving
import com.tmplayer.i18n.L
import java.io.File
import java.io.IOException

/**
 * Manages the active [LoopbackStream] serving a video (TDLib stream, >4 GB local file, or ZIP
 * entry) over `http://127.0.0.1` with 64-bit HTTP byte-range support to external players,
 * backed by [ExternalStreamService] while active.
 */
object ExternalStreams {

    private const val TAG = "ExternalStreams"

    @Volatile
    private var stream: LoopbackStream? = null

    @Volatile
    private var returnedAt = 0L

    @Volatile
    var title: String = ""
        private set

    fun current(): LoopbackStream? = stream?.takeIf { it.running }

    @androidx.annotation.OptIn(UnstableApi::class)
    suspend fun open(
        context: Context,
        fileId: Int,
        sizeBytes: Long,
        mime: String,
        name: String,
        title: String,
        downloaded: File?,
        customSource: CastSource? = null,
    ): String {
        close(context)
        val streaming = customSource ?: if (downloaded == null && fileId > 0 && sizeBytes > 0) {
            val client = Td.awaitAuthorizedSession().client
            DataSourceCastSource(TdDataSource.Factory(client), tdFileUri(fileId), sizeBytes)
        } else {
            null
        }
        val session = LoopbackStream.start(
            streaming = streaming,
            downloaded = downloaded,
            mime = mime.ifBlank { "video/*" },
            name = name.ifBlank { "video" },
            config = LoopbackStream.Config(onFailure = { Log.w(TAG, "A read failed: ${it.message}") }),
        )
        stream = session
        returnedAt = 0L
        this.title = title
        runCatching { ContextCompat.startForegroundService(context.applicationContext, ExternalStreamService.intent(context)) }
            .onFailure { Log.w(TAG, "No foreground service; stream lives while app stays open", it) }
        return session.url
    }

    fun markReturned(now: Long = SystemClock.elapsedRealtime()) {
        if (stream != null && returnedAt == 0L) returnedAt = now
    }

    val hasReturned: Boolean get() = returnedAt != 0L

    fun closeIfDone(context: Context): Boolean {
        val s = stream ?: return true
        if (!s.running) {
            close(context)
            return true
        }
        if (ExternalPlay.streamShouldClose(returned = hasReturned, running = true, holdsWindow = s.holdsWindow)) {
            close(context)
            return true
        }
        return false
    }

    fun close(context: Context) {
        val s = stream
        stream = null
        returnedAt = 0L
        if (s != null) runCatching { s.close() }
        runCatching { context.applicationContext.stopService(Intent(context.applicationContext, ExternalStreamService::class.java)) }
    }
}

class ExternalStreamService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private val check = object : Runnable {
        override fun run() {
            if (ExternalStreams.closeIfDone(this@ExternalStreamService) || ExternalStreams.current() == null) {
                stopSelf()
            } else {
                handler.postDelayed(this, CHECK_MS)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            ExternalStreams.close(this)
            stopSelf()
            return START_NOT_STICKY
        }
        PlaybackService.ensureChannel(this)
        val foreground = runCatching {
            val note = notification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, note)
            }
        }.onFailure { Log.w(TAG, "Not allowed into the foreground", it) }.isSuccess
        if (!foreground) {
            stopSelf()
            return START_NOT_STICKY
        }
        handler.removeCallbacks(check)
        handler.postDelayed(check, CHECK_MS)
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val stop = PendingIntent.getService(
            this,
            ACTION_STOP.hashCode(),
            Intent(this, ExternalStreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val tap = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return notificationBuilder(this, PlaybackService.CHANNEL_ID, NotificationManager.IMPORTANCE_LOW)
            .setSmallIcon(R.drawable.ic_notify_resume)
            .setContentTitle(ExternalStreams.title.ifBlank { L.externalStreamingTitle })
            .setContentText(L.externalStreaming)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(tap)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notify_cancel), L.externalStop, stop).build())
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacks(check)
        stopForegroundRemoving()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ExternalStreamService"
        private const val NOTIFICATION_ID = 0x7A4
        private const val CHECK_MS = 15_000L
        private const val ACTION_STOP = "com.tmplayer.player.EXTERNAL_STOP"

        fun intent(context: Context): Intent = Intent(context, ExternalStreamService::class.java)
    }
}
