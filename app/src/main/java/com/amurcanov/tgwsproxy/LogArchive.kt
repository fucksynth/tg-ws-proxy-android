package com.amurcanov.tgwsproxy

import android.app.ActivityManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.telephony.TelephonyManager
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Полный журнал приложения на диске и выгрузка его архивом.
 *
 * Пока процесс жив, весь его logcat (ядро прокси со всеми отладочными
 * строками, проверки воркера и способов обхода, Kotlin, падения) пишется в
 * files/logs/app.log; при 3 МБ файл уходит в app.1.log. Экран журнала
 * показывает только последние строки, а здесь — всё.
 */
object LogArchive {
    private const val MAX_BYTES = 3L * 1024 * 1024
    private const val AUTHORITY_SUFFIX = ".logs"

    @Volatile
    private var started = false

    private fun logDir(ctx: Context) = File(ctx.filesDir, "logs").apply { mkdirs() }

    /** Запускает запись журнала в файл (один раз на процесс). */
    fun start(context: Context) {
        synchronized(this) {
            if (started) return
            started = true
        }
        val app = context.applicationContext
        Thread({ record(app) }, "log-archive").apply {
            isDaemon = true
            start()
        }
    }

    private fun stamp(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())

    private fun record(ctx: Context) {
        val pid = android.os.Process.myPid()
        var first = true
        while (true) {
            try {
                // Первый запуск забирает и то, что уже было в буфере с начала
                // процесса; при перезапуске logcat — только новое.
                val cmd = mutableListOf("logcat", "-v", "threadtime", "--pid", pid.toString())
                if (!first) cmd += listOf("-T", "1")
                val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
                val file = File(logDir(ctx), "app.log")
                var out = FileOutputStream(file, true).bufferedWriter()
                var size = file.length()
                if (first) {
                    val head = "\n===== запуск процесса ${stamp()} pid=$pid версия ${BuildConfig.VERSION_NAME} =====\n"
                    out.write(head)
                    out.flush()
                    size += head.length
                }
                first = false
                p.inputStream.bufferedReader().use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        out.write(line)
                        out.newLine()
                        out.flush()
                        size += line.length + 1
                        if (size > MAX_BYTES) {
                            out.close()
                            val old = File(logDir(ctx), "app.1.log")
                            old.delete()
                            file.renameTo(old)
                            out = FileOutputStream(file, false).bufferedWriter()
                            size = 0
                        }
                    }
                }
                out.close()
                p.destroy()
            } catch (_: Throwable) {
            }
            try {
                Thread.sleep(3000)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun run(vararg cmd: String): String = try {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text
    } catch (t: Throwable) {
        "не удалось: $t"
    }

    private fun deviceInfo(ctx: Context): String = buildString {
        val pm = ctx.packageManager
        val pi = runCatching { pm.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        appendLine("Собрано: ${stamp()} (${TimeZone.getDefault().id})")
        appendLine("Приложение: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), установлено ${pi?.firstInstallTime?.let { Date(it) }}, обновлено ${pi?.lastUpdateTime?.let { Date(it) }}")
        appendLine("Устройство: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
        appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), сборка ${Build.DISPLAY}")
        appendLine("ABI: ${Build.SUPPORTED_ABIS.joinToString()}")
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val net = when {
            caps == null -> "нет сети"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "мобильная"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "другая"
        }
        appendLine("Сеть: $net")
        val tm = ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        runCatching { tm?.networkOperatorName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?.let { appendLine("Оператор: $it") }
        val power = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        appendLine("Без ограничения батареи: ${power?.isIgnoringBatteryOptimizations(ctx.packageName)}")
        appendLine("Экономия энергии: ${power?.isPowerSaveMode}")
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        appendLine("Фоновая работа ограничена: ${runCatching { am?.isBackgroundRestricted }.getOrNull()}")
        appendLine("Прокси запущен: ${ProxyService.isVerifiedRunning.value}")
    }

    private fun ZipOutputStream.text(name: String, body: String, mask: LogMask) {
        putNextEntry(ZipEntry(name))
        write(mask.mask(body).toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    /** Файл построчно: журнал бывает до 3 МБ. */
    private fun ZipOutputStream.file(name: String, f: File, mask: LogMask) {
        if (!f.isFile) return
        putNextEntry(ZipEntry(name))
        f.useLines { lines -> lines.forEach { write((mask.mask(it) + "\n").toByteArray(Charsets.UTF_8)) } }
        closeEntry()
    }

    /** Собирает архив. Вызывать не из главного потока. */
    suspend fun buildZip(context: Context): File {
        val ctx = context.applicationContext
        start(ctx)
        val pid = android.os.Process.myPid()
        val dir = File(ctx.cacheDir, "share").apply {
            mkdirs()
            listFiles()?.forEach { it.delete() }
        }
        val name = "tgwsproxy-logs-" +
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".zip"
        val zip = File(dir, name)
        // Без настроек не узнать, что прятать, — тогда архив лучше не собирать.
        val mask = SettingsStore(ctx).logMask()
        val settings = runCatching { SettingsStore(ctx).dumpForLogs() }.getOrElse { "не удалось: $it" }
        val stats = runCatching { NativeProxy.getStats() }.getOrNull() ?: "нет"
        ZipOutputStream(FileOutputStream(zip)).use { z ->
            z.text("device.txt", deviceInfo(ctx), mask)
            z.text("settings.txt", settings, mask)
            z.text("stats.json", stats, mask)
            z.file("app.1.log", File(logDir(ctx), "app.1.log"), mask)
            z.file("app.log", File(logDir(ctx), "app.log"), mask)
            // Свежий буфер целиком — на случай, если запись в файл не успела.
            z.text("logcat-now.txt", run("logcat", "-d", "-v", "threadtime", "--pid", pid.toString()), mask)
            z.text("logcat-crash.txt", run("logcat", "-d", "-b", "crash", "-v", "threadtime"), mask)
            // Что запомнил обход: способы, найденные IP Cloudflare.
            ctx.cacheDir.listFiles()
                ?.filter { it.isFile && it.name.endsWith(".txt") && it.length() < 512 * 1024 }
                ?.forEach { z.file("dpi/${it.name}", it, mask) }
        }
        return zip
    }

    /** Открывает системное «Поделиться» с архивом (Диск, почта, мессенджеры). */
    fun share(context: Context, zip: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, zip)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, zip.name)
            clipData = ClipData.newRawUri(zip.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, context.getString(R.string.logs_share_title))
        if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }
}
