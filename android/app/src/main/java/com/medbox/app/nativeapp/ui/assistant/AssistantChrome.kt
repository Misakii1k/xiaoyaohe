package com.medbox.app.nativeapp.ui.assistant

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.components.*

@Composable
internal fun ConversationHeader(
    state: AssistantUiState, back: () -> Unit, settings: () -> Unit, history: () -> Unit, newChat: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val background = if (state.streaming) colors.surface else Color.Transparent
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(color = background, shape = CircleShape) {
            MedboxIconButton(Icons.AutoMirrored.Rounded.ArrowBack, "返回", back, Modifier.testTag("assistant_back_btn"))
        }
        Surface(onClick = settings, color = Color.Transparent, shape = RoundedCornerShape(18.dp),
            modifier = Modifier.weight(1f).testTag("assistant_settings_btn")) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("盒宝", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                if (state.hasConfiguredModel && state.configuredModelName.isNotBlank()) {
                    Text(state.configuredModelName, style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).padding(start = 6.dp))
                }
                Icon(Icons.Rounded.ExpandMore, "AI 模型设置", Modifier.size(18.dp))
            }
        }
        Surface(color = background, shape = CircleShape) {
            Row {
                MedboxIconButton(Icons.Rounded.Edit, "新建对话", newChat, Modifier.testTag("assistant_new_session_btn"))
                MedboxIconButton(Icons.Rounded.History, "历史会话", history, Modifier.testTag("assistant_sessions_btn"))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ConversationComposer(
    state: AssistantUiState, light: AssistantEnergy, value: String, change: (String) -> Unit,
    camera: () -> Unit, gallery: () -> Unit, remove: (Int) -> Unit, stop: () -> Unit, send: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val context = LocalContext.current
    var attachments by remember { mutableStateOf(false) }
    val hasSpeech = remember(context) {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).resolveActivity(context.packageManager) != null
    }
    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                ?.takeIf { it.isNotBlank() }?.let { change(value + it) }
        }
    }
    val canSend = value.isNotBlank() || state.attachedImageDataUrls.isNotEmpty()
    Surface(
        color = colors.surface, shape = RoundedCornerShape(38.dp), shadowElevation = 3.dp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().assistantOutline(light)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (state.attachedImageDataUrls.isNotEmpty()) {
                FlowRow(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.attachedImageDataUrls.indices.forEach { i ->
                        Surface(onClick = { remove(i) }, shape = CircleShape, color = colors.primaryContainer) {
                            Text("图片 ${i + 1}  ×", Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MedboxIconButton(Icons.Rounded.Add, "添加图片", { attachments = true },
                    enabled = !state.streaming && state.attachedImageDataUrls.size < AssistantViewModel.MAX_ATTACHMENTS)
                BasicTextField(
                    value, change, maxLines = 5, cursorBrush = SolidColor(colors.primary),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                    modifier = Modifier.weight(1f).testTag("assistant_input"),
                    decorationBox = { field ->
                        Box(Modifier.heightIn(min = 48.dp).padding(vertical = 10.dp), contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) Text("问问盒宝", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                            field()
                        }
                    }
                )
                Surface(color = if (state.streaming) colors.surfaceContainerHigh else colors.primaryContainer, shape = CircleShape) {
                    when {
                        state.streaming -> MedboxIconButton(Icons.Rounded.Stop, "停止生成", stop, tint = colors.onSurface)
                        canSend -> MedboxIconButton(Icons.Rounded.ArrowUpward, "发送消息", {
                            focus.clearFocus()
                            send()
                        }, Modifier.testTag("assistant_send_btn"), tint = colors.onPrimaryContainer)
                        !hasSpeech -> MedboxIconButton(Icons.Rounded.PhotoCamera, "拍照添加图片", camera, tint = colors.onPrimaryContainer)
                        else -> MedboxIconButton(Icons.Rounded.Mic, "系统语音输入", {
                            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                            try {
                                voice.launch(intent)
                            } catch (_: android.content.ActivityNotFoundException) {
                                android.widget.Toast.makeText(context, "系统未提供语音输入", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }, tint = colors.onPrimaryContainer)
                    }
                }
            }
        }
    }
    if (attachments) MedboxBottomSheet("添加图片", onDismissRequest = { attachments = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MedboxButton("拍照", { attachments = false; camera() }, Modifier.weight(1f),
                variant = MedboxButtonVariant.Tonal, leadingIcon = Icons.Rounded.PhotoCamera)
            MedboxButton("相册", { attachments = false; gallery() }, Modifier.weight(1f),
                variant = MedboxButtonVariant.Tonal, leadingIcon = Icons.Rounded.PhotoLibrary)
        }
    }
}
