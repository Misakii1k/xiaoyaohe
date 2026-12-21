package com.medbox.app.nativeapp.ui.assistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import com.medbox.app.R
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Brush
import com.medbox.app.nativeapp.ui.components.AssistantMark
import com.medbox.app.nativeapp.ui.components.AssistantPhase
import com.medbox.app.nativeapp.ui.theme.MedboxAccents
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.medbox.app.nativeapp.ai.AssistantCardBlock
import com.medbox.app.nativeapp.ai.ScheduleCardItem
import com.medbox.app.nativeapp.platform.media.rememberCameraCaptureLauncher
import com.medbox.app.nativeapp.ui.components.MedboxBottomSheet
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxIconButton
import com.medbox.app.nativeapp.ui.components.MedboxSnackbarVisuals
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxPillShape
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import com.medbox.app.nativeapp.ui.theme.medboxAnimateItem
import com.medbox.app.nativeapp.ui.theme.medboxStateTransitions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/**
 * Pure solid-surface Material 3 Expressive AI Assistant screen (ZERO liquid glass / blur).
 * Embeds in-place medication check-in buttons with 5-second Undo Snackbars inside schedule cards.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssistantScreen(
    viewModel: AssistantViewModel,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onOpenAiSettings: () -> Unit,
    onNavigateRoute: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var inputText by remember { mutableStateOf("") }
    var showSessionsSheet by remember { mutableStateOf(false) }
    val phase = when {
        state.streaming && state.streamingContent.isNotBlank() -> AssistantPhase.Responding
        state.streaming -> AssistantPhase.Thinking
        inputText.isNotBlank() || state.attachedImageDataUrls.isNotEmpty() -> AssistantPhase.Typing
        state.completedReplyId != null && state.completedReplyId == state.messages.lastOrNull()?.id -> AssistantPhase.Done
        else -> AssistantPhase.Idle
    }
    val activeBorder = remember {
        BorderStroke(1.5.dp, Brush.horizontalGradient(MedboxAccents.intelligence))
    }

    val handleAssistantImageUri: (android.net.Uri) -> Unit = { uri ->
        scope.launch {
            val dataUrl = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val bmp = BitmapFactory.decodeStream(stream) ?: return@use null
                        val maxSide = 1024
                        val scaled = if (bmp.width > maxSide || bmp.height > maxSide) {
                            val r = maxSide.toFloat() / maxOf(bmp.width, bmp.height)
                            Bitmap.createScaledBitmap(bmp, (bmp.width * r).toInt().coerceAtLeast(1), (bmp.height * r).toInt().coerceAtLeast(1), true)
                        } else bmp
                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
                        if (scaled !== bmp) scaled.recycle()
                        bmp.recycle()
                        "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    }
                }.getOrNull()
            }
            if (dataUrl != null) viewModel.addImageAttachment(dataUrl)
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) handleAssistantImageUri(uri)
    }
    val cameraCaptureLauncher = rememberCameraCaptureLauncher(onPhotoCaptured = handleAssistantImageUri)

    // Follow new turns, but never pull the reader down on each streamed token.
    val reducedMotion = MedboxThemeTokens.reducedMotion
    LaunchedEffect(state.sessionId, state.messages.lastOrNull()?.id, state.pendingConfirmation) {
        if (state.messages.isNotEmpty()) {
            val index = if (state.pendingConfirmation != null) state.messages.size else state.messages.lastIndex
            if (index > listState.firstVisibleItemIndex && listState.canScrollForward) {
                if (reducedMotion || index > listState.firstVisibleItemIndex + 3) listState.scrollToItem(index)
                else listState.animateScrollToItem(index)
            }
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.refreshModelConfig()
        viewModel.events.collectLatest { event ->
            when (event) {
                is AssistantEvent.UndoImport -> {
                    val result = snackbarHostState.showSnackbar(
                        MedboxSnackbarVisuals(message = event.message, actionLabel = "整批撤销")
                    )
                    if (result == SnackbarResult.ActionPerformed) viewModel.undoImport(event.id)
                }
                is AssistantEvent.ShowUndoSnackbar -> {
                    val res = snackbarHostState.showSnackbar(
                        MedboxSnackbarVisuals(message = event.message, actionLabel = "撤销")
                    )
                    if (res == SnackbarResult.ActionPerformed) {
                        viewModel.undoIntakeToken(event.token)
                    }
                }
                is AssistantEvent.ShowMessage -> {
                    snackbarHostState.showSnackbar(MedboxSnackbarVisuals(message = event.message))
                }
                is AssistantEvent.NavigateRoute -> onNavigateRoute(event.route)
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .testTag("assistant_screen")
    ) {
        // Solid Topbar
        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxWidth()
        ) {
            FlowRow(
                itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MedboxSpacing.Space2, vertical = MedboxSpacing.Space2)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MedboxIconButton(
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescriptionText = "返回",
                        onClick = onBack,
                        modifier = Modifier.testTag("assistant_back_btn")
                    )
                    AssistantMark(phase)
                    Column(Modifier.padding(start = MedboxSpacing.Space2)) {
                        Text(
                            text = "AI 助手",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() }
                        )
                        if (!state.hasConfiguredModel) {
                            Text(
                                text = "本地模式",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Row {
                    MedboxIconButton(
                        icon = Icons.Rounded.Add,
                        contentDescriptionText = "新建对话",
                        onClick = viewModel::startNewSession,
                        modifier = Modifier.testTag("assistant_new_session_btn")
                    )
                    MedboxIconButton(
                        icon = Icons.Rounded.History,
                        contentDescriptionText = "历史会话",
                        onClick = { showSessionsSheet = true },
                        modifier = Modifier.testTag("assistant_sessions_btn")
                    )
                    MedboxIconButton(
                        icon = Icons.Rounded.Settings,
                        contentDescriptionText = "AI 模型设置",
                        onClick = onOpenAiSettings,
                        modifier = Modifier.testTag("assistant_settings_btn")
                    )
                }
            }
        }

        // Messages list or dynamic local welcome
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(MedboxSpacing.Space4),
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (state.messages.isEmpty() && !state.streaming) {
                item(key = "assistant_welcome") {
                    AssistantWelcomeCard(
                        hasConfiguredModel = state.hasConfiguredModel,
                        modelName = state.configuredModelName,
                        activeMedCount = state.activeMedCount,
                        onOpenSettings = onOpenAiSettings,
                        onQuickToday = { viewModel.runQuickLocalTool("看看今天该吃什么药", "get_today_plan") },
                        onQuickStock = { viewModel.runQuickLocalTool("查看库存与补货建议", "get_restock_plan") },
                        onQuickStats = { viewModel.runQuickLocalTool("看看近 7 天服药统计", "get_adherence_report") },
                        modifier = medboxAnimateItem()
                    )
                }
            }

            items(state.messages, key = { it.id }) { msg ->
                AssistantMessageBubble(
                    message = msg,
                    takenOccurrenceIds = state.takenOccurrenceIds,
                    busyTakeIds = state.busyTakeIds,
                    onTakeCardItem = viewModel::confirmCardItemInPlace,
                    onNavigateRoute = onNavigateRoute,
                    modifier = medboxAnimateItem()
                )
            }

            if (state.streaming) {
                item(key = "assistant_streaming_bubble") {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        modifier = medboxAnimateItem().fillMaxWidth().padding(vertical = MedboxSpacing.Space2)
                    ) {
                        if (state.activeToolSteps.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
                            ) {
                                state.activeToolSteps.forEach { step ->
                                    MedboxStatusBadge(step.label, MedboxStatusTone.Info)
                                }
                            }
                        }
                        Text(
                            text = state.streamingContent.ifBlank { "正在查询…" },
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }

            val pending = state.pendingConfirmation
            if (pending != null) {
                item(key = "assistant_pending_confirm") {
                    Surface(
                        shape = MedboxShapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(MedboxElevation.SelectedBorderWidth, MaterialTheme.colorScheme.primary),
                        modifier = medboxAnimateItem()
                            .fillMaxWidth()
                            .testTag("assistant_pending_confirm_card")
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                            modifier = Modifier.padding(MedboxSpacing.Space4)
                        ) {
                            Text(text = pending.displayLabel, style = MaterialTheme.typography.titleMedium)
                            val batch = pending.toolName == "batch_import_medications"
                            var selected by remember(pending) { mutableStateOf(emptySet<Int>()) }
                            if (batch) {
                                val meds by viewModel.importMeds.collectAsStateWithLifecycle(initialValue = null)
                                val rows = remember(meds, pending) {
                                    val json = runCatching { org.json.JSONObject(pending.argsJson) }.getOrDefault(org.json.JSONObject())
                                    meds?.let { com.medbox.app.nativeapp.ai.previewMedicineImport(json, it) }.orEmpty()
                                }
                                LaunchedEffect(rows) {
                                    selected = rows.filter { it.conflict == null && !it.differentStrength }.map { it.index }.toSet()
                                }
                                if (meds != null && rows.isEmpty()) Text("未找到药品")
                                rows.forEach { entry ->
                                    Surface(
                                        onClick = {
                                            selected = if (entry.index in selected) selected - entry.index else selected + entry.index
                                        },
                                        enabled = entry.conflict == null,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        shape = MedboxShapes.medium,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                                            androidx.compose.material3.Checkbox(
                                                checked = entry.index in selected,
                                                enabled = entry.conflict == null,
                                                onCheckedChange = null,
                                                modifier = Modifier.padding(8.dp)
                                            )
                                            Column(Modifier.weight(1f)) {
                                                Text(entry.name.ifBlank { "第 ${entry.index + 1} 项" }, style = MaterialTheme.typography.titleSmall)
                                                Text(entry.details, style = MaterialTheme.typography.bodySmall,
                                                    color = if (entry.conflict != null || entry.differentStrength)
                                                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            } else Text(
                                text = pending.description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                MedboxButton(
                                    text = "取消",
                                    onClick = { viewModel.confirmPendingTool(false) },
                                    variant = MedboxButtonVariant.Tonal,
                                    modifier = Modifier.weight(1f)
                                )
                                MedboxButton(
                                    text = if (batch) "导入 ${selected.size} 种" else "确认",
                                    enabled = !batch || selected.isNotEmpty(),
                                    onClick = { viewModel.confirmPendingTool(true, selected) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("assistant_confirm_tool_btn")
                                )
                            }
                        }
                    }
                }
            }
        }

        // Solid bottom composer (IME inset is already applied by MedboxScaffold's innerPadding)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = if (state.streaming) activeBorder else null,
            shape = MedboxShapes.extraLarge,
            shadowElevation = MedboxElevation.Card,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MedboxSpacing.Space3, vertical = MedboxSpacing.Space2)
            ) {
                if (state.attachedImageDataUrls.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
                    ) {
                        state.attachedImageDataUrls.forEachIndexed { idx, _ ->
                            Surface(
                                onClick = { viewModel.removeImageAttachment(idx) },
                                shape = MedboxPillShape,
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = "图片 ${idx + 1} ×",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    MedboxIconButton(
                        icon = Icons.Rounded.PhotoCamera,
                        contentDescriptionText = "拍照添加图片",
                        onClick = cameraCaptureLauncher,
                        enabled = state.attachedImageDataUrls.size < AssistantViewModel.MAX_ATTACHMENTS
                    )
                    MedboxIconButton(
                        icon = Icons.Rounded.PhotoLibrary,
                        contentDescriptionText = "从相册选择图片（最多9张）",
                        onClick = { imagePicker.launch("image/*") },
                        enabled = state.attachedImageDataUrls.size < AssistantViewModel.MAX_ATTACHMENTS
                    )
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        placeholder = { Text("问问盒宝") },
                        maxLines = 4,
                        shape = MedboxShapes.medium,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("assistant_input")
                    )
                    if (state.streaming) {
                        MedboxIconButton(
                            icon = Icons.Rounded.Stop,
                            contentDescriptionText = "停止生成",
                            onClick = viewModel::cancelStreaming,
                            tint = MaterialTheme.colorScheme.error
                        )
                    } else {
                        MedboxIconButton(
                            icon = Icons.AutoMirrored.Rounded.Send,
                            contentDescriptionText = "发送消息",
                            onClick = {
                                val text = inputText
                                inputText = ""
                                viewModel.sendUserMessage(text)
                            },
                            enabled = inputText.isNotBlank() || state.attachedImageDataUrls.isNotEmpty(),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.testTag("assistant_send_btn")
                        )
                    }
                }
            }
        }
    }

    if (showSessionsSheet) {
        MedboxBottomSheet(title = "历史对话", onDismissRequest = { showSessionsSheet = false }) {
            if (state.sessions.isEmpty()) {
                Text("暂无对话", style = MaterialTheme.typography.bodyMedium)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)) {
                    state.sessions.forEach { sess ->
                        Surface(
                            onClick = {
                                viewModel.switchSession(sess.sessionId)
                                showSessionsSheet = false
                            },
                            shape = MedboxShapes.medium,
                            color = if (sess.sessionId == state.sessionId) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerLow
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MedboxSpacing.Space3, vertical = MedboxSpacing.Space2)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = sess.title, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "${sess.messageCount} 条消息",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                MedboxIconButton(
                                    icon = Icons.Rounded.DeleteOutline,
                                    contentDescriptionText = "删除会话",
                                    onClick = { viewModel.deleteSession(sess.sessionId) },
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AssistantWelcomeCard(
    hasConfiguredModel: Boolean,
    modelName: String,
    activeMedCount: Int,
    onOpenSettings: () -> Unit,
    onQuickToday: () -> Unit,
    onQuickStock: () -> Unit,
    onQuickStats: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier.fillMaxWidth().testTag("assistant_welcome_card")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("你好，我是盒宝", style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (activeMedCount > 0) "药箱里有 $activeMedCount 种药" else "想先了解什么？",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (hasConfiguredModel && modelName.isNotBlank()) {
                    Text(modelName, style = MaterialTheme.typography.bodySmall)
                }
            }
            androidx.compose.foundation.Image(
                painter = painterResource(R.drawable.mascot_empty),
                contentDescription = null, modifier = Modifier.size(94.dp)
            )
        }
        QuickQuery("今天有哪些药要吃？", Icons.Rounded.Medication, onQuickToday, "assistant_quick_today_btn")
        QuickQuery("哪些药需要补货？", Icons.Rounded.Inventory2, onQuickStock, "assistant_quick_stock_btn")
        QuickQuery("看近 7 天服药记录", Icons.Rounded.BarChart, onQuickStats, "assistant_quick_stats_btn")
        if (!hasConfiguredModel) {
            MedboxButton(
                text = "设置对话模型",
                leadingIcon = Icons.Rounded.Settings,
                variant = MedboxButtonVariant.Text,
                onClick = onOpenSettings,
                modifier = Modifier.align(Alignment.CenterHorizontally).testTag("assistant_go_config_btn")
            )
        }
    }
}

@Composable
private fun QuickQuery(label: String, icon: ImageVector, onClick: () -> Unit, tag: String) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().testTag(tag)
    ) {
        Row(
            Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(shape = MedboxPillShape, color = MaterialTheme.colorScheme.primaryContainer) {
                Icon(icon, null, Modifier.padding(9.dp).size(19.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantMessageBubble(
    message: AssistantMessageUi,
    takenOccurrenceIds: Set<String>,
    busyTakeIds: Set<String>,
    onTakeCardItem: (ScheduleCardItem) -> Unit,
    onNavigateRoute: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val isUser = message.role == "user"
    Column(
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
        modifier = modifier.fillMaxWidth()
    ) {
        val step = message.toolSteps.singleOrNull()
        val card = message.blocks.singleOrNull()
        val repeatedSummary = !isUser && step?.status == "done" && step.summary == message.content &&
            card != null && (card.type == "schedule" || card.type == "adherence" || card.subtitle == message.content)
        if (!repeatedSummary) {
            Surface(
                shape = if (isUser) RoundedCornerShape(22.dp, 22.dp, 5.dp, 22.dp) else MedboxShapes.large,
                color = if (isUser) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                contentColor = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                modifier = if (isUser) Modifier.padding(start = 32.dp) else Modifier.fillMaxWidth()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    modifier = if (isUser) Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        else Modifier.padding(vertical = MedboxSpacing.Space2)
                ) {
                    if (!isUser && message.toolSteps.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
                        ) {
                            message.toolSteps.forEach { step ->
                                MedboxStatusBadge(
                                    label = step.label,
                                    tone = if (step.status == "done") MedboxStatusTone.Ok else MedboxStatusTone.Warn
                                )
                            }
                        }
                    }
                    if (isUser) {
                        Text(text = message.content, style = MaterialTheme.typography.bodyLarge)
                    } else {
                        AssistantMarkdownContent(markdown = message.content)
                    }
                }
            }

        }

        // Structured cards rendered directly below assistant reply
        message.blocks.forEach { block ->
            AssistantStructuredCard(
                block = block,
                takenOccurrenceIds = takenOccurrenceIds,
                busyTakeIds = busyTakeIds,
                onTakeCardItem = onTakeCardItem,
                onNavigateRoute = onNavigateRoute
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantStructuredCard(
    block: AssistantCardBlock,
    takenOccurrenceIds: Set<String>,
    busyTakeIds: Set<String>,
    onTakeCardItem: (ScheduleCardItem) -> Unit,
    onNavigateRoute: (String) -> Unit
) {
    val (stateEnter, stateExit) = medboxStateTransitions()
    val (accentColors, headerIcon) = when (block.type) {
        "schedule" -> MedboxAccents.todayGradient to Icons.Rounded.Schedule
        "adherence" -> MedboxAccents.intelligence to Icons.Rounded.BarChart
        "stock", "inventory" -> MedboxAccents.inventoryGradient to Icons.Rounded.Inventory2
        "search_refs", "citations" -> MedboxAccents.medsGradient to Icons.Rounded.AutoAwesome
        "tips", "warning", "alert" -> MedboxAccents.sortingGradient to Icons.Rounded.Info
        else -> MedboxAccents.intelligence to Icons.Rounded.Medication
    }
    Surface(
        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("assistant_card_${block.type}")
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            com.medbox.app.nativeapp.ui.components.MedboxEnergyAccentBar(
                colors = accentColors,
                height = 3.5.dp
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                modifier = Modifier.padding(MedboxSpacing.Space4)
            ) {
                if (block.title.isNotBlank() || block.subtitle.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        com.medbox.app.nativeapp.ui.components.MedboxGradientIconBadge(
                            icon = headerIcon,
                            colors = accentColors,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            if (block.title.isNotBlank()) {
                                Text(
                                    text = block.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (block.subtitle.isNotBlank()) {
                                Text(
                                    text = block.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

            when (block.type) {
                "schedule" -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        block.scheduleItems.forEachIndexed { idx, item ->
                            val isTakenLive = item.status == "taken" || item.occurrenceId in takenOccurrenceIds || item.legacyLogId in takenOccurrenceIds
                            val isBusy = item.occurrenceId in busyTakeIds
                            Surface(
                                shape = com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape(
                                    index = idx,
                                    totalCount = block.scheduleItems.size,
                                    outerRadius = 20.dp,
                                    innerRadius = 6.dp
                                ),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(MedboxSpacing.Space3)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = item.medName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        text = "${item.slotLabel} ${item.timeLocal} · ${item.doseLabel}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                AnimatedContent(
                                    targetState = isTakenLive,
                                    transitionSpec = { stateEnter togetherWith stateExit },
                                    label = "ai_card_take_state"
                                ) { taken ->
                                    if (taken) {
                                        MedboxStatusBadge(
                                            label = "已服",
                                            tone = MedboxStatusTone.Ok,
                                            icon = Icons.Rounded.Check,
                                            modifier = Modifier.testTag("ai_card_taken_badge_${item.occurrenceId}")
                                        )
                                    } else if (item.status == "skipped") {
                                        MedboxStatusBadge(label = "已跳过", tone = MedboxStatusTone.Muted)
                                    } else {
                                        // Mandatory workspace contract: in-place 「已服」 button right inside the card!
                                        MedboxButton(
                                            text = "已服",
                                            onClick = { onTakeCardItem(item) },
                                            variant = MedboxButtonVariant.Tonal,
                                            loading = isBusy,
                                            modifier = Modifier.testTag("ai_card_take_btn_${item.occurrenceId}")
                                        )
                                    }
                                }
                            }
                        }
                        }
                    }
                }

                "adherence" -> {
                    // Oil-UI contract: hero percentage + compact single-row multi-segment bar
                    val extended = MedboxThemeTokens.extendedColors
                    FlowRow(
                        itemVerticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                    ) {
                        Text(
                            text = "${block.adherencePercent}%",
                            style = MaterialTheme.typography.displaySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = block.adherenceTier,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp)
                        )
                    }
                    val total = (block.takenCount + block.missedCount + block.skippedCount).coerceAtLeast(1)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(10.dp)
                            .clip(MedboxPillShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    ) {
                        if (block.takenCount > 0) Box(Modifier.weight(block.takenCount.toFloat() / total).fillMaxSize().background(extended.ok.fg))
                        if (block.missedCount > 0) Box(Modifier.weight(block.missedCount.toFloat() / total).fillMaxSize().background(extended.danger.fg))
                        if (block.skippedCount > 0) Box(Modifier.weight(block.skippedCount.toFloat() / total).fillMaxSize().background(extended.muted.fg))
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1)
                    ) {
                        val style = MaterialTheme.typography.bodySmall
                        val color = MaterialTheme.colorScheme.onSurfaceVariant
                        Text(text = "已服 ${block.takenCount}", style = style, color = color)
                        Text(text = "漏服 ${block.missedCount}", style = style, color = color)
                        Text(text = "跳过 ${block.skippedCount}", style = style, color = color)
                    }
                }

                "stock", "inventory" -> {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        block.stockItems.forEachIndexed { idx, st ->
                            Surface(
                                shape = com.medbox.app.nativeapp.ui.components.medboxExpressiveItemShape(
                                    index = idx,
                                    totalCount = block.stockItems.size,
                                    outerRadius = 18.dp,
                                    innerRadius = 6.dp
                                ),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = st.medName,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Medium
                                        )
                                        Text(
                                            text = st.remainingText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    val tone = when (st.tone) {
                                        "ok" -> MedboxStatusTone.Ok
                                        "warn" -> MedboxStatusTone.Warn
                                        "danger" -> MedboxStatusTone.Danger
                                        else -> MedboxStatusTone.Muted
                                    }
                                    MedboxStatusBadge(label = st.statusLabel, tone = tone)
                                }
                            }
                        }
                    }
                }

                "search_refs", "citations" -> {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                    ) {
                        block.searchRefs.forEach { ref ->
                            MedboxStatusBadge(
                                label = ref.title,
                                tone = MedboxStatusTone.Info,
                                icon = Icons.Rounded.AutoAwesome
                            )
                        }
                    }
                }

                "nav", "action" -> {
                    val route = block.navRoute
                    if (!route.isNullOrBlank()) {
                        MedboxButton(
                            text = block.navLabel ?: "前往查看",
                            onClick = { onNavigateRoute(route) },
                            variant = MedboxButtonVariant.Tonal,
                            leadingIcon = Icons.Rounded.ChevronRight,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            }
        }
    }
}
