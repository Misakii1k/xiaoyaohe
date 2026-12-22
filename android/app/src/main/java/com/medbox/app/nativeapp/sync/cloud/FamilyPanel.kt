package com.medbox.app.nativeapp.sync.cloud

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.ui.components.*
import kotlinx.coroutines.*

/** Shares are scoped server snapshots. They are never imported into the local medicine database. */
@Composable
fun FamilyPanel() {
    var open by remember { mutableStateOf(false) }
    MedboxButton("查看家人", { open = true }, Modifier.fillMaxWidth(), variant = MedboxButtonVariant.Tonal)
    if (!open) return
    val app = NativeAppContainer.getInstance(LocalContext.current)
    val family = remember(app) { FamilyAccess(app) }
    val scope = rememberCoroutineScope()
    var roster by remember { mutableStateOf(FamilyRoster()) }
    var active by remember { mutableStateOf<Relative?>(null) }
    var card by remember { mutableStateOf<FamilyCard?>(null) }
    var input by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf<Pair<String, suspend () -> String>?>(null) }
    fun request(task: suspend () -> String) {
        if (busy) return
        busy = true
        notice = ""
        card = null
        scope.launch {
            try {
                val message = withContext(Dispatchers.IO) { task() }
                roster = withContext(Dispatchers.IO) { family.load() }
                val peer = active?.let { before -> roster.peers.find { it == before } }
                active = peer
                if (peer != null) card = withContext(Dispatchers.IO) { family.view(peer) }
                notice = message
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                roster = FamilyRoster()
                active = null
                notice = if (e is CloudApiException) e.message ?: "请重试" else "暂时无法核对，请刷新"
            } finally { busy = false }
        }
    }
    LaunchedEffect(family) {
        request { "" }
        CloudAutoSync.familyUpdates.collect { request { "" } }
    }
    MedboxBottomSheet("家庭药箱", onDismissRequest = { open = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (notice.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer {
                Text(notice, color = MaterialTheme.colorScheme.primary)
            }
            val peer = active
            if (peer != null) {
                Text(peer.title, style = MaterialTheme.typography.titleMedium)
                MedboxButton("返回成员", { active = null; card = null; notice = "" }, enabled = !busy,
                    variant = MedboxButtonVariant.Outlined)
                val snapshot = card
                if (snapshot != null) {
                    Text(snapshot.day, style = MaterialTheme.typography.labelMedium)
                    snapshot.meds.forEach { med ->
                        Text(med.name, style = MaterialTheme.typography.titleSmall)
                        Text(listOf(med.dose, med.stock, med.expiry).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall)
                        med.items.forEach { dose ->
                            val label = listOf(dose.time, dose.dose, dose.status).filter { it.isNotBlank() }.joinToString(" · ")
                            if (peer.canRequest && dose.state == "pending" && snapshot.day == java.time.LocalDate.now().toString()) {
                                MedboxButton("$label · 代打卡", {
                                    confirm = "向 ${peer.username} 发起 ${med.name} ${dose.time} 代打卡？需本人确认。" to
                                        suspend { family.request(peer, dose.id) }
                                }, enabled = !busy, variant = MedboxButtonVariant.Tonal)
                            } else Text(label)
                        }
                    }
                } else if (!busy) Text("未收到分享")
                MedboxButton("分享今日药箱", {
                    confirm = "将今天的药品、剂量、库存、有效期和服药记录分享给 ${peer.username}？" to
                        suspend { family.share(peer) }
                }, enabled = !busy)
                MedboxButton("停止分享", {
                    confirm = "停止向 ${peer.username} 分享？" to suspend { family.unshare(peer) }
                }, enabled = !busy, variant = MedboxButtonVariant.Outlined)
                if (peer.isOwner) {
                    val label = if (peer.mayAssist) "取消代打卡授权" else "允许发起代打卡"
                    MedboxButton(label, {
                        confirm = "${peer.username} · $label？" to suspend { family.grant(peer) }
                    }, enabled = !busy, variant = MedboxButtonVariant.Tonal)
                }
            } else {
                roster.pending.forEach { row ->
                    MedboxButton("${row.peer.username} · ${row.label}", {
                        confirm = "已服用 ${row.label}？确认后记入我的药箱。" to suspend { family.accept(row) }
                    }, enabled = !busy, variant = MedboxButtonVariant.Tonal)
                }
                roster.peers.forEach { member ->
                    MedboxButton(member.title, {
                        active = member
                        request { "" }
                    }, Modifier.fillMaxWidth(), enabled = !busy, variant = MedboxButtonVariant.Tonal)
                }
                roster.invitations.forEach { group ->
                    MedboxButton("邀请加入 ${group.name}", {
                        confirm = "生成新邀请码？之前的邀请码将失效。" to suspend { family.invite(group) }
                    }, enabled = !busy, variant = MedboxButtonVariant.Outlined)
                }
                OutlinedTextField(input, { input = it.take(100) }, label = { Text("家庭名或邀请码") },
                    modifier = Modifier.fillMaxWidth(), singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MedboxButton("创建", { val name = input.trim()
                        confirm = "创建家庭「$name」？" to suspend { family.create(name) }
                    }, Modifier.weight(1f), enabled = !busy && input.trim().length in 1..24)
                    MedboxButton("加入", { val code = input.trim()
                        confirm = "用此邀请码加入家庭？" to suspend { family.join(code) }
                    }, Modifier.weight(1f), enabled = !busy && input.isNotBlank())
                }
            }
            MedboxButton("刷新", { request { "" } }, enabled = !busy, variant = MedboxButtonVariant.Outlined)
        }
    }
    confirm?.let { (label, task) ->
        MedboxConfirmDialog("请确认", label, "确认", onConfirm = { confirm = null; request(task) },
            onDismiss = { confirm = null })
    }
}
