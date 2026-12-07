package com.tmplayer.player

/**
 * Intensity preset for player Night Mode audio processing (upward dynamic-range compression +
 * quiet dialogue lift + peak limiting), kept strictly separate from visual UI themes.
 */
enum class NightModeLevel(val makeupDb: Float, val ratio: Float) {
    Off(makeupDb = 0f, ratio = 1f),
    Light(makeupDb = 6f, ratio = 2f),
    Medium(makeupDb = 10f, ratio = 3f),
    Strong(makeupDb = 15f, ratio = 4f),
    ;

    val isEnabled: Boolean get() = this != Off

    companion object {
        fun parse(stored: String?, legacyEnabled: Boolean = false): NightModeLevel {
            val clean = stored?.trim().orEmpty()
            entries.firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let { return it }
            return if (legacyEnabled) Medium else Off
        }
    }
}
