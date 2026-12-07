package com.tmplayer.player

import com.tmplayer.data.OpeningStall

/** Actions and flood-wait visibility for the player's opening/stalled recovery sheet. */
object StalledSheet {

    enum class Action {
        TryAgain,
        DownloadFirst,
        LighterCopy,
        OpenInAnotherApp,
        Back,
    }

    const val OPEN_IN_ANOTHER_APP_ON_SHEET = false
    const val MAX_FLOOD_NOTE_S = 2 * 86_400

    fun floodWaitSeconds(remainingSeconds: Int): Int? = remainingSeconds.takeIf { it in 1..MAX_FLOOD_NOTE_S }

    fun actions(
        reason: OpeningStall.Reason,
        canDownload: Boolean,
        lighterCopy: Boolean,
        canOpenInAnotherApp: Boolean,
    ): List<Action> = buildList {
        add(Action.TryAgain)
        if (canDownload) add(Action.DownloadFirst)
        if (lighterCopy && reason == OpeningStall.Reason.Slow) add(Action.LighterCopy)
        if (OPEN_IN_ANOTHER_APP_ON_SHEET && canOpenInAnotherApp) add(Action.OpenInAnotherApp)
        add(Action.Back)
    }
}
