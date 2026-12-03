package com.amurcanov.tgwsproxy

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.amurcanov.tgwsproxy.ui.ConnectionTab
import com.amurcanov.tgwsproxy.ui.LogsTab
import com.amurcanov.tgwsproxy.ui.InfoTab
import com.amurcanov.tgwsproxy.ui.SettingsTab
import com.amurcanov.tgwsproxy.ui.TgWsProxyTheme
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "ru-w393dp-h852dp-xxhdpi")
class ScreensTest {
    @get:Rule
    val rule = createComposeRule()

    private fun shot(name: String, dark: Boolean, content: @Composable () -> Unit) {
        rule.setContent {
            TgWsProxyTheme(themeMode = if (dark) "dark" else "light", dynamicColor = false, themePalette = "indigo") {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/screens/$name.png")
    }

    @Test fun settingsLight() = shot("settings-light", false) { SettingsTab(SettingsStore(LocalContext.current)) }
    @Test fun settingsDark() = shot("settings-dark", true) { SettingsTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w411dp-h1600dp-xxhdpi") fun settingsEnglish() = shot("settings-en", false) { SettingsTab(SettingsStore(LocalContext.current)) }
    @Test fun connectionLight() = shot("connection-light", false) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test fun connectionDark() = shot("connection-dark", true) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test fun infoLight() = shot("info-light", false) { InfoTab(SettingsStore(LocalContext.current)) }
    @Test fun logsLight() = shot("logs-light", false) { LogsTab(SettingsStore(LocalContext.current)) }
}
