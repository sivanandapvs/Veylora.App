package com.tmplayer.data

import com.tmplayer.platform.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

object RestoreRun {
    private const val TAG = "RestoreRun"
    private val state = MutableStateFlow(false)
    val running: StateFlow<Boolean> = state.asStateFlow()

    enum class Outcome { Done, Failed, AlreadyRunning }

    suspend fun run(work: suspend () -> Unit): Outcome {
        if (!state.compareAndSet(false, true)) return Outcome.AlreadyRunning
        return try {
            work()
            Outcome.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "restore failed: ${e::class.simpleName}: ${e.message.orEmpty().take(200)}")
            Outcome.Failed
        } finally {
            state.value = false
        }
    }

    fun start(work: suspend () -> Unit, tell: (Outcome) -> Unit): Job =
        start(Accounts.profileScope, { Accounts.stamp }, work, tell)

    internal fun start(scope: CoroutineScope, stamp: () -> AccountStamp, work: suspend () -> Unit, tell: (Outcome) -> Unit): Job {
        val owner = stamp()
        return scope.launch {
            val outcome = run(work)
            if (stamp() == owner) runCatching { tell(outcome) }
        }
    }
}
