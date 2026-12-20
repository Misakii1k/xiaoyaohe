package com.medbox.app.nativeapp

import com.medbox.app.lansync.ApkIntegrity
import com.medbox.app.lansync.ResumableHttpDownloader
import com.medbox.app.nativeapp.update.ApkPackageVerifier
import com.medbox.app.nativeapp.update.AppReleaseManifest
import com.medbox.app.nativeapp.update.NativeAppUpdater
import com.medbox.app.nativeapp.update.VerifiedApkInfo
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class Phase9UpdateAndZeroWebTest {

    @Test
    fun nativeUpdaterChecksManifestDownloadsViaRangeAndVerifiesSha256() = runBlocking {
        val fakeApkPayload = ByteArray(320 * 1024) { ((it * 31 + 17) and 0xFF).toByte() }
        val expectedSha256 = ApkIntegrity.sha256Hex(fakeApkPayload)
        val rangeRequests = AtomicInteger(0)

        val server = RangeTestHttpServer(
            manifestProvider = { port ->
                """
                {
                  "version": "1.5.0",
                  "versionCode": 120,
                  "releaseDate": "2026-12-20",
                  "updateScope": "native",
                  "downloadUrl": "/api/download?tag=v1.5.0",
                  "fileSize": ${fakeApkPayload.size},
                  "sha256": "$expectedSha256",
                  "releaseNotes": "1. 全新原生界面，更流畅省电。"
                }
                """.trimIndent()
            },
            apkPayload = fakeApkPayload,
            rangeCounter = rangeRequests
        )

        val cacheDir = Files.createTempDirectory("medbox_p9_upd").toFile()
        try {
            val updater = NativeAppUpdater(
                cacheDir = cacheDir,
                currentVersionName = "1.4.3",
                currentVersionCode = 111,
                baseOrigin = "http://127.0.0.1:${server.port}",
                packageVerifier = object : ApkPackageVerifier {
                    override fun verifyPackageArchive(apkFile: File, expectedVersionCode: Int?): VerifiedApkInfo {
                        assertEquals(120, expectedVersionCode)
                        return VerifiedApkInfo(
                            file = apkFile,
                            packageName = "com.medbox.app",
                            versionCode = 120L,
                            versionName = "1.5.0",
                            sha256 = ApkIntegrity.sha256File(apkFile)
                        )
                    }
                },
                allowLoopbackForTests = true,
                downloaderFactory = {
                    ResumableHttpDownloader(2, 50L, 5_000, 5_000, 4, 64L * 1024L)
                }
            )

            val check = updater.checkForUpdates()
            assertTrue(check.hasUpdate)
            val latest = check.latest!!
            assertEquals("1.5.0", latest.version)
            assertEquals(120, latest.versionCode)

            val verified = updater.downloadAndVerifyApk(latest)
            assertEquals(expectedSha256, verified.sha256)
            assertEquals(fakeApkPayload.size.toLong(), verified.file.length())
            assertTrue("Multi-thread Range requests must be exercised", rangeRequests.get() >= 2)
            assertEquals(100, updater.progress.value.percent)
        } finally {
            server.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun nativeUpdaterBlocksTamperedSha256AndDeletesBadApk() = runBlocking {
        val tamperedPayload = ByteArray(16 * 1024) { 0x42 }
        val wrongHash = "0".repeat(64)

        val server = RangeTestHttpServer(
            manifestProvider = { _ ->
                """{"version":"1.5.0","versionCode":120,"downloadUrl":"/api/download?tag=v1.5.0","sha256":"$wrongHash","releaseNotes":"test"}"""
            },
            apkPayload = tamperedPayload,
            rangeCounter = AtomicInteger(0)
        )

        val cacheDir = Files.createTempDirectory("medbox_p9_bad").toFile()
        var packageVerifierCalled = false
        try {
            val updater = NativeAppUpdater(
                cacheDir = cacheDir,
                currentVersionName = "1.4.3",
                currentVersionCode = 111,
                baseOrigin = "http://127.0.0.1:${server.port}",
                packageVerifier = object : ApkPackageVerifier {
                    override fun verifyPackageArchive(apkFile: File, expectedVersionCode: Int?): VerifiedApkInfo {
                        packageVerifierCalled = true
                        error("Should never reach package verification when SHA-256 fails")
                    }
                },
                allowLoopbackForTests = true
            )
            val manifest = AppReleaseManifest(
                version = "1.5.0",
                versionCode = 120,
                releaseDate = "2026-12-20",
                downloadUrl = "/api/download?tag=v1.5.0",
                fileSize = tamperedPayload.size.toLong(),
                sha256 = wrongHash,
                releaseNotes = "test"
            )
            try {
                updater.downloadAndVerifyApk(manifest)
                fail("Tampered SHA-256 must throw SecurityException")
            } catch (sec: SecurityException) {
                assertTrue(sec.message!!.contains("SHA-256"))
            }
            assertFalse("Package verifier must not be invoked after SHA-256 mismatch", packageVerifierCalled)
            val leftovers = cacheDir.listFiles().orEmpty().filter { it.name.endsWith(".apk") || it.name.endsWith(".part") }
            assertTrue("Tampered APK and partial files must be deleted immediately", leftovers.isEmpty())
        } finally {
            server.close()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun productionUpdaterEnforcesHttpsAndOfficialHostAllowlist() {
        val cacheDir = Files.createTempDirectory("medbox_p9_host").toFile()
        try {
            val updater = NativeAppUpdater(
                cacheDir = cacheDir,
                packageVerifier = object : ApkPackageVerifier {
                    override fun verifyPackageArchive(apkFile: File, expectedVersionCode: Int?): VerifiedApkInfo =
                        error("Unused")
                },
                allowLoopbackForTests = false
            )
            // Official HTTPS host passes
            updater.validateTrustedDownloadUrl("https://xiaoyaohe.pages.dev/api/download?tag=v1.5.0")

            // Cleartext HTTP rejected
            try {
                updater.validateTrustedDownloadUrl("http://xiaoyaohe.pages.dev/api/download?tag=v1.5.0")
                fail("Cleartext HTTP must be rejected in production")
            } catch (_: SecurityException) {
                // Expected
            }

            // Untrusted third-party host rejected
            try {
                updater.validateTrustedDownloadUrl("https://evil.example.com/xiaoyaohe.apk")
                fail("Untrusted host must be rejected")
            } catch (_: SecurityException) {
                // Expected
            }
        } finally {
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun zeroWebRuntimeAndZeroCapacitorStaticAudit() {
        val appDir = locateAndroidAppDir()
        val mainSrcDir = File(appDir, "src/main/java")
        val allSources = mainSrcDir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        assertTrue("Expected native source files", allSources.size >= 40)

        val forbiddenTokens = listOf(
            "com.getcapacitor",
            "com.capacitorjs",
            "com.kyant.backdrop",
            "com.kyant.shapes",
            "KeepAliveService",
            "BridgeActivity"
        )
        for (file in allSources) {
            val text = file.readText(Charsets.UTF_8)
            for (token in forbiddenTokens) {
                assertFalse("Forbidden decommissioned dependency '$token' found in ${file.name}", text.contains(token))
            }
            if (text.contains("android.webkit.WebView")) {
                assertEquals(
                    "Only LegacyExportBridge.kt may reference android.webkit.WebView for one-shot v1.4.3 migration",
                    "LegacyExportBridge.kt",
                    file.name
                )
            }
        }

        // Verify assets/public web app bundle is completely gone
        assertFalse("assets/public web bundle must NOT exist in pure native app", File(appDir, "src/main/assets/public").exists())
        assertFalse("capacitor.config.json must NOT exist", File(appDir, "src/main/assets/capacitor.config.json").exists())

        // Verify AndroidManifest launcher cutover & no KeepAliveService
        val manifest = File(appDir, "src/main/AndroidManifest.xml").readText(Charsets.UTF_8)
        assertTrue("Launcher must be .nativeapp.MainActivity", manifest.contains("android:name=\".nativeapp.MainActivity\""))
        assertFalse("KeepAliveService must not remain in AndroidManifest", manifest.contains("KeepAliveService"))

        // Verify Gradle build files contain zero Capacitor/Cordova/backdrop
        val appGradle = File(appDir, "build.gradle").readText(Charsets.UTF_8)
        assertFalse(appGradle.contains("capacitor"))
        assertFalse(appGradle.contains("backdrop"))
        val settingsGradle = File(appDir.parentFile, "settings.gradle").readText(Charsets.UTF_8)
        assertFalse(settingsGradle.contains("capacitor"))
    }

    private fun locateAndroidAppDir(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return listOf(cwd, File(cwd, "app"), File(cwd, "android/app"))
            .first { File(it, "src/main/AndroidManifest.xml").isFile }
    }

    private class RangeTestHttpServer(
        private val manifestProvider: (Int) -> String,
        private val apkPayload: ByteArray,
        private val rangeCounter: AtomicInteger
    ) : AutoCloseable {
        private val socket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val pool = Executors.newCachedThreadPool()
        val port: Int = socket.localPort

        init {
            pool.submit {
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    pool.submit {
                        client.use { s ->
                            val input = BufferedInputStream(s.getInputStream())
                            val headerBytes = ByteArrayOutputStream()
                            var matched = 0
                            while (matched < 4) {
                                val b = input.read()
                                if (b == -1) return@use
                                headerBytes.write(b)
                                matched = when {
                                    (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                                    (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                                    b == '\r'.code -> 1
                                    else -> 0
                                }
                            }
                            val lines = headerBytes.toString("ISO-8859-1").split("\r\n").filter { it.isNotEmpty() }
                            val parts = lines.firstOrNull()?.split(" ") ?: return@use
                            val method = parts.getOrNull(0) ?: "GET"
                            val path = parts.getOrNull(1) ?: "/"
                            val headers = lines.drop(1).mapNotNull { l ->
                                val idx = l.indexOf(':')
                                if (idx > 0) l.substring(0, idx).trim().lowercase() to l.substring(idx + 1).trim() else null
                            }.toMap()
                            val out = s.getOutputStream()

                            when {
                                path.startsWith("/version.json") -> {
                                    val body = manifestProvider(port).toByteArray(Charsets.UTF_8)
                                    val head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                                    out.write(head.toByteArray(Charsets.ISO_8859_1))
                                    out.write(body)
                                }
                                path.startsWith("/api/download") -> {
                                    if (method == "HEAD") {
                                        val head = "HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\nETag: \"v150\"\r\nContent-Length: ${apkPayload.size}\r\nConnection: close\r\n\r\n"
                                        out.write(head.toByteArray(Charsets.ISO_8859_1))
                                    } else {
                                        val rangeHdr = headers["range"]
                                        if (rangeHdr != null && rangeHdr.startsWith("bytes=")) {
                                            rangeCounter.incrementAndGet()
                                            val spec = rangeHdr.removePrefix("bytes=").split("-")
                                            val start = spec[0].toInt()
                                            val end = spec.getOrNull(1)?.takeIf { it.isNotEmpty() }?.toInt() ?: (apkPayload.size - 1)
                                            val slice = apkPayload.copyOfRange(start, end + 1)
                                            val head = "HTTP/1.1 206 Partial Content\r\nAccept-Ranges: bytes\r\nETag: \"v150\"\r\nContent-Range: bytes $start-$end/${apkPayload.size}\r\nContent-Length: ${slice.size}\r\nConnection: close\r\n\r\n"
                                            out.write(head.toByteArray(Charsets.ISO_8859_1))
                                            out.write(slice)
                                        } else {
                                            val head = "HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\nContent-Length: ${apkPayload.size}\r\nConnection: close\r\n\r\n"
                                            out.write(head.toByteArray(Charsets.ISO_8859_1))
                                            out.write(apkPayload)
                                        }
                                    }
                                }
                                else -> {
                                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                                }
                            }
                            out.flush()
                        }
                    }
                }
            }
        }

        override fun close() {
            runCatching { socket.close() }
            pool.shutdownNow()
        }
    }
}
