package com.medbox.app.nativeapp.migration

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayInputStream

/**
 * Abstraction for exporting legacy v1.4.3 WebView IndexedDB + localStorage into a disk staging store.
 */
interface LegacyDataExporter {
    suspend fun exportToStaging(
        stagingStore: LegacyStagingStore,
        onProgress: (stageLabel: String, fraction: Float) -> Unit
    ): LegacyExportManifest
}

/**
 * Headless, one-shot, read-only WebView exporter anchored strictly on `https://localhost`
 * (matching `capacitor.config.ts` `server.androidScheme = 'https'`).
 *
 * Security & boundary guarantees:
 * - Only serves `assets/legacy-migration/exporter.html` and `exporter.js` under
 *   `https://localhost/__medbox_legacy_migration__/`.
 * - Blocks every external network request and never loads the legacy Web app UI.
 * - Strictly read-only: never deletes, mutates, or upgrades legacy IndexedDB stores.
 * - Safe to remove in a future release once legacy v1.4.3 upgrades are complete.
 */
class LegacyExportBridge(
    private val context: Context,
    private val timeoutMillis: Long = DEFAULT_EXPORT_TIMEOUT_MS
) : LegacyDataExporter {

    @SuppressLint("SetJavaScriptEnabled")
    override suspend fun exportToStaging(
        stagingStore: LegacyStagingStore,
        onProgress: (stageLabel: String, fraction: Float) -> Unit
    ): LegacyExportManifest {
        stagingStore.reset()
        onProgress("正在读取旧版本地药箱数据…", 0.1f)

        val completion = CompletableDeferred<LegacyExportManifest>()
        var webView: WebView? = null
        val mainHandler = Handler(Looper.getMainLooper())

        try {
            withContext(Dispatchers.Main) {
                val wv = WebView(context.applicationContext)
                webView = wv
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    cacheMode = WebSettings.LOAD_NO_CACHE
                    blockNetworkLoads = false
                }

                val jsBridge = object {
                    @JavascriptInterface
                    fun onRecordsBatch(storeName: String, batchJson: String) {
                        runCatching {
                            stagingStore.appendStoreBatch(storeName, batchJson)
                            onProgress("正在读取旧数据（${friendlyStoreName(storeName)}）…", 0.25f)
                        }.onFailure { err ->
                            completion.completeExceptionally(err)
                        }
                    }

                    @JavascriptInterface
                    fun onPhotoChunk(photoId: String, role: String, chunkIndex: Int, base64Chunk: String) {
                        runCatching {
                            stagingStore.appendPhotoChunk(photoId, role, chunkIndex, base64Chunk)
                        }.onFailure { err ->
                            completion.completeExceptionally(err)
                        }
                    }

                    @JavascriptInterface
                    fun onPhotoComplete(metaJson: String) {
                        runCatching {
                            stagingStore.recordPhotoMetadata(metaJson)
                            onProgress("正在校验旧版药盒照片…", 0.45f)
                        }.onFailure { err ->
                            completion.completeExceptionally(err)
                        }
                    }

                    @JavascriptInterface
                    fun onLocalStorageDump(json: String) {
                        runCatching {
                            stagingStore.writeLocalStorageDump(json)
                        }.onFailure { err ->
                            completion.completeExceptionally(err)
                        }
                    }

                    @JavascriptInterface
                    fun onExportFinished(manifestJson: String) {
                        runCatching {
                            val manifest = stagingStore.writeManifest(manifestJson)
                            completion.complete(manifest)
                        }.onFailure { err ->
                            completion.completeExceptionally(err)
                        }
                    }

                    @JavascriptInterface
                    fun onExportError(stage: String, message: String) {
                        completion.completeExceptionally(
                            LegacyMigrationException(
                                stage = stage,
                                userMessage = "读取旧版数据时出现异常，原有数据未改动，请重试。",
                                retryable = true,
                                cause = IllegalStateException("Exporter error at $stage: $message")
                            )
                        )
                    }
                }

                wv.addJavascriptInterface(jsBridge, BRIDGE_OBJECT_NAME)
                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse {
                        val uri = request?.url ?: return blockedResponse()
                        return serveMigrationAssetOrBlock(uri)
                    }
                }
                wv.loadUrl(EXPORTER_URL)
            }

            return withTimeout(timeoutMillis) {
                completion.await()
            }
        } catch (err: LegacyMigrationException) {
            throw err
        } catch (err: Throwable) {
            throw LegacyMigrationException(
                stage = "export_webview",
                userMessage = "读取旧版本地数据超时或受限，您仍可重试或通过备份文件导入。",
                retryable = true,
                cause = err
            )
        } finally {
            mainHandler.post {
                runCatching {
                    webView?.apply {
                        stopLoading()
                        removeJavascriptInterface(BRIDGE_OBJECT_NAME)
                        destroy()
                    }
                }
            }
        }
    }

    private fun serveMigrationAssetOrBlock(uri: Uri): WebResourceResponse {
        val isExpectedOrigin = uri.scheme.equals("https", ignoreCase = true) &&
            uri.host.equals("localhost", ignoreCase = true)
        if (!isExpectedOrigin) return blockedResponse()

        val assetPath = when (uri.path) {
            "$EXPORTER_PATH_PREFIX/exporter.html" -> "legacy-migration/exporter.html" to "text/html"
            "$EXPORTER_PATH_PREFIX/exporter.js" -> "legacy-migration/exporter.js" to "application/javascript"
            else -> return blockedResponse()
        }

        return runCatching {
            val stream = context.assets.open(assetPath.first)
            WebResourceResponse(assetPath.second, "UTF-8", 200, "OK", emptyMap(), stream)
        }.getOrElse { blockedResponse() }
    }

    private fun blockedResponse(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "UTF-8",
            403,
            "Forbidden",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )

    private fun friendlyStoreName(storeName: String): String = when (storeName) {
        "meds" -> "药品清单"
        "rules" -> "提醒计划"
        "logs" -> "服药记录"
        "scheduleRevisions" -> "历史计划"
        "inventoryLogs" -> "库存明细"
        "reminderPeriods" -> "提醒时段"
        "assistantMessages" -> "助手记录"
        "photos" -> "药盒照片"
        "pushStates" -> "提醒状态"
        "syncLanMetadata" -> "局域网同步信息"
        "cloudSyncAccounts" -> "云同步进度"
        else -> "历史归档"
    }

    companion object {
        const val LEGACY_ORIGIN = "https://localhost"
        const val EXPORTER_PATH_PREFIX = "/__medbox_legacy_migration__"
        const val EXPORTER_URL = "$LEGACY_ORIGIN$EXPORTER_PATH_PREFIX/exporter.html"
        private const val BRIDGE_OBJECT_NAME = "MedboxLegacyBridge"
        private const val DEFAULT_EXPORT_TIMEOUT_MS = 60_000L
    }
}
