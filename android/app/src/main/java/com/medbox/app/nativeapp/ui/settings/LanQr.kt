package com.medbox.app.nativeapp.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.medbox.app.nativeapp.platform.scanner.NativeBarcodeScannerSheet
import com.medbox.app.nativeapp.sync.lan.LanInvitation
import com.medbox.app.nativeapp.ui.components.*
import kotlinx.coroutines.*
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.UUID

@Composable
internal fun LanQrPanel(viewModel: SettingsViewModel) {
    val app = viewModel.appContainer
    val manager = app.lanSyncManager
    val scope = rememberCoroutineScope()
    var scan by remember { mutableStateOf(false) }
    var invite by remember { mutableStateOf<LanInvitation?>(null) }
    var qr by remember { mutableStateOf<LanInvitation?>(null) }
    var result by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var request by remember { mutableStateOf<Pair<String, CompletableDeferred<Boolean>>?>(null) }

    fun begin(join: LanInvitation?) {
        if (job != null) return
        result = "正在连接…"
        job = scope.launch {
            // Close blocking sockets on cancellation, including when the screen is removed.
            val sockets = mutableListOf<Closeable>()
            val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally {
                    synchronized(sockets) { sockets.forEach { runCatching { it.close() } } }
                }
            }
            fun track(socket: Closeable) {
                synchronized(sockets) {
                    if (closer.isActive) sockets.add(socket) else socket.close()
                }
            }
            try {
                val prefs = app.preferencesStore.snapshot()
                val id = prefs.lanDeviceId.ifBlank { UUID.randomUUID().toString() }
                val name = prefs.lanDeviceName.ifBlank { android.os.Build.MODEL }.take(32)
                val inventory = prefs.lanSyncExtraInventory
                val summary = withContext(Dispatchers.IO) {
                    if (join != null) {
                        val code = LanInvitation.parse(join.wire)
                        manager.syncWithPeerTcp(code.host, code.port, code.session, code.secret,
                            id, name, inventory && code.inventory, ::track)
                    } else {
                        val host = manager.getLocalPrivateIpv4() ?: error("offline")
                        ServerSocket(0, 1, InetAddress.getByName(host)).use { server ->
                            track(server)
                            server.soTimeout = LanInvitation.LIFE.toInt()
                            val code = LanInvitation.create(host, server.localPort, inventory)
                            withContext(Dispatchers.Main) { qr = code }
                            manager.acceptSingleHostSync(server, code.session, code.secret, id, name,
                                inventory, ::track) { peer ->
                                require(System.currentTimeMillis() < code.expires)
                                val consent = CompletableDeferred<Boolean>()
                                withContext(Dispatchers.Main) {
                                    qr = null
                                    request = peer.take(32) to consent
                                }
                                val agreed = withTimeoutOrNull(60_000) { consent.await() }
                                if (agreed != true) error("declined")
                            }
                        }
                    }
                }
                result = summary.message()
            } catch (e: CancellationException) {
                result = "已停止连接"
                throw e
            } catch (e: Exception) {
                result = when {
                    e.message == "offline" -> "请先连接局域网 Wi-Fi"
                    e.message == "declined" -> "未确认同步"
                    e is SocketTimeoutException -> "等待超时，请重新生成同步码"
                    else -> "连接中断或同步码已过期，请确认两台设备连接同一 Wi-Fi 后重试"
                }
            } finally {
                closer.cancel()
                qr = null
                request = null
                // A dropped acknowledgement can occur after the local transaction committed.
                withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { app.alarmScheduler.reconcileFromDatabase() }
                        .onFailure { result += "。请检查提醒权限" }
                }
                job = null
            }
        }
    }

    Text("同一 Wi-Fi 下逐条合并，以最新修改为准。库存需双方开启。", style = MaterialTheme.typography.bodySmall)
    MedboxButton("生成同步码", { begin(null) }, Modifier.fillMaxWidth().testTag("lan_qr_host"), enabled = job == null)
    MedboxButton("扫码同步", { scan = true }, Modifier.fillMaxWidth().testTag("lan_qr_scan"),
        variant = MedboxButtonVariant.Tonal, enabled = job == null)
    val (enter, exit) = com.medbox.app.nativeapp.ui.theme.medboxRiseTransitions()
    androidx.compose.animation.AnimatedVisibility(visible = result.isNotBlank(), enter = enter, exit = exit) {
        Text(result, style = MaterialTheme.typography.bodyMedium)
    }
    if (job != null && qr == null && request == null) {
        MedboxButton("停止连接", { job?.cancel() }, variant = MedboxButtonVariant.Outlined)
    }
    if (scan) NativeBarcodeScannerSheet(title = "扫描另一台设备的同步码", qrOnly = true,
        onDismiss = { scan = false }, onCodeDetected = { raw ->
            scan = false
            invite = runCatching { LanInvitation.parse(raw) }.getOrNull()
            if (invite == null) result = if (raw.startsWith("medbox-lan://join?v=1&")) {
                "这是旧版同步码，请在两台设备上使用原生版"
            } else "同步码无效或已过期，请重新生成"
        })
    invite?.let { code ->
        MedboxConfirmDialog("与 ${code.host} 同步？", "将向对方发送本机用药数据，双方合并记录。请确认对方是可信设备。", "确认同步",
            onConfirm = { invite = null; begin(code) }, onDismiss = { invite = null })
    }
    qr?.let { code ->
        MedboxBottomSheet("一次性同步码", onDismissRequest = { job?.cancel() }) {
            PairingQr(code.wire)
            Text("请用另一台设备选择「扫码同步」。两分钟内有效，仅向可信设备展示。")
        }
    }
    request?.let { (peer, consent) ->
        MedboxConfirmDialog("与「$peer」同步？", "两台设备将合并用药记录，同一条记录以较新的修改为准。", "确认同步",
            onConfirm = { request = null; consent.complete(true) },
            onDismiss = { request = null; consent.complete(false) })
    }
}
