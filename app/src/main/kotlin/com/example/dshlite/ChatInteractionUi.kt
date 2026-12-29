package com.example.dshlite

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.theme.MochiTheme

/**
 * 显示当前需要用户处理的审批或提问。一次显示一个；回答后下一个会自然浮出。
 */
@Composable
fun InteractionCard(
    interaction: ChatInteraction,
    remaining: Int,
    onApproval: (Boolean) -> Unit,
    onQuestion: (List<QuestionAnswer>) -> Unit,
) {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(colors.surfaceContainerHigh)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (interaction) {
            is ChatInteraction.Approval -> ApprovalCard(interaction, remaining, onApproval)
            is ChatInteraction.Questions -> QuestionCard(interaction, remaining, onQuestion)
        }
    }
}

@Composable
private fun ApprovalCard(
    interaction: ChatInteraction.Approval,
    remaining: Int,
    onApproval: (Boolean) -> Unit,
) {
    val colors = MochiTheme.colorScheme
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MochiText(
            "工具需要审批",
            style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.weight(1f),
        )
        MochiChip(
            label = interaction.toolName.take(24),
            selected = false,
            onClick = {},
            enabled = false,
        )
    }
    MochiText(
        interaction.title,
        style = MochiTheme.textStyles.body,
    )
    if (!interaction.detail.isNullOrBlank()) {
        MochiText(
            interaction.detail,
            style = MochiTheme.textStyles.footnote,
            color = colors.onSurfaceVariant,
        )
    }
    MochiText(
        "允许一次只对这次调用生效；如果不需要执行，请选择拒绝。",
        style = MochiTheme.textStyles.footnote,
        color = colors.onSurfaceVariant,
    )
    if (remaining > 0) {
        MochiText(
            "还有 $remaining 个待处理请求",
            style = MochiTheme.textStyles.footnote,
            color = colors.onSurfaceVariant,
        )
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        MochiButton(
            onClick = { onApproval(false) },
            style = MochiButtonStyle.Outlined,
        ) {
            MochiText("拒绝")
        }
        MochiButton(
            onClick = { onApproval(true) },
            style = MochiButtonStyle.Filled,
        ) {
            MochiText("允许一次")
        }
    }
}

@Composable
private fun QuestionCard(
    interaction: ChatInteraction.Questions,
    remaining: Int,
    onQuestion: (List<QuestionAnswer>) -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val selections = remember(interaction.id) {
        mutableStateMapOf<String, Set<String>>()
    }
    val customs = remember(interaction.id) {
        mutableStateMapOf<String, String>()
    }
    val allAnswered = interaction.questions.all { q ->
        selections[q.id].orEmpty().isNotEmpty() || customs[q.id].orEmpty().isNotBlank()
    }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MochiText(
            "DSH 需要你的回答",
            style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.weight(1f),
        )
        if (remaining > 0) {
            MochiText(
                "还有 $remaining 个",
                style = MochiTheme.textStyles.footnote,
                color = colors.onSurfaceVariant,
            )
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 310.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        interaction.questions.forEach { question ->
            if (!question.header.isNullOrBlank() && question.header != question.question) {
                MochiText(
                    question.header,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.onSurfaceVariant,
                )
            }
            MochiText(
                question.question,
                style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
            )
            if (!question.detail.isNullOrBlank()) {
                MochiText(
                    question.detail,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.onSurfaceVariant,
                )
            }
            question.options.forEach { option ->
                val selected = selections[question.id].orEmpty().contains(option.label)
                val shape = RoundedCornerShape(12.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(if (selected) colors.primaryContainer else colors.surfaceContainer)
                        .border(1.dp, if (selected) colors.primary else colors.outlineVariant, shape)
                        .clickable {
                            val current = selections[question.id].orEmpty()
                            selections[question.id] = when {
                                question.multiSelect -> if (selected) current - option.label else current + option.label
                                else -> setOf(option.label)
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MochiText(
                            if (selected) if (question.multiSelect) "☑" else "◉" else if (question.multiSelect) "☐" else "○",
                            style = MochiTheme.textStyles.body,
                            color = if (selected) colors.primary else colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(8.dp))
                        MochiText(option.label, style = MochiTheme.textStyles.body)
                    }
                    if (!option.description.isNullOrBlank()) {
                        MochiText(
                            option.description,
                            style = MochiTheme.textStyles.footnote,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }
            }
            MochiTextField(
                value = customs[question.id].orEmpty(),
                onValueChange = { customs[question.id] = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "自定义答案（可选）",
                singleLine = true,
            )
        }
    }

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
    ) {
        MochiButton(
            onClick = {
                onQuestion(interaction.questions.map { QuestionAnswer(it.id) })
            },
            style = MochiButtonStyle.Outlined,
        ) {
            MochiText("跳过")
        }
        MochiButton(
            onClick = {
                onQuestion(
                    interaction.questions.map { question ->
                        val custom = customs[question.id].orEmpty().trim()
                        val selected = selections[question.id].orEmpty().toList()
                        QuestionAnswer(
                            id = question.id,
                            selected = if (custom.isNotBlank() && !question.multiSelect) emptyList() else selected,
                            custom = custom.takeIf { it.isNotBlank() },
                        )
                    },
                )
            },
            enabled = allAnswered,
            style = MochiButtonStyle.Filled,
        ) {
            MochiText("提交")
        }
    }
}

@Composable
fun PermissionPickerSheet(
    catalog: PermissionCatalog,
    current: String?,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = rememberMochiSheetState()
    LaunchedEffect(Unit) { sheet.show() }
    val colors = MochiTheme.colorScheme
    var confirmPreset by remember { mutableStateOf<String?>(null) }

    MochiSheet(sheet, onDismiss = onDismiss) {
        MochiSheetHeader("会话权限")
        MochiSheetContent {
            MochiText(
                "权限档位决定工具能直接执行什么。工作区修改会在工具越权时请求你审批，完全权限会跳过审批。",
                style = MochiTheme.textStyles.footnote,
                color = colors.onSurfaceVariant,
            )
            catalog.options.forEach { option ->
                val dangerous = option.value == "danger-full-access" || option.value == "auto"
                MochiListRow(
                    title = permissionLabel(option.value, option.name),
                    subtitle = option.description,
                    onClick = {
                        if (dangerous) {
                            confirmPreset = option.value
                        } else {
                            onSelect(option.value)
                            onDismiss()
                        }
                    },
                    trailing = {
                        if (option.value == current) {
                            MochiText("当前", style = MochiTheme.textStyles.footnote)
                        }
                    },
                )
            }
            MochiConfirmationDialog(
                visible = confirmPreset != null,
                onDismissRequest = { confirmPreset = null },
                title = if (confirmPreset == "auto") "启用自动审查？" else "启用完全权限？",
                message = if (confirmPreset == "auto") {
                    "自动审查仍会请求你审批模型判断为风险的调用，但会消耗额外 token。"
                } else {
                    "完全权限会减少确认步骤，工具可以直接修改文件或执行命令。只在信任后续任务时使用。"
                },
                actions = listOf(
                    MochiDialogAction("取消", role = MochiDialogActionRole.Cancel),
                    MochiDialogAction("启用", role = MochiDialogActionRole.Destructive) {
                        confirmPreset?.let {
                            onSelect(it)
                            onDismiss()
                        }
                    },
                ).toImmutableList(),
            )
        }
    }
}

fun permissionLabel(value: String?, fallbackName: String? = null): String {
    return when (value) {
        "workspace-write" -> "工作区修改（审批）"
        "danger-full-access" -> "完全权限"
        "read-only" -> "仅查看"
        "auto" -> "自动审查（实验）"
        "custom" -> "自定义"
        null, "" -> fallbackName ?: "未设置"
        else -> fallbackName ?: value
    }
}
