package com.tmplayer.data

import com.tmplayer.platform.Background
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

object ProfileUnlock {
    const val GRACE_MS = 60_000L

    private val open = MutableStateFlow<String?>(null)
    val unlockedId: StateFlow<String?> = open.asStateFlow()

    @Volatile
    private var leftAt: Long = -1L

    private val lockListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    init {
        Accounts.onSwitch { lock() }
        AppLockSession.onLock { lock() }
    }

    fun install() = Unit

    fun unlock(id: String) {
        open.value = id
    }

    fun lock() {
        val was = open.value
        open.value = null
        if (was != null) for (each in lockListeners) runCatching(each)
    }

    fun onLock(block: () -> Unit) {
        lockListeners += block
    }

    fun isUnlocked(id: String, now: Long = PinClock.now()): Boolean = open.value == id && !awayTooLong(now)

    @Volatile
    private var timer: Job? = null

    fun onBackground(now: Long = PinClock.now(), lockAfterMs: Long = GRACE_MS + 1) {
        leftAt = now
        away.value = true
        timer?.cancel()
        timer = Background.scope.launch {
            delay(lockAfterMs)
            if (leftAt >= 0) lock()
        }
    }

    fun onForeground(now: Long = PinClock.now()) {
        timer?.cancel()
        timer = null
        val tooLong = awayTooLong(now)
        leftAt = -1L
        away.value = false
        if (tooLong) lock()
    }

    private val away = MutableStateFlow(false)

    private fun awayTooLong(now: Long): Boolean = leftAt >= 0 && now - leftAt > GRACE_MS

    fun needsPin(profile: Profile?, now: Long = PinClock.now()): Boolean {
        if (profile == null || profile.pin == null) return false
        return !isUnlocked(profile.id, now)
    }

    fun hiddenNow(list: AccountList?, now: Long = PinClock.now()): Boolean {
        val active = list?.active ?: return false
        return active.pin != null && (away.value || !isUnlocked(active.id, now))
    }

    fun hidden(): Flow<Boolean> {
        val book = Accounts.book ?: return flowOf(false)
        return combine(book.list, unlockedId, away) { list, unlocked, isAway ->
            val active = list.active
            active?.pin != null && (isAway || unlocked != active.id || awayTooLong(PinClock.now()))
        }.distinctUntilChanged()
    }

    fun secureWindow(openHasPin: Boolean): Boolean = openHasPin

    fun castTitles(title: String, subtitle: String, openHasPin: Boolean, appName: String): Pair<String, String> =
        if (openHasPin) appName to "" else title to subtitle

    fun openHasPin(): Flow<Boolean> {
        val book = Accounts.book ?: return flowOf(false)
        return book.list.map { it.active?.pin != null }.distinctUntilChanged()
    }
}

object OwnedSessions {
    fun mayAct(
        owner: AccountStamp,
        current: AccountStamp = Accounts.stamp,
        switching: Boolean = Accounts.book?.list?.value?.switchingTo != null,
    ): Boolean = owner == current && !switching

    suspend fun <S : Any> await(
        owner: AccountStamp,
        mayAct: () -> Boolean,
        ownerOf: (S) -> AccountStamp,
        timeoutMs: Long,
        next: suspend () -> S,
    ): S? {
        if (!mayAct()) return null
        val session = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { next() } ?: return null
        return session.takeIf { ownerOf(it) == owner && mayAct() }
    }

    class ProfileGone : IllegalStateException("another profile is open")

    suspend fun ensure() {
        val owner = kotlinx.coroutines.currentCoroutineContext()[AccountOwner]?.stamp ?: return
        if (!mayAct(owner)) throw ProfileGone()
    }
}
