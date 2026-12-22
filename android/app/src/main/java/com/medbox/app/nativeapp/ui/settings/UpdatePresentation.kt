package com.medbox.app.nativeapp.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.medbox.app.BuildConfig
import com.medbox.app.nativeapp.ui.assistant.AssistantMarkdownContent
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.update.AppReleaseManifest

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpdateIdentity(latest: AppReleaseManifest?) {
    val context = LocalContext.current
    val icon = remember(context) {
        context.packageManager.getApplicationIcon(context.applicationInfo).toBitmap(192, 192).asImageBitmap()
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Image(icon, null, Modifier.size(64.dp).clip(RoundedCornerShape(16.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                if (latest == null) "小药盒" else "发现新版本",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "v${latest?.version ?: BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Text(
                        if (latest != null) "完整安装" else if (BuildConfig.DEBUG) "测试版" else "正式版",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun UpdateNotes(latest: AppReleaseManifest?) {
    val raw = latest?.releaseNotes ?: BuildConfig.RELEASE_NOTES
    val notes = remember(raw) {
        raw.replace(Regex("(?s)<!--.*?-->"), "")
            .replace(Regex("(?m)^#\\s+.*更新说明.*$"), "")
            .replace(Regex("(?m)^[ \\t]*\\d+[.)、]\\s+"), "- ")
            .trim()
    }
    if (notes.isBlank()) return
    // Long notes written as bold titles plus descriptions can be skimmed or read in full.
    val summary = remember(notes) {
        val lines = notes.lines().filter { it.isNotBlank() }
        val titles = lines.mapNotNull { Regex("^[-*]\\s+\\*\\*([^*]+)\\*\\*[：:]").find(it.trim())?.groupValues?.get(1) }
        if (titles.size == lines.size && notes.length > 120) titles.joinToString("\n") { "- $it" } else null
    }
    var expanded by remember(notes) { mutableStateOf(false) }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (latest == null) "本版更新" else "更新内容",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() }
            )
            if (summary != null) {
                MedboxButton(
                    text = if (expanded) "收起" else "展开详情",
                    onClick = { expanded = !expanded },
                    variant = MedboxButtonVariant.Text
                )
            }
        }
        com.medbox.app.nativeapp.ui.components.MedboxSwap(if (expanded) notes else summary ?: notes) {
            AssistantMarkdownContent(it)
        }
    }
}
