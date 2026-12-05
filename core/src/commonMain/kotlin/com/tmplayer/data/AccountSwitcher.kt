package com.tmplayer.data

import com.tmplayer.platform.Logger
import com.tmplayer.platform.Paths
import dev.g000sha256.tdl.TdlResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

private const val TAG = "AccountSwitcher"

/**
 * Who a profile signed in as, read once it is Ready: [profileId] is the profile that was open and
 * [session] the client generation it came from. Either no longer matching means a switch came in
 * between, and the answer is dropped ([AccountSwitcher.noteSignedIn]).
 */
data class SignedInAs(
    val profileId: String,
    val session: Long?,
    val telegramId: Long,
    val name: String,
    val photo: ByteArray?,
) {
    override fun equals(other: Any?) = other is SignedInAs && other.profileId == profileId && other.session == session &&
        other.telegramId == telegramId && other.name == name

    override fun hashCode() = (profileId.hashCode() * 31 + telegramId.hashCode()) * 31 + name.hashCode()
}

/** The one live TDLib client, as [AccountSwitcher] drives it. [TdClientHost] in the app, a fake in tests. */
interface ClientHost {
    suspend fun reopen(paths: Paths, timeoutMs: Long, onClosed: () -> Unit): Boolean
    suspend fun awaitOpen()
    suspend fun endSession(timeoutMs: Long): Boolean
    fun sessionNow(): Long?
    val signedIn: Flow<SignedInAs>
}

sealed interface SwitchState {
    data object Idle : SwitchState
    data class Switching(val toId: String) : SwitchState
    data class ClosingSlowly(val toId: String) : SwitchState
}

sealed interface SwitchResult {
    data object Switched : SwitchResult
    data object Already : SwitchResult
    data object Superseded : SwitchResult
    data object Unknown : SwitchResult
    data object NotStarted : SwitchResult
    data class Recoverable(val state: ProfileState.Recoverable) : SwitchResult
    data object Failed : SwitchResult
    data object ReopenFailed : SwitchResult
}

sealed interface AddResult {
    data class Added(val profile: Profile) : AddResult
    data object Full : AddResult
    data class NoSpace(val neededBytes: Long, val freeBytes: Long) : AddResult
    data object NotStarted : AddResult
    data object Failed : AddResult
}

sealed interface SignOutResult {
    data class SignedOut(val next: Profile?, val partialWipe: Boolean = false) : SignOutResult
    data object Unknown : SignOutResult
    data object NotStarted : SignOutResult
    data object Failed : SignOutResult
}

sealed interface RemoveResult {
    data object Removed : RemoveResult
    data object Unknown : RemoveResult
    data object Active : RemoveResult
    data object Last : RemoveResult
}

sealed interface AccountEvent {
    data class SameAccount(val existing: Profile) : AccountEvent
}

private class InsideSwitcher : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<InsideSwitcher>
}

class AccountSwitcher(
    private val book: AccountBook,
    private val host: ClientHost,
    private val base: () -> Paths?,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val closeTimeoutMs: Long = CLOSE_TIMEOUT_MS,
    private val minFreeBytes: Long = MIN_FREE_BYTES,
    private val onSleepingBytes: (Long) -> Unit = {},
) {
    private val mutex = Mutex()
    private val asked = AtomicLong(0)
    private val _state = MutableStateFlow<SwitchState>(SwitchState.Idle)
    val state: StateFlow<SwitchState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<AccountEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<AccountEvent> = _events.asSharedFlow()

    val profiles: StateFlow<AccountList> get() = book.list

    val pickerAtLaunch: Boolean get() = book.list.value.profiles.size >= 2

    fun stateOf(profile: Profile): ProfileState {
        val base = base() ?: return ProfileState.Ready
        return AccountDirs.stateOf(AccountDirs.pathsFor(base, profile), profile)
    }

    private suspend fun reentered(): Boolean {
        if (currentCoroutineContext()[InsideSwitcher] == null) return false
        Logger.w(TAG, "the switcher was called from inside a sign out's wipe; refused")
        return true
    }

    suspend fun switchTo(id: String, signInAgain: Boolean = false): SwitchResult {
        if (reentered()) return SwitchResult.Failed
        val ticket = asked.incrementAndGet()
        return withContext(NonCancellable) {
            mutex.withLock {
                if (ticket != asked.get()) SwitchResult.Superseded else switchLocked(id, signInAgain)
            }
        }
    }

    private suspend fun switchLocked(id: String, signInAgain: Boolean): SwitchResult {
        val list = book.list.value
        val target = list.byId(id) ?: return SwitchResult.Unknown
        if (list.activeId == id && list.switchingTo == null) return SwitchResult.Already
        val base = base() ?: return SwitchResult.NotStarted
        val paths = AccountDirs.pathsFor(base, target)
        val state = AccountDirs.stateOf(paths, target)
        if (state is ProfileState.Recoverable) {
            if (!signInAgain) return SwitchResult.Recoverable(state)
            AccountDirs.wipe(paths)
        }
        if (!withContext(Dispatchers.IO) { AccountDirs.make(paths) }) return SwitchResult.Failed
        book.update { it.copy(switchingTo = id) }
        _state.value = SwitchState.Switching(id)
        val flip = { book.update { l -> if (l.byId(id) == null) l.copy(switchingTo = null) else l.copy(activeId = id, switchingTo = null) } }
        try {
            if (!host.reopen(paths, closeTimeoutMs, onClosed = { flip() })) {
                Logger.i(TAG, "the last client is slow to close; waiting for it before the next one opens")
                _state.value = SwitchState.ClosingSlowly(id)
                host.awaitOpen()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "the client could not be reopened for another profile", e)
            if (book.list.value.activeId != id) return SwitchResult.ReopenFailed
        } finally {
            if (book.list.value.switchingTo == id) book.update { it.copy(switchingTo = null) }
            _state.value = SwitchState.Idle
        }
        measureSleeping(base)
        return SwitchResult.Switched
    }

    suspend fun add(): AddResult {
        if (reentered()) return AddResult.Failed
        asked.incrementAndGet()
        return withContext(NonCancellable) {
            mutex.withLock {
                val list = book.list.value
                if (!AccountRules.canAdd(list)) return@withLock AddResult.Full
                val base = base() ?: return@withLock AddResult.NotStarted
                val disk = withContext(Dispatchers.IO) { runCatching { base.disk() }.getOrDefault(DiskInfo.EMPTY) }
                if (disk.totalBytes > 0 && disk.freeBytes < minFreeBytes) return@withLock AddResult.NoSpace(minFreeBytes, disk.freeBytes)
                val folder = AccountRules.newFolder(list)
                val profile = Profile(id = folder, folder = folder, createdAt = clock(), adding = true)
                book.update { it.copy(profiles = it.profiles + profile) }
                when (switchLocked(profile.id, signInAgain = true)) {
                    SwitchResult.Switched -> AddResult.Added(profile)
                    else -> {
                        book.update { AccountRules.removed(it, profile) }
                        book.sweep(base)
                        AddResult.Failed
                    }
                }
            }
        }
    }

    suspend fun noteSignedIn(who: SignedInAs) {
        if (reentered()) return
        withContext(NonCancellable) {
            mutex.withLock {
                val list = book.list.value
                val active = list.active ?: return@withLock
                if (who.profileId != active.id || list.switchingTo != null || who.session != host.sessionNow()) {
                    Logger.i(TAG, "who signed in arrived after a switch; dropped")
                    return@withLock
                }
                if (who.telegramId == 0L) {
                    if (active.adding) book.update { l -> l.byId(active.id)?.let { l.replace(it.copy(adding = false)) } ?: l }
                    return@withLock
                }
                val existing = AccountRules.sameTelegram(list, who.telegramId, active.id)
                if (existing != null) {
                    refuseSameAccount(active, existing)
                    return@withLock
                }
                val photo = who.photo?.let { bytes -> withContext(Dispatchers.IO) { keepPhoto(active, bytes) } } ?: active.photo
                book.update { l ->
                    val now = l.byId(active.id) ?: return@update l
                    l.replace(now.copy(telegramId = who.telegramId, name = who.name.take(128), photo = photo, adding = false))
                }
            }
        }
    }

    private suspend fun refuseSameAccount(active: Profile, existing: Profile) {
        Logger.i(TAG, "a new profile signed in as an account another profile holds; refused")
        host.endSession(LOG_OUT_TIMEOUT_MS)
        val base = base()
        if (switchLocked(existing.id, signInAgain = false) == SwitchResult.Switched) {
            book.update { AccountRules.removed(it, active, existing.id) }
            base?.let { book.sweep(it) }
        } else {
            book.update { l -> l.byId(active.id)?.let { l.replace(it.copy(telegramId = 0L, name = "", photo = null)) } ?: l }
        }
        _events.tryEmit(AccountEvent.SameAccount(existing))
    }

    fun attach(scope: CoroutineScope) {
        scope.launch {
            host.signedIn.collect { who ->
                try {
                    noteSignedIn(who)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "recording who signed in failed", e)
                }
            }
        }
    }

    suspend fun signOutProfile(id: String, wipe: suspend (Profile, last: Boolean) -> Unit): SignOutResult {
        if (reentered()) return SignOutResult.Unknown
        asked.incrementAndGet()
        return withContext(NonCancellable) { mutex.withLock { signOutLocked(id, wipe) } }
    }

    private suspend fun signOutLocked(id: String, wipe: suspend (Profile, last: Boolean) -> Unit): SignOutResult {
        val base = base() ?: return SignOutResult.NotStarted
        val before = book.list.value
        val target = before.byId(id) ?: return SignOutResult.Unknown
        val previous = before.activeId
        if (before.activeId != id) {
            when (switchLocked(id, signInAgain = false)) {
                SwitchResult.Switched, SwitchResult.Already -> Unit
                SwitchResult.ReopenFailed, SwitchResult.Failed -> return SignOutResult.Failed
                else -> {
                    book.update { AccountRules.removed(it, target, previous) }
                    book.sweep(base)
                    return SignOutResult.SignedOut(book.list.value.active)
                }
            }
        }
        val others = book.list.value.profiles.filter { it.id != id }
        var partial = false
        try {
            withContext(InsideSwitcher()) { wipe(target, others.isEmpty()) }
        } catch (e: CancellationException) {
            if (!currentCoroutineContext().isActive) throw e
            partial = true
            Logger.w(TAG, "the sign out's own clearing was cut short; the rest of the sign out goes on", e)
        } catch (e: Exception) {
            partial = true
            Logger.w(TAG, "the sign out's own clearing failed; the sweep clears the profile's keys", e)
        }
        if (!host.endSession(LOG_OUT_TIMEOUT_MS)) Logger.w(TAG, "TDLib was slow to finish logging out")
        val candidates = others.sortedBy { if (it.id == previous) 0 else 1 }
        val next = candidates.firstOrNull { switchLocked(it.id, signInAgain = false) == SwitchResult.Switched }
        if (next == null) {
            book.update { l ->
                l.byId(id)?.let {
                    l.replace(it.copy(telegramId = 0L, name = "", photo = null, adding = false, pin = null, pinFailures = 0, pinWaitLeftMs = 0L, pinWaitStamp = 0L))
                } ?: l
            }
            target.photo?.let { runCatching { File(it).delete() } }
            return SignOutResult.SignedOut(null, partial)
        }
        book.update { AccountRules.removed(it, target, next.id) }
        book.sweep(base)
        measureSleeping(base)
        return SignOutResult.SignedOut(book.list.value.byId(next.id), partial)
    }

    suspend fun remove(id: String): RemoveResult {
        if (reentered()) return RemoveResult.Unknown
        return withContext(NonCancellable) {
            mutex.withLock {
                val list = book.list.value
                val target = list.byId(id) ?: return@withLock RemoveResult.Unknown
                if (list.profiles.size <= 1) return@withLock RemoveResult.Last
                if (list.activeId == id || list.switchingTo == id) return@withLock RemoveResult.Active
                book.update { AccountRules.removed(it, target) }
                base()?.let { book.sweep(it) }
                RemoveResult.Removed
            }
        }
    }

    suspend fun removeAll(wipe: suspend (Profile, last: Boolean) -> Unit): SignOutResult {
        if (reentered()) return SignOutResult.Unknown
        asked.incrementAndGet()
        return withContext(NonCancellable) {
            mutex.withLock {
                val base = base() ?: return@withLock SignOutResult.NotStarted
                val start = book.list.value
                val order = start.profiles.filter { it.id != start.activeId } + listOfNotNull(start.active)
                var partial = false
                for (profile in order) {
                    if (book.list.value.byId(profile.id) == null) continue
                    val result = signOutLocked(profile.id, wipe)
                    if (result is SignOutResult.Failed) return@withLock SignOutResult.Failed
                    if (result is SignOutResult.SignedOut && result.partialWipe) partial = true
                }
                val left = book.list.value
                val adoptedLeft = left.profiles.singleOrNull()?.adopted == true
                if (!adoptedLeft) {
                    val fresh = Profile(AccountRules.ADOPTED_ID, folder = null, createdAt = clock())
                    withContext(Dispatchers.IO) { AccountDirs.wipe(base) }
                    book.purgeKeys("")
                    withContext(Dispatchers.IO) { AccountDirs.make(base) }
                    book.update {
                        it.copy(
                            profiles = it.profiles + fresh,
                            switchingTo = fresh.id,
                            trash = it.trash - "",
                        )
                    }
                    val flip = {
                        book.update { l -> AccountList(listOf(fresh), fresh.id, trash = (l.trash + l.profiles.filter { !it.adopted }.map { it.folder ?: "" }).distinct()) }
                    }
                    if (!host.reopen(base, closeTimeoutMs, onClosed = { flip() })) host.awaitOpen()
                    if (book.list.value.switchingTo != null) book.update { it.copy(switchingTo = null) }
                    book.sweep(base)
                }
                onSleepingBytes(0L)
                SignOutResult.SignedOut(null, partial)
            }
        }
    }

    suspend fun rename(id: String, label: String?): Boolean = withContext(Dispatchers.Default) {
        val clean = label?.let(AccountRules::cleanLabel)
        var done = false
        book.update { l ->
            val now = l.byId(id) ?: return@update l
            done = true
            l.replace(now.copy(label = clean))
        }
        done
    }

    suspend fun setPin(id: String, pin: String?): Boolean = withContext(Dispatchers.Default) {
        val profile = book.list.value.byId(id) ?: return@withContext false
        val made = ProfilePin.set(profile, pin) ?: return@withContext false
        var done = false
        book.update { l ->
            val now = l.byId(id) ?: return@update l
            done = true
            l.replace(now.copy(pin = made.pin, pinFailures = 0, pinWaitLeftMs = 0L, pinWaitStamp = 0L))
        }
        done
    }

    suspend fun checkPin(id: String, pin: String, now: Long = PinClock.now()): PinCheck = withContext(Dispatchers.Default) {
        var check: PinCheck = PinCheck.NoPin
        book.update { l ->
            val profile = l.byId(id) ?: return@update l
            val (next, answer) = ProfilePin.check(profile, pin, now)
            check = answer
            if (next == profile) l else l.replace(next)
        }
        check
    }

    private fun keepPhoto(profile: Profile, bytes: ByteArray): String? = runCatching {
        if (bytes.isEmpty() || bytes.size > MAX_PHOTO_BYTES) return@runCatching profile.photo
        val dir = book.photoDir.apply { mkdirs() }
        val file = File(dir, "${profile.folder ?: profile.id}.jpg")
        val temp = File(dir, file.name + ".tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
        file.path
    }.getOrNull()

    private suspend fun measureSleeping(base: Paths) {
        val list = book.list.value
        val bytes = withContext(Dispatchers.IO) {
            list.profiles.filter { it.id != list.activeId }
                .sumOf { AccountDirs.bytesUnder(AccountDirs.pathsFor(base, it).filesDir) }
        }
        onSleepingBytes(bytes)
    }

    companion object {
        const val CLOSE_TIMEOUT_MS = 20_000L
        const val LOG_OUT_TIMEOUT_MS = 30_000L
        const val MIN_FREE_BYTES = 200L * 1024 * 1024
        private const val MAX_PHOTO_BYTES = 512 * 1024

        @Volatile
        private var process: AccountSwitcher? = null

        fun current(): AccountSwitcher? = process ?: synchronized(this) {
            process ?: Accounts.book?.let { book ->
                AccountSwitcher(book, TdClientHost, base = { Td.platformPaths }, onSleepingBytes = { Td.sleepingCacheBytes = it })
                    .also { process = it }
            }
        }
    }
}

data class ReadySession(val profileId: String, val generation: Long)

internal object SignedInFlow {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun of(
        ready: Flow<ReadySession>,
        read: suspend (ReadySession) -> SignedInAs?,
        tries: Int = 4,
        gapMs: Long = 20_000L,
    ): Flow<SignedInAs> = ready.distinctUntilChanged().transformLatest { r ->
        emit(SignedInAs(r.profileId, r.generation, 0L, "", null))
        repeat(tries) {
            val who = try {
                read(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (who != null && who.telegramId != 0L) {
                emit(who)
                return@transformLatest
            }
            delay(gapMs)
        }
    }
}

object TdClientHost : ClientHost {
    @Volatile
    private var opened: CompletableDeferred<Long>? = null

    override suspend fun reopen(paths: Paths, timeoutMs: Long, onClosed: () -> Unit): Boolean {
        val carried = runCatching { Td.proxies() }.getOrDefault(emptyList())
        val ran = CompletableDeferred<Long>()
        opened = ran
        Td.reopenFor(paths) {
            try {
                onClosed()
            } finally {
                ran.complete(Td.generationsMade)
            }
        }
        val done = withTimeoutOrNull(timeoutMs) { awaitAfter(ran) } != null
        if (done) carryProxies(carried)
        return done
    }

    private suspend fun awaitAfter(ran: CompletableDeferred<Long>) {
        val made = ran.await()
        Td.sessions.first { it != null && it.generation > made }
    }

    override suspend fun awaitOpen() {
        opened?.let { awaitAfter(it) }
    }

    override suspend fun endSession(timeoutMs: Long): Boolean {
        val was = Td.generationsMade
        Td.logOut()
        return withTimeoutOrNull(timeoutMs) { Td.sessions.first { it != null && it.generation > was } } != null
    }

    override fun sessionNow(): Long? = Td.sessionGeneration

    override val signedIn: Flow<SignedInAs> = SignedInFlow.of(
        ready = combine(Td.auth, Td.sessions) { auth, session ->
            session?.takeIf { auth is AuthState.Ready }?.let { ReadySession(Accounts.active.id, it.generation) }
        }.filterNotNull(),
        read = ::readSignedIn,
    )

    private suspend fun carryProxies(from: List<ProxyEntry>) {
        if (from.isEmpty()) return
        val have = runCatching { Td.proxies() }.getOrDefault(emptyList())
        val anyOn = have.any { it.enabled }
        for (entry in from) {
            if (have.any { it.spec == entry.spec }) continue
            runCatching { Td.addProxy(entry.spec, enable = entry.enabled && !anyOn) }
        }
    }

    private suspend fun readSignedIn(ready: ReadySession): SignedInAs? {
        val session = withTimeoutOrNull(READ_TIMEOUT_MS) { Td.awaitAuthorizedSession() } ?: return null
        if (session.generation != ready.generation) return null
        val me = Td.me(session) ?: return null
        val id = Td.myId().takeIf { it != 0L } ?: return null
        val photo = me.photoFileId.takeIf { it > 0 }?.let { fileId ->
            withTimeoutOrNull(READ_TIMEOUT_MS) {
                session.client.downloadFile(fileId, PHOTO_PRIORITY, 0, 0, true)
                (session.client.readFilePart(fileId, 0, 0) as? TdlResult.Success)?.result?.data
            }
        } ?: me.miniThumbnail
        return SignedInAs(ready.profileId, ready.generation, id, me.name, photo)
    }

    private const val READ_TIMEOUT_MS = 15_000L
    private const val PHOTO_PRIORITY = 1
}
