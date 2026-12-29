package com.example.dshlite

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLargeTitleScaffold
import ui.feice.mochi.theme.MochiTheme

@Composable
fun SettingsHubScreen(
    onBack: () -> Unit,
    onOpenModelChannels: () -> Unit,
    onOpenEngine: () -> Unit,
    onOpenBackground: () -> Unit,
) {
    val runtime by RuntimeController.state.collectAsState()
    MochiLargeTitleScaffold(
        title = "设置",
        subtitle = "DSH Lite",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        MochiListSection(header = "模型") {
            MochiListRow(
                title = "模型渠道",
                subtitle = "DeepSeek 官方 API 与自定义模型提供商",
                chevron = true,
                onClick = onOpenModelChannels,
            )
        }
        MochiListSection(header = "运行环境") {
            MochiListRow(
                title = "本机引擎",
                subtitle = when (runtime.phase) {
                    Phase.RUNNING -> "运行中"
                    Phase.STARTING -> "正在启动…"
                    Phase.STOPPING -> "正在停止…"
                    Phase.INSTALLING -> "正在准备运行环境…"
                    Phase.READY -> "已就绪，尚未启动"
                    Phase.FAILED -> runtime.message
                    Phase.NOT_INSTALLED -> "未安装"
                },
                chevron = true,
                onClick = onOpenEngine,
            )
        }
        MochiListSection(header = "后台") {
            MochiListRow(
                title = "后台保活",
                subtitle = "前台服务、常驻通知与电池优化权限",
                chevron = true,
                onClick = onOpenBackground,
            )
        }
        MochiListSection(header = "关于") {
            MochiListRow(
                title = "DSH Lite",
                subtitle = "Android 壳 + Husk 本机 Ubuntu + DSH 0.3.0-rc.2",
            )
            MochiListRow(
                title = "界面",
                value = "Mochi Compose",
            )
        }
    }
}
