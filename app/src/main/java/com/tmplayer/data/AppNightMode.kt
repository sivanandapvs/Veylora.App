package com.tmplayer.data

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import com.tmplayer.platform.Logger

/** Persist the Compose appearance choice in Android's resource configuration on API 31+. */
internal object AppNightMode {
    fun apply(context: Context, choice: ThemeChoice) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || FormFactor.isTv(context)) return
        val manager = context.getSystemService(UiModeManager::class.java) ?: return
        val mode = when {
            choice == ThemeChoice.System -> UiModeManager.MODE_NIGHT_AUTO
            choice.alwaysDark -> UiModeManager.MODE_NIGHT_YES
            else -> UiModeManager.MODE_NIGHT_NO
        }
        runCatching { manager.setApplicationNightMode(mode) }
            .onFailure { Logger.w("AppNightMode", "Could not apply the Android appearance setting", it) }
    }
}
