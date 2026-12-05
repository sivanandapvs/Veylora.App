package com.tmplayer.ui.browse

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.tmplayer.data.Accounts
import com.tmplayer.data.FormFactor
import com.tmplayer.data.SettingsStore
import com.tmplayer.data.ThemeChoice
import com.tmplayer.ui.theme.TmMaterialTheme
import java.nio.file.Files
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, qualifiers = "w960dp-h540dp-land-television-night-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CatalogTvTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Before fun television() { FormFactor.override(true) }
    @After fun reset() { FormFactor.override(false) }

    @Test fun catalogSettingsRenderInAllThemesAndAcceptRemoteInput() {
        val root = Files.createTempDirectory("catalog-tv").toFile()
        val accounts = Accounts.open(root)
        accounts.update { it.replace(accounts.active.copy(telegramId = 1001, adding = false)) }
        val settings = SettingsStore(SettingsStore.openDataStore(root.resolve(SettingsStore.FILE_NAME)))
        var theme by mutableStateOf(ThemeChoice.System)
        val viewRoot = rule.activity.window.decorView.parent
        ReflectionHelpers.callInstanceMethod<Any>(
            viewRoot, "ensureTouchMode",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        ReflectionHelpers.callInstanceMethod<Any>(
            viewRoot, "windowFocusChanged",
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        rule.setContent {
            TmMaterialTheme(dark = theme.isDark(systemDark = true), night = theme == ThemeChoice.Night) {
                val home = rememberCatalogHome(settings) {}
                LazyColumn { catalogShelves(home, androidx.compose.ui.unit.Dp(16f)) }
                home?.Overlay()
            }
        }
        rule.waitUntil(5_000) {
            runCatching { rule.onNodeWithText("Catalog Settings").assertIsDisplayed() }.isSuccess
        }
        rule.onNodeWithText("Catalog Settings").performClick()
        for (choice in listOf(ThemeChoice.Light, ThemeChoice.Dark, ThemeChoice.Night, ThemeChoice.System)) {
            rule.runOnIdle { theme = choice }
            rule.onNodeWithText("Automatic").assertIsDisplayed()
            rule.onNodeWithText("Order and Hide").assertIsDisplayed()
        }
        rule.onNodeWithText("Close").assertIsFocused()
        rule.onNodeWithText("Close").performKeyInput { pressKey(Key.DirectionDown) }
        rule.onNodeWithText("Close").assertIsNotFocused()
    }
}
