package com.example.dshlite

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLazyCompactTitleScaffold
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

@Composable
fun ExtensionsScreen(onBack: () -> Unit) {
    val state by ChatController.extensions.collectAsState()
    val colors = MochiTheme.colorScheme
    MochiLazyCompactTitleScaffold(
        title = "插件与技能",
        subtitle = "已安装的 DSH 插件与技能",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        item(key = "toolbar") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MochiDefaults.PageHorizontalPadding, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MochiButton(
                    onClick = { ChatController.refreshExtensions() },
                    style = MochiButtonStyle.Tonal,
                    enabled = !state.loading,
                ) {
                    MochiText("刷新")
                }
                if (state.loading) MochiProgressRing(progress = null, size = 16.dp)
                MochiText(
                    "插件 ${state.plugins.size} · 技能 ${state.skills.size}",
                    style = MochiTheme.textStyles.footnote,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        item(key = "skills") {
            MochiListSection(header = "技能（${state.skills.size}）") {
                if (state.skills.isEmpty()) {
                    MochiText(
                        "暂无技能；启动引擎后会自动安装 DSH 自带技能。",
                        style = MochiTheme.textStyles.footnote,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = MochiDefaults.PageHorizontalPadding, vertical = 8.dp),
                    )
                }
                for (skill in state.skills) {
                    MochiListRow(
                        leading = { AppIcon(R.drawable.ic_skill, colors.primary) },
                        title = skill.name,
                        subtitle = skill.description.ifBlank { skill.source },
                        value = skill.source,
                    )
                }
            }
        }
        item(key = "plugins-header") {
            MochiListSection(header = "插件（${state.plugins.size}）") {
                if (state.plugins.isEmpty()) {
                    MochiText(
                        "暂无插件信息。",
                        style = MochiTheme.textStyles.footnote,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = MochiDefaults.PageHorizontalPadding, vertical = 8.dp),
                    )
                }
            }
        }
        items(state.plugins, key = { it.id }) { plugin ->
            MochiListRow(
                leading = { AppIcon(R.drawable.ic_plugin, colors.primary) },
                title = plugin.name.substringAfterLast('/'),
                subtitle = plugin.description.ifBlank { plugin.name },
                trailing = {
                    MochiChip(
                        label = if (plugin.enabled) "已启用" else "已禁用",
                        selected = plugin.enabled,
                        enabled = !plugin.readOnly && !state.loading,
                        onClick = {
                            ChatController.setPluginEnabled(plugin.id, !plugin.enabled) { error ->
                                if (error != null) ChatController.appendNotice("插件切换失败：$error")
                            }
                        },
                    )
                },
            )
        }
        item(key = "errors") {
            if (state.errors.isNotEmpty()) {
                MochiText(
                    state.errors.joinToString("；"),
                    style = MochiTheme.textStyles.footnote,
                    color = colors.error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = MochiDefaults.PageHorizontalPadding, vertical = 8.dp),
                )
            }
        }
    }
}
