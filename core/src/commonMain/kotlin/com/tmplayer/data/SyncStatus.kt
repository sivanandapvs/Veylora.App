package com.tmplayer.data

import com.tmplayer.i18n.L

data class SyncStatus(
    val kind: Kind,
    val at: Long,
    val received: Int = 0,
    val dropped: Int = 0,
    val detail: String = "",
    val failures: Int = 0,
) {
    enum class Kind(val code: String) {
        Done("done"),
        NoConnection("offline"),
        WaitingForUnmetered("metered"),
        WaitingForFile("pending"),
        Failed("failed"),
        Unreadable("unreadable"),
        TooNew("newer"),
        OtherAccount("account"),
        ;

        companion object {
            fun ofCode(code: String?): Kind? = entries.firstOrNull { it.code == code }
        }
    }

    fun encode(): String = listOf(
        kind.code,
        at.toString(),
        received.toString(),
        dropped.toString(),
        detail.replace(SEP, ' ').replace('\n', ' ').take(DETAIL_MAX),
        failures.coerceIn(0, SyncStreak.COUNT_MAX).toString(),
    ).joinToString(SEP.toString())

    companion object {
        private const val SEP = '\u001F'
        private const val DETAIL_MAX = 200

        fun decode(text: String?): SyncStatus? {
            if (text.isNullOrEmpty()) return null
            val parts = text.split(SEP)
            if (parts.size < 4) return null
            return SyncStatus(
                kind = Kind.ofCode(parts[0]) ?: return null,
                at = parts[1].toLongOrNull() ?: return null,
                received = parts[2].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                dropped = parts[3].toIntOrNull()?.coerceAtLeast(0) ?: 0,
                detail = parts.getOrNull(4).orEmpty().take(DETAIL_MAX),
                failures = parts.getOrNull(5)?.toIntOrNull()?.coerceIn(0, SyncStreak.COUNT_MAX) ?: 0,
            )
        }
    }
}

object SyncWords {

    fun status(status: SyncStatus?, lastSyncedAt: Long, syncing: Boolean): String {
        if (syncing) return L.settingsResumeSyncSyncing
        val f = L.messages.formatter
        val last = if (lastSyncedAt > 0) L.settingsResumeSyncLast(f.dateTime(lastSyncedAt)) else L.settingsResumeSyncNever
        if (status == null) return last
        val line = when (status.kind) {
            SyncStatus.Kind.Done -> {
                val done = L.settingsResumeSyncDone(f.dateTime(status.at), status.received)
                if (status.dropped > 0) done + " " + L.settingsResumeSyncDropped(status.dropped) else done
            }
            SyncStatus.Kind.NoConnection -> L.settingsResumeSyncOffline
            SyncStatus.Kind.WaitingForUnmetered -> L.settingsResumeSyncMetered
            SyncStatus.Kind.WaitingForFile -> L.settingsResumeSyncPending
            SyncStatus.Kind.Failed ->
                if (SyncStreak.stopped(status)) stopped(status) else L.settingsResumeSyncFailed(status.detail.ifBlank { "?" })
            SyncStatus.Kind.Unreadable -> L.settingsResumeSyncUnreadable
            SyncStatus.Kind.TooNew -> L.settingsResumeSyncTooNew
            SyncStatus.Kind.OtherAccount -> L.settingsResumeSyncOtherAccount
        }
        return if (status.kind == SyncStatus.Kind.Done || lastSyncedAt <= 0) line else "$line $last"
    }

    fun stopped(status: SyncStatus): String =
        L.settingsResumeSyncStopped + status.detail.trim().takeIf { it.isNotEmpty() }?.let { " $it" }.orEmpty()

    fun action(status: SyncStatus?): String =
        if (status?.kind == SyncStatus.Kind.Unreadable) L.settingsResumeSyncReplace else L.settingsResumeSyncNow
}

object SyncStreak {

    const val STOP_AFTER = 3
    const val COUNT_MAX = 99

    fun next(previous: SyncStatus?, now: SyncStatus): Int = when (now.kind) {
        SyncStatus.Kind.Failed -> ((previous?.failures ?: 0) + 1).coerceAtMost(COUNT_MAX)
        SyncStatus.Kind.Done -> 0
        SyncStatus.Kind.NoConnection, SyncStatus.Kind.WaitingForUnmetered, SyncStatus.Kind.WaitingForFile -> previous?.failures ?: 0
        SyncStatus.Kind.Unreadable, SyncStatus.Kind.TooNew, SyncStatus.Kind.OtherAccount -> 0
    }

    fun stopped(status: SyncStatus?): Boolean = status != null && status.failures >= STOP_AFTER
}
