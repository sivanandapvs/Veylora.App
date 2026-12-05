package com.tmplayer.data

import kotlinx.coroutines.delay

/**
 * Runs [block] up to [tries] times, sitting out any Telegram FLOOD_WAIT within [maxWaitSec]
 * seconds. A wait longer than [maxWaitSec], or any other answer, is returned to the caller as-is.
 */
internal suspend fun <T> waitingOutFlood(
    tries: Int,
    maxWaitSec: Int,
    waitSeconds: (T) -> Int?,
    block: suspend () -> T,
): T {
    var attempt = 0
    while (true) {
        val result = block()
        attempt++
        val seconds = waitSeconds(result)
        if (attempt >= tries || seconds == null || seconds <= 0 || seconds > maxWaitSec) {
            return result
        }
        delay(seconds * 1000L + 250L)
    }
}
