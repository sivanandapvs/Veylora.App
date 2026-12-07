package com.tmplayer.data

import com.tmplayer.i18n.L
import com.tmplayer.platform.Background
import com.tmplayer.platform.Logger
import com.tmplayer.torbox.TorBoxConnection
import dev.g000sha256.tdl.TdlClient
import dev.g000sha256.tdl.TdlResult
import dev.g000sha256.tdl.dto.FormattedText
import dev.g000sha256.tdl.dto.InputDocument
import dev.g000sha256.tdl.dto.InputFileLocal
import dev.g000sha256.tdl.dto.InputMessageDocument
import dev.g000sha256.tdl.dto.InputMessageText
import dev.g000sha256.tdl.dto.LinkPreviewOptions
import dev.g000sha256.tdl.dto.Message
import dev.g000sha256.tdl.dto.MessageDocument
import dev.g000sha256.tdl.dto.MessageSendOptions
import dev.g000sha256.tdl.dto.MessageText
import dev.g000sha256.tdl.dto.SearchMessagesFilterDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

object ResumeSync {

    private val lock = Mutex()
    private val lastAutoAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun lastAutoAtNow(): Long = lastAutoAt[Accounts.stamp.folder.orEmpty()] ?: 0L
    @Volatile private var lastPullAt = 0L
    @Volatile private var lastSendAt = 0L
    @Volatile private var lastSendChat = 0L

    private val healTried: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    @Volatile private var watchedStore: WatchedStore? = null
    @Volatile private var bookmarkStore: BookmarkStore? = null
    @Volatile private var connectivity: Connectivity? = null
    @Volatile private var television = false
    @Volatile private var appVersion = ""

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    fun install(
        watched: WatchedStore,
        connectivity: Connectivity?,
        television: Boolean,
        appVersion: String,
        bookmarks: BookmarkStore? = null,
        lowEnd: Boolean = false,
    ) {
        watchedStore = watched
        bookmarkStore = bookmarks
        this.lowEnd = lowEnd
        this.connectivity = connectivity
        this.television = television
        this.appVersion = appVersion
    }

    sealed interface Outcome {
        data object Off : Outcome
        data object NoConnection : Outcome
        data object WaitingForUnmetered : Outcome
        data object WaitingForFile : Outcome
        data object OtherAccount : Outcome
        data class TooNew(val version: Int) : Outcome
        data object Unreadable : Outcome
        data class Done(val received: Int, val wrote: Boolean, val dropped: Int) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    fun syncSoon(settings: SettingsStore, afterMs: Long = START_DELAY_MS) =
        scheduler(settings).ask(if (afterMs <= 0) SyncScheduler.Why.TurnedOn else SyncScheduler.Why.Start)

    fun pushSoon(settings: SettingsStore) = scheduler(settings).ask(SyncScheduler.Why.Settled)

    fun leavingPlayer(settings: SettingsStore) = scheduler(settings).ask(SyncScheduler.Why.LeftPlayer)

    fun setForeground(visible: Boolean) {
        foreground = visible
        if (visible) scheduler?.foregrounded()
    }

    @Volatile var connectWaitMs: Long = 30_000L

    @Volatile private var scheduler: SyncScheduler? = null
    @Volatile private var foreground = true
    @Volatile private var lowEnd = false

    private fun scheduler(settings: SettingsStore): SyncScheduler = scheduler ?: synchronized(this) {
        scheduler ?: SyncScheduler(
            scope = Background.scope,
            clock = System::currentTimeMillis,
            foreground = { foreground },
            lowEnd = lowEnd,
            lastRunAt = { lastAutoAtNow() },
            stopped = { stoppedByFailures(settings) },
            job = { why ->
                val owner = Accounts.stamp
                withContext(AccountOwner(owner)) {
                    val ran = sync(settings, manual = why == SyncScheduler.Why.Manual) != Outcome.Off
                    if (ran) {
                        val now = System.currentTimeMillis()
                        lastAutoAt[owner.folder.orEmpty()] = now
                        runCatching { settings.setResumeSyncWroteAt(now) }
                    }
                    ran
                }
            },
        ).also {
            scheduler = it
            fun load() {
                val owner = Accounts.stamp
                Background.scope.launch(AccountOwner(owner)) {
                    val stored = runCatching { settings.resumeSyncWroteAtNow() }.getOrDefault(0L)
                    val key = owner.folder.orEmpty()
                    lastAutoAt[key] = maxOf(lastAutoAt[key] ?: 0L, stored)
                }
            }
            load()
            Accounts.onSwitch { load() }
        }
    }

    suspend fun pullFor(settings: SettingsStore) {
        if (!runCatching { settings.resumeSyncNow() }.getOrDefault(false)) return
        if (stoppedByFailures(settings)) return
        val now = System.currentTimeMillis()
        if (now - lastPullAt < MIN_PULL_INTERVAL_MS) return
        lastPullAt = now
        runCatching { withTimeoutOrNull(PULL_TIMEOUT_MS) { sync(settings, push = false) } }
    }

    suspend fun sync(
        settings: SettingsStore,
        push: Boolean = true,
        manual: Boolean = false,
        replace: Boolean = false,
    ): Outcome {
        val owner = currentCoroutineContext()[AccountOwner]?.stamp ?: Accounts.stamp
        return lock.withLock {
            if (!OwnedSessions.mayAct(owner)) return@withLock Outcome.Off
            withContext(Dispatchers.IO + AccountOwner(owner)) {
                _running.value = true
                current = currentCoroutineContext()[Job]
                try {
                    val outcome = run(settings, push, manual, replace)
                    if (outcome != Outcome.Off) runCatching { settings.setResumeSyncStatus(withStreak(settings, statusOf(outcome))) }
                    outcome
                } finally {
                    current = null
                    _running.value = false
                }
            }
        }
    }

    private suspend fun withStreak(settings: SettingsStore, status: SyncStatus): SyncStatus {
        val before = runCatching { settings.resumeSyncStatus.first() }.getOrNull()
        return status.copy(failures = SyncStreak.next(before, status))
    }

    private suspend fun stoppedByFailures(settings: SettingsStore): Boolean =
        SyncStreak.stopped(runCatching { settings.resumeSyncStatus.first() }.getOrNull())

    @Volatile private var current: Job? = null

    private val stopBeforeSwitch: suspend () -> Unit = {
        current?.let { job ->
            job.cancel()
            withTimeoutOrNull(SWITCH_WAIT_MS) { job.join() }
        }
    }

    const val SWITCH_WAIT_MS = 20_000L

    init {
        BeforeSwitch.add(stopBeforeSwitch) { if (current != null) com.tmplayer.i18n.L.profilesWaitingSync else null }
    }

    suspend fun changeDestination(settings: SettingsStore, choice: SyncChannelChoice?): String? {
        val owner = currentCoroutineContext()[AccountOwner]?.stamp ?: Accounts.stamp
        return lock.withLock { withContext(AccountOwner(owner)) { SyncDestinations.applyChoice(settings, choice) } }
    }

    suspend fun turnOffAndDelete(settings: SettingsStore): Boolean {
        val owner = currentCoroutineContext()[AccountOwner]?.stamp ?: Accounts.stamp
        return turnOffAndDelete(settings, owner)
    }

    private suspend fun turnOffAndDelete(settings: SettingsStore, owner: AccountStamp): Boolean = lock.withLock {
        withContext(Dispatchers.IO + AccountOwner(owner)) {
            current = currentCoroutineContext()[Job]
            try {
                val known = runCatching { settings.resumeSyncFileNow() }.getOrDefault(0L)
                val knownFileChat = runCatching { settings.syncFileChatNow() }.getOrDefault(0L)
                val knownLegacy = runCatching { settings.resumeSyncMessageNow() }.getOrDefault(0L)
                val choice = runCatching { settings.syncChannelNow() }.getOrNull()
                settings.setResumeSync(false)
                settings.setSyncOldCopy("")
                val session = Td.sessionFor(owner) ?: return@withContext false
                try {
                    val td = session.client
                    val myId = Td.myId().takeIf { it != 0L } ?: return@withContext false
                    val saved = td.createPrivateChat(myId, false).valueOrNull?.id ?: myId
                    var clean = true
                    val chats = listOfNotNull(saved, choice?.takeIf { it.account == myId }?.chatId)
                    for (chat in chats) {
                        val hint = if (knownFileChat == chat || (knownFileChat == 0L && chat == saved)) known else 0L
                        val ids = findFiles(td, chat, hint).map { it.id }.toMutableSet()
                        if (chat == saved) findLegacy(td, chat, knownLegacy)?.let { ids += it.id }
                        if (ids.isEmpty()) continue
                        if (waited { td.deleteMessages(chat, ids.toLongArray(), true) } !is TdlResult.Success) clean = false
                    }
                    return@withContext clean
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "Deleting the sync file failed", e)
                    false
                }
            } finally {
                current = null
            }
        }
    }

    private suspend fun run(settings: SettingsStore, push: Boolean, manual: Boolean, replace: Boolean): Outcome {
        if (!settings.resumeSyncNow()) return Outcome.Off
        val watched = watchedStore ?: return Outcome.Failed("not ready")
        val bookmarks = bookmarkStore
        if (!manual && holdForLine(settings)) return Outcome.WaitingForUnmetered
        val runOwner = currentCoroutineContext()[AccountOwner]?.stamp ?: Accounts.stamp
        val session = Td.sessionFor(runOwner, connectWaitMs) ?: return Outcome.NoConnection
        val td = session.client
        return try {
            val myId = Td.myId().takeIf { it != 0L } ?: return Outcome.NoConnection
            val owner = settings.resumeSyncAccountNow()
            if (owner != 0L && owner != myId) {
                settings.setResumeSync(false)
                return Outcome.OtherAccount
            }
            val saved = td.createPrivateChat(myId, false).valueOrNull?.id ?: myId
            val place = SyncDestinations.resolve(settings, myId, saved, TdChannelProbe(td))
            if (place is SyncPlace.Unreachable) return Outcome.Failed(place.reason)
            val chat = place.chatId
            val inChannel = place is SyncPlace.Channel
            val now = System.currentTimeMillis()
            val budget = Budget(LOOKUP_BUDGET)
            val repository = ChatRepository(td)
            val titles = HashMap<Long, String>()
            suspend fun chatTitle(chatId: Long): String =
                titles.getOrPut(chatId) { td.getChat(chatId).valueOrNull?.title.orEmpty() }

            val legacy = if (inChannel) null else findLegacy(td, chat, settings.resumeSyncMessageNow())
            var received = legacy?.let { takeInLegacy(it, settings, repository, budget, ::chatTitle) } ?: 0

            val files = findFiles(td, chat, knownFileFor(settings, chat, saved))
            var remote = SyncDocument(account = myId)
            var unreadable = false
            var newest = 0
            for (message in files) {
                when (val read = download(td, message)) {
                    is Download.Failed -> return Outcome.Failed(read.reason)
                    is Download.Bytes -> when (val doc = SyncDocuments.decode(read.bytes, myId)) {
                        is SyncRead.Ok -> remote = SyncDocuments.merge(remote, doc.doc, now)
                        is SyncRead.TooNew -> newest = maxOf(newest, doc.version)
                        is SyncRead.OtherAccount, SyncRead.NotASyncFile -> unreadable = true
                    }
                    Download.TooLarge -> unreadable = true
                }
            }
            if (newest > 0) return Outcome.TooNew(newest)
            if (unreadable && !replace) return Outcome.Unreadable

            val torBoxConnected = TorBoxConnection.isConnected
            val base = settings.resumeSyncBaseNow()
            val local = SyncDocuments.collect(
                settings = settings.rawEntries(),
                watched = watched.rawEntries(),
                base = base,
                remoteFavourites = remote.favourites,
                account = myId,
                now = now,
                appVersion = appVersion,
                bookmarks = bookmarks?.rawEntries().orEmpty(),
                torBoxConnected = torBoxConnected,
            )
            val (merged, cappedOut) = SyncDocuments.mergeCounting(remote, local, now)
            val apply = SyncDocuments.apply(local, merged)

            val imported = HashSet<String>()
            for (record in apply.resumeIn.sortedByDescending { it.updatedAt }) {
                if (record.identity is MediaIdentity.TorBox) {
                    // Wait until TorBox is connected on this device before hydrating TorBox resume entries.
                    if (!torBoxConnected) continue
                    if (settings.importSyncedResume(record, fileId = 0, title = record.title, chatTitle = record.chatTitle.ifBlank { "TorBox" })) {
                        imported += record.progressKey
                    }
                } else {
                    if (!budget.take()) break
                    val found = repository.lookupMedia(record.chatId, record.messageId) as? MessageLookup.Found ?: continue
                    if (settings.importSyncedResume(record, found.item.fileId, found.item.title, chatTitle(record.chatId))) {
                        imported += record.progressKey
                    }
                }
            }
            for ((key, at) in apply.resumeOut) {
                if (!torBoxConnected && key.startsWith("torbox:")) continue
                settings.dropSyncedResume(key, at)
            }
            val filteredApply = if (torBoxConnected) {
                apply
            } else {
                apply.copy(
                    watchedIn = apply.watchedIn.filterNot { it.identity is MediaIdentity.TorBox },
                    watchedOut = apply.watchedOut.filterKeys { !it.startsWith("torbox:") },
                    laterIn = apply.laterIn.filterNot { it.identity is MediaIdentity.TorBox },
                    laterOut = apply.laterOut.filterKeys { !it.startsWith("torbox:") },
                    bookmarksIn = apply.bookmarksIn.filterNot { it.bookmark.identity is MediaIdentity.TorBox },
                    bookmarksOut = apply.bookmarksOut.filterKeys { !it.startsWith("torbox:") },
                    correctionsIn = apply.correctionsIn.filterNot { it.identity is MediaIdentity.TorBox },
                    correctionsOut = apply.correctionsOut.filterKeys { !it.startsWith("torbox:") },
                )
            }
            val listChanges = watched.applySync(filteredApply) + watched.lists.mergeIn(merged.lists) +
                (bookmarks?.applySync(filteredApply.bookmarksIn, filteredApply.bookmarksOut) ?: 0) +
                settings.applySyncedCorrections(filteredApply.correctionsIn, filteredApply.correctionsOut) +
                settings.applySyncedCatalogPreferences(filteredApply.catalogPreferencesIn, filteredApply.catalogPrefsAtIn) +
                settings.applySyncedCustomCatalogs(filteredApply.customCatalogsIn, filteredApply.customCatalogsOut, myId)
            settings.applySyncedFavourites(filteredApply.favouritesIn, filteredApply.favouritesOut)
            received += imported.size + listChanges + filteredApply.favouritesIn.size + filteredApply.favouritesOut.size
            heal(watched, repository, budget, ::chatTitle)

            settings.setResumeSyncBase(
                base.copy(
                    resumeKeys = base.resumeKeys - filteredApply.resumeOut.keys + imported,
                    favourites = base.favourites - filteredApply.favouritesOut + filteredApply.favouritesIn,
                ),
            )
            if (!push) return Outcome.Done(received, wrote = false, dropped = 0)

            val encoded = SyncDocuments.encode(merged.copy(account = myId, updatedAt = now, appVersion = appVersion))
            val changed = files.isEmpty() || unreadable || files.size > 1 || !sameLists(remote, encoded.doc)
            var wrote = false
            if (changed) {
                if (inChannel) SyncDestinations.verifyBeforeWrite(settings, TdChannelProbe(td), chat)?.let { return Outcome.Failed(it) }
                when (val write = write(td, chat, files.firstOrNull(), encoded.bytes, settings, pin = !inChannel)) {
                    WriteResult.Written -> wrote = true
                    WriteResult.WaitingForFile -> return Outcome.WaitingForFile
                    is WriteResult.Failed -> {
                        if (inChannel && write.refused) SyncDestinations.notePostingRefused(settings)
                        return Outcome.Failed(if (inChannel && write.refused) SyncChannelBlock.PostingBlocked().words() else write.reason)
                    }
                }
                val extra = files.drop(1).map { it.id }
                if (extra.isNotEmpty()) waited { td.deleteMessages(chat, extra.toLongArray(), true) }
            }
            legacy?.let { keepLegacyCurrent(td, chat, it, settings, base, now) }
            settings.setResumeSyncBase(
                SyncBase(
                    resumeKeys = local.resume.mapTo(HashSet()) { it.progressKey } - filteredApply.resumeOut.keys + imported,
                    favourites = local.favourites.keys - filteredApply.favouritesOut + filteredApply.favouritesIn,
                    at = now,
                ),
            )
            settings.setResumeSyncAccount(myId)
            Outcome.Done(received, wrote, dropped = cappedOut.total + encoded.dropped.total)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Resume sync failed", e)
            Outcome.Failed(Failures.humanise(e))
        }
    }

    private suspend fun holdForLine(settings: SettingsStore): Boolean {
        val metered = connectivity?.metered?.value ?: return false
        return metered && MeteredPolicy.saveMobileDataInForce(settings.saveMobileDataNow(), television)
    }

    private fun sameLists(a: SyncDocument, b: SyncDocument): Boolean =
        a.copy(account = 0, updatedAt = 0, appVersion = "") == b.copy(account = 0, updatedAt = 0, appVersion = "")

    fun statusOf(outcome: Outcome, now: Long = System.currentTimeMillis()): SyncStatus = when (outcome) {
        is Outcome.Done -> SyncStatus(SyncStatus.Kind.Done, now, outcome.received, outcome.dropped)
        Outcome.NoConnection, Outcome.Off -> SyncStatus(SyncStatus.Kind.NoConnection, now)
        Outcome.WaitingForUnmetered -> SyncStatus(SyncStatus.Kind.WaitingForUnmetered, now)
        Outcome.WaitingForFile -> SyncStatus(SyncStatus.Kind.WaitingForFile, now)
        Outcome.OtherAccount -> SyncStatus(SyncStatus.Kind.OtherAccount, now)
        is Outcome.TooNew -> SyncStatus(SyncStatus.Kind.TooNew, now)
        Outcome.Unreadable -> SyncStatus(SyncStatus.Kind.Unreadable, now)
        is Outcome.Failed -> SyncStatus(SyncStatus.Kind.Failed, now, detail = outcome.reason)
    }

    private suspend fun knownFileFor(settings: SettingsStore, chat: Long, saved: Long): Long {
        val at = settings.syncFileChatNow()
        return if (at == chat || (at == 0L && chat == saved)) settings.resumeSyncFileNow() else 0L
    }

    private suspend fun findFiles(td: TdlClient, chatId: Long, known: Long): List<Message> {
        val found = LinkedHashMap<Long, Message>()
        fun keep(message: Message?) {
            if (message != null && isFile(message) && message.sendingState == null) found[message.id] = message
        }
        if (known != 0L) keep(waited { td.getMessage(chatId, known) }.valueOrNull)
        for (tag in listOf(FILE_TAG, LEGACY_FILE_TAG)) {
            waited { td.searchChatMessages(chatId, null, tag, null, 0, 0, SEARCH_LIMIT, SearchMessagesFilterDocument()) }
                .valueOrNull?.messages?.forEach { keep(it) }
        }
        keep(td.getChatPinnedMessage(chatId).valueOrNull)
        if (found.isEmpty()) {
            td.getChatHistory(chatId, 0, 0, HISTORY_LIMIT, false).valueOrNull?.messages?.forEach { keep(it) }
        }
        return found.values.sortedWith(compareByDescending<Message> { it.date }.thenByDescending { it.id })
    }

    private fun isFile(message: Message): Boolean {
        val content = message.content as? MessageDocument ?: return false
        val caption = content.caption?.text?.trimStart().orEmpty()
        val name = content.document?.fileName.orEmpty()
        val hasTag = caption.startsWith(FILE_TAG) || caption.startsWith(LEGACY_FILE_TAG)
        val hasStem = name.startsWith(FILE_STEM) || name.startsWith(LEGACY_FILE_STEM)
        return hasTag && hasStem
    }

    private sealed interface Download {
        class Bytes(val bytes: ByteArray) : Download
        data object TooLarge : Download
        class Failed(val reason: String) : Download
    }

    private suspend fun download(td: TdlClient, message: Message): Download {
        val file = (message.content as? MessageDocument)?.document?.document ?: return Download.TooLarge
        if (file.size > SyncDocuments.MAX_READ_BYTES || file.expectedSize > SyncDocuments.MAX_READ_BYTES) return Download.TooLarge
        if (file.local?.isDownloadingCompleted != true) {
            val result = withTimeoutOrNull(DOWNLOAD_TIMEOUT_MS) { waited { td.downloadFile(file.id, 1, 0, 0, true) } }
                ?: return Download.Failed(L.settingsResumeSyncOffline)
            if (result !is TdlResult.Success) return Download.Failed(Failures.humanise(result.errorMessage ?: "download"))
        }
        val data = waited { td.readFilePart(file.id, 0, 0) }
        val bytes = data.valueOrNull?.data ?: return Download.Failed(Failures.humanise(data.errorMessage ?: "read"))
        return Download.Bytes(bytes)
    }

    private sealed interface WriteResult {
        data object Written : WriteResult
        data object WaitingForFile : WriteResult
        class Failed(val reason: String, val refused: Boolean = false) : WriteResult
    }

    private suspend fun write(
        td: TdlClient,
        chatId: Long,
        target: Message?,
        bytes: ByteArray,
        settings: SettingsStore,
        pin: Boolean = true,
    ): WriteResult {
        val dir = uploadDir() ?: return WriteResult.Failed("no folder")
        sweep(dir)
        if (!hasRoomFor(dir, bytes.size.toLong())) return WriteResult.Failed(L.syncchannelNoSpace)
        val now = System.currentTimeMillis()
        val folder = File(dir, now.toString()).apply { mkdirs() }
        val local = File(folder, "$FILE_STEM.json.gz")
        local.writeBytes(bytes)
        val caption = FormattedText("$FILE_TAG\n${L.settingsResumeSyncCaption}", emptyArray())
        val content = InputMessageDocument(InputDocument(InputFileLocal(local.absolutePath), null, true), caption)
        if (target != null) {
            val edited = waited { td.editMessageMedia(chatId, target.id, null, content) }
            if (edited is TdlResult.Success) {
                settings.setResumeSyncFile(edited.result.id)
                settings.setSyncFileChat(chatId)
                return WriteResult.Written
            }
            val gone = when (val answer = td.getMessage(chatId, target.id)) {
                is TdlResult.Success -> false
                is TdlResult.Failure -> StaleEntries.classify(answer.code, answer.message) is MessageLookup.Gone
            }
            if (!gone) return WriteResult.Failed(Failures.humanise(edited.errorMessage ?: "edit"), SyncChannelCheck.refusedPosting(edited.errorMessage))
        }
        val storedAt = settings.resumeSyncSentAtNow()
        val sentAt = maxOf(lastSendAt, storedAt)
        val sentChat = if (lastSendAt >= storedAt && lastSendAt > 0) lastSendChat else settings.syncSentChatNow()
        if ((sentChat == 0L || sentChat == chatId) && now - sentAt in 0 until RESEND_GUARD_MS) return WriteResult.WaitingForFile
        lastSendAt = now
        lastSendChat = chatId
        settings.setResumeSyncSentAt(now)
        settings.setSyncSentChat(chatId)
        settings.setResumeSyncFile(0L)
        settings.setSyncFileChat(chatId)
        val options = MessageSendOptions(null, true, false, false, false, 0L, false, null, 0L, 0, false)
        val sent = waited { td.sendMessage(chatId, null, null, options, null, content) }
        if (sent !is TdlResult.Success) return WriteResult.Failed(Failures.humanise(sent.errorMessage ?: "send"), SyncChannelCheck.refusedPosting(sent.errorMessage))
        repeat(CONFIRM_TRIES) {
            delay(CONFIRM_STEP_MS)
            val confirmed = td.getChatHistory(chatId, 0, 0, 10, false).valueOrNull?.messages?.firstOrNull { m ->
                m != null && isFile(m) && m.sendingState == null && m.date * 1000L >= now - 120_000L
            }
            if (confirmed != null) {
                settings.setResumeSyncFile(confirmed.id)
                if (pin) runCatching {
                    OwnedSessions.ensure()
                    td.pinChatMessage(chatId, confirmed.id, true, false)
                }
                return WriteResult.Written
            }
        }
        return WriteResult.Written
    }

    internal fun uploadDir(): File? {
        val paths = Td.paths ?: return null
        val parent = paths.databaseDir.parentFile ?: paths.databaseDir
        return File(parent, "veylora-sync").takeIf { it.isDirectory || it.mkdirs() }
    }

    internal fun hasRoomFor(dir: File, bytes: Long): Boolean {
        val free = DiskInfo.of(dir).freeBytes
        return free <= 0L || free >= bytes * 3 + MIN_FREE_BYTES
    }

    internal fun sweep(dir: File) {
        val old = System.currentTimeMillis() - 60 * 60 * 1000L
        dir.listFiles()?.forEach { if (it.lastModified() < old) it.deleteRecursively() }
    }

    private suspend fun heal(
        watched: WatchedStore,
        repository: ChatRepository,
        budget: Budget,
        chatTitle: suspend (Long) -> String,
    ) {
        val found = HashMap<String, Pair<MediaItem, String>>()
        for ((chatId, messageId) in watched.withoutFile(HEAL_LIMIT)) {
            val key = ProgressKeys.of(chatId, messageId)
            if (key in healTried) continue
            if (!budget.take()) break
            when (val lookup = repository.lookupMedia(chatId, messageId)) {
                is MessageLookup.Found -> found[key] = lookup.item to chatTitle(chatId)
                else -> healTried += key
            }
        }
        watched.healFiles(found)
    }

    private class Budget(private var left: Int) {
        fun take(): Boolean = left-- > 0
    }

    private suspend fun findLegacy(td: TdlClient, chatId: Long, known: Long): Message? {
        if (known > 0L) {
            val message = waited { td.getMessage(chatId, known) }.valueOrNull
            if (message != null && isLegacy(message)) return message
        }
        return waited { td.searchChatMessages(chatId, null, ResumeSyncDoc.TAG, null, 0, 0, SEARCH_LIMIT, null) }
            .valueOrNull?.messages?.firstOrNull { it != null && isLegacy(it) }
    }

    private fun isLegacy(message: Message): Boolean =
        (message.content as? MessageText)?.text?.text?.trimStart()?.startsWith(ResumeSyncDoc.TAG) == true &&
            message.sendingState == null

    private suspend fun takeInLegacy(
        message: Message,
        settings: SettingsStore,
        repository: ChatRepository,
        budget: Budget,
        chatTitle: suspend (Long) -> String,
    ): Int {
        settings.setResumeSyncMessage(message.id)
        val remote = ResumeSyncDoc.decode((message.content as? MessageText)?.text?.text) ?: return 0
        val mine = Backups.resumeOf(settings.rawEntries()).associateBy { it.progressKey }
        var received = 0
        for (entry in remote.entries.sortedByDescending { it.updatedAt }) {
            val here = mine[entry.key]
            if (here != null && here.updatedAt >= entry.updatedAt) continue
            if (!budget.take()) break
            val found = repository.lookupMedia(entry.chatId, entry.messageId) as? MessageLookup.Found ?: continue
            if (settings.importResume(entry.copy(chatTitle = entry.chatTitle.ifBlank { chatTitle(entry.chatId) }), found.item.fileId)) {
                received++
            }
        }
        for (tomb in remote.tombs) settings.dropSyncedResume(tomb)
        return received
    }

    private suspend fun keepLegacyCurrent(td: TdlClient, chatId: Long, message: Message, settings: SettingsStore, base: SyncBase, now: Long) {
        val text = (message.content as? MessageText)?.text?.text
        val remote = ResumeSyncDoc.decode(text) ?: return
        val records = Backups.resumeOf(settings.rawEntries())
        val local = records.filter { it.identity !is MediaIdentity.TorBox }.map(ResumeSyncDoc::entryOf)
        val localKeys = local.mapTo(HashSet()) { it.key }
        val tombs = base.resumeKeys.filter { it !in localKeys && !it.startsWith("torbox:") }.mapNotNull { key ->
            val ids = key.split('_').takeIf { it.size == 2 } ?: return@mapNotNull null
            ResumeSyncDoc.Tomb(ids[0].toLongOrNull() ?: return@mapNotNull null, ids[1].toLongOrNull() ?: return@mapNotNull null, now)
        }
        val merged = ResumeSyncDoc.merge(remote, ResumeSyncDoc.Doc(local, tombs), now)
        val next = ResumeSyncDoc.encode(merged, L.settingsResumeSyncMessage)
        if (next == text) return
        val content = InputMessageText(FormattedText(next, emptyArray()), LinkPreviewOptions(true, "", false, false, false), false)
        waited { td.editMessageText(chatId, message.id, null, content) }
    }

    private suspend fun <T> waited(call: suspend () -> TdlResult<T>): TdlResult<T> {
        OwnedSessions.ensure()
        return waitingOutFlood(TRIES, MAX_FLOOD_WAIT_S, { result -> (result as? TdlResult.Failure)?.let { Failures.floodWaitSeconds(it.message) } }) {
            OwnedSessions.ensure()
            call()
        }
    }

    const val FILE_TAG = "#VeyloraSyncFile"
    const val LEGACY_FILE_TAG = "#TMPlayerSyncFile"
    private const val FILE_STEM = "veylora-sync"
    private const val LEGACY_FILE_STEM = "tmplayer-sync"
    private const val TAG = "ResumeSync"
    private const val START_DELAY_MS = SyncScheduler.START_DELAY_MS
    private const val PULL_TIMEOUT_MS = 2_500L
    private const val MIN_PULL_INTERVAL_MS = 60_000L

    const val MIN_INTERVAL_MS = SyncScheduler.MIN_GAP_MS
    private const val DOWNLOAD_TIMEOUT_MS = 30_000L
    private const val SEARCH_LIMIT = 10
    private const val HISTORY_LIMIT = 30
    private const val RESEND_GUARD_MS = 15 * 60 * 1000L
    private const val CONFIRM_TRIES = 10
    private const val CONFIRM_STEP_MS = 2_000L

    private const val LOOKUP_BUDGET = 80
    private const val HEAL_LIMIT = 200
    private const val MIN_FREE_BYTES = 1_048_576L
    private const val TRIES = 3
    private const val MAX_FLOOD_WAIT_S = 60
}
