package com.medbox.app.nativeapp.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.medbox.app.nativeapp.ui.theme.MedboxElevation
import com.medbox.app.nativeapp.ui.theme.MedboxShapes
import com.medbox.app.nativeapp.ui.theme.MedboxSpacing
import com.medbox.app.nativeapp.ui.theme.MedboxThemeTokens
import kotlin.math.roundToInt

@Composable
fun MedboxStepper(
    value: Double,
    onValueChange: (Double) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    minValue: Double = 0.0,
    maxValue: Double = 9999.0,
    step: Double = 1.0,
    unit: String? = null,
    allowDecimal: Boolean = false,
    minusTag: String? = null,
    plusTag: String? = null,
    valueTag: String? = null
) {
    val minTouch = MedboxThemeTokens.minTouchTarget
    val formatted = remember(value, allowDecimal) { formatStepperValue(value, allowDecimal) }
    var textInput by remember { mutableStateOf(formatted) }

    LaunchedEffect(formatted) {
        if (textInput.toDoubleOrNull() != value) {
            textInput = formatted
        }
    }

    val canDecrease = value > minValue + 1e-6
    val canIncrease = value < maxValue - 1e-6

    Column(
        verticalArrangement = Arrangement.spacedBy(MedboxSpacing.Space1),
        modifier = modifier
    ) {
        if (label.isNotBlank()) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        Surface(
            shape = MedboxShapes.medium,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MedboxElevation.BorderWidth, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(
                    onClick = {
                        val next = (value - step).coerceIn(minValue, maxValue)
                        onValueChange(roundStepper(next))
                    },
                    enabled = canDecrease,
                    shape = MedboxShapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = if (canDecrease) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = minTouch, minHeight = minTouch)
                        .semantics {
                            role = Role.Button
                            contentDescription = "减少$label"
                        }
                        .let { if (minusTag != null) it.testTag(minusTag) else it }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.defaultMinSize(minWidth = minTouch, minHeight = minTouch)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Remove,
                            contentDescription = null
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = MedboxSpacing.Space2)
                ) {
                    BasicTextField(
                        value = textInput,
                        onValueChange = { raw ->
                            val cleaned = raw.filter { ch ->
                                ch.isDigit() || (allowDecimal && ch == '.')
                            }
                            textInput = cleaned
                            cleaned.toDoubleOrNull()?.let { parsed ->
                                onValueChange(roundStepper(parsed.coerceIn(minValue, maxValue)))
                            }
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            fontFeatureSettings = "tnum"
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (allowDecimal) KeyboardType.Decimal else KeyboardType.Number
                        ),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .semantics {
                                contentDescription = "$label 数值 $formatted${unit.orEmpty()}"
                            }
                            .let { if (valueTag != null) it.testTag(valueTag) else it }
                    )
                    if (!unit.isNullOrBlank()) {
                        Text(
                            text = unit,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(start = MedboxSpacing.Space1)
                        )
                    }
                }

                Surface(
                    onClick = {
                        val next = (value + step).coerceIn(minValue, maxValue)
                        onValueChange(roundStepper(next))
                    },
                    enabled = canIncrease,
                    shape = MedboxShapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = if (canIncrease) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                    },
                    modifier = Modifier
                        .defaultMinSize(minWidth = minTouch, minHeight = minTouch)
                        .semantics {
                            role = Role.Button
                            contentDescription = "增加$label"
                        }
                        .let { if (plusTag != null) it.testTag(plusTag) else it }
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.defaultMinSize(minWidth = minTouch, minHeight = minTouch)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null
                        )
                    }
                }
            }
        }
    }
}

private fun roundStepper(value: Double): Double = (value * 1000.0).roundToInt() / 1000.0

private fun formatStepperValue(value: Double, allowDecimal: Boolean): String {
    val rounded = roundStepper(value)
    return if (!allowDecimal || rounded % 1.0 == 0.0) {
        rounded.toInt().toString()
    } else {
        rounded.toBigDecimal().stripTrailingZeros().toPlainString()
    }
}
