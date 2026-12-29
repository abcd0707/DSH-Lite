package com.example.dshlite

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiLogView
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.MochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLargeTitleScaffold
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

@Composable
fun EngineScreen(
    onBack: () -> Unit,
    onUninstalled: () -> Unit,
    onOpenChat: () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val clipboard = LocalClipboardManager.current
    val state by RuntimeController.state.collectAsState()
    var confirmUninstall by remember { mutableStateOf(false) }
    var pendingUninstall by remember { mutableStateOf(false) }
    val busy = state.phase == Phase.INSTALLING || state.phase == Phase.STARTING ||
        state.phase == Phase.STOPPING

    LaunchedEffect(Unit) { RuntimeController.attach(context) }
    LaunchedEffect(state.installed, pendingUninstall, state.phase) {
        if (pendingUninstall && (!state.installed || state.phase == Phase.FAILED)) {
            pendingUninstall = false
            if (!state.installed) onUninstalled()
        }
    }

    MochiLargeTitleScaffold(
        title = "本机引擎",
        subtitle = "Husk · Ubuntu · DSH",
        navigationIcon = { MochiBackButton(onClick = onBack) },
    ) {
        val ringProgress = when (state.phase) {
            Phase.RUNNING -> 1f
            Phase.READY -> 0.35f
            Phase.FAILED -> 1f
            Phase.INSTALLING -> state.progress?.fraction
            Phase.NOT_INSTALLED -> 0f
            Phase.STARTING, Phase.STOPPING -> null
        }
        val ringColor = if (state.phase == Phase.FAILED) MochiTheme.colorScheme.error else MochiTheme.colorScheme.primary
        val ringLabel = when (state.phase) {
            Phase.RUNNING -> "运行"
            Phase.READY -> "就绪"
            Phase.FAILED -> "!"
            Phase.INSTALLING -> state.progress?.fraction?.let { "${(it * 100).toInt()}%" } ?: "…"
            Phase.NOT_INSTALLED -> "—"
            Phase.STARTING, Phase.STOPPING -> "…"
        }

        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = MochiDefaults.PageHorizontalPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            MochiProgressRing(
                progress = ringProgress,
                size = 132.dp,
                strokeWidth = 6.dp,
                color = ringColor,
                content = {
                    MochiText(ringLabel, style = MochiTheme.textStyles.titleLarge, color = ringColor)
                },
            )
            MochiText(
                when (state.phase) {
                    Phase.RUNNING -> "引擎运行中"
                    Phase.READY -> "引擎已就绪"
                    Phase.STARTING -> "正在启动引擎"
                    Phase.STOPPING -> "正在停止引擎"
                    Phase.INSTALLING -> "正在准备运行环境"
                    Phase.FAILED -> "引擎需要处理"
                    Phase.NOT_INSTALLED -> "运行环境未安装"
                },
                style = MochiTheme.textStyles.headlineSmall,
            )
            MochiText(
                state.message,
                style = MochiTheme.textStyles.footnote,
                color = MochiTheme.colorScheme.onSurfaceVariant,
            )
            MochiText(
                "DSH ${state.probe?.dsh ?: "0.3.0-rc.2"} · Node ${state.probe?.node ?: "24.22.3"}",
                style = MochiTheme.textStyles.footnote,
                color = MochiTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.installed) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MochiDefaults.PageHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MochiButton(
                    onClick = { RuntimeController.start(context) },
                    enabled = !busy && (state.phase == Phase.READY || state.phase == Phase.FAILED),
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText("启动")
                }
                MochiButton(
                    onClick = { RuntimeController.stop(context) },
                    enabled = !busy && state.phase == Phase.RUNNING,
                    style = MochiButtonStyle.Outlined,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText("停止")
                }
                MochiButton(
                    onClick = { RuntimeController.restart(context) },
                    enabled = !busy && (state.phase == Phase.RUNNING || state.phase == Phase.READY || state.phase == Phase.FAILED),
                    style = MochiButtonStyle.Tonal,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText("重启")
                }
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MochiDefaults.PageHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MochiButton(
                    onClick = { RuntimeController.install(context) },
                    enabled = !busy,
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText(if (state.phase == Phase.INSTALLING) "正在安装…" else "安装运行环境")
                }
            }
        }

        if (state.phase == Phase.RUNNING) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MochiDefaults.PageHorizontalPadding),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MochiButton(
                    onClick = onOpenChat,
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.weight(1f),
                ) {
                    MochiText("打开对话")
                }
                MochiButton(
                    onClick = { RuntimeController.refresh() },
                    style = MochiButtonStyle.Text,
                ) {
                    MochiText("刷新状态")
                }
            }
        }

        MochiListSection(header = "运行环境") {
            MochiListRow(title = "系统", value = state.probe?.os ?: "Ubuntu 24.04")
            MochiListRow(title = "架构", value = "arm64-v8a")
            MochiListRow(title = "Node", value = state.probe?.node ?: "24.22.3")
            MochiListRow(title = "DSH", value = state.probe?.dsh ?: "0.3.0-rc.2")
            MochiListRow(title = "打开 App 自动启动", value = "已开启")
            MochiListRow(
                title = "GPU 节点",
                value = when {
                    state.probe == null -> "—"
                    state.probe?.mali == true -> "Mali · /dev/mali0"
                    state.probe?.kgsl == true -> "Adreno · /dev/kgsl-3d0"
                    else -> "未发现"
                },
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MochiDefaults.PageHorizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            MochiText("日志", style = MochiTheme.textStyles.navTitle)
            MochiButton(
                onClick = {
                    clipboard.setText(AnnotatedString(state.logs.joinToString("\n")))
                    Toast.makeText(context, "日志已复制", Toast.LENGTH_SHORT).show()
                },
                enabled = state.logs.isNotEmpty(),
                style = MochiButtonStyle.Text,
            ) {
                MochiText("复制日志")
            }
        }
        MochiLogView(
            lines = state.logs.toImmutableList(),
            state = rememberLazyListState(),
            followTail = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MochiDefaults.PageHorizontalPadding)
                .height(220.dp),
        )

        if (state.installed) {
            MochiListSection {
                MochiListRow(
                    title = "卸载运行环境",
                    subtitle = "删除本机 Ubuntu、DSH、对话与模型配置，下次打开会重新进入初始化",
                    destructive = true,
                    chevron = true,
                    onClick = { confirmUninstall = true },
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    if (confirmUninstall) {
        MochiDialog(
            visible = true,
            onDismissRequest = { confirmUninstall = false },
            title = "卸载本机运行环境？",
            message = "会停止引擎并删除 App 私有的 Husk、Ubuntu、DSH、对话与模型配置。手机上其他文件不受影响。",
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction(
                    label = "卸载",
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        pendingUninstall = true
                        RuntimeController.uninstall(context)
                    },
                ),
            ),
        )
    }
}
