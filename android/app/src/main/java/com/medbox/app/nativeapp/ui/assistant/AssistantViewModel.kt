package com.medbox.app.nativeapp.ui.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.medbox.app.nativeapp.NativeAppContainer
import com.medbox.app.nativeapp.ai.AssistantCardBlock
import com.medbox.app.nativeapp.ai.AssistantToolStep
import com.medbox.app.nativeapp.ai.LlmChatMessage
import com.medbox.app.nativeapp.ai.LlmStreamEvent
import com.medbox.app.nativeapp.ai.PendingToolConfirmation
import com.medbox.app.nativeapp.ai.ScheduleCardItem
import com.medbox.app.nativeapp.ai.selectMedicineImports
import org.json.JSONObject
import com.medbox.app.nativeapp.data.entity.AssistantMessageEntity
import com.medbox.app.nativeapp.data.entity.IntakeLogEntity
import com.medbox.app.nativeapp.data.preferences.AssistantPermissionMode
import com.medbox.app.nativeapp.data.repository.MedboxJson
import com.medbox.app.nativeapp.ui.settings.AiProviders
import com.medbox.app.nativeapp.ui.settings.AiTask
import com.medbox.app.nativeapp.domain.intake.IntakeUndoToken
import com.medbox.app.nativeapp.domain.schedule.MedicationOccurrence
import com.medbox.app.nativeapp.domain.schedule.MedicationScheduleEngine
import com.medbox.app.nativeapp.ui.settings.SecureAiLlmConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.time.ZoneId
import java.util.UUID

data class AssistantMessageUi(
    val id: String,
    val role: String,
    val content: String,
    val reasoning: String?,
    val blocks: List<AssistantCardBlock>,
    val toolSteps: List<AssistantToolStep>,
    val createdAt: Long
)

data class AssistantSessionSummaryUi(
    val sessionId: String,
    val title: String,
    val messageCount: Int,
    val lastAt: Long
)

data class AssistantUiState(
    val sessionId: String = "",
    val messages: List<AssistantMessageUi> = emptyList(),
    val sessions: List<AssistantSessionSummaryUi> = emptyList(),
    val hasConfiguredModel: Boolean = false,
    val configuredModelName: String = "",
    val permissionMode: AssistantPermissionMode = AssistantPermissionMode.Balanced,
    val activeMedCount: Int = 0,
    val streaming: Boolean = false,
    val completedReplyId: String? = null,
    val streamingContent: String = "",
    val streamingReasoning: String = "",
    val activityLabel: String = "",
    val activeToolSteps: List<AssistantToolStep> = emptyList(),
    val pendingConfirmation: PendingToolConfirmation? = null,
    val attachedImageDataUrls: List<String> = emptyList(),
    val takenOccurrenceIds: Set<String> = emptySet(),
    val busyTakeIds: Set<String> = emptySet()
)

sealed interface AssistantEvent {
    data class UndoImport(val id: String, val message: String) : AssistantEvent
    data class ShowUndoSnackbar(val message: String, val token: IntakeUndoToken) : AssistantEvent
    data class ShowMessage(val message: String) : AssistantEvent
    data class NavigateRoute(val route: String) : AssistantEvent
}

class AssistantViewModel(
    private val container: NativeAppContainer,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
) : ViewModel() {

    private val currentSessionIdFlow = MutableStateFlow("session_${UUID.randomUUID().toString().take(8)}")
    private val streamingStateFlow = MutableStateFlow(StreamingLocalState())
    private val attachedImagesFlow = MutableStateFlow<List<String>>(emptyList())
    private val busyTakeFlow = MutableStateFlow<Set<String>>(emptySet())
    private val modelConfigFlow = MutableStateFlow<SecureAiLlmConfig?>(null)

    private var activeRunJob: Job? = null

    private val _events = MutableSharedFlow<AssistantEvent>(extraBufferCapacity = 8)
    internal val importMeds = container.medicationRepository.observeActiveMedications()
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            refreshModelConfig()
            val prefs = container.preferencesStore.snapshot()
            val existing = container.assistantRepository.listAllMessages()
            val now = clock()
            val idleExceedsTwoHours = prefs.assistantLastActiveAt > 0L && (now - prefs.assistantLastActiveAt) >= TWO_HOURS_MS
            val latestSession = existing.maxByOrNull { it.createdAt }?.sessionId
            if (!idleExceedsTwoHours && !latestSession.isNullOrBlank()) {
                currentSessionIdFlow.value = latestSession
            }
            container.preferencesStore.setAssistantLastActiveAt(now)
        }
    }

    fun refreshModelConfig() {
        viewModelScope.launch {
            val cfg = withContext(Dispatchers.IO) {
                runCatching {
                    AiProviders(container.secretStore).resolve(AiTask.Chat)
                }.getOrNull()
            }
            modelConfigFlow.value = cfg
        }
    }

    private val todayLogsFlow = run {
        val today = MedicationScheduleEngine.toLocalDate(clock(), zoneProvider())
        val (start, end) = MedicationScheduleEngine.localDayBounds(today, zoneProvider())
        container.intakeAndInventoryRepository.observeIntakeLogs(start, end)
    }

    private val dataSourcesFlow = combine(
        container.assistantRepository.observeAllMessages(),
        container.medicationRepository.observeActiveMedications(),
        container.preferencesStore.preferencesFlow,
        todayLogsFlow,
        modelConfigFlow
    ) { allMsgs, meds, prefs, logs, modelCfg ->
        AssistantDataBundle(allMsgs, meds.size, prefs.assistantPermissionMode, logs, modelCfg)
    }

    val uiState: StateFlow<AssistantUiState> = combine(
        dataSourcesFlow,
        currentSessionIdFlow,
        streamingStateFlow,
        attachedImagesFlow,
        busyTakeFlow
    ) { data, sessionId, stream, attachments, busyTakes ->
        val takenIds = data.todayLogs
            .filter { !it.deleted && it.status == "taken" }
            .flatMap { listOfNotNull(it.occurrenceId, it.id) }
            .toSet()

        val groupedSessions = data.allMsgs
            .groupBy { it.sessionId ?: LEGACY_SESSION_ID }
            .map { (sid, list) ->
                val ordered = list.sortedBy { it.createdAt }
                val firstUser = ordered.firstOrNull { it.role == "user" }?.content?.take(22) ?: "历史对话"
                AssistantSessionSummaryUi(
                    sessionId = sid,
                    title = firstUser,
                    messageCount = ordered.size,
                    lastAt = ordered.maxOfOrNull { it.createdAt } ?: 0L
                )
            }
            .sortedByDescending { it.lastAt }

        val sessionMsgs = data.allMsgs
            .filter { (it.sessionId ?: LEGACY_SESSION_ID) == sessionId }
            .sortedBy { it.createdAt }
            .map { entity ->
                val blocks = entity.blocksJson?.let {
                    runCatching { MedboxJson.decodeFromString<List<AssistantCardBlock>>(it) }.getOrDefault(emptyList())
                }.orEmpty()
                val steps = entity.toolStepsJson?.let {
                    runCatching { MedboxJson.decodeFromString<List<AssistantToolStep>>(it) }.getOrDefault(emptyList())
                }.orEmpty()
                AssistantMessageUi(
                    id = entity.id,
                    role = entity.role,
                    content = entity.content,
                    reasoning = entity.reasoning,
                    blocks = blocks,
                    toolSteps = steps,
                    createdAt = entity.createdAt
                )
            }

        AssistantUiState(
            sessionId = sessionId,
            messages = sessionMsgs,
            sessions = groupedSessions,
            hasConfiguredModel = !data.modelConfig?.apiKey.isNullOrBlank() && !data.modelConfig?.baseUrl.isNullOrBlank(),
            configuredModelName = data.modelConfig?.model.orEmpty(),
            permissionMode = data.permissionMode,
            activeMedCount = data.activeMedCount,
            streaming = stream.streaming,
            completedReplyId = stream.completedReplyId,
            streamingContent = stream.content,
            streamingReasoning = stream.reasoning,
            activityLabel = when {
                stream.pendingConfirmation != null -> "等待确认"
                !stream.streaming -> ""
                else -> stream.toolSteps.lastOrNull { it.status == "running" }?.let {
                    val read = container.assistantToolRegistry.findTool(it.toolName)?.risk == com.medbox.app.nativeapp.ai.ToolRiskLevel.Read
                    (if (read) "查询中" else "执行中") + " · " + it.label
                } ?: when {
                    stream.content.isNotBlank() -> "回答中"
                    stream.reasoning.isNotBlank() -> "思考中"
                    else -> "思考中"
                }
            },
            activeToolSteps = stream.toolSteps,
            pendingConfirmation = stream.pendingConfirmation,
            attachedImageDataUrls = attachments,
            takenOccurrenceIds = takenIds,
            busyTakeIds = busyTakes
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AssistantUiState()
    )

    fun startNewSession() {
        cancelStreaming()
        currentSessionIdFlow.value = "session_${UUID.randomUUID().toString().take(8)}"
        attachedImagesFlow.value = emptyList()
    }

    fun switchSession(sessionId: String) {
        cancelStreaming()
        currentSessionIdFlow.value = sessionId
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            container.assistantRepository.deleteSession(sessionId)
            if (currentSessionIdFlow.value == sessionId) {
                startNewSession()
            }
            _events.emit(AssistantEvent.ShowMessage("已删除历史会话"))
        }
    }

    fun addImageAttachment(dataUrl: String) {
        attachedImagesFlow.update { cur ->
            if (cur.size >= MAX_ATTACHMENTS) cur else cur + dataUrl
        }
    }

    fun removeImageAttachment(index: Int) {
        attachedImagesFlow.update { cur ->
            cur.filterIndexed { i, _ -> i != index }
        }
    }

    fun cancelStreaming() {
        activeRunJob?.cancel()
        activeRunJob = null
        streamingStateFlow.value = StreamingLocalState()
    }

    /**
     * In-place check-in directly inside an AI Schedule Card (mandatory workspace contract):
     * marks occurrence taken in Room, cancels system alarm notification, and emits 5s Undo Snackbar.
     */
    fun confirmCardItemInPlace(item: ScheduleCardItem) {
        viewModelScope.launch {
            busyTakeFlow.value = busyTakeFlow.value + item.occurrenceId
            try {
                val occ = MedicationOccurrence(
                    id = item.occurrenceId,
                    medId = item.medId,
                    sourceRuleId = item.sourceRuleId,
                    scheduleRevisionId = item.scheduleRevisionId ?: "ai_card",
                    localDate = item.localDate,
                    slot = item.slot,
                    dueAt = item.dueAt,
                    timeLocal = item.timeLocal,
                    mealRels = emptyList(),
                    doseQuantity = null,
                    doseUnit = null,
                    legacyLogId = item.legacyLogId
                )
                val outcome = container.intakeUseCases.confirmOccurrence(occ, clock())
                _events.emit(
                    AssistantEvent.ShowUndoSnackbar(
                        message = "已确认服用 ${item.medName}",
                        token = outcome.undoToken
                    )
                )
            } catch (err: Throwable) {
                _events.emit(AssistantEvent.ShowMessage(err.message ?: "原位打卡失败，请重试"))
            } finally {
                busyTakeFlow.value = busyTakeFlow.value - item.occurrenceId
            }
        }
    }

    fun undoIntakeToken(token: IntakeUndoToken) {
        viewModelScope.launch {
            runCatching {
                container.intakeUseCases.undoOccurrence(token, clock(), enforceWindow = false)
            }.onSuccess {
                _events.emit(AssistantEvent.ShowMessage("已撤销上次服药打卡"))
            }.onFailure {
                _events.emit(AssistantEvent.ShowMessage(it.message ?: "撤销失败"))
            }
        }
    }

    /**
     * Executes a deterministic local quick-query card even when no remote LLM API key is configured.
     */
    fun runQuickLocalTool(userPrompt: String, toolName: String, argsJson: String = "{}") {
        if (activeRunJob?.isActive == true || streamingStateFlow.value.pendingConfirmation != null) return
        val sessionId = currentSessionIdFlow.value
        activeRunJob = viewModelScope.launch {
            val now = clock()
            container.preferencesStore.setAssistantLastActiveAt(now)
            container.assistantRepository.appendMessage(
                AssistantMessageEntity(
                    id = "msg_${UUID.randomUUID()}",
                    sessionId = sessionId,
                    role = "user",
                    content = userPrompt,
                    createdAt = now
                )
            )
            val spec = container.assistantToolRegistry.findTool(toolName)
            val stepLabel = spec?.label ?: toolName
            streamingStateFlow.value = StreamingLocalState(
                streaming = true,
                toolSteps = listOf(AssistantToolStep(toolName, stepLabel, "running"))
            )
            val perm = uiState.value.permissionMode
            val res = container.assistantToolRegistry.execute(toolName, argsJson, perm)
            val doneStep = AssistantToolStep(toolName, stepLabel, if (res.ok) "done" else "error", res.summary)
            val replyId = "msg_${UUID.randomUUID()}"
            container.assistantRepository.appendMessage(
                AssistantMessageEntity(
                    id = replyId,
                    sessionId = sessionId,
                    role = "assistant",
                    content = res.summary,
                    blocksJson = if (res.blocks.isNotEmpty()) MedboxJson.encodeToString(res.blocks) else null,
                    toolStepsJson = MedboxJson.encodeToString(listOf(doneStep)),
                    createdAt = clock()
                )
            )
            streamingStateFlow.value = StreamingLocalState(completedReplyId = replyId.takeIf { res.ok })
        }
    }

    fun sendUserMessage(text: String) {
        val trimmed = text.trim()
        val attachments = attachedImagesFlow.value
        if (trimmed.isEmpty() && attachments.isEmpty()) return
        if (activeRunJob?.isActive == true || streamingStateFlow.value.pendingConfirmation != null) return

        val cfg = modelConfigFlow.value
        if (cfg == null || cfg.apiKey.isBlank() || cfg.baseUrl.isBlank()) {
            val sessionId = currentSessionIdFlow.value
            viewModelScope.launch {
                val now = clock()
                container.assistantRepository.appendMessage(
                    AssistantMessageEntity(id = "msg_${UUID.randomUUID()}", sessionId = sessionId, role = "user", content = trimmed, createdAt = now)
                )
                container.assistantRepository.appendMessage(
                    AssistantMessageEntity(
                        id = "msg_${UUID.randomUUID()}",
                        sessionId = sessionId,
                        role = "assistant",
                        content = "请在「AI 助手」设置里选择对话模型。",
                        createdAt = now + 1
                    )
                )
            }
            return
        }

        val sessionId = currentSessionIdFlow.value
        val history = uiState.value.takeIf { it.sessionId == sessionId }?.messages.orEmpty().takeLast(16)
        attachedImagesFlow.value = emptyList()

        activeRunJob = viewModelScope.launch {
            val now = clock()
            container.preferencesStore.setAssistantLastActiveAt(now)
            container.assistantRepository.appendMessage(
                AssistantMessageEntity(
                    id = "msg_${UUID.randomUUID()}",
                    sessionId = sessionId,
                    role = "user",
                    content = trimmed.ifEmpty { "（附带 ${attachments.size} 张图片）" },
                    createdAt = now
                )
            )

            streamingStateFlow.value = StreamingLocalState(streaming = true)
            val collectedBlocks = mutableListOf<AssistantCardBlock>()
            val collectedSteps = mutableListOf<AssistantToolStep>()

            try {
                val contextMessages = history.map {
                    LlmChatMessage(role = it.role, content = it.content)
                }
                val chatMessages = mutableListOf(
                    LlmChatMessage(
                        role = "system",
                        content = "你是小药盒的用药管理助手，先理解完整诉求。解释、假设、举例、设计反馈直接回答，提到库存或余量不代表要求查询。仅明确需要个人数据时调用相关工具，不明确先追问。只查所需药品和时段，指定药名填 medNames，单项填 field，问数量用 display=count，简答用 text，明细才用 card。余量用 list_my_medications，只有要求采购建议才用 get_restock_plan。仅明确要求修改时才可写入，用简洁温和的简体中文回复，绝不编造药品或打卡数据。"
                    )
                )
                chatMessages.addAll(contextMessages)
                chatMessages.add(LlmChatMessage(role = "user", content = trimmed, imageDataUrls = attachments))

                val result = container.llmStreamingClient.streamChat(
                    baseUrl = cfg.baseUrl,
                    apiKey = cfg.apiKey,
                    model = cfg.model.ifBlank { "gpt-4o-mini" },
                    messages = chatMessages,
                    reasoningEffort = cfg.reasoningEffort,
                    useResponsesApi = cfg.baseUrl.trimEnd('/').endsWith("/responses"),
                    tools = container.assistantToolRegistry.toOpenAiToolsJson()
                ) { event ->
                    when (event) {
                        is LlmStreamEvent.ContentDelta -> streamingStateFlow.update { it.copy(content = it.content + event.delta) }
                        is LlmStreamEvent.ReasoningDelta -> streamingStateFlow.update { it.copy(reasoning = it.reasoning + event.delta) }
                    }
                }

                // Execute returned tool calls (up to 4 per turn)
                for (tc in result.toolCalls.take(4)) {
                    val spec = container.assistantToolRegistry.findTool(tc.name)
                    val label = spec?.label ?: tc.name
                    val runningStep = AssistantToolStep(tc.name, label, "running")
                    streamingStateFlow.update { it.copy(content = "", toolSteps = collectedSteps + runningStep) }
                    val toolRes = container.assistantToolRegistry.execute(
                        toolName = tc.name,
                        argsJson = tc.argumentsJson,
                        permissionMode = uiState.value.permissionMode,
                        attachedImageDataUrls = attachments
                    )
                    if (toolRes.requiresConfirmation) {
                        streamingStateFlow.update {
                            it.copy(
                                streaming = false,
                                pendingConfirmation = PendingToolConfirmation(
                                    id = tc.id,
                                    toolName = tc.name,
                                    displayLabel = label,
                                    description = toolRes.summary,
                                    argsJson = tc.argumentsJson,
                                    pillPhoto = if (tc.name == "count_pills") attachments.firstOrNull { it.isNotBlank() } else null
                                )
                            )
                        }
                        return@launch
                    }
                    collectedSteps.add(AssistantToolStep(tc.name, label, if (toolRes.ok) "done" else "error", toolRes.summary))
                    collectedBlocks.addAll(toolRes.blocks)
                    toolRes.navigateRoute?.let { _events.emit(AssistantEvent.NavigateRoute(it)) }
                }

                val finalContent = if (collectedSteps.isEmpty()) result.content.ifBlank { "未收到回复，请重试。" } else {
                    collectedSteps.map { it.summary }.distinct().joinToString("\n").ifBlank { "已完成处理。" }
                }
                val replyId = "msg_${UUID.randomUUID()}"
                container.assistantRepository.appendMessage(
                    AssistantMessageEntity(
                        id = replyId,
                        sessionId = sessionId,
                        role = "assistant",
                        content = finalContent,
                        blocksJson = if (collectedBlocks.isNotEmpty()) MedboxJson.encodeToString(collectedBlocks.distinct()) else null,
                        toolStepsJson = if (collectedSteps.isNotEmpty()) MedboxJson.encodeToString(collectedSteps) else null,
                        reasoning = result.reasoning.takeIf { it.isNotBlank() },
                        createdAt = clock()
                    )
                )
                streamingStateFlow.value = StreamingLocalState(
                    completedReplyId = replyId.takeIf { collectedSteps.none { step -> step.status == "error" } }
                )
            } catch (_: CancellationException) {
                if (activeRunJob == coroutineContext[Job]) streamingStateFlow.value = StreamingLocalState()
                _events.emit(AssistantEvent.ShowMessage("已停止本次生成"))
            } catch (err: Throwable) {
                streamingStateFlow.value = StreamingLocalState()
                container.assistantRepository.appendMessage(
                    AssistantMessageEntity(
                        id = "msg_${UUID.randomUUID()}",
                        sessionId = sessionId,
                        role = "assistant",
                        content = err.message ?: "请求失败，请检查网络或模型设置。",
                        createdAt = clock()
                    )
                )
            }
        }
    }

    fun undoImport(id: String) {
        viewModelScope.launch {
            val message = try {
                container.assistantToolRegistry.undoMedicineImport(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                error.message ?: "撤销失败"
            }
            _events.emit(AssistantEvent.ShowMessage(message))
        }
    }

    fun confirmPendingTool(approve: Boolean, selection: Set<Int> = emptySet()) {
        val pending = streamingStateFlow.value.pendingConfirmation ?: return
        val sessionId = currentSessionIdFlow.value
        streamingStateFlow.value = StreamingLocalState()
        if (!approve) {
            viewModelScope.launch {
                container.assistantRepository.appendMessage(
                    AssistantMessageEntity(
                        id = "msg_${UUID.randomUUID()}",
                        sessionId = sessionId,
                        role = "assistant",
                        content = "已取消「${pending.displayLabel}」。",
                        createdAt = clock()
                    )
                )
            }
            return
        }
        activeRunJob = viewModelScope.launch {
            streamingStateFlow.value = StreamingLocalState(streaming = true,
                toolSteps = listOf(AssistantToolStep(pending.toolName, pending.displayLabel, "running")))
            try {
                val args = if (pending.toolName == "batch_import_medications") {
                    val original = runCatching { JSONObject(pending.argsJson) }.getOrDefault(JSONObject())
                    selectMedicineImports(original, selection).toString()
                } else pending.argsJson
                val res = container.assistantToolRegistry.execute(
                    toolName = pending.toolName,
                    argsJson = args,
                    permissionMode = container.preferencesStore.snapshot().assistantPermissionMode,
                    userConfirmed = true,
                    attachedImageDataUrls = listOfNotNull(pending.pillPhoto)
                )
                val step = AssistantToolStep(pending.toolName, pending.displayLabel, if (res.ok) "done" else "error", res.summary)
                container.assistantRepository.appendMessage(
                    AssistantMessageEntity(
                        id = "msg_${UUID.randomUUID()}",
                        sessionId = sessionId,
                        role = "assistant",
                        content = res.summary,
                        blocksJson = if (res.blocks.isNotEmpty()) MedboxJson.encodeToString(res.blocks) else null,
                        toolStepsJson = MedboxJson.encodeToString(listOf(step)),
                        createdAt = clock()
                    )
                )
                if (res.ok && pending.toolName == "batch_import_medications") {
                    val token = JSONObject(res.dataJson).optString("undoBatchId")
                    if (token.isNotEmpty()) _events.emit(AssistantEvent.UndoImport(token, "已导入药品"))
                }
            } finally {
                if (activeRunJob == coroutineContext[Job]) streamingStateFlow.value = StreamingLocalState()
            }
        }
    }

    private data class StreamingLocalState(
        val completedReplyId: String? = null,
        val streaming: Boolean = false,
        val content: String = "",
        val reasoning: String = "",
        val toolSteps: List<AssistantToolStep> = emptyList(),
        val pendingConfirmation: PendingToolConfirmation? = null
    )

    private data class AssistantDataBundle(
        val allMsgs: List<AssistantMessageEntity>,
        val activeMedCount: Int,
        val permissionMode: AssistantPermissionMode,
        val todayLogs: List<IntakeLogEntity>,
        val modelConfig: SecureAiLlmConfig?
    )

    companion object {
        const val TWO_HOURS_MS = 2 * 60 * 60 * 1000L
        const val MAX_ATTACHMENTS = 9
        private const val LEGACY_SESSION_ID = "legacy_default"

        fun factory(container: NativeAppContainer): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return AssistantViewModel(container) as T
                }
            }
    }
}
