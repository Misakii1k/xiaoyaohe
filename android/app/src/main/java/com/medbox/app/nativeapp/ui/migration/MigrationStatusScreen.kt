package com.medbox.app.nativeapp.ui.migration

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.migration.LegacyMigrationState
import com.medbox.app.nativeapp.migration.LegacyMigrationSummary
import com.medbox.app.nativeapp.ui.components.MedboxButton
import com.medbox.app.nativeapp.ui.components.MedboxButtonVariant
import com.medbox.app.nativeapp.ui.components.MedboxErrorState
import com.medbox.app.nativeapp.ui.components.MedboxScaffold
import com.medbox.app.nativeapp.ui.components.MedboxStatusBadge
import com.medbox.app.nativeapp.ui.components.MedboxStatusTone
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens

/**
 * User-facing migration progress, verified summary, and recoverable retry / backup fallback UI.
 * Never exposes technical stack traces; all interactive controls follow the >= 48dp M3E baseline.
 */
@Composable
fun MigrationStatusScreen(
    state: LegacyMigrationState,
    onStartOrRetry: () -> Unit,
    onContinue: () -> Unit,
    onImportBackupFallback: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    MedboxScaffold(modifier = modifier.testTag("migration_screen")) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MedboxSpacing.Space5, vertical = MedboxSpacing.Space6)
        ) {
            Text(
                text = "升级药箱数据",
                style = MaterialTheme.typography.headlineLarge,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "旧版本药品、提醒、服药记录、库存与照片会自动无损导入新版本，导入完成前原有数据不会改动。",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            when (state) {
                is LegacyMigrationState.Idle -> {
                    Surface(
                        shape = MedboxShapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                            modifier = Modifier.padding(MedboxSpacing.Space5)
                        ) {
                            Text(text = "准备就绪", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "整个过程在手机本地离线完成，无需联网。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            MedboxButton(
                                text = "开始导入旧数据",
                                onClick = onStartOrRetry,
                                leadingIcon = Icons.Rounded.Sync,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("migration_start_btn")
                            )
                        }
                    }
                }

                is LegacyMigrationState.Running -> {
                    Surface(
                        shape = MedboxShapes.large,
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
                            modifier = Modifier.padding(MedboxSpacing.Space5)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = state.stageLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${(state.progressFraction * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { state.progressFraction.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp),
                                color = MaterialTheme.colorScheme.primary,
                                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh
                            )
                            Text(
                                text = "请稍候，期间退出也不会丢失旧数据，下次打开可继续。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                is LegacyMigrationState.Completed -> {
                    MigrationSummaryCard(summary = state.summary)
                    MedboxButton(
                        text = "进入小药盒",
                        onClick = onContinue,
                        leadingIcon = Icons.Rounded.CheckCircle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("migration_continue_btn")
                    )
                }

                is LegacyMigrationState.Failed -> {
                    MedboxErrorState(
                        title = "暂未完成导入",
                        description = state.userMessage,
                        onRetry = if (state.retryable) onStartOrRetry else null,
                        retryLabel = "重新导入"
                    )
                    if (onImportBackupFallback != null) {
                        MedboxButton(
                            text = "从备份文件导入",
                            onClick = onImportBackupFallback,
                            variant = MedboxButtonVariant.Tonal,
                            leadingIcon = Icons.Rounded.FolderOpen,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("migration_backup_fallback_btn")
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MigrationSummaryCard(summary: LegacyMigrationSummary) {
    val ok = MedboxThemeTokens.extendedColors.ok
    val displayRows = listOf(
        "药品档案" to (summary.tableCounts["meds"] ?: 0),
        "提醒计划" to (summary.tableCounts["rules"] ?: 0),
        "服药记录" to (summary.tableCounts["logs"] ?: 0),
        "库存记录" to (summary.tableCounts["inventoryLogs"] ?: 0),
        "药盒照片" to (summary.tableCounts["photos"] ?: 0),
        "助手对话" to (summary.tableCounts["assistantMessages"] ?: 0)
    )

    Surface(
        shape = MedboxShapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MedboxElevation.BorderWidth, ok.border),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("migration_summary_card")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3),
            modifier = Modifier.padding(MedboxSpacing.Space5)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = ok.fg
                    )
                    Text(
                        text = if (summary.alreadyCompleted) "数据已完成核对" else "数据已无损导入",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                MedboxStatusBadge(label = "校验通过", tone = MedboxStatusTone.Ok)
            }

            displayRows.forEach { (label, count) ->
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "$count 项",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            if (summary.migratedSecretsCount > 0) {
                Spacer(modifier = Modifier.height(MedboxSpacing.Space1))
                Text(
                    text = "已将 ${summary.migratedSecretsCount} 项账号与模型凭据安全迁入本机加密保险库。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
