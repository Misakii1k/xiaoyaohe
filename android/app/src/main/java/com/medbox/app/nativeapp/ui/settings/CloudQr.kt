package com.medbox.app.nativeapp.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.medbox.app.nativeapp.platform.scanner.NativeBarcodeScannerSheet
import com.medbox.app.nativeapp.sync.cloud.CloudApiException
import com.medbox.app.nativeapp.sync.cloud.LoginRequest
import com.medbox.app.nativeapp.sync.cloud.LoginTicket
import com.medbox.app.nativeapp.ui.components.*
import kotlinx.coroutines.*

@Composable
internal fun PairingQr(value: String) {
    val matrix = remember(value) {
        QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 1, 1, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8"))
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(220.dp).testTag("pairing_qr")) {
            drawRect(Color.White)
            val unit = (size.minDimension / matrix.width).toInt().coerceAtLeast(1).toFloat()
            val left = ((size.width - matrix.width * unit) / 2).toInt()
            val top = ((size.height - matrix.height * unit) / 2).toInt()
            for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset(left + x * unit, top + y * unit), Size(unit, unit))
            }
        }
    }
}

@Composable
internal fun CloudQrPanel(viewModel: SettingsViewModel, state: SettingsUiState) {
    val client = viewModel.appContainer.cloudSyncClient
    val scope = rememberCoroutineScope()
    var scan by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf(false) }
    var approval by remember { mutableStateOf<String?>(null) }
    var device by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val loggedIn = state.system.hasCloudSession
    MedboxButton(
        text = if (loggedIn) "扫码授权新设备" else "显示登录码",
        onClick = {
            message = ""
            if (loggedIn) scan = true else show = true
        },
        enabled = !state.busy && !working,
        modifier = Modifier.fillMaxWidth().testTag("cloud_qr_btn"),
        variant = MedboxButtonVariant.Tonal
    )
    if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium)
    if (scan && loggedIn) NativeBarcodeScannerSheet(
        title = "扫描新设备的登录码", qrOnly = true,
        onDismiss = { scan = false },
        onCodeDetected = { raw ->
            scan = false
            try {
                device = LoginRequest.parse(raw).device
                approval = raw
            } catch (_: IllegalArgumentException) {
                message = "登录码无效或已过期，请重新生成"
            }
        }
    )
    approval?.let { code ->
        MedboxConfirmDialog("允许这台设备登录？",
            "设备「$device」将能访问账号 ${state.system.cloudUsername} 的用药数据。请仅授权自己的设备。",
            "确认授权", onDismiss = { approval = null }, onConfirm = {
                approval = null
                working = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { client.approve(code, state.system.cloudUsername) }
                        message = "已授权，请在新设备上查看登录结果"
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { message = loginMessage(e) }
                    finally { working = false }
                }
            })
    }
    if (show && !loggedIn) {
        var ticket by remember { mutableStateOf<LoginTicket?>(null) }
        var expired by remember { mutableStateOf(false) }
        var attempt by remember { mutableIntStateOf(0) }
        MedboxBottomSheet("扫码登录", onDismissRequest = { show = false }) {
            if (expired) {
                Text("登录码已过期")
                MedboxButton("重新生成", onClick = { attempt++ })
            } else {
                ticket?.let { PairingQr(it.qr) }
                Text("用已登录设备打开「账号与云同步」，选择「扫码授权新设备」。登录码两分钟内有效，请勿分享。")
            }
        }
        LaunchedEffect(attempt) {
            expired = false
            ticket = null
            try {
                val current = client.newTicket(state.system.deviceInfo.model)
                ticket = current
                val session = withTimeoutOrNull(120_000L) {
                    var result = withContext(Dispatchers.IO) { client.claim(current) }
                    while (result == null) {
                        delay(1500)
                        result = withContext(Dispatchers.IO) { client.claim(current) }
                    }
                    result
                }
                if (session == null) expired = true else {
                    message = "已登录 ${session.username}"
                    show = false
                    viewModel.refreshSystemStatus()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                show = false
                message = loginMessage(e)
            }
        }
    }
}

private fun loginMessage(error: Exception) = when (error) {
    is CloudApiException -> error.message ?: "登录失败"
    is IllegalArgumentException -> "登录码无效或已过期，请重新生成"
    else -> "无法完成登录，请检查网络后重试"
}
