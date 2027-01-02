package com.example.dshlite

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.theme.MochiTheme

/**
 * DSH Go 风格的模型选择面板：渠道 chip 过滤 + 两列模型卡 + 思考档位。
 * 与 DSH Go 一样没有搜索框；点模型立即生效，有多个思考档位时继续选择。
 */
@Composable
fun ModelPickerSheet(
    catalog: ModelCatalog,
    current: ModelSelection?,
    onSelect: (ModelSelection) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
    title: String = "选择模型",
) {
    val sheet = rememberMochiSheetState()
    LaunchedEffect(Unit) { sheet.show() }
    val groups = catalog.groups.filter { it.models.isNotEmpty() }
    val initialProvider = current?.provider?.takeIf { p -> groups.any { it.id == p } } ?: groups.firstOrNull()?.id
    var providerFilter by remember { mutableStateOf(initialProvider) }
    var pending by remember { mutableStateOf(current) }
    val colors = MochiTheme.colorScheme

    MochiSheet(sheet, onDismiss = onDismiss) {
        MochiSheetHeader(title)
        MochiSheetContent {
            if (groups.isEmpty()) {
                MochiText(
                    "还没有可用模型。先在模型渠道里配置 API Key 或添加自定义渠道。",
                    color = colors.onSurfaceVariant,
                    style = MochiTheme.textStyles.subhead,
                )
                MochiButton(onClick = onManage, style = MochiButtonStyle.Tonal) {
                    MochiText("管理模型")
                }
                return@MochiSheetContent
            }

            if (groups.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    groups.forEach { group ->
                        MochiChip(
                            label = group.name,
                            selected = group.id == providerFilter,
                            onClick = { providerFilter = group.id },
                        )
                    }
                }
            }

            val group = groups.firstOrNull { it.id == providerFilter } ?: groups.first()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                group.models.chunked(2).forEach { rowModels ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        rowModels.forEach { model ->
                            val selected = pending?.provider == group.id && pending?.model == model.id
                            ModelCard(
                                model = model,
                                selected = selected,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    val effort = startingEffort(
                                        model,
                                        pending?.takeIf { it.provider == group.id && it.model == model.id }?.reasoningEffort,
                                    )
                                    val selection = ModelSelection(group.id, model.id, effort)
                                    pending = selection
                                    onSelect(selection)
                                    if (model.efforts.size < 2) onDismiss()
                                },
                            )
                        }
                        if (rowModels.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }

            val selectedModel = pending?.let { catalog.find(it) }

            if (selectedModel != null && selectedModel.efforts.size >= 2) {
                MochiText(
                    "思考深度",
                    style = MochiTheme.textStyles.subhead,
                    color = colors.onSurfaceVariant,
                )
                val efforts = selectedModel.efforts
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    efforts.chunked(4).forEach { row ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            row.forEach { effort ->
                                MochiChip(
                                    label = effort.name,
                                    selected = pending?.reasoningEffort == effort.id,
                                    onClick = {
                                        val sel = pending ?: return@MochiChip
                                        val next = sel.copy(reasoningEffort = effort.id)
                                        pending = next
                                        onSelect(next)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (row.size < 4) repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
            }
            MochiButton(
                onClick = {
                    onManage()
                    onDismiss()
                },
                style = MochiButtonStyle.Text,
                modifier = Modifier.fillMaxWidth(),
            ) {
                MochiText("管理模型 ›")
            }
        }
    }
}

@Composable
private fun ModelCard(
    model: ModelEntry,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(
                if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
            )
            .border(
                width = if (selected) 1.5.dp else 0.dp,
                color = if (selected) colors.primary else colors.surfaceContainerHigh,
                shape = shape,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                MochiText(
                    text = model.name,
                    style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!model.description.isNullOrBlank()) {
                    Spacer(Modifier.height(2.dp))
                    MochiText(
                        text = model.description,
                        style = MochiTheme.textStyles.footnote,
                        color = colors.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .border(1.5.dp, if (selected) colors.primary else colors.outlineVariant, RoundedCornerShape(50))
                    .padding(2.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(50))
                            .background(colors.primary)
                            .padding(3.dp),
                    ) {
                        MochiText("✓", style = MochiTheme.textStyles.labelSmall, color = colors.onPrimary)
                    }
                } else {
                    Spacer(Modifier.padding(5.dp))
                }
            }
        }
    }
}
