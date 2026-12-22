package com.medbox.app.nativeapp.ui.settings

import com.medbox.app.nativeapp.ai.ReasoningEffort
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val AiTask.title: String
    get() = when (this) {
        AiTask.Chat -> "聊天"
        AiTask.Vision -> "识图填表"
        AiTask.Enhance -> "药盒照片增强"
    }

private class FormAction(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "操作失败，请重试"
            } finally {
                busy = false
            }
        }
    }
}

@Composable
private fun rememberAction(): FormAction {
    val scope = rememberCoroutineScope()
    return remember(scope) { FormAction(scope) }
}

@Composable
internal fun AiProviderList(ai: AiProviderState, viewModel: SettingsViewModel) {
    if (ai.providers.isEmpty()) {
        ProviderEditor(null, true, viewModel) {}
        return
    }
    var editor by remember { mutableStateOf<String?>(null) }
    ai.providers.forEach { provider ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(provider.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val host = provider.baseUrl.toHttpUrlOrNull()?.host
                Text(
                    listOfNotNull(host?.takeUnless { it == provider.label }, if (provider.hasKey) "密钥已加密" else "缺少密钥")
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            MedboxIconButton(
                icon = Icons.Rounded.Edit, contentDescriptionText = "编辑${provider.label}",
                onClick = { editor = provider.id }
            )
        }
    }
    if (ai.providers.size < 8) {
        MedboxButton(
            text = "添加服务商", onClick = { editor = "" }, variant = MedboxButtonVariant.Tonal,
            modifier = Modifier.fillMaxWidth().testTag("ai_add_provider")
        )
    }
    editor?.let { id ->
        val current = ai.providers.find { it.id == id }
        MedboxBottomSheet(if (current == null) "添加服务商" else "编辑服务商", onDismissRequest = { editor = null }) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ProviderEditor(current, ai.routes[AiTask.Chat] == null, viewModel) { editor = null }
            }
        }
    }
}

@Composable
private fun ProviderEditor(
    provider: AiProvider?, offerChat: Boolean, viewModel: SettingsViewModel, onDone: () -> Unit
) {
    var label by remember { mutableStateOf(provider?.label.orEmpty()) }
    var url by remember { mutableStateOf(provider?.baseUrl.orEmpty()) }
    var secret by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var effort by remember { mutableStateOf(ReasoningEffort.Default) }
    var confirmDelete by remember { mutableStateOf(false) }
    val action = rememberAction()
    val shape = RoundedCornerShape(18.dp)
    val colors = medboxExpressiveFieldColors()
    OutlinedTextField(
        value = label, onValueChange = { label = it }, singleLine = true, enabled = !action.busy,
        label = { Text("名称（可选）") }, shape = shape, colors = colors,
        modifier = Modifier.fillMaxWidth().testTag("ai_provider_label")
    )
    OutlinedTextField(
        value = url, onValueChange = { url = it }, singleLine = true, enabled = !action.busy,
        label = { Text("接口地址") }, placeholder = { Text("https://api.openai.com/v1") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        shape = shape, colors = colors, modifier = Modifier.fillMaxWidth().testTag("ai_base_url_input")
    )
    val sameAddress = provider != null && url.trim().trimEnd('/') == provider.baseUrl.trimEnd('/')
    val reuse = sameAddress && provider?.hasKey == true
    OutlinedTextField(
        value = secret, onValueChange = { secret = it }, singleLine = true, enabled = !action.busy,
        label = { Text(if (reuse) "新密钥（留空不改）" else "密钥") },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        visualTransformation = PasswordVisualTransformation(),
        shape = shape, colors = colors, modifier = Modifier.fillMaxWidth().testTag("ai_key_input")
    )
    if (provider != null && !sameAddress) {
        Text("更换地址后需重新选择模型", style = MaterialTheme.typography.bodySmall)
    }
    val ready = url.isNotBlank() && (reuse || secret.isNotBlank())
    key(url, secret) {
        ModelField(if (offerChat) "聊天模型（可选）" else "切换聊天模型（留空不改）", model, { model = it }, ready && !action.busy) {
            viewModel.listAiModels(provider?.id, url, secret)
        }
    }
    com.medbox.app.nativeapp.ui.components.MedboxExpand(model.isNotBlank()) {
        ReasoningPicker(effort) { effort = it }
    }
    action.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (provider != null) {
            MedboxButton(
                text = "删除", variant = MedboxButtonVariant.Text, enabled = !action.busy,
                onClick = { confirmDelete = true }
            )
        }
        MedboxButton(
            text = "加密保存", enabled = ready, loading = action.busy,
            modifier = Modifier.weight(1f).testTag("ai_save_config_btn"),
            onClick = {
                action.run {
                    viewModel.saveProvider(provider?.id, label, url, secret, model, effort)
                    secret = ""
                    onDone()
                }
            }
        )
    }
    if (confirmDelete && provider != null) {
        MedboxConfirmDialog(
            title = "删除${provider.label}？", message = "同时移除密钥和关联的模型选择。",
            confirmText = "删除", isDanger = true, onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                action.run { viewModel.deleteProvider(provider.id); onDone() }
            }
        )
    }
}

@Composable
internal fun AiTaskRoutes(ai: AiProviderState, viewModel: SettingsViewModel) {
    var editing by remember { mutableStateOf<AiTask?>(null) }
    AiTask.entries.forEach { task ->
        val route = ai.routes[task]
        val provider = ai.providers.find { it.id == route?.providerId }
        MedboxPickerField(
            label = task.title,
            valueText = if (route != null && provider != null) "${provider.label} · ${route.model}" +
                (if (task == AiTask.Chat) " · ${route.reasoningEffort.label}" else "") else "",
            placeholder = "未设置",
            onClick = { editing = task },
            modifier = Modifier.testTag("ai_route_${task.name}")
        )
    }
    editing?.let { task ->
        MedboxBottomSheet(task.title, onDismissRequest = { editing = null }) {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RouteEditor(task, ai, viewModel) { editing = null }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RouteEditor(
    task: AiTask, ai: AiProviderState, viewModel: SettingsViewModel, onDone: () -> Unit
) {
    val original = ai.routes[task]
    var selectedId by remember { mutableStateOf(original?.providerId ?: ai.providers.first().id) }
    val current = ai.providers.find { it.id == selectedId } ?: ai.providers.first()
    val action = rememberAction()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ai.providers.forEach { provider ->
            MedboxButton(
                text = provider.label, enabled = !action.busy,
                variant = if (current.id == provider.id) MedboxButtonVariant.Filled else MedboxButtonVariant.Tonal,
                onClick = { selectedId = provider.id }
            )
        }
    }
    key(current.id) {
        val initial = original?.takeIf { it.providerId == current.id }?.model
            ?: current.defaultModel.takeIf { task == AiTask.Chat }.orEmpty()
        var model by remember { mutableStateOf(initial) }
        var effort by remember {
            mutableStateOf(original?.takeIf { it.providerId == current.id }?.reasoningEffort ?: ReasoningEffort.Default)
        }
        if (!current.hasKey) Text("请先编辑服务商，补充密钥", color = MaterialTheme.colorScheme.error)
        ModelField("模型名称", model, { model = it }, current.hasKey && !action.busy) {
            viewModel.listAiModels(current.id, current.baseUrl, "")
        }
        if (task == AiTask.Chat) ReasoningPicker(effort) { effort = it }
        action.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (original != null) {
                MedboxButton(
                    text = "停用", variant = MedboxButtonVariant.Text, enabled = !action.busy,
                    onClick = { action.run { viewModel.setAiRoute(task, null); onDone() } }
                )
            }
            MedboxButton(
                text = "保存", loading = action.busy, enabled = current.hasKey && model.isNotBlank(),
                onClick = { action.run { viewModel.setAiRoute(task, AiRoute(current.id, model, effort)); onDone() } },
                modifier = Modifier.weight(1f).testTag("ai_route_save")
            )
        }
    }
}

@Composable
private fun ReasoningPicker(value: ReasoningEffort, onChange: (ReasoningEffort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    MedboxPickerField(
        label = "思考等级", valueText = value.label,
        onClick = { open = true }, modifier = Modifier.testTag("ai_reasoning_effort")
    )
    if (open) {
        MedboxSelectSheet(
            title = "思考等级",
            options = ReasoningEffort.entries.map { MedboxSelectOption(it, it.label) },
            selectedValue = value, onSelect = onChange, onDismiss = { open = false }
        )
    }
}

@Composable
private fun ModelField(
    label: String,
    value: String,
    onValue: (String) -> Unit,
    canLoad: Boolean,
    fetch: suspend () -> List<String>
) {
    val action = rememberAction()
    var choices by remember { mutableStateOf<List<String>?>(null) }
    var query by remember { mutableStateOf("") }
    OutlinedTextField(
        value = value, onValueChange = onValue,
        label = { Text(label) }, singleLine = true,
        shape = RoundedCornerShape(18.dp), colors = medboxExpressiveFieldColors(),
        modifier = Modifier.fillMaxWidth().testTag("ai_model_input")
    )
    MedboxButton(
        text = if (choices == null) "获取模型列表" else "收起列表",
        variant = MedboxButtonVariant.Tonal, loading = action.busy, enabled = canLoad,
        modifier = Modifier.fillMaxWidth().testTag("ai_load_models"),
        onClick = {
            query = ""
            if (choices != null) choices = null
            else action.run { choices = fetch() }
        }
    )
    action.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    com.medbox.app.nativeapp.ui.components.MedboxSwap(choices) { list ->
        val models = list ?: return@MedboxSwap
        if (models.size > 6) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text("搜索模型") }, shape = RoundedCornerShape(18.dp),
                colors = medboxExpressiveFieldColors(), modifier = Modifier.fillMaxWidth()
            )
        }
        val matches = remember(models, query) { models.filter { it.contains(query.trim(), ignoreCase = true) } }
        if (matches.isEmpty()) {
            Text(if (models.isEmpty()) "未返回模型，可手动填写" else "没有匹配的模型")
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 240.dp)) {
                items(matches, key = { it }) { name ->
                    Surface(
                        onClick = { onValue(name); choices = null },
                        color = if (value == name) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(14.dp))
                    }
                }
            }
        }
    }
}
