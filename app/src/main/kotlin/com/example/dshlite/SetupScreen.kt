package com.example.dshlite

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

private fun etaText(seconds: Long): String = when {
    seconds < 5 -> "马上就好"
    seconds < 60 -> "约 ${((seconds + 4) / 5 * 5).coerceAtLeast(5)} 秒"
    else -> "约 ${seconds / 60} 分钟"
}

/**
 * 首次运行/卸载后的环境初始化。与 DSH Go 的环境准备页一致的中心圆环、
 * 百分比、ETA、日志抽屉和失败重试；安装完成后自动启动引擎并进入对话。
 */
@Composable
fun SetupScreen(
    onDone: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val runtime by RuntimeController.state.collectAsState()
    val logSheet = rememberMochiSheetState()
    var started by remember { mutableStateOf(false) }
    var installStartedAt by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) { RuntimeController.attach(context) }
    LaunchedEffect(runtime.phase) {
        if (runtime.phase == Phase.INSTALLING) {
            if (installStartedAt == 0L) installStartedAt = System.currentTimeMillis()
            while (true) {
                delay(500)
                now = System.currentTimeMillis()
            }
        }
    }

    // 安装完成（或引擎已就绪）即进入对话，不再依赖 progress 恰好到达 1.0，
    // 避免解压日志已结束但进度未刷新时卡在「正在准备运行环境」。
    val installDone = started && runtime.installed &&
        (runtime.phase == Phase.READY || runtime.phase == Phase.RUNNING ||
            (runtime.progress?.fraction ?: 0f) >= 0.999f)
    LaunchedEffect(installDone) {
        if (installDone) {
            delay(600)
            RuntimeController.start(context)
            onDone()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MochiDefaults.groupedBackground())
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        when {
            !started && runtime.installed -> ReadyToChat(onDone = onDone)
            !started -> Welcome(
                onStart = {
                    started = true
                    installStartedAt = System.currentTimeMillis()
                    RuntimeController.install(context)
                },
            )
            runtime.phase == Phase.FAILED -> InstallFailed(
                message = runtime.message,
                onRetry = {
                    installStartedAt = System.currentTimeMillis()
                    RuntimeController.install(context)
                },
                onShowLogs = { logSheet.show() },
            )
            installDone -> InstallReady()
            else -> InstallProgress(
                runtime = runtime,
                startedAt = installStartedAt,
                now = now,
                onShowLogs = { logSheet.show() },
            )
        }
    }

    MochiSheet(logSheet) {
        MochiSheetHeader("安装日志")
        MochiSheetContent {
            val logs = runtime.logs.takeLast(200)
            if (logs.isEmpty()) {
                MochiText("还没有日志", style = MochiTheme.textStyles.footnote, color = MochiTheme.colorScheme.onSurfaceVariant)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    logs.forEach { line ->
                        MochiText(
                            line,
                            style = MochiTheme.textStyles.footnote.copy(fontFamily = FontFamily.Monospace),
                            color = MochiTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Welcome(onStart: () -> Unit) {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(28.dp))
                .background(colors.primaryContainer)
                .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            MochiText("◈", style = MochiTheme.textStyles.largeTitle, color = colors.onPrimaryContainer)
        }
        Spacer(Modifier.height(22.dp))
        MochiText(
            "DSH Lite",
            style = MochiTheme.textStyles.largeTitle.copy(textAlign = TextAlign.Center),
            color = colors.onSurface,
        )
        Spacer(Modifier.height(8.dp))
        MochiText(
            "把智能体装进口袋",
            style = MochiTheme.textStyles.headlineSmall.copy(textAlign = TextAlign.Center),
            color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(10.dp))
        MochiText(
            "本机运行 Husk、Ubuntu 与 DSH，不依赖远程服务器。准备好后，打开 App 会直接进入对话并自动启动引擎。",
            style = MochiTheme.textStyles.footnote.copy(textAlign = TextAlign.Center),
            color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            WelcomeFeature("本机运行", "引擎和对话都在手机上，离线也能启动。")
            WelcomeFeature("模型可换", "DeepSeek 官方 API Key，或接入自己的兼容接口。")
            WelcomeFeature("工具可控", "读写文件、运行命令，工具调用过程可展开查看。")
        }
        Spacer(Modifier.height(28.dp))
        MochiButton(
            onClick = onStart,
            style = MochiButtonStyle.Filled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            MochiText("准备运行环境")
        }
        Spacer(Modifier.height(10.dp))
        MochiText(
            "首次会解压约 1 GB 的运行环境，全程在本机完成。",
            style = MochiTheme.textStyles.footnote.copy(textAlign = TextAlign.Center),
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun WelcomeFeature(title: String, description: String) {
    val colors = MochiTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(colors.primary.copy(alpha = 0.14f))
                .padding(6.dp),
        ) {
            MochiText("✓", style = MochiTheme.textStyles.footnote, color = colors.primary)
        }
        Column(Modifier.weight(1f)) {
            MochiText(title, style = MochiTheme.textStyles.body)
            MochiText(description, style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun ReadyToChat(onDone: () -> Unit) {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MochiProgressRing(
            progress = 1f,
            size = 132.dp,
            strokeWidth = 5.dp,
            content = {
                MochiText("✓", style = MochiTheme.textStyles.headlineSmall, color = colors.primary)
            },
        )
        Spacer(Modifier.height(20.dp))
        MochiText("运行环境已经准备好", style = MochiTheme.textStyles.headlineSmall)
        MochiText("可以开始对话了。", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(18.dp))
        MochiButton(onClick = onDone, style = MochiButtonStyle.Filled) {
            MochiText("开始对话")
        }
    }
}

@Composable
private fun InstallProgress(
    runtime: RuntimeUiState,
    startedAt: Long,
    now: Long,
    onShowLogs: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    val fraction = runtime.progress?.fraction
    val percent = fraction?.let { (it * 100).toInt() } ?: 0
    val eta = if (startedAt > 0 && fraction != null && fraction > 0.02f) {
        val elapsed = (now - startedAt) / 1000f
        val remaining = (elapsed * (1f - fraction) / fraction).toLong()
        etaText(remaining)
    } else null
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MochiProgressRing(
            progress = fraction,
            size = 168.dp,
            strokeWidth = 5.dp,
            content = {
                MochiText(
                    if (fraction == null) "…" else "$percent%",
                    style = MochiTheme.textStyles.headlineSmall,
                    color = colors.primary,
                )
            },
        )
        Spacer(Modifier.height(22.dp))
        MochiText("正在准备运行环境", style = MochiTheme.textStyles.headlineSmall)
        Spacer(Modifier.height(6.dp))
        MochiText("首次准备约需一两分钟", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
        Spacer(Modifier.height(14.dp))
        MochiText(
            "正在本机解压 Husk、Ubuntu 与 DSH，请保持 App 在前台。",
            style = MochiTheme.textStyles.footnote.copy(textAlign = TextAlign.Center),
            color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(14.dp))
        MochiText(
            buildString {
                append(runtime.progress?.label ?: "正在准备运行环境")
                if (fraction != null) append(" · $percent%")
                if (eta != null) append(" · $eta")
            },
            style = MochiTheme.textStyles.footnote.copy(fontFamily = FontFamily.Monospace, textAlign = TextAlign.Center),
            color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
        MochiButton(onClick = onShowLogs, style = MochiButtonStyle.Tonal) {
            MochiText("查看日志")
        }
    }
}

@Composable
private fun InstallReady() {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MochiProgressRing(
            progress = 1f,
            size = 168.dp,
            strokeWidth = 5.dp,
            content = {
                MochiText("✓", style = MochiTheme.textStyles.headlineSmall, color = colors.primary)
            },
        )
        Spacer(Modifier.height(22.dp))
        MochiText("准备就绪", style = MochiTheme.textStyles.headlineSmall)
        Spacer(Modifier.height(6.dp))
        MochiText("即将继续", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun InstallFailed(
    message: String,
    onRetry: () -> Unit,
    onShowLogs: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        MochiProgressRing(
            progress = 1f,
            size = 132.dp,
            strokeWidth = 5.dp,
            color = colors.error,
            content = {
                MochiText("!", style = MochiTheme.textStyles.headlineSmall, color = colors.error)
            },
        )
        Spacer(Modifier.height(20.dp))
        MochiText("安装未完成", style = MochiTheme.textStyles.headlineSmall)
        Spacer(Modifier.height(6.dp))
        MochiText(
            message,
            style = MochiTheme.textStyles.footnote.copy(textAlign = TextAlign.Center),
            color = colors.onSurfaceVariant,
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MochiButton(onClick = onRetry, style = MochiButtonStyle.Filled) {
                MochiText("重试")
            }
            MochiButton(onClick = onShowLogs, style = MochiButtonStyle.Tonal) {
                MochiText("查看日志")
            }
        }
    }
}
