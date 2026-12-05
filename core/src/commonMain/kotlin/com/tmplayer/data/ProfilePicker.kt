package com.tmplayer.data

import kotlinx.coroutines.launch

data class PickerModel(
    val tiles: List<ProfileTile>,
    val canAdd: Boolean,
    val atLimit: Boolean,
)

data class ProfileTile(
    val id: String,
    val name: String,
    val number: Int,
    val photo: String?,
    val locked: Boolean,
    val status: TileStatus,
    val active: Boolean,
)

enum class TileStatus {
    Ready,
    NeedsAttention,
    SignInAgain,
    Adding,
}

object ProfilePicker {

    fun atLaunch(list: AccountList): Boolean = list.profiles.size >= 2

    fun model(list: AccountList, stateOf: (Profile) -> ProfileState, activeNeedsSignIn: Boolean): PickerModel {
        val tiles = list.profiles.mapIndexed { index, profile ->
            val active = profile.id == list.activeId
            val state = runCatching { stateOf(profile) }.getOrDefault(ProfileState.Ready)
            val status = when {
                state is ProfileState.Recoverable -> TileStatus.NeedsAttention
                profile.adding || (!profile.signedIn && !profile.adopted) -> TileStatus.Adding
                active && activeNeedsSignIn -> TileStatus.SignInAgain
                else -> TileStatus.Ready
            }
            ProfileTile(
                id = profile.id,
                name = profile.shownName,
                number = index + 1,
                photo = profile.photo,
                locked = profile.pin != null,
                status = status,
                active = active,
            )
        }
        val canAdd = AccountRules.canAdd(list)
        return PickerModel(tiles, canAdd = canAdd, atLimit = !canAdd)
    }

    fun needsPin(tile: ProfileTile): Boolean = tile.locked && tile.status != TileStatus.NeedsAttention

    fun asksFirst(playing: Boolean, downloading: Boolean): Boolean = playing || downloading
}

object BeforeSwitch {
    private class Entry(val hook: suspend () -> Unit, val label: () -> String?)

    private val hooks = java.util.concurrent.CopyOnWriteArrayList<Entry>()

    fun add(hook: suspend () -> Unit, label: () -> String? = { null }) {
        hooks += Entry(hook, label)
    }

    fun remove(hook: suspend () -> Unit): Boolean = hooks.removeAll { it.hook === hook }

    suspend fun runAll(deadlineMs: Long = DEADLINE_MS, onWaiting: (List<String>) -> Unit = {}) {
        val entries = hooks.toList()
        if (entries.isEmpty()) return
        val left = java.util.concurrent.ConcurrentHashMap<Int, String>()
        entries.forEachIndexed { index, entry -> runCatching { entry.label() }.getOrNull()?.let { left[index] = it } }
        fun say() = runCatching { onWaiting(left.entries.sortedBy { it.key }.map { it.value }) }
        say()
        kotlinx.coroutines.withTimeoutOrNull(deadlineMs) {
            kotlinx.coroutines.coroutineScope {
                entries.forEachIndexed { index, entry ->
                    launch {
                        try {
                            entry.hook()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            com.tmplayer.platform.Logger.w("BeforeSwitch", "a hook before a profile switch failed", e)
                        } finally {
                            left.remove(index)
                            say()
                        }
                    }
                }
            }
        } ?: com.tmplayer.platform.Logger.w("BeforeSwitch", "some work before a profile switch did not stop in time; its writes are dropped")
    }

    const val DEADLINE_MS = 30_000L

    val count: Int get() = hooks.size

    private val players = java.util.concurrent.atomic.AtomicInteger(0)

    fun addPlayer(hook: suspend () -> Unit, label: () -> String? = { null }) {
        add(hook, label)
        players.incrementAndGet()
    }

    fun removePlayer(hook: suspend () -> Unit) {
        if (remove(hook)) players.decrementAndGet()
    }

    val playerCount: Int get() = players.get()
}

class SwitchWait {
    private val phase = java.util.concurrent.atomic.AtomicInteger(IDLE)

    fun begin() = phase.set(WAITING)

    fun cancel(): Boolean = phase.compareAndSet(WAITING, CANCELLED)

    fun commit(): Boolean = phase.compareAndSet(WAITING, COMMITTED)

    fun finish() = phase.set(IDLE)

    private companion object {
        const val IDLE = 0
        const val WAITING = 1
        const val CANCELLED = 2
        const val COMMITTED = 3
    }
}
