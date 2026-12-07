package com.amurcanov.tgwsproxy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Обновление внутри приложения: APK из релиза GitHub качается сюда же и
 * отдаётся системному установщику. Ставит пользователь одним нажатием —
 * без браузера и поиска файла в загрузках.
 */
object AppUpdater {
    private const val REPO = "fucksynth/tg-ws-proxy-android"
    private const val TAG = "TgWsProxy"

    sealed interface State {
        data object Idle : State
        data class Downloading(val done: Long, val total: Long) : State
        /** Нужно разрешить установку из этого приложения, потом нажать ещё раз. */
        data object NeedPermission : State
        data object Installing : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    @Volatile
    private var readyFile: File? = null

    fun reset() {
        if (_state.value !is State.Downloading) _state.value = State.Idle
    }

    private fun httpText(url: String): String? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "TGWSProxyAndroid/${BuildConfig.VERSION_NAME}")
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            if (c.responseCode in 200..299) c.inputStream.bufferedReader().use { it.readText() } else null
        } catch (_: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    /** APK под архитектуру телефона: arm64, затем armv7, затем универсальный. */
    private fun pickAsset(assets: JSONArray): Pair<String, Long>? {
        val apks = (0 until assets.length()).map { assets.getJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return null
        val abis = Build.SUPPORTED_ABIS.toList()
        fun find(key: String) = apks.firstOrNull { it.optString("name").contains(key, ignoreCase = true) }
        val chosen = (if ("arm64-v8a" in abis) find("arm64") else null)
            ?: (if ("arm64-v8a" !in abis && abis.any { it.startsWith("armeabi") }) find("armv7") ?: find("armeabi") else null)
            ?: find("universal")
            ?: apks.first()
        return chosen.optString("browser_download_url") to chosen.optLong("size")
    }

    private fun download(context: Context, url: String, dest: File, expected: Long) {
        var c: HttpURLConnection? = null
        try {
            c = URL(url).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "TGWSProxyAndroid/${BuildConfig.VERSION_NAME}")
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            if (c.responseCode !in 200..299) throw IOException(context.getString(R.string.upd_err_server, c.responseCode))
            val total = c.contentLengthLong.takeIf { it > 0 } ?: expected
            var done = 0L
            var last = 0L
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (done - last > 128 * 1024) {
                            last = done
                            _state.value = State.Downloading(done, total)
                        }
                    }
                }
            }
            if (total > 0 && done < total) throw IOException(context.getString(R.string.upd_err_partial))
        } finally {
            c?.disconnect()
        }
    }

    /** Скачивает APK релиза и открывает установщик. */
    suspend fun update(context: Context, release: AppReleaseInfo) = withContext(Dispatchers.IO) {
        if (_state.value is State.Downloading) return@withContext
        val ctx = context.applicationContext
        try {
            _state.value = State.Downloading(0, 0)
            val tag = release.versionTag
            val json = httpText("https://api.github.com/repos/$REPO/releases/tags/$tag")
                ?: httpText("https://api.github.com/repos/$REPO/releases/tags/${tag.removePrefix("v")}")
                ?: httpText("https://api.github.com/repos/$REPO/releases/latest")
                ?: throw IOException(context.getString(R.string.upd_err_github))
            val (url, size) = pickAsset(JSONObject(json).optJSONArray("assets") ?: JSONArray())
                ?: throw IOException(context.getString(R.string.upd_err_no_apk))
            val dir = File(ctx.cacheDir, "update").apply {
                mkdirs()
                listFiles()?.forEach { it.delete() }
            }
            val file = File(dir, "tgwsproxy-$tag.apk")
            Log.i(TAG, "Update: downloading $tag (${size / 1024} KB)")
            download(context, url, file, size)
            val info = ctx.packageManager.getPackageArchiveInfo(file.path, 0)
                ?: throw IOException(context.getString(R.string.upd_err_broken))
            if (info.packageName != ctx.packageName) throw IOException(context.getString(R.string.upd_err_package))
            readyFile = file
            Log.i(TAG, "Update: $tag downloaded, opening the installer")
            withContext(Dispatchers.Main) { install(ctx) }
        } catch (e: Exception) {
            Log.w(TAG, "[WARN] Update failed: ${e.message}")
            _state.value = State.Failed(e.message ?: e.toString())
        }
    }

    /** Открывает установщик для скачанного файла (или просит разрешение). */
    fun install(context: Context) {
        val file = readyFile ?: run {
            _state.value = State.Failed(context.getString(R.string.upd_err_no_file))
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            _state.value = State.NeedPermission
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".logs", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        _state.value = State.Installing
        runCatching { context.startActivity(intent) }
            .onFailure { _state.value = State.Failed(context.getString(R.string.upd_err_installer, it.message ?: "")) }
    }
}
