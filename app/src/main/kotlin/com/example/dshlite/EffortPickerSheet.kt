package com.example.dshlite

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ui.feice.mochi.basic.MochiChip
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
    MochiSheet(sheet, onDismiss = onDismiss) {
        MochiSheetHeader("思考深度")
        MochiSheetContent {
            MochiText(
                "调节模型的推理深度；档位越高通常思考越充分，响应也更慢。",
                color = colors.onSurfaceVariant,
                style = MochiTheme.textStyles.footnote,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                efforts.chunked(4).forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        row.forEach { effort ->
                            MochiChip(
                                label = effort.name,
                                selected = effort.id == current,
                                onClick = {
                                    onSelect(effort.id)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (row.size < 4) repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
