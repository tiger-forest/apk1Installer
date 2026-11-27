package com.apk1.installer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ApkStagingManagerTest {

    @Test
    fun normalizeApkFileName_stripsNumericSuffix() {
        assertEquals("WeChat.apk", ApkStagingManager.normalizeApkFileName("WeChat.apk.1"))
        assertEquals("app_release.apk", ApkStagingManager.normalizeApkFileName("app_release.APK.2"))
        assertEquals("my-app.apk", ApkStagingManager.normalizeApkFileName("my-app.apk"))
        assertEquals("unknown.apk", ApkStagingManager.normalizeApkFileName("unknown"))
        assertEquals("package.apk", ApkStagingManager.normalizeApkFileName(null))
    }

    @Test
    fun formatFileSize_formatsHumanReadableUnits() {
        assertEquals("512 B", ApkStagingManager.formatFileSize(512))
        assertEquals("2.0 KB", ApkStagingManager.formatFileSize(2048))
        assertEquals("1.5 MB", ApkStagingManager.formatFileSize((1.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun isZipMagicValid_checksPkHeader() {
        val valid = File.createTempFile("valid", ".apk").apply {
            writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00))
            deleteOnExit()
        }
        val invalid = File.createTempFile("invalid", ".apk").apply {
            writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x03))
            deleteOnExit()
        }
        assertTrue(ApkStagingManager.isZipMagicValid(valid))
        assertFalse(ApkStagingManager.isZipMagicValid(invalid))
    }
}
