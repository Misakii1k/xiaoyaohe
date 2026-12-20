package com.medbox.app.nativeapp

import com.medbox.app.nativeapp.data.preferences.NativePreferencesStore
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.platform.power.NativePowerSettings
import com.medbox.app.nativeapp.platform.security.NativeSecurityAndStorageService
import com.medbox.app.nativeapp.ui.settings.SecureAiLlmConfig
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Phase7PlatformAndSecurityUnitTest {

    @Test
    fun oemBrandDetectionMatchesMajorChineseAndGenericDevices() {
        assertEquals("xiaomi", NativePowerSettings.detectOemBrand("Xiaomi", "Redmi"))
        assertEquals("huawei", NativePowerSettings.detectOemBrand("HUAWEI", "HONOR"))
        assertEquals("oppo", NativePowerSettings.detectOemBrand("OnePlus", "OnePlus"))
        assertEquals("oppo", NativePowerSettings.detectOemBrand("realme", "realme"))
        assertEquals("vivo", NativePowerSettings.detectOemBrand("vivo", "iQOO"))
        assertEquals("generic", NativePowerSettings.detectOemBrand("Google", "google"))
    }

    @Test
    fun formatBytesProducesHumanReadableUnits() {
        assertEquals("512 B", NativeSecurityAndStorageService.formatBytes(512L))
        assertEquals("4 KB", NativeSecurityAndStorageService.formatBytes(4096L))
        assertEquals("2.5 MB", NativeSecurityAndStorageService.formatBytes((2.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun secureAiConfigSerializesCleanlyAndDataStoreContainsNoSecretKeys() {
        val cfg = SecureAiLlmConfig(
            provider = "openai",
            baseUrl = "https://api.example.com/v1",
            model = "gpt-4o-mini",
            apiKey = "sk-test-secret-12345"
        )
        val encoded = MedboxJson.encodeToString(cfg)
        val decoded = MedboxJson.decodeFromString<SecureAiLlmConfig>(encoded)
        assertEquals(cfg, decoded)

        // Verify DataStore Keys object declares zero API-key / password / bearer-token fields
        val keyFields = NativePreferencesStore.Keys::class.java.declaredFields.map { it.name.lowercase() }
        assertTrue(keyFields.isNotEmpty())
        assertFalse(keyFields.any { "api_key" in it || "password" in it || "secret" in it || "refresh_token" in it })
    }

    @Test
    fun nativeAppNeverStartsWebViewKeepAliveService() {
        val nativeRoot = File("src/main/java/com/medbox/app/nativeapp")
        assertTrue(nativeRoot.isDirectory)
        val offenders = nativeRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                file.readLines()
                    .filterNot { line ->
                        val t = line.trim()
                        t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
                    }
                    .any { "KeepAliveService" in it }
            }
            .toList()
        assertTrue("Native Kotlin code must not reference KeepAliveService: $offenders", offenders.isEmpty())
    }
}
