package com.example.dshlite

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collect
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme

@Composable
fun ChatScreen(
    onOpenSettings: () -> Unit,
    onOpenModelChannels: () -> Unit,
    onOpenEngine: () -> Unit,
    onOpenSessions: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val runtime by RuntimeController.state.collectAsState()
    val chat by ChatController.state.collectAsState()
    val ready = runtime.ready
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("") }
    var showPicker by remember { mutableStateOf(false) }
    var showPermissionPicker by remember { mutableStateOf(false) }
    var showEffortPicker by remember { mutableStateOf(false) }
    // 用户上滑查看历史时暂停自动跟随，避免模型流式输出把视野一直拽回底部。
    var stickToBottom by remember { mutableStateOf(true) }
    var lastFirstIndex by remember { mutableIntStateOf(0) }
    val canChat = ready != null && chat.connected && chat.modelReady == true
    val inputPlaceholder = when {
        ready == null -> "引擎启动后开始对话"
        chat.modelReady == false && chat.catalog != null -> "先到设置配置模型"
        !chat.connected && chat.modelReady == true ->
            if (chat.error?.contains("自动重连") == true) "连接已断开，正在自动重连…" else "连接已断开，点击重连"
        chat.running -> "正在生成，点击停止"
        else -> "给 DSH 发消息…"
    }

    LaunchedEffect(ready?.port, ready?.token) {
        if (ready == null) ChatController.engineUnavailable() else ChatController.attach(ready)
    }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { index ->
            // 程序自动跟随只会向下（index 增大）；index 变小说明用户向上滚动。
            if (index < lastFirstIndex) stickToBottom = false
            lastFirstIndex = index
            if (!listState.canScrollForward) stickToBottom = true
        }
    }
    LaunchedEffect(chat.messages) {
        if (stickToBottom && chat.messages.isNotEmpty()) {
            runCatching { listState.scrollToItem(chat.messages.lastIndex) }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(MochiDefaults.groupedBackground())
            .statusBarsPadding()
            .imePadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MochiText(
                    "对话",
                    style = MochiTheme.textStyles.headlineSmall,
                    modifier = Modifier.padding(start = 6.dp),
                )
                Spacer(Modifier.weight(1f))
                MochiButton(
                    onClick = { ChatController.newSession() },
                    // 连接断了但引擎还在时也允许开新会话，避免旧会话无法 follow 时卡死。
                    enabled = ready != null && !chat.running,
                    style = MochiButtonStyle.Text,
                ) {
                    MochiText("新对话")
                }
                MochiButton(
                    onClick = onOpenSessions,
                    style = MochiButtonStyle.Text,
                ) {
                    MochiText("历史")
                }
                MochiButton(
                    onClick = onOpenSettings,
                    style = MochiButtonStyle.Text,
                ) {
                    MochiText("设置")
                }
            }

            if (chat.messages.isNotEmpty()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(chat.messages, key = { it.id }) { item ->
                        when (item) {
                            is ChatItem.User -> UserBubble(item.text)
                            is ChatItem.Assistant -> AssistantRow(item)
                            is ChatItem.Tool -> ToolCard(item)
                            is ChatItem.Notice -> NoticeRow(item)
                            is ChatItem.Deliverable -> DeliverableRow(item, context)
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        ready == null -> EngineWaiting(runtime, context, onOpenEngine)
                        chat.modelReady == false && chat.catalog != null -> ModelNeeded(onOpenModelChannels)
                        !chat.connected || chat.modelReady == null -> Connecting(ready)
                        else -> EmptyChat(onSend = { prompt -> input = ""; ChatController.send(prompt) })
                    }
                }
            }

            chat.interactions.firstOrNull()?.let { interaction ->
                InteractionCard(
                    interaction = interaction,
                    remaining = chat.interactions.size - 1,
                    onApproval = { allow ->
                        ChatController.answerApproval(interaction.id, allow)
                    },
                    onQuestion = { answers ->
                        ChatController.answerQuestion(interaction.id, answers)
                    },
                )
            }

            ChatComposer(
                input = input,
                onInputChange = { input = it },
                canChat = canChat,
                running = chat.running,
                chat = chat,
                placeholder = inputPlaceholder,
                onOpenModelPicker = { showPicker = true },
                onOpenModelChannels = onOpenModelChannels,
                onOpenPermissionPicker = { showPermissionPicker = true },
                onOpenEffortPicker = { showEffortPicker = true },
                onSend = {
                    val text = input.trim()
                    if (text.isNotEmpty() && ChatController.send(text)) input = ""
                },
                onStop = { ChatController.stop() },
                onReconnect = {
                    // 既尝试重连，也刷新运行环境状态：如果引擎换了端口或已停止，会进入等待/启动态。
                    RuntimeController.refresh()
                    ChatController.reconnect()
                },
            )
        }
    }

    if (showPicker && chat.catalog != null) {
        ModelPickerSheet(
            catalog = chat.catalog!!,
            current = chat.selection,
            onSelect = { ChatController.selectModel(it) },
            onManage = {
                showPicker = false
                onOpenModelChannels()
            },
            onDismiss = { showPicker = false },
        )
    }
    if (showPermissionPicker && chat.permissionCatalog != null) {
        PermissionPickerSheet(
            catalog = chat.permissionCatalog!!,
            current = chat.permissionPreset,
            onSelect = { ChatController.setPermission(it) },
            onDismiss = { showPermissionPicker = false },
        )
    }
    if (showEffortPicker) {
        val catalog = chat.catalog
        val selection = chat.selection
        val model = if (catalog != null && selection != null) catalog.find(selection) else null
        if (model != null && selection != null && model.efforts.size >= 2) {
            EffortPickerSheet(
                efforts = model.efforts,
                current = selection.reasoningEffort,
                onSelect = { effortId ->
                    ChatController.selectModel(selection.copy(reasoningEffort = effortId))
                    showEffortPicker = false
                },
                onDismiss = { showEffortPicker = false },
            )
        } else {
            showEffortPicker = false
        }
    }
}

@Composable
private fun ChatComposer(
    input: String,
    onInputChange: (String) -> Unit,
    canChat: Boolean,
    running: Boolean,
    chat: ChatUiState,
    placeholder: String,
    onOpenModelPicker: () -> Unit,
    onOpenModelChannels: () -> Unit,
    onOpenPermissionPicker: () -> Unit,
    onOpenEffortPicker: () -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onReconnect: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (running) {
            val activeTool = chat.messages.lastOrNull { it is ChatItem.Tool && it.status == ToolStatus.RUNNING } as? ChatItem.Tool
            val statusText = chat.retryStatus
                ?: activeTool?.let { toolActivityText(it.name, it.arguments) }
                ?: "正在生成回复…"
            Row(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceContainerHigh)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MochiProgressRing(progress = null, size = 14.dp, strokeWidth = 2.dp)
                MochiText(
                    statusText,
                    style = MochiTheme.textStyles.footnote,
                    color = if (chat.retryStatus != null) colors.error else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else if (chat.error != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.errorContainer)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MochiText(
                    chat.error,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.onErrorContainer,
                    modifier = Modifier.weight(1f),
                )
                MochiButton(
                    onClick = { ChatController.clearError() },
                    style = MochiButtonStyle.Text,
                ) {
                    MochiText("关闭", style = MochiTheme.textStyles.footnote)
                }
                MochiButton(
                    onClick = onReconnect,
                    style = MochiButtonStyle.Text,
                ) {
                    MochiText("重连", style = MochiTheme.textStyles.footnote)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (chat.modelReady == true && chat.selection != null && chat.catalog != null) {
                val label = chat.catalog?.label(chat.selection).orEmpty()
                MochiChip(
                    label = (if (label.length > 34) label.take(33) + "…" else label) + "  ⌄",
                    selected = false,
                    onClick = onOpenModelPicker,
                    enabled = chat.catalog?.groups?.isNotEmpty() == true,
                )
            } else if (chat.modelReady == false && chat.catalog != null) {
                MochiButton(
                    onClick = onOpenModelChannels,
                    style = MochiButtonStyle.Tonal,
                ) {
                    MochiText("配置模型")
                }
            }
            if (chat.permissionCatalog != null) {
                val current = chat.permissionPreset
                val option = chat.permissionCatalog!!.options.firstOrNull { it.value == current }
                MochiChip(
                    label = "权限：" + permissionLabel(current, option?.name),
                    selected = false,
                    onClick = onOpenPermissionPicker,
                    enabled = chat.connected && chat.sessionId != null,
                )
            }
            if (chat.modelReady == true && chat.selection != null && chat.catalog != null) {
                val selectedModel = chat.catalog?.find(chat.selection)
                if (selectedModel != null && selectedModel.efforts.size >= 2) {
                    val effort = selectedModel.efforts.firstOrNull { it.id == chat.selection?.reasoningEffort }
                    MochiChip(
                        label = "思考：" + (effort?.name ?: "默认"),
                        selected = false,
                        onClick = onOpenEffortPicker,
                    )
                }
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MochiTextField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier.weight(1f),
                placeholder = placeholder,
                enabled = canChat && !running,
                singleLine = false,
                maxLines = 6,
            )
            if (running) {
                MochiButton(
                    onClick = onStop,
                    style = MochiButtonStyle.Outlined,
                    modifier = Modifier.padding(bottom = 2.dp),
                ) {
                    MochiText("停止")
                }
            } else {
                MochiButton(
                    onClick = onSend,
                    enabled = canChat && input.isNotBlank(),
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.padding(bottom = 2.dp),
                ) {
                    MochiText("发送")
                }
            }
        }
    }
}

@Composable
private fun EngineWaiting(
    runtime: RuntimeUiState,
    context: android.content.Context,
    onOpenEngine: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val orbiting = runtime.phase == Phase.STARTING || runtime.phase == Phase.STOPPING || runtime.phase == Phase.INSTALLING
        if (orbiting) {
            MochiProgressRing(progress = runtime.progress?.fraction, size = 56.dp, strokeWidth = 4.dp)
        }
        MochiText(
            when (runtime.phase) {
                Phase.STARTING -> "正在启动本机引擎"
                Phase.STOPPING -> "正在停止引擎"
                Phase.INSTALLING -> "正在准备运行环境"
                Phase.READY -> "引擎尚未启动"
                Phase.FAILED -> "引擎启动失败"
                Phase.NOT_INSTALLED -> "运行环境未安装"
                Phase.RUNNING -> "正在连接对话"
            },
            style = MochiTheme.textStyles.titleLarge,
            color = colors.onSurface,
        )
        MochiText(
            when (runtime.phase) {
                Phase.STARTING -> "启动完成后就可以开始对话，首次启动可能需要十几秒。"
                Phase.STOPPING -> "请稍等…"
                Phase.INSTALLING -> runtime.progress?.label ?: "正在准备运行环境"
                Phase.READY -> "点击启动后，这里会自动连接。"
                Phase.FAILED -> runtime.message
                Phase.NOT_INSTALLED -> "先到设置里安装本机运行环境。"
                Phase.RUNNING -> "引擎已运行，正在建立对话连接…"
            },
            style = MochiTheme.textStyles.footnote,
            color = colors.onSurfaceVariant,
        )
        if (runtime.phase == Phase.READY || runtime.phase == Phase.FAILED || runtime.phase == Phase.NOT_INSTALLED) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (runtime.phase != Phase.NOT_INSTALLED) {
                    MochiButton(
                        onClick = { RuntimeController.start(context) },
                        style = MochiButtonStyle.Filled,
                    ) {
                        MochiText("启动引擎")
                    }
                }
                MochiButton(
                    onClick = onOpenEngine,
                    style = MochiButtonStyle.Tonal,
                ) {
                    MochiText("运行环境")
                }
            }
        }
    }
}

@Composable
private fun Connecting(ready: ReadyInfo) {
    val colors = MochiTheme.colorScheme
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MochiProgressRing(progress = null, size = 40.dp, strokeWidth = 3.dp)
        MochiText("正在连接对话…", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
        MochiText(
            "本机引擎 ${ready.engine ?: "已就绪"}",
            style = MochiTheme.textStyles.footnote,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun ModelNeeded(onOpenModelChannels: () -> Unit) {
    val colors = MochiTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MochiText("还没有可用的模型", style = MochiTheme.textStyles.titleLarge)
        MochiText(
            "在「模型渠道」里配置 DeepSeek 官方 API Key，或者添加一个自定义模型提供商。配置完成后就可以在这里对话。",
            style = MochiTheme.textStyles.footnote,
            color = colors.onSurfaceVariant,
        )
        MochiButton(onClick = onOpenModelChannels, style = MochiButtonStyle.Filled) {
            MochiText("配置模型")
        }
    }
}

@Composable
private fun EmptyChat(onSend: (String) -> Unit) {
    val colors = MochiTheme.colorScheme
    val starters = listOf(
        "看看工作区" to "帮我看一下 /root/work 里现在有什么。",
        "写一个小工具" to "帮我写一个小工具，并告诉我怎么使用。",
        "解释代码" to "我想让你解释一段代码，先问我要代码。",
        "拆解任务" to "帮我把一个任务拆成可执行的步骤。",
    )
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        MochiText("今天想做点什么？", style = MochiTheme.textStyles.headlineSmall, color = colors.onSurface)
        MochiText(
            "我是 DSH，可以读写文件、运行命令、查资料，也可以帮你把想法做成能运行的结果。",
            style = MochiTheme.textStyles.footnote,
            color = colors.onSurfaceVariant,
        )
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            starters.chunked(2).forEach { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    row.forEach { (title, prompt) ->
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(18.dp))
                                .background(colors.surfaceContainerHigh)
                                .clickable { onSend(prompt) }
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            MochiText(
                                title,
                                style = MochiTheme.textStyles.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                            )
                            MochiText(
                                prompt,
                                style = MochiTheme.textStyles.footnote,
                                color = colors.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
