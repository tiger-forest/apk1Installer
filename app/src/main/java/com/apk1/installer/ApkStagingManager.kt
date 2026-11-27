package com.apk1.installer

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

data class StagedApkInfo(
    val apkFile: File,
    val originalDisplayName: String,
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val fileSizeBytes: Long,
    val icon: Drawable?,
    val installedVersionName: String?
)

object ApkStagingManager {

    private const val STAGING_DIR = "apks"
    private val APK_SUFFIX_REGEX = Regex("\\.apk\\.\\d+$", RegexOption.IGNORE_CASE)
    private val UNSAFE_CHAR_REGEX = Regex("[^a-zA-Z0-9._\\-\\u4e00-\\u9fa5]")

    fun getStagingDir(context: Context): File {
        return File(context.cacheDir, STAGING_DIR).apply { mkdirs() }
    }

    /**
     * Converts filenames like "QQ_app.apk.1" or "app.APK.2" to "QQ_app.apk".
     */
    fun normalizeApkFileName(displayName: String?): String {
        val raw = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: "package.apk"
        val base = when {
            APK_SUFFIX_REGEX.containsMatchIn(raw) -> APK_SUFFIX_REGEX.replace(raw, ".apk")
            raw.lowercase(Locale.ROOT).endsWith(".apk") -> raw
            else -> "$raw.apk"
        }
        val sanitized = UNSAFE_CHAR_REGEX.replace(base, "_")
        return if (sanitized.lowercase(Locale.ROOT).endsWith(".apk")) sanitized else "$sanitized.apk"
    }

    fun isZipMagicValid(file: File): Boolean {
        if (!file.exists() || file.length() < 4L) return false
        val header = ByteArray(4)
        FileInputStream(file).use { input ->
            if (input.read(header) != 4) return false
        }
        return header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() &&
            header[3] == 0x04.toByte()
    }

    fun formatFileSize(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun resolveDisplayName(context: Context, uri: Uri): String {
        if (uri.scheme == "content") {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) {
                            val name = cursor.getString(idx)
                            if (!name.isNullOrBlank()) return name
                        }
                    }
                }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "package.apk.1"
    }

    fun stageAndInspect(context: Context, uri: Uri): Result<StagedApkInfo> {
        return runCatching {
            val displayName = resolveDisplayName(context, uri)
            val normalizedName = normalizeApkFileName(displayName)
            val stagingDir = getStagingDir(context)

            // Keep cache tidy by removing previously staged APKs before copying the new one.
            stagingDir.listFiles()?.forEach { it.delete() }

            val targetFile = File(stagingDir, normalizedName)
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: error("无法打开文件输入流")

            if (!isZipMagicValid(targetFile)) {
                targetFile.delete()
                throw IllegalArgumentException(context.getString(R.string.invalid_apk))
            }

            val pm = context.packageManager
            val archiveInfo = getPackageArchiveInfoCompat(pm, targetFile.absolutePath)
                ?: run {
                    targetFile.delete()
                    throw IllegalArgumentException(context.getString(R.string.invalid_apk))
                }

            val appInfo = archiveInfo.applicationInfo?.apply {
                sourceDir = targetFile.absolutePath
                publicSourceDir = targetFile.absolutePath
            }

            val appName = appInfo?.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() }
                ?: normalizedName.removeSuffix(".apk")
            val icon = appInfo?.loadIcon(pm)
            val versionName = archiveInfo.versionName ?: "未知"
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                archiveInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                archiveInfo.versionCode.toLong()
            }

            val installedVersion = getInstalledVersionName(pm, archiveInfo.packageName)

            StagedApkInfo(
                apkFile = targetFile,
                originalDisplayName = displayName,
                appName = appName,
                packageName = archiveInfo.packageName,
                versionName = versionName,
                versionCode = versionCode,
                fileSizeBytes = targetFile.length(),
                icon = icon,
                installedVersionName = installedVersion
            )
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun getCacheSizeBytes(context: Context): Long {
        val dir = getStagingDir(context)
        return dir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun clearCache(context: Context) {
        getStagingDir(context).listFiles()?.forEach { it.delete() }
    }

    private fun getPackageArchiveInfoCompat(pm: PackageManager, apkPath: String): PackageInfo? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, 0)
        }
    }

    private fun getInstalledVersionName(pm: PackageManager, packageName: String): String? {
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            info.versionName ?: "已安装"
        }.getOrNull()
    }
}
