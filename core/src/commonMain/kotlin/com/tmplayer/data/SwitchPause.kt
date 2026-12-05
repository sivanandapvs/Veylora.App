package com.tmplayer.data

/**
 * The downloads a profile switch's wait paused, kept in memory only, so canceling the switch
 * restores them safely without crossing database boundaries.
 */
object SwitchPause {
    data class Paused(val fileId: Int, val chatId: Long, val messageId: Long)

    data class Held(val stamp: AccountStamp, val rows: Long, val paused: List<Paused>)

    fun hold(before: Held?, stamp: AccountStamp, rows: Long, now: List<Paused>): Held {
        val kept = before?.takeIf { it.stamp == stamp && it.rows == rows }?.paused.orEmpty()
        return Held(stamp, rows, (kept + now).distinctBy { it.fileId })
    }

    fun toResume(held: Held?, stamp: AccountStamp, rowsGeneration: Long, rows: Map<Int, Pair<Long, Long>>): List<Int> {
        if (held == null || held.stamp != stamp || held.rows != rowsGeneration) return emptyList()
        return held.paused.filter { rows[it.fileId] == (it.chatId to it.messageId) }.map { it.fileId }
    }
}
