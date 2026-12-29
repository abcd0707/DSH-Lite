package com.example.dshlite

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.theme.MochiDefaults

private sealed interface AppScreen {
    data object Setup : AppScreen
    data object Chat : AppScreen
    data object Settings : AppScreen
    data object ModelChannels : AppScreen
    data class ProviderDetail(val provider: ProviderItem) : AppScreen
    data class ProviderForm(val initial: ProviderItem?) : AppScreen
    data object DeepSeekKey : AppScreen
    data object Engine : AppScreen
}

@Composable
fun DSHLiteApp() {
    val context = LocalContext.current.applicationContext
    val runtime by RuntimeController.state.collectAsState()
    var screen by remember { mutableStateOf<AppScreen?>(null) }
    var channelsReturnChat by remember { mutableStateOf(true) }
    var formReturn by remember { mutableStateOf<AppScreen>(AppScreen.ModelChannels) }

    LaunchedEffect(Unit) { RuntimeController.attach(context) }

    LaunchedEffect(runtime.initialized, runtime.installed) {
        if (screen == null && runtime.initialized) {
            screen = if (runtime.installed) AppScreen.Chat else AppScreen.Setup
        }
    }

    // 打开 App 后默认进入对话，并自动启动一次引擎。安装/重启后留在当前页面，
    // 启动完成后由 ChatScreen 自动连接；用户手动停止后本次进程内不再自动拉起。
    LaunchedEffect(screen, runtime.initialized, runtime.installed) {
        if (screen == AppScreen.Chat && runtime.initialized && runtime.installed) {
            RuntimeController.ensureStarted(context)
        }
    }

    val current = screen
    BackHandler(
        enabled = current != null && current != AppScreen.Chat && current != AppScreen.Setup,
    ) {
        screen = when (current) {
            AppScreen.Settings -> AppScreen.Chat
            AppScreen.ModelChannels -> if (channelsReturnChat) AppScreen.Chat else AppScreen.Settings
            is AppScreen.ProviderDetail -> AppScreen.ModelChannels
            is AppScreen.ProviderForm -> formReturn
            AppScreen.DeepSeekKey -> AppScreen.ModelChannels
            AppScreen.Engine -> AppScreen.Settings
            else -> AppScreen.Chat
        }
    }

    if (current == null) {
        Column(
            Modifier
                .fillMaxSize()
                .background(MochiDefaults.groupedBackground()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            MochiProgressRing(progress = null, size = 44.dp)
            MochiText(
                "正在读取本机环境…",
                style = ui.feice.mochi.theme.MochiTheme.textStyles.footnote,
                color = ui.feice.mochi.theme.MochiTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        return
    }

    when (current) {
        AppScreen.Setup -> SetupScreen(onDone = { screen = AppScreen.Chat })
        AppScreen.Chat -> ChatScreen(
            onOpenSettings = { screen = AppScreen.Settings },
            onOpenModelChannels = {
                channelsReturnChat = true
                screen = AppScreen.ModelChannels
            },
            onOpenEngine = { screen = AppScreen.Engine },
        )
        AppScreen.Settings -> SettingsHubScreen(
            onBack = { screen = AppScreen.Chat },
            onOpenModelChannels = {
                channelsReturnChat = false
                screen = AppScreen.ModelChannels
            },
            onOpenEngine = { screen = AppScreen.Engine },
        )
        AppScreen.ModelChannels -> ModelChannelsScreen(
            ready = runtime.ready,
            onBack = { screen = if (channelsReturnChat) AppScreen.Chat else AppScreen.Settings },
            onAddProvider = {
                formReturn = AppScreen.ModelChannels
                screen = AppScreen.ProviderForm(null)
            },
            onOpenProvider = { provider -> screen = AppScreen.ProviderDetail(provider) },
            onOpenDeepSeekKey = { screen = AppScreen.DeepSeekKey },
            onOpenEngine = { screen = AppScreen.Engine },
        )
        is AppScreen.ProviderDetail -> ProviderDetailScreen(
            provider = current.provider,
            ready = runtime.ready,
            onBack = { screen = AppScreen.ModelChannels },
            onEdit = {
                formReturn = AppScreen.ProviderDetail(current.provider)
                screen = AppScreen.ProviderForm(current.provider)
            },
            onDeleted = { screen = AppScreen.ModelChannels },
        )
        is AppScreen.ProviderForm -> ProviderFormScreen(
            initial = current.initial,
            ready = runtime.ready,
            onBack = { screen = formReturn },
            onSaved = { screen = AppScreen.ModelChannels },
        )
        AppScreen.DeepSeekKey -> DeepSeekKeyScreen(
            ready = runtime.ready,
            onBack = { screen = AppScreen.ModelChannels },
            onSaved = { screen = AppScreen.ModelChannels },
        )
        AppScreen.Engine -> EngineScreen(
            onBack = { screen = AppScreen.Settings },
            onUninstalled = { screen = AppScreen.Setup },
            onOpenChat = { screen = AppScreen.Chat },
        )
    }
}
