package com.example.dshlite

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiSegmentedControl
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.theme.MochiTheme

/** 思考深度调节：独立面板，直接从输入框上方「思考：」入口打开，实时切换当前模型的 reasoningEffort。 */
@Composable
fun EffortPickerSheet(
    efforts: List<EffortInfo>,
    current: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberMochiSheetState()
    LaunchedEffect(Unit) { sheet.show() }
    val colors = MochiTheme.colorScheme
    var selectedIndex by remember { mutableStateOf(efforts.indexOfFirst { it.id == current }.coerceAtLeast(0)) }
    MochiSheet(sheet, onDismiss = onDismiss) {
        MochiSheetHeader("思考深度")
        MochiSheetContent {
            MochiText(
                "调节模型的推理深度；档位越高通常思考越充分，响应也更慢。",
                color = colors.onSurfaceVariant,
                style = MochiTheme.textStyles.footnote,
            )
            MochiSegmentedControl(
                selectedIndex = selectedIndex,
                onSelect = { index ->
                    selectedIndex = index
                    val effort = efforts.getOrNull(index) ?: return@MochiSegmentedControl
                    onSelect(effort.id)
                    onDismiss()
                },
                items = efforts.map { it.name }.toImmutableList(),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}
