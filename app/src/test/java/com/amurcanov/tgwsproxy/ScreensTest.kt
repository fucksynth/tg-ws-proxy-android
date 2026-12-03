package com.amurcanov.tgwsproxy

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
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
        rule.onRoot().captureRoboImage("../docs/screenshots/$name.png")
    }


    private fun sampleLogs() {
        val lines = listOf(
            4 to "TG WS Proxy запущен",
            4 to "Адрес: 127.0.0.1:1443",
            4 to "CF worker pool warmup started for 5 DC(s)",
            4 to "DPI: подбираю способ для my-worker.example.workers.dev (19 вариантов)",
            3 to "DPI:   ok «tlsrec-spill» — 96 КБ прошло (412 мс)",
            5 to "DPI:   fail «direct» — данные замерли на 16 КБ",
            4 to "DPI: для my-worker.example.workers.dev работает «tlsrec-spill» (412 мс)",
            4 to "DC2 подключен через CF",
            4 to "DC4 подключен через CF",
            4 to "[c12] DC2 -> pool hit via CF",
            4 to "[c13] DC4media -> pool hit via CF",
            4 to "[c14] DC5 -> pool hit via CF",
        )
        LogManager.logs.value = lines.mapIndexed { i, (pr, msg) ->
            LogEntry(key = "s$i", message = msg, count = if (i >= 9) 3 + i else 1, isError = false, priority = pr, isEssential = true)
        }
    }

    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruConnection() = shot("ru/connection", false) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruConnectionDark() = shot("ru/connection-dark", true) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruSettings() = shot("ru/settings", false) { SettingsTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruInfo() = shot("ru/info", false) { InfoTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruLogs() { sampleLogs(); shot("ru/logs", false) { LogsTab(SettingsStore(LocalContext.current)) } }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enConnection() = shot("en/connection", false) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enConnectionDark() = shot("en/connection-dark", true) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enSettings() = shot("en/settings", false) { SettingsTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enInfo() = shot("en/info", false) { InfoTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enLogs() { sampleLogs(); shot("en/logs", false) { LogsTab(SettingsStore(LocalContext.current)) } }

    @Composable
    private fun AppIcon(shape: Shape, size: Int = 108) {
        Box(Modifier.size(size.dp).clip(shape)) {
            Image(painterResource(R.drawable.ic_launcher_bg), null, Modifier.fillMaxSize())
            Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.fillMaxSize())
        }
    }

    /** Иконка для README: 108 dp при xxhdpi = 324 px. */
    @Test @Config(qualifiers = "w108dp-h108dp-xxhdpi")
    fun icon() {
        rule.setContent { AppIcon(RoundedCornerShape(28)) }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("../docs/icon.png")
    }

    /** Как иконка выглядит в разных лаунчерах, включая тематическую. */
    @Test @Config(qualifiers = "w520dp-h140dp-xxhdpi")
    fun iconVariants() {
        rule.setContent {
            Row(Modifier.fillMaxSize().background(Color(0xFFEDEBF5)).padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AppIcon(RoundedCornerShape(28))
                AppIcon(CircleShape)
                AppIcon(RoundedCornerShape(12))
                Box(Modifier.size(108.dp).clip(CircleShape).background(Color(0xFFD6E3FF))) {
                    Image(painterResource(R.drawable.ic_launcher_mono), null, Modifier.fillMaxSize(),
                        colorFilter = ColorFilter.tint(Color(0xFF1B3A6B)))
                }
            }
        }
        rule.waitForIdle()
        rule.onRoot().captureRoboImage("build/icon-variants.png")
    }
}
