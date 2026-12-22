package com.medbox.app.nativeapp.ui.components

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccessTime
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Medication
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxTheme
import kotlinx.coroutines.launch

/**
 * Design-system showcase composable for Phase 1 component verification & IDE previews.
 * Strictly demonstrates shared M3E primitives without fabricated medication domain records.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MedboxDesignSystemShowcase(
    darkTheme: Boolean,
    dynamicColor: Boolean,
    careMode: Boolean,
    onToggleDarkTheme: () -> Unit,
    onToggleDynamicColor: () -> Unit,
    onToggleCareMode: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var selectedSegment by remember { mutableStateOf("sort") }
    var morningSelected by remember { mutableStateOf(true) }
    var stepperCount by remember { mutableDoubleStateOf(1.0) }
    var selectedTime by remember { mutableStateOf("08:00") }
    var selectedDate by remember { mutableStateOf("2026-12-20") }
    var showTimePicker by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showConfirmDialog by remember { mutableStateOf(false) }
    var cardSelected by remember { mutableStateOf(false) }

    MedboxTheme(
        darkTheme = darkTheme,
        dynamicColor = dynamicColor,
        careMode = careMode
    ) {
        MedboxScaffold(
            modifier = Modifier.testTag("preview_root"),
            snackbarHostState = snackbarHostState
        ) { innerPadding ->
            Column(
                verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space4),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MedboxSpacing.Space4, vertical = MedboxSpacing.Space3)
            ) {
                Text(
                    text = "小药盒原生设计系统",
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier
                        .testTag("preview_header")
                        .semantics { heading() }
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                ) {
                    MedboxButton(
                        text = if (darkTheme) "浅色模式" else "深色模式",
                        onClick = onToggleDarkTheme,
                        variant = MedboxButtonVariant.Tonal,
                        modifier = Modifier.testTag("toggle_dark_mode")
                    )
                    MedboxButton(
                        text = if (dynamicColor) "品牌青绿" else "动态取色",
                        onClick = onToggleDynamicColor,
                        variant = MedboxButtonVariant.Outlined,
                        modifier = Modifier.testTag("toggle_dynamic_color")
                    )
                    MedboxButton(
                        text = if (careMode) "标准字号" else "关怀大字",
                        onClick = onToggleCareMode,
                        variant = MedboxButtonVariant.Tonal,
                        modifier = Modifier.testTag("toggle_care_mode")
                    )
                }

                MedboxStepProgressBar(
                    currentStep = 2,
                    totalSteps = 3,
                    stepTitle = "设定提醒与用量"
                )

                Column(verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)) {
                    MedboxButton(
                        text = "主要操作",
                        onClick = {},
                        variant = MedboxButtonVariant.Filled,
                        leadingIcon = Icons.Rounded.CheckCircle,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_filled")
                    )
                    MedboxButton(
                        text = "次级操作",
                        onClick = {},
                        variant = MedboxButtonVariant.Tonal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_tonal")
                    )
                    MedboxButton(
                        text = "描边操作",
                        onClick = {},
                        variant = MedboxButtonVariant.Outlined,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_outlined")
                    )
                    MedboxButton(
                        text = "删除确认",
                        onClick = { showConfirmDialog = true },
                        variant = MedboxButtonVariant.Danger,
                        leadingIcon = Icons.Rounded.Delete,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_danger")
                    )
                    MedboxButton(
                        text = "触发撤销提示",
                        onClick = {
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    MedboxSnackbarVisuals(
                                        message = "操作已记录",
                                        actionLabel = "撤销"
                                    )
                                )
                            }
                        },
                        variant = MedboxButtonVariant.Text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("btn_text")
                    )
                }

                MedboxSegmentedControl(
                    options = listOf(
                        MedboxSegmentOption("sort", "分药后扣库存"),
                        MedboxSegmentOption("intake", "服药后扣库存")
                    ),
                    selectedValue = selectedSegment,
                    onSelect = { selectedSegment = it },
                    itemTagPrefix = "segment_item"
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                ) {
                    MedboxStatusBadge(label = "已服药", tone = MedboxStatusTone.Ok)
                    MedboxStatusBadge(label = "待补充", tone = MedboxStatusTone.Warn)
                    MedboxStatusBadge(label = "已过期", tone = MedboxStatusTone.Danger)
                    MedboxStatusBadge(label = "提示", tone = MedboxStatusTone.Info)
                    MedboxStatusBadge(label = "未开启", tone = MedboxStatusTone.Muted)
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2),
                    verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space2)
                ) {
                    MedboxSlotChip(
                        label = "早上",
                        slotKind = MedboxSlotKind.Morning,
                        selected = morningSelected,
                        onClick = { morningSelected = !morningSelected },
                        icon = Icons.Rounded.WbSunny,
                        modifier = Modifier.testTag("slot_chip_morning")
                    )
                    MedboxSlotChip(label = "中午", slotKind = MedboxSlotKind.Noon)
                    MedboxSlotChip(label = "晚上", slotKind = MedboxSlotKind.Evening)
                    MedboxSlotChip(label = "睡前", slotKind = MedboxSlotKind.Bedtime)
                }

                MedboxStepper(
                    value = stepperCount,
                    onValueChange = { stepperCount = it },
                    label = "每日片数",
                    minValue = 0.5,
                    maxValue = 20.0,
                    step = 0.5,
                    unit = "片",
                    allowDecimal = true,
                    minusTag = "stepper_minus",
                    plusTag = "stepper_plus",
                    valueTag = "stepper_value"
                )

                MedboxPickerField(
                    label = "提醒时间",
                    valueText = selectedTime,
                    onClick = { showTimePicker = true },
                    leadingIcon = Icons.Rounded.AccessTime
                )
                MedboxPickerField(
                    label = "到期日期",
                    valueText = selectedDate,
                    onClick = { showDatePicker = true },
                    leadingIcon = Icons.Rounded.CalendarMonth
                )

                Row(horizontalArrangement = Arrangement.spacedBy(MedboxSpacing.Space3)) {
                    MedboxSelectableCard(
                        selected = cardSelected,
                        onClick = { cardSelected = !cardSelected },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(text = "轻量选中卡片", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = if (cardSelected) "已选中（2dp 主色描边）" else "点击切换选中态",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = MedboxShapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = MedboxElevation.None,
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(modifier = Modifier.padding(MedboxSpacing.Space4)) {
                            Text(text = "实色容器", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "零模糊、高帧率",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                MedboxEmptyState(
                    title = "当前没有记录",
                    description = "真实空态仅引导用户添加，不展示虚拟示例。",
                    icon = Icons.Rounded.Medication,
                    primaryActionLabel = "添加记录",
                    onPrimaryAction = {}
                )

                MedboxErrorState(
                    title = "暂时无法读取",
                    description = "请稍后重试，现有本地数据未受影响。",
                    onRetry = {}
                )
            }
        }

        if (showTimePicker) {
            val parts = selectedTime.split(":")
            MedboxTimePickerSheet(
                title = "选择提醒时间",
                initialHour = parts.getOrNull(0)?.toIntOrNull() ?: 8,
                initialMinute = parts.getOrNull(1)?.toIntOrNull() ?: 0,
                onConfirm = { h, m ->
                    selectedTime = "%02d:%02d".format(h, m)
                    showTimePicker = false
                },
                onDismiss = { showTimePicker = false }
            )
        }

        if (showDatePicker) {
            MedboxDatePickerSheet(
                title = "选择日期",
                initialLocalDate = selectedDate,
                onConfirm = { localDate ->
                    selectedDate = localDate
                    showDatePicker = false
                },
                onDismiss = { showDatePicker = false }
            )
        }

        if (showConfirmDialog) {
            MedboxConfirmDialog(
                title = "确认删除此记录？",
                message = "删除后可从回收站恢复。",
                confirmText = "删除",
                isDanger = true,
                onConfirm = { showConfirmDialog = false },
                onDismiss = { showConfirmDialog = false }
            )
        }
    }
}

@Preview(name = "Phone Light 390dp", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewPhoneLight() {
    MedboxDesignSystemShowcase(
        darkTheme = false,
        dynamicColor = false,
        careMode = false,
        onToggleDarkTheme = {},
        onToggleDynamicColor = {},
        onToggleCareMode = {}
    )
}

@Preview(
    name = "Phone Dark 390dp",
    widthDp = 390,
    heightDp = 844,
    uiMode = Configuration.UI_MODE_NIGHT_YES,
    showBackground = true
)
@Composable
private fun PreviewPhoneDark() {
    MedboxDesignSystemShowcase(
        darkTheme = true,
        dynamicColor = false,
        careMode = false,
        onToggleDarkTheme = {},
        onToggleDynamicColor = {},
        onToggleCareMode = {}
    )
}

@Preview(name = "Phone Dynamic Color", widthDp = 390, heightDp = 844, showBackground = true)
@Composable
private fun PreviewDynamicColor() {
    MedboxDesignSystemShowcase(
        darkTheme = false,
        dynamicColor = true,
        careMode = false,
        onToggleDarkTheme = {},
        onToggleDynamicColor = {},
        onToggleCareMode = {}
    )
}

@Preview(name = "Care Mode Narrow 320dp", widthDp = 320, heightDp = 700, showBackground = true)
@Composable
private fun PreviewCareModeNarrow() {
    MedboxDesignSystemShowcase(
        darkTheme = false,
        dynamicColor = false,
        careMode = true,
        onToggleDarkTheme = {},
        onToggleDynamicColor = {},
        onToggleCareMode = {}
    )
}

@Preview(name = "Landscape Phone 844x390", widthDp = 844, heightDp = 390, showBackground = true)
@Composable
private fun PreviewLandscape() {
    MedboxDesignSystemShowcase(
        darkTheme = false,
        dynamicColor = false,
        careMode = false,
        onToggleDarkTheme = {},
        onToggleDynamicColor = {},
        onToggleCareMode = {}
    )
}

@Preview(name = "Tablet 1024x768", widthDp = 1024, heightDp = 768, showBackground = true)
@Composable
private fun PreviewTablet() {
    MedboxDesignSystemShowcase(
        darkTheme = false,
        dynamicColor = false,
        careMode = false,
        onToggleDarkTheme = {},
        onToggleDynamicColor = {},
        onToggleCareMode = {}
    )
}
