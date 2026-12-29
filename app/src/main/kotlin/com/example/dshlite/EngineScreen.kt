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
import java.io.File
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiLogView
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiSlider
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
    val paths = remember { RuntimePaths(context) }
    var confirmUninstall by remember { mutableStateOf(false) }
    var confirmReinstall by remember { mutableStateOf(false) }
    var pendingUninstall by remember { mutableStateOf(false) }
    var showMemoryLimitDialog by remember { mutableStateOf(false) }
    var draftMemoryMb by remember { mutableStateOf(state.maxMemoryMb) }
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
            MochiListRow(
                leading = { AppIcon(R.drawable.ic_engine, MochiTheme.colorScheme.primary) },
                title = "GPU 路径诊断",
                subtitle = "开启详细诊断并重启引擎，用于排查 GPU 不可用问题",
                chevron = true,
                enabled = state.installed && !busy,
                onClick = {
                    val marker = File(paths.rootfsDir, "run/app/gpu-diag")
                    runCatching {
                        marker.parentFile?.mkdirs()
                        marker.writeText("1\n")
                        RuntimeController.restart(context)
                    }
                },
            )
            MochiListRow(
                leading = { AppIcon(R.drawable.ic_model, MochiTheme.colorScheme.primary) },
                title = "GPU 后端",
                value = "CSF · PanVK（默认）",
                subtitle = "已默认启用 Mesa 26.3.1 通用 PanVK，直连 /dev/mali0；点此恢复默认配置并重启",
                chevron = true,
                enabled = state.installed && !busy,
                onClick = {
                    val gpuEnv = File(paths.rootfsDir, "etc/husk/gpu-env")
                    runCatching {
                        File(paths.rootfsDir, "root/.dsh/dsh-lite-gpu-env-custom").delete()
                        gpuEnv.parentFile?.mkdirs()
                        gpuEnv.writeText(
                            """
                            @GPU_FAMILY=mali-kbase
                            VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/husk_panvk_newgen.json
                            VK_DRIVER_FILES=/usr/share/vulkan/icd.d/husk_panvk_newgen.json
                            PANVK_KBASE_DRI3=false
                            PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1
                            MESA_VK_IGNORE_CONFORMANCE_WARNING=1
                            MESA_GLES_VERSION_OVERRIDE=3.2
                            GSK_RENDERER=cairo
                            """.trimIndent() + "\n",
                        )
                        RuntimeController.restart(context)
                    }
                },
            )
            MochiListRow(
                leading = { AppIcon(R.drawable.ic_file, MochiTheme.colorScheme.primary) },
                title = "复制 GPU 诊断",
                subtitle = "复制上次 GPU 路径诊断的完整结果",
                chevron = true,
                enabled = state.installed,
                onClick = {
                    val file = File(paths.rootfsDir, "run/app/gpu-diag.txt")
                    val text = if (file.isFile) file.readText() else "尚无 GPU 诊断结果，请先点「GPU 路径诊断」"
                    clipboard.setText(AnnotatedString(text))
                    Toast.makeText(context, "GPU 诊断已复制", Toast.LENGTH_SHORT).show()
                },
            )
        }

        MochiListSection(header = "内存") {
            val memory = state.memory
            val limitBytes = if (state.maxMemoryMb > 0) state.maxMemoryMb * 1024L * 1024L else 0L
            val effectiveLimitBytes = if (limitBytes > 0) limitBytes else memory?.limitBytes ?: 0L
            val rssMb = memory?.rssBytes?.let { "%.0f".format(it / (1024.0 * 1024.0)) } ?: "—"
            val heapMb = memory?.heapUsedBytes?.let { "%.0f".format(it / (1024.0 * 1024.0)) } ?: "—"
            val peakMb = memory?.peakRssBytes?.let { "%.0f".format(it / (1024.0 * 1024.0)) } ?: "—"
            val limitMb = if (effectiveLimitBytes > 0) {
                "%.0f".format(effectiveLimitBytes / (1024.0 * 1024.0))
            } else "未限制"
            val usageRatio = if (effectiveLimitBytes > 0 && memory != null) {
                (memory.rssBytes.toFloat() / effectiveLimitBytes).coerceIn(0f, 1f)
            } else null

            MochiListRow(
                title = "当前占用（RSS）",
                value = if (rssMb == "—") "—" else "$rssMb MB",
                subtitle = if (usageRatio != null) {
                    "约为上限的 ${(usageRatio * 100).toInt()}%"
                } else "引擎主进程常驻内存（含原生库）",
            )
            MochiListRow(title = "峰值占用", value = if (peakMb == "—") "—" else "$peakMb MB")
            MochiListRow(title = "JS 堆已用", value = if (heapMb == "—") "—" else "$heapMb MB")
            MochiListRow(
                title = "内存上限",
                value = if (state.maxMemoryMb > 0) "${state.maxMemoryMb} MB" else "不限制",
                subtitle = "重启引擎后生效；达到上限时引擎会被系统回收并自动重启",
                chevron = true,
                onClick = {
                    draftMemoryMb = state.maxMemoryMb
                    showMemoryLimitDialog = true
                },
            )
            MochiListRow(title = "实际生效上限", value = "$limitMb MB")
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
                    title = "重新安装引擎",
                    subtitle = "重新解压 Ubuntu / Husk / DSH 并同步当前安装包；保留 /root/work、对话与模型配置",
                    chevron = true,
                    enabled = !busy,
                    onClick = { confirmReinstall = true },
                )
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

    if (confirmReinstall) {
        MochiDialog(
            visible = true,
            onDismissRequest = { confirmReinstall = false },
            title = "重新安装本机引擎？",
            message = "会停止并重新解压 Ubuntu / Husk / DSH 运行环境，然后自动启动。/root/work 工作区、对话记录与模型配置会保留；修复损坏的运行时或更新大版本时可用。",
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction(
                    label = "重新安装",
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        confirmReinstall = false
                        RuntimeController.reinstall(context)
                    },
                ),
            ),
        )
    }

    if (showMemoryLimitDialog) {
        val presets = listOf(0, 2048, 3072, 4096, 6144)
        val clamped = draftMemoryMb.coerceIn(2048, 6144)
        MochiDialog(
            visible = true,
            onDismissRequest = { showMemoryLimitDialog = false },
            title = "引擎最大内存",
            message = "限制 DSH 进程及其子进程的虚拟地址空间与 Node 堆大小。设置后需要重启引擎才会生效；过低可能导致模型或工具分配失败。建议 3072–4096 MB。",
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction("保存并重启", MochiDialogActionRole.Primary) {
                    RuntimeController.setMaxMemoryMb(context, draftMemoryMb)
                    showMemoryLimitDialog = false
                    RuntimeController.restart(context)
                },
            ),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MochiText(
                        if (draftMemoryMb == 0) "不限制（默认）" else "$draftMemoryMb MB",
                        style = MochiTheme.textStyles.titleSmall,
                    )
                    MochiSlider(
                        value = clamped.toFloat(),
                        onValueChange = { draftMemoryMb = it.toInt() },
                        valueRange = 2048f..6144f,
                        steps = 16,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    androidx.compose.foundation.layout.FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        presets.forEach { preset ->
                            val selected = draftMemoryMb == preset
                            MochiButton(
                                onClick = { draftMemoryMb = preset },
                                style = if (selected) MochiButtonStyle.Filled else MochiButtonStyle.Outlined,
                            ) {
                                MochiText(if (preset == 0) "不限" else "${preset / 1024} GB")
                            }
                        }
                    }
                    MochiText(
                        "如果不限制，引擎仍受手机系统自身的内存上限约束。",
                        style = MochiTheme.textStyles.footnote,
                        color = MochiTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
    }
}
