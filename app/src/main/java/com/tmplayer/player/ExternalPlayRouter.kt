package com.tmplayer.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.tmplayer.cast.Cast
import com.tmplayer.cast.CastSessionState
import com.tmplayer.cast.CastSource
import com.tmplayer.cast.LoopbackStream
import com.tmplayer.data.ChatGate
import com.tmplayer.data.DiskSpace
import com.tmplayer.data.LocalDownloads
import com.tmplayer.data.LocalFileAvailability
import com.tmplayer.data.LocalVideo
import com.tmplayer.data.MediaIdentity
import com.tmplayer.data.MediaItem
import com.tmplayer.data.ResumeRecord
import com.tmplayer.data.SettingsStore
import com.tmplayer.data.Td
import com.tmplayer.data.valueOrNull
import com.tmplayer.i18n.L
import com.tmplayer.i18n.Translator
import com.tmplayer.platform.JobFailures
import com.tmplayer.ui.components.showMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Routes video handoffs to external players (via default choice or explicit "Open in another app"),
 * serving partial TDLib streams, >4 GB files, and ZIP archives over 64-bit `LoopbackStream`
 * (`http://127.0.0.1`) and complete <= 4 GB local files via `FileProvider`.
 */
object ExternalPlayRouter {

    private const val TAG = "ExternalPlayRouter"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + JobFailures.handler(TAG))

    data class Chooser(
        val item: MediaItem,
        val chatTitle: String,
        val apps: List<InstalledPlayers.Found>,
        val gone: PlayerChoice.App?,
        val forced: Boolean,
        val streamSource: CastSource? = null,
        val directUrl: String? = null,
    )

    data class Closed(val item: MediaItem, val chatTitle: String, val appLabel: String)

    private class Sent(
        val item: MediaItem,
        val chatTitle: String,
        val app: ExternalApp,
        val at: Long,
        val durationMs: Long,
        var stopped: Boolean = false,
        var reportedMs: Long? = null,
    )

    private val _chooser = MutableStateFlow<Chooser?>(null)
    val chooser: StateFlow<Chooser?> = _chooser

    private val _closed = MutableStateFlow<Closed?>(null)
    val closed: StateFlow<Closed?> = _closed

    @Volatile
    var launcher: ((Intent) -> Unit)? = null

    @Volatile
    var playBuiltIn: ((MediaItem, String) -> Unit)? = null

    private val bypass = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var sent: Sent? = null

    private fun key(item: MediaItem) = item.progressKey

    fun bypassNext(item: MediaItem) {
        bypass.add(key(item))
    }

    fun playHere(item: MediaItem, chatTitle: String) {
        bypassNext(item)
        playBuiltIn?.invoke(item, chatTitle)
    }

    suspend fun take(
        context: Context,
        settings: SettingsStore,
        item: MediaItem,
        chatTitle: String,
        forceAsk: Boolean = false,
        streamSource: CastSource? = null,
        directUrl: String? = null,
    ): Boolean {
        if (!forceAsk && bypass.remove(key(item))) return false
        return try {
            takeNow(context, settings, item, chatTitle, forceAsk, streamSource, directUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not route press to external player", e)
            false
        }
    }

    private suspend fun takeNow(
        context: Context,
        settings: SettingsStore,
        item: MediaItem,
        chatTitle: String,
        forceAsk: Boolean,
        streamSource: CastSource?,
        directUrl: String?,
    ): Boolean {
        val choice = settings.defaultPlayerNow()
        if (choice == PlayerChoice.TmPlayer && !forceAsk) return false

        val readiness = if (streamSource == null && directUrl == null) readiness(settings, item) else Readiness(false, null, null)
        val over4Gb = item.sizeBytes >= LoopbackStream.LARGE_FILE_HANDOFF_BYTES ||
            (readiness.file?.length() ?: 0L) >= LoopbackStream.LARGE_FILE_HANDOFF_BYTES
        val needsStream = streamSource != null || directUrl != null || !readiness.complete || over4Gb
        val installed = InstalledPlayers.find(context)
        val plan = ExternalPlay.plan(
            choice = choice,
            installed = installed.map { it.app },
            kidsLocked = ChatGate.allowed.value != null,
            casting = Cast.existing()?.session?.value.let { it != null && it !is CastSessionState.Idle },
            forceAsk = forceAsk,
            needsStream = needsStream,
            cannotHand = item.isJoined && streamSource == null && !readiness.complete,
        )
        return when (plan) {
            is ExternalPlay.Plan.BuiltIn -> {
                if (forceAsk) tell(context, plan.why)
                forceAsk
            }
            is ExternalPlay.Plan.Launch -> {
                val found = installed.first { it.app.packageName == plan.app.packageName }
                launch(context, settings, item, chatTitle, found.app, viaDefault = true, fallback = true, streamSource = streamSource, directUrl = directUrl)
                true
            }
            is ExternalPlay.Plan.Ask -> {
                val apps = plan.apps.mapNotNull { app -> installed.firstOrNull { it.app.packageName == app.packageName } }
                _chooser.value = Chooser(item, chatTitle, apps, plan.gone, forced = forceAsk, streamSource = streamSource, directUrl = directUrl)
                true
            }
        }
    }

    private fun tell(context: Context, why: ExternalPlay.BuiltInWhy) {
        val text = when (why) {
            ExternalPlay.BuiltInWhy.KidsLock -> L.externalKidsLock
            ExternalPlay.BuiltInWhy.Casting -> L.externalCasting
            ExternalPlay.BuiltInWhy.NoApps -> L.externalNoApps
            ExternalPlay.BuiltInWhy.CannotHand -> L.externalCannotHand
            ExternalPlay.BuiltInWhy.Chosen -> return
        }
        showMessage(context, text)
    }

    fun chosen(context: Context, settings: SettingsStore, request: Chooser, choice: PlayerChoice, always: Boolean) {
        _chooser.value = null
        scope.launch {
            if (always) runCatching { settings.setDefaultPlayer(choice) }
            when (choice) {
                is PlayerChoice.App -> {
                    val app = request.apps.firstOrNull { it.app.packageName == choice.packageName }?.app
                    if (app == null) playHere(request.item, request.chatTitle)
                    else launch(
                        context, settings, request.item, request.chatTitle, app,
                        viaDefault = always, fallback = !request.forced,
                        streamSource = request.streamSource, directUrl = request.directUrl,
                    )
                }
                else -> playHere(request.item, request.chatTitle)
            }
        }
    }

    fun dismissChooser() {
        _chooser.value = null
    }

    fun dismissClosed() {
        _closed.value = null
    }

    fun playHereFromClosed() {
        val c = _closed.value ?: return
        _closed.value = null
        playHere(c.item, c.chatTitle)
    }

    private class Readiness(val complete: Boolean, val local: LocalVideo?, val file: File?)

    private suspend fun readiness(settings: SettingsStore, item: MediaItem): Readiness {
        if (item.identity is MediaIdentity.TorBox) return Readiness(false, null, null)
        LocalDownloads.videoFor(settings, item.chatId, item.messageId)?.let { return Readiness(true, it, it.file) }
        if (item.fileId <= 0) return Readiness(false, null, null)
        val availability = runCatching { Td.localFileAvailability(item.fileId) }.getOrDefault(LocalFileAvailability.Missing)
        if (availability != LocalFileAvailability.Complete) return Readiness(false, null, null)
        val path = runCatching {
            Td.awaitAuthorizedSession().client.getFile(item.fileId).valueOrNull?.local?.path
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return Readiness(false, null, null)
        return Readiness(true, LocalVideo.of(null, path), File(path))
    }

    private suspend fun launch(
        context: Context,
        settings: SettingsStore,
        item: MediaItem,
        chatTitle: String,
        app: ExternalApp,
        viaDefault: Boolean,
        fallback: Boolean,
        streamSource: CastSource? = null,
        directUrl: String? = null,
    ) {
        val prepared = runCatching { prepare(context, settings, item, app, streamSource, directUrl) }
            .onFailure { Log.w(TAG, "Could not prepare ${app.packageName}", it) }
            .getOrNull()
        val intent = prepared?.intent
        if (intent == null) {
            showMessage(context, prepared?.problem ?: L.externalNotHanded(app = app.label))
            if (fallback) playHere(item, chatTitle)
            return
        }
        val record = Sent(item, chatTitle, app, SystemClock.elapsedRealtime(), item.durationSec * 1000L)
        sent = record
        val started = runCatching {
            val start = launcher
            if (start != null) start(intent) else context.startActivity(intent)
        }
        if (started.isFailure) {
            Log.w(TAG, "${app.packageName} would not open", started.exceptionOrNull())
            sent = null
            ExternalStreams.close(context)
            showMessage(context, L.externalNotHanded(app = app.label))
            if (fallback) playHere(item, chatTitle)
            return
        }
        if (viaDefault && !runCatching { settings.externalHintSeenNow() }.getOrDefault(true)) {
            runCatching { settings.markExternalHintSeen() }
            showMessage(context, L.externalHint(app = app.label))
        }
    }

    private class Prepared(val intent: Intent?, val problem: String? = null)

    private suspend fun prepare(
        context: Context,
        settings: SettingsStore,
        item: MediaItem,
        app: ExternalApp,
        streamSource: CastSource?,
        directUrl: String?,
    ): Prepared {
        val positionMs = runCatching { settings.resumeStartFor(item) }.getOrDefault(0L)
        val readiness = if (streamSource == null && directUrl == null) readiness(settings, item) else Readiness(false, null, null)
        val name = item.fileName.ifBlank { item.title }
        val mime = item.mimeType.ifBlank { "video/*" }
        val over4Gb = item.sizeBytes >= LoopbackStream.LARGE_FILE_HANDOFF_BYTES ||
            (readiness.file?.length() ?: 0L) >= LoopbackStream.LARGE_FILE_HANDOFF_BYTES
        val uri: Uri
        var streamOpened = false
        if (!directUrl.isNullOrBlank()) {
            uri = Uri.parse(directUrl)
        } else if (streamSource == null && readiness.complete && readiness.local != null && app.acceptsFile && !over4Gb) {
            val path = readiness.file?.absolutePath ?: readiness.local.uri().toString()
            uri = LocalVideo.handoutUri(context, path) ?: return Prepared(null, L.playerHandoffRefused)
        } else {
            if (!app.acceptsStream) return Prepared(null, L.externalNotHanded(app = app.label))
            if (streamSource == null && !readiness.complete) {
                val remaining = (item.sizeBytes - runCatching { Td.localDownloadedBytes(item.fileId) }.getOrDefault(0L)).coerceAtLeast(0L)
                val free = DiskSpace.read(context).freeBytes
                if (!ExternalPlay.hasRoomToStream(remaining, free)) {
                    val formatter = Translator.messages.formatter
                    return Prepared(null, L.externalNoRoom(need = formatter.size(ExternalPlay.streamNeeds(remaining)), free = formatter.size(free.coerceAtLeast(0L))))
                }
                if (item.fileId <= 0 || item.sizeBytes <= 0) return Prepared(null, L.playerHandoffNothing)
            }
            val address = try {
                ExternalStreams.open(
                    context = context,
                    fileId = item.fileId,
                    sizeBytes = streamSource?.length ?: item.sizeBytes,
                    mime = mime,
                    name = name,
                    title = item.title,
                    downloaded = if (streamSource == null && readiness.complete) readiness.file else null,
                    customSource = streamSource,
                )
            } catch (e: IOException) {
                Log.w(TAG, "No loopback stream", e)
                return Prepared(null, L.externalNotHanded(app = app.label))
            }
            streamOpened = true
            uri = Uri.parse(address)
        }
        try {
            val language = runCatching { settings.trackPreferencesNow().subtitleKey }.getOrNull()
            val subtitle = runCatching {
                ExternalSubtitleFile.forVideo(context, item.progressKey, readiness.file, language)
            }.getOrNull()
            return Prepared(ExternalPlayer.viewIntent(context, app, uri, mime, item.title, positionMs, subtitle))
        } catch (e: Throwable) {
            if (streamOpened) runCatching { ExternalStreams.close(context) }
            throw e
        }
    }

    fun onStopped() {
        sent?.stopped = true
    }

    fun onResult(context: Context, settings: SettingsStore, data: Intent?) {
        val record = sent ?: return
        val extras = runCatching { data?.extras }.getOrNull()
        val vlc = runCatching { extras?.getLong("extra_position", -1L) }.getOrNull()
        val mx = runCatching { extras?.getInt("position", -1)?.toLong() }.getOrNull()
        val position = ExternalPlay.positionFrom(listOf(vlc, mx), record.durationMs)
        record.reportedMs = position
        if (position != null) {
            scope.launch {
                runCatching {
                    val item = record.item
                    val description = ResumeRecord.encode(
                        fileId = item.fileId,
                        title = item.title,
                        chatTitle = record.chatTitle,
                        sizeBytes = item.sizeBytes,
                        durationSec = item.durationSec,
                        updatedAt = System.currentTimeMillis(),
                        fileName = item.fileName,
                        caption = item.caption,
                    )
                    if (item.identity != null) {
                        settings.saveResumePosition(
                            item.progressKey,
                            position,
                            record.durationMs,
                            description,
                        )
                    } else {
                        settings.saveResumePosition(item.chatId, item.messageId, position, record.durationMs, description)
                    }
                }
            }
        }
    }

    fun onResumed(context: Context) {
        val record = sent ?: return
        if (!record.stopped) return
        sent = null
        ExternalStreams.markReturned()
        val away = SystemClock.elapsedRealtime() - record.at
        if (ExternalPlay.closedTooFast(away, record.reportedMs)) {
            ExternalStreams.close(context)
            _closed.value = Closed(record.item, record.chatTitle, record.app.label)
        }
    }
}
