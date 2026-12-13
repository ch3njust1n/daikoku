package com.budgetpilot.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.budgetpilot.app.BuildConfig
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class OtaReleaseInfo(
    val available: Boolean,
    val versionCode: Int,
    val versionName: String,
    val sha256: String,
    val sizeBytes: Long,
    val builtAt: String,
    val releaseNotes: String,
    val isUpdateAvailable: Boolean,
)

object OtaUpdater {

    val installedVersionCode: Int get() = BuildConfig.VERSION_CODE
    val installedVersionName: String get() = BuildConfig.VERSION_NAME

    fun checkLatest(settings: AppSettings): OtaReleaseInfo? {
        if (settings.cdcServerUrl.isBlank()) return null
        val res = ServerClient.request(
            settings = settings,
            pathWithQuery = "/api/ota/latest",
            method = "GET",
            connectTimeoutMs = 5_000,
            readTimeoutMs = 8_000,
        )
        if (!res.isSuccess) return null
        val obj = JSONObject(res.body)
        if (!obj.optBoolean("available", false)) {
            return OtaReleaseInfo(
                available = false,
                versionCode = installedVersionCode,
                versionName = installedVersionName,
                sha256 = "",
                sizeBytes = 0L,
                builtAt = "",
                releaseNotes = "",
                isUpdateAvailable = false,
            )
        }
        val code = obj.optInt("version_code", 0)
        val name = obj.optString("version_name", "").ifBlank { "1.0.$code" }
        return OtaReleaseInfo(
            available = true,
            versionCode = code,
            versionName = name,
            sha256 = obj.optString("sha256", "").trim().lowercase(),
            sizeBytes = obj.optLong("size_bytes", 0L),
            builtAt = obj.optString("built_at", ""),
            releaseNotes = obj.optString("release_notes", ""),
            isUpdateAvailable = code > installedVersionCode,
        )
    }

    fun needsInstallPermission(context: Context): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun downloadAndVerify(
        context: Context,
        settings: AppSettings,
        info: OtaReleaseInfo,
        onProgress: (Float) -> Unit,
    ): File {
        val candidates = ServerClient.candidateBaseUrls(settings.cdcServerUrl)
        if (candidates.isEmpty()) throw IOException("Server URL not configured")

        val otaDir = File(context.cacheDir, "ota").apply { mkdirs() }
        val tmpFile = File(otaDir, "daikoku-update.tmp")
        val finalFile = File(otaDir, "daikoku-update.apk")
        val token = settings.cdcToken.trim()
        var lastError: Exception? = null

        for (base in candidates) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("$base/api/ota/apk").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 30_000
                    useCaches = false
                    setRequestProperty("Connection", "close")
                    if (token.isNotBlank()) {
                        setRequestProperty("X-Webhook-Token", token)
                    }
                }
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IOException("Server returned HTTP $code")
                }
                val expectedLen = conn.contentLengthLong.takeIf { it > 0L } ?: info.sizeBytes.coerceAtLeast(1L)
                val digest = MessageDigest.getInstance("SHA-256")
                var totalRead = 0L
                val buf = ByteArray(32 * 1024)

                conn.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            totalRead += n
                            onProgress((totalRead.toFloat() / expectedLen.toFloat()).coerceIn(0f, 1f))
                        }
                        output.flush()
                    }
                }

                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (info.sha256.isNotBlank() && !actualSha.equals(info.sha256, ignoreCase = true)) {
                    tmpFile.delete()
                    throw IOException("APK checksum mismatch — download corrupted, please retry.")
                }

                if (finalFile.exists()) finalFile.delete()
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(1f)
                return finalFile
            } catch (e: Exception) {
                lastError = e
                tmpFile.delete()
            } finally {
                runCatching { conn?.disconnect() }
            }
        }
        throw lastError ?: IOException("Failed to download OTA update")
    }

    fun launchApkInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
