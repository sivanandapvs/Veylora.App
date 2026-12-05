package com.tmplayer.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first

data class WatchedMark(val keys: Set<String>, val owner: AccountStamp)

object WatchedMarks {
    private val flow = MutableSharedFlow<WatchedMark>(extraBufferCapacity = 64)
    val events: SharedFlow<WatchedMark> = flow.asSharedFlow()

    internal fun marked(keys: Set<String>, owner: AccountStamp) {
        if (keys.isNotEmpty()) flow.tryEmit(WatchedMark(keys, owner))
    }
}

class RemoveAfterWatching(
    private val enabled: Flow<Boolean>,
    @Suppress("unused") private val watched: Flow<Map<String, WatchedRecord>>? = null,
    private val downloads: suspend () -> List<ResumeRecord>,
    private val busy: (ResumeRecord) -> Boolean = ::isFetching,
    private val profile: () -> AccountStamp = { Accounts.stamp },
    private val marks: Flow<WatchedMark> = WatchedMarks.events,
    private val mayAct: (AccountStamp) -> Boolean = { owner -> OwnedSessions.mayAct(owner, current = owner) },
    private val delete: suspend (ResumeRecord) -> Boolean,
) {
    suspend fun run() {
        var retry: Set<String> = emptySet()
        var retryFor: AccountStamp? = null
        marks.collect { mark ->
            val on = runCatching { enabled.first() }.getOrDefault(false)
            val stamp = profile()
            if (!on || mark.owner != stamp) return@collect
            val keys = mark.keys + if (retryFor == stamp) retry else emptySet()
            val failed = mutableSetOf<String>()
            kotlinx.coroutines.withContext(AccountOwner(stamp)) {
                for (record in due(keys, runCatching { downloads() }.getOrDefault(emptyList()))) {
                    if (profile() != stamp || !mayAct(stamp)) break
                    val gone = !busy(record) && runCatching { delete(record) }.getOrDefault(false)
                    if (!gone) failed += record.progressKey
                }
            }
            retry = failed
            retryFor = stamp
        }
    }

    companion object {
        fun due(newlyWatched: Set<String>, records: List<ResumeRecord>): List<ResumeRecord> =
            records.filter { it.progressKey in newlyWatched }

        fun isFetching(record: ResumeRecord): Boolean = OfflineDownloads.active.value.values.any {
            it.request.chatId == record.chatId && it.request.messageId == record.messageId
        }
    }
}
