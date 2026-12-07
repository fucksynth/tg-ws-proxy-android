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


    private fun sampleLogs(en: Boolean) {
        fun t(ru: String, enText: String) = if (en) enText else ru
        val host = "my-worker.example.workers.dev"
        val method = t("«TLS-записи, разрез внутри второй + пауза»", "\"TLS records, cut inside the second + pause\"")
        val lines = listOf(
            4 to t("TG WS Proxy запущен", "TG WS Proxy started"),
            4 to t("Адрес: 127.0.0.1:1443", "Address: 127.0.0.1:1443"),
            4 to t("DPI: сеть — wifi, запомнено способов: 1", "DPI: network - wifi, methods remembered: 1"),
            4 to "CF worker pool warmup started for 5 DC(s)",
            5 to t("DPI: «Без обхода» для $host — данные замирают (16 КБ из 96), подбираю другой способ",
                "DPI: \"No tricks\" for $host - data freezes (16 KB of 96), picking another method"),
            4 to t("DPI: для $host выбран $method — данные проходят (412 мс)",
                "DPI: $host now uses $method - data gets through (412 ms)"),
            4 to t("DC2 подключен через CF", "DC2 connected via CF"),
            4 to t("DC4 подключен через CF", "DC4 connected via CF"),
        )
        LogManager.logs.value = lines.mapIndexed { i, (pr, msg) ->
            LogEntry(key = "s$i", message = msg, count = if (i >= 6) i else 1, isError = false, priority = pr, isEssential = true)
        }
    }

    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruConnection() = shot("ru/connection", false) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruConnectionDark() = shot("ru/connection-dark", true) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruSettings() = shot("ru/settings", false) { SettingsTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruInfo() = shot("ru/info", false) { InfoTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "ru-w393dp-h852dp-xxhdpi") fun ruLogs() { sampleLogs(false); shot("ru/logs", false) { LogsTab(SettingsStore(LocalContext.current)) } }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enConnection() = shot("en/connection", false) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enConnectionDark() = shot("en/connection-dark", true) { ConnectionTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enSettings() = shot("en/settings", false) { SettingsTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enInfo() = shot("en/info", false) { InfoTab(SettingsStore(LocalContext.current)) }
    @Test @Config(qualifiers = "en-w393dp-h852dp-xxhdpi") fun enLogs() { sampleLogs(true); shot("en/logs", false) { LogsTab(SettingsStore(LocalContext.current)) } }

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
