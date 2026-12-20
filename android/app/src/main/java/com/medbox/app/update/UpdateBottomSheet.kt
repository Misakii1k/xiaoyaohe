package com.medbox.app.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.medbox.app.ui.components.ExpressiveButton
import com.medbox.app.ui.components.ExpressiveLinearWavyProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.medbox.app.BuildConfig

@Composable
fun NativeUpdateBottomSheet(
    state: NativeUpdateState,
    onDismiss: () -> Unit,
    onStartDownload: (ReleaseInfo) -> Unit,
    onInstall: (ReleaseInfo, java.io.File) -> Unit,
    onSnooze: () -> Unit,
    onSkip: (Int) -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val release = when (state) {
                is NativeUpdateState.Available -> state.release
                is NativeUpdateState.Downloading -> state.release
                is NativeUpdateState.Verifying -> state.release
                is NativeUpdateState.ReadyToInstall -> state.release
                is NativeUpdateState.Error -> state.release
                else -> null
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Column {
                    Text(
                        text = if (release != null) "发现新版本 v${release.version}" else "应用更新",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = buildString {
                            append("当前 v${BuildConfig.VERSION_NAME}")
                            if (release != null && release.fileSize > 0) {
                                append(" · 安装包 ${formatByteSize(release.fileSize)}")
                            }
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (release != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "本次更新内容",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        release.notes.forEach { note ->
                            Text(
                                text = "• $note",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }

            when (state) {
                is NativeUpdateState.Downloading -> {
                    val progress = (state.percent / 100f).coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExpressiveLinearWavyProgressIndicator(
                            progress = progress,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = if (state.reconnecting) {
                                    "网络波动，正在重连 (${state.attempt}/${state.maxAttempts})..."
                                } else {
                                    "${state.threads} 线程断点续传 · ${formatSpeed(state.speedBytesPerSec)}"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "${state.percent}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                is NativeUpdateState.Verifying -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExpressiveLinearWavyProgressIndicator(progress = null, modifier = Modifier.fillMaxWidth())
                        Text(
                            text = "正在校验安装包安全性...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                is NativeUpdateState.ReadyToInstall -> {
                    ExpressiveButton(
                        onClick = { onInstall(state.release, state.apkFile) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Icon(Icons.Rounded.InstallMobile, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("立即安装 v${state.release.version}")
                    }
                }

                is NativeUpdateState.Available -> {
                    ExpressiveButton(
                        onClick = { onStartDownload(state.release) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("立即下载更新（${NativeAppUpdater.DOWNLOAD_THREADS} 线程续传）")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        TextButton(onClick = onSnooze, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("明天提醒")
                        }
                        TextButton(
                            onClick = { onSkip(state.release.versionCode) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("跳过此版本")
                        }
                    }
                }

                is NativeUpdateState.Error -> {
                    Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (state.release != null) {
                        FilledTonalButton(
                            onClick = { onStartDownload(state.release) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                        ) {
                            Text("继续下载（保留断点）")
                        }
                    }
                }

                is NativeUpdateState.UpToDate -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = "当前已是最新版本 v${state.currentVersion}",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                    }
                }

                else -> Unit
            }

            Spacer(Modifier.height(12.dp))
        }
    }
}
