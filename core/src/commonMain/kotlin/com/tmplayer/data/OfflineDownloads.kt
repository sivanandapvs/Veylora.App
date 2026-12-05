package com.tmplayer.data

import com.tmplayer.i18n.L
import com.tmplayer.platform.Logger
import com.tmplayer.player.StreamStats
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val DATABASE_OF_STORE = "__store_database__"

object OfflineDownloads {

    init {
        Accounts.onSwitch { dropRows() }
    }

    @Volatile var rowsOwner: AccountStamp? = null
        private set

    @Volatile var rowsGeneration: Long = 0L
        private set

    private val _databaseChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val databaseChanges: SharedFlow<Unit> = _databaseChanges

    internal fun resetForTest() = dropRows()

    private var restoredFor: Pair<AccountStamp, Long>? = null
    internal var afterStoredRead: (suspend () -> Unit)? = null
    internal var afterMerge: (suspend () -> Unit)? = null

    internal fun dropRowsQuietly() = dropRows()

    private fun dropRows() {
        synchronized(this) {
            _active.value = emptyMap()
            rowsOwner = null
            rowsGeneration++
            restoredFor = null
        }
    }

    fun newDatabase() {
        dropRows()
        _databaseChanges.tryEmit(Unit)
    }

    class Rows(val generation: Long) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key : kotlin.coroutines.CoroutineContext.Key<Rows>
    }

    fun <T> ifRows(generation: Long?, update: () -> T): T? = synchronized(this) {
        if (generation != null && generation != rowsGeneration) null else update()
    }

    data class PersistSnapshot(val owner: AccountStamp?, val requests: List<DownloadRequest>, val generation: Long)

    fun forgetQueuedIn(fileId: Int, rows: Long) {
        ifRows(rows) { forget(fileId) }
    }

    fun persistSnapshot(): PersistSnapshot = synchronized(this) { PersistSnapshot(rowsOwner, ordered.map { it.request }, rowsGeneration) }

    private val persistLock = Mutex()

    suspend fun persistQueue(
        settings: SettingsStore,
        database: String? = DATABASE_OF_STORE,
        onlyFor: Pair<AccountStamp, Long>? = null,
        afterSnapshot: suspend () -> Unit = {},
    ) {
        persistLock.withLock {
            val (owner, queued, generation) = persistSnapshot()
            afterSnapshot()
            if (owner == null) return@withLock
            if (onlyFor != null && (owner != onlyFor.first || generation != onlyFor.second)) return@withLock
            try {
                settings.saveDownloadQueue(queued, owner = owner, database = database, rowsGeneration = generation)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Logger.w(TAG, "could not write the download queue", failed)
            }
        }
    }

    enum class Stage {
        Queued,
        Running,
        Paused,
        Offline,
        NoWifi,
        Yielding,
        Failed,
        Moving,
    }

    data class Progress(
        val request: DownloadRequest,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val stage: Stage,
        val failure: String? = null,
        val bytesPerSecond: Long = 0,
        val sampledAtMs: Long = 0,
        val order: Long = 0,
        val movedBytes: Long = 0,
        val heldByPlayer: Boolean = false,
    ) {
        val fileId: Int get() = request.fileId
        val title: String get() = request.title

        val fraction: Float?
            get() = if (totalBytes > 0) (downloadedBytes.toFloat() / totalBytes).coerceIn(0f, 1f) else null

        val moveFraction: Float?
            get() = if (stage == Stage.Moving && totalBytes > 0) {
                (movedBytes.toFloat() / totalBytes).coerceIn(0f, 1f)
            } else {
                null
            }

        val remainingSeconds: Long?
            get() {
                if (totalBytes <= 0) return null
                return StreamStats.secondsForBytes(totalBytes - downloadedBytes, bytesPerSecond)
            }

        val busy: Boolean
            get() = stage == Stage.Running || stage == Stage.Queued ||
                stage == Stage.Offline || stage == Stage.NoWifi || stage == Stage.Yielding ||
                stage == Stage.Moving
    }

    private val _active = MutableStateFlow<Map<Int, Progress>>(emptyMap())
    val active: StateFlow<Map<Int, Progress>> = _active.asStateFlow()

    fun runningCount(rows: Map<Int, Progress>): Int = rows.values.count { it.stage == Stage.Running }

    val ordered: List<Progress> get() = _active.value.values.sortedBy { it.order }

    fun isDownloading(fileId: Int): Boolean = _active.value.containsKey(fileId)

    fun start(runner: DownloadRunner, item: MediaItem, chatTitle: String) {
        if (!item.canBeSaved) {
            Logger.i(TAG, "Not downloading ${item.title}: its chat does not allow saving")
            return
        }
        if (item.isJoined) {
            item.pieces.filter { !isDownloading(it.fileId) }.forEach { piece ->
                start(runner, DownloadRequest.from(piece.copy(canBeSaved = item.canBeSaved), chatTitle))
            }
            return
        }
        start(runner, DownloadRequest.from(item, chatTitle))
    }

    fun start(runner: DownloadRunner, request: DownloadRequest) {
        runCatching {
            runner.download(request)
        }.onFailure {
            Logger.w(TAG, "Could not start the download service", it)
            refused(request, runner.refusal)
        }
    }

    private fun refused(request: DownloadRequest, refusal: String) {
        val existing = _active.value[request.fileId]
        val row = existing ?: Progress(
            request = request,
            downloadedBytes = 0,
            totalBytes = request.sizeBytes,
            stage = Stage.Failed,
            order = nextOrder(),
        )
        note(row.copy(stage = Stage.Failed, failure = refusal, bytesPerSecond = 0))
    }

    fun nextOrder(): Long = (_active.value.values.maxOfOrNull { it.order } ?: -1L) + 1L

    fun cancel(runner: DownloadRunner, fileId: Int) = send(runner, Action.Cancel, fileId)
    fun pause(runner: DownloadRunner, fileId: Int) = send(runner, Action.Pause, fileId)

    fun resume(runner: DownloadRunner, fileId: Int) {
        val request = _active.value[fileId]?.request ?: return
        start(runner, request)
    }

    fun pauseAll(runner: DownloadRunner) = send(runner, Action.Pause, EVERYTHING)

    fun resumeAll(runner: DownloadRunner) {
        val held = _active.value.values.filter { !it.busy }.sortedBy { it.order }
        if (held.isEmpty()) return
        held.forEach { start(runner, it.request) }
    }

    private enum class Action { Cancel, Pause }

    private fun send(runner: DownloadRunner, action: Action, fileId: Int) {
        runCatching {
            when (action) {
                Action.Cancel -> runner.cancel(fileId)
                Action.Pause -> runner.pause(fileId)
            }
        }.onFailure {
            Logger.w(TAG, "Could not reach the download service for $action", it)
            val touched =
                if (fileId == EVERYTHING) _active.value.keys.toList() else listOf(fileId)
            when (action) {
                Action.Cancel -> touched.forEach(::forget)
                Action.Pause -> touched.forEach { stage(it, Stage.Paused) }
            }
        }
    }

    suspend fun restore(settings: SettingsStore, database: String? = DATABASE_OF_STORE, beforeMarkers: Boolean? = null) {
        val owner = Accounts.stamp
        val generation = rowsGeneration
        if (synchronized(this) { restoredFor == owner to generation }) return
        val marker = if (database == DATABASE_OF_STORE) Td.databaseMarkerFor(owner.folder) else database
        if (marker == null) return
        val stored = runCatching { settings.downloadQueueNow() }.getOrDefault(emptyList())
        val storedFor = runCatching { settings.downloadQueueDatabaseNow() }.getOrNull()
        val old = beforeMarkers ?: (database == DATABASE_OF_STORE && Td.databaseFromBeforeMarkers(owner.folder, marker))
        val usable = if (stored.isEmpty() || DatabaseMarker.matches(storedFor, marker, old)) stored else emptyList()
        val live = _active.value
        var order = -usable.size.toLong()
        val restored = usable.filter { it.fileId !in live }.mapNotNull { request ->
            val availability = runCatching { Td.localFileAvailability(request.fileId) }
                .getOrDefault(LocalFileAvailability.Missing)
            val record = runCatching { settings.downloadRecord(request.chatId, request.messageId) }.getOrNull()
            if (record?.localPath != null) return@mapNotNull null
            if (availability == LocalFileAvailability.Complete && record != null) return@mapNotNull null
            val done = runCatching { Td.localDownloadedBytes(request.fileId) }.getOrDefault(0L)
            request.fileId to Progress(
                request = request,
                downloadedBytes = done,
                totalBytes = request.sizeBytes,
                stage = Stage.Paused,
                order = order++,
            )
        }.toMap()
        afterStoredRead?.invoke()
        val merged = synchronized(this) {
            if (Accounts.stamp != owner || rowsGeneration != generation) return@synchronized false
            if (restoredFor == owner to generation) return@synchronized false
            _active.value = restored + _active.value
            rowsOwner = owner
            restoredFor = owner to generation
            true
        }
        if (!merged) return
        afterMerge?.invoke()
        persistQueue(settings, database = marker, onlyFor = owner to generation)
    }

    fun note(progress: Progress) {
        synchronized(this) {
            _active.update { it + (progress.fileId to progress) }
        }
    }

    fun stage(fileId: Int, stage: Stage, failure: String? = null) {
        _active.update { map ->
            val previous = map[fileId] ?: return@update map
            map + (
                fileId to previous.copy(
                    stage = stage,
                    failure = failure,
                    bytesPerSecond = if (stage == Stage.Running) previous.bytesPerSecond else 0,
                    sampledAtMs = if (stage == Stage.Running) previous.sampledAtMs else 0,
                    heldByPlayer = stage == Stage.Moving && previous.heldByPlayer,
                )
                )
        }
    }

    fun sample(fileId: Int, downloadedBytes: Long, nowMs: Long = System.currentTimeMillis()) {
        _active.update { map ->
            val previous = map[fileId] ?: return@update map
            if (previous.stage != Stage.Running) return@update map
            val elapsedMs = nowMs - previous.sampledAtMs
            val ready = previous.sampledAtMs > 0 && elapsedMs >= MIN_SAMPLE_MS
            val rate = when {
                !ready -> previous.bytesPerSecond.toDouble()
                else -> {
                    val instant = ((downloadedBytes - previous.downloadedBytes) * 1000.0 / elapsedMs)
                        .coerceAtLeast(0.0)
                    if (previous.bytesPerSecond <= 0L) {
                        instant
                    } else {
                        previous.bytesPerSecond * (1 - SMOOTHING) + instant * SMOOTHING
                    }
                }
            }
            map + (
                fileId to previous.copy(
                    downloadedBytes = downloadedBytes,
                    bytesPerSecond = rate.toLong().coerceAtLeast(0L),
                    sampledAtMs = if (ready || previous.sampledAtMs == 0L) nowMs else previous.sampledAtMs,
                )
                )
        }
    }

    fun moving(fileId: Int, movedBytes: Long = 0, heldByPlayer: Boolean = false) {
        _active.update { map ->
            val previous = map[fileId] ?: return@update map
            val total = previous.totalBytes.takeIf { it > 0 } ?: previous.downloadedBytes
            map + (
                fileId to previous.copy(
                    stage = Stage.Moving,
                    failure = null,
                    downloadedBytes = maxOf(previous.downloadedBytes, total),
                    movedBytes = movedBytes.coerceAtLeast(0),
                    heldByPlayer = heldByPlayer,
                    bytesPerSecond = 0,
                    sampledAtMs = 0,
                )
                )
        }
    }

    fun forget(fileId: Int) {
        _active.update { it - fileId }
    }

    const val EVERYTHING = 0
    private const val TAG = "OfflineDownloads"
    private const val MIN_SAMPLE_MS = 500L
    private const val SMOOTHING = 0.3
}

interface DownloadRunner {
    val refusal: String get() = REFUSED_ANYWHERE
    fun download(request: DownloadRequest)
    fun cancel(fileId: Int)
    fun pause(fileId: Int)

    companion object {
        val REFUSED_ANYWHERE: String get() = L.downloadsRefusedAnywhere
    }
}

fun isNoSpaceFailure(failure: String?): Boolean {
    if (failure.isNullOrBlank()) return false
    val mark = "\u0000"
    val stems = listOf(
        com.tmplayer.i18n.L.downloadsNoSpace(mark),
        com.tmplayer.i18n.L.downloadsNoSpaceFolder(mark),
        com.tmplayer.i18n.L.downloadsNotEnoughSpace(mark),
    ).map { it.substringBefore(mark) }.filter { it.isNotBlank() }
    return failure == com.tmplayer.i18n.L.errorsNoSpace || stems.any { failure.startsWith(it) }
}
