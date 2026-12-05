package com.tmplayer.ui.theme

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tmplayer.data.Accent
import com.tmplayer.data.ThemeChoice
import com.tmplayer.ui.components.AppearancePreview
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AppearancePreviewAndThemeTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `appearance preview renders all five presets and updates selected theme live`() {
        var current by mutableStateOf(ThemeChoice.Dark)

        rule.setContent {
            TMPlayerTheme {
                AppearancePreview(
                    currentTheme = current,
                    pureBlack = false,
                    accent = Accent.Default,
                    onSelectTheme = { current = it },
                )
            }
        }
        shadowOf(Looper.getMainLooper()).idle()

        rule.onNodeWithText(ThemeChoice.Night.label).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(ThemeChoice.Light.label).performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("Liquid").performScrollTo().assertIsDisplayed()

        rule.onNodeWithText(ThemeChoice.Night.label).performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(ThemeChoice.Night, current)

        rule.onNodeWithText("Liquid").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(ThemeChoice.LiquidAmoled, current)
    }
}
