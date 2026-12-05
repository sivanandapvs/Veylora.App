package com.tmplayer.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SyncScheduler(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val foreground: () -> Boolean,
    private val lowEnd: Boolean,
    private val lastRunAt: () -> Long,
    private val job: suspend (Why) -> Boolean,
    private val onRan: (Long) -> Unit = {},
    private val stopped: suspend () -> Boolean = { false },
) {
    enum class Why(val settleMs: Long) {
        Start(START_DELAY_MS),
        Settled(PUSH_SETTLE_MS),
        LeftPlayer(LEAVE_SETTLE_MS),
        TurnedOn(0L),
        Manual(0L),
    }

    private var pending: Job? = null
    private var held: Why? = null

    var runs: Int = 0
        private set

    fun ask(why: Why) {
        pending?.cancel()
        held = null
        pending = scope.launch {
            val viewerAsked = why == Why.TurnedOn || why == Why.Manual
            delay(why.settleMs)
            while (true) {
                if (lowEnd && !foreground() && !viewerAsked) {
                    held = why
                    return@launch
                }
                val more = if (viewerAsked) 0L else gapLeft(why)
                if (more <= 0L) break
                delay(more)
            }
            if (!viewerAsked && stopped()) return@launch
            withContext(NonCancellable) {
                runs++
                val ran = try {
                    job(why)
                } catch (e: CancellationException) {
                    false
                } catch (e: Exception) {
                    true
                }
                if (ran) onRan(clock())
            }
        }
    }

    fun foregrounded() {
        val why = held ?: return
        ask(why)
    }

    private fun gapLeft(why: Why): Long {
        val now = clock()
        val gap = if (why == Why.LeftPlayer) LEAVE_GAP_MS else MIN_GAP_MS
        val last = lastRunAt()
        return if (last in 1..now) (gap - (now - last)).coerceAtLeast(0L) else 0L
    }

    companion object {
        const val START_DELAY_MS = 8_000L
        const val PUSH_SETTLE_MS = 20_000L
        const val LEAVE_SETTLE_MS = 2_000L
        const val MIN_GAP_MS = 3 * 60 * 1000L
        const val LEAVE_GAP_MS = 30 * 1000L
    }
}

suspend fun <T> waitingOutFlood(
    tries: Int,
    maxWaitS: Int,
    floodSeconds: (T) -> Int?,
    pause: suspend (Long) -> Unit = { delay(it) },
    call: suspend () -> T,
): T {
    repeat(tries - 1) {
        val result = call()
        val wait = floodSeconds(result) ?: return result
        if (wait > maxWaitS) return result
        pause(wait * 1000L + 250L)
    }
    return call()
}
