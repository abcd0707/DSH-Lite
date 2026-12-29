package com.example.dshlite

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.collect
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.rememberMochiSheetState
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
    var showAttachMenu by remember { mutableStateOf(false) }
    var attachments by remember { mutableStateOf<List<AttachmentPayload>>(emptyList()) }
    val onAttachmentsPicked: (List<Uri>) -> Unit = { uris ->
        if (uris.isNotEmpty()) {
            val added = uris.mapNotNull { uri -> readAttachment(context, uri) }
            attachments = attachments + added
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents(), onAttachmentsPicked)
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents(), onAttachmentsPicked)
    // 用户上滑查看历史时暂停自动跟随，避免模型流式输出把视野一直拽回底部。
    var stickToBottom by remember { mutableStateOf(true) }
    // 发送消息走 HTTP，不依赖事件 WebSocket；WS 断开时仍可继续发送并触发重连。
    val canChat = runtime.phase == Phase.RUNNING && ready != null &&
        chat.modelReady == true && chat.sessionId != null
    val inputPlaceholder = when {
        runtime.phase != Phase.RUNNING || ready == null -> "引擎启动后开始对话"
        chat.modelReady == false && chat.catalog != null -> "先到设置配置模型"
        !chat.connected && chat.modelReady == true ->
            if (chat.error?.contains("自动重连") == true) "事件流重连中，仍可发送消息…" else "事件流已断开，仍可发送消息"
        chat.running -> "正在生成，点击停止"
        else -> "给 DSH 发消息…"
    }

    LaunchedEffect(ready?.port, ready?.token) {
        if (ready == null) ChatController.engineUnavailable() else ChatController.attach(ready)
    }
    // 用户主动拖动列表才暂停自动跟随；程序 scrollToItem 不会触发 DragInteraction。
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> stickToBottom = false
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    if (!listState.canScrollForward) stickToBottom = true
                }
            }
        }
    }
    // 只有用户发新消息（或开启新一轮生成）时恢复跟随，避免流式输出把手动上滑的视野拽回底部。
    var lastUserMsgCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(chat.messages) {
        val userCount = chat.messages.count { it is ChatItem.User }
        if (userCount > lastUserMsgCount) {
            lastUserMsgCount = userCount
            stickToBottom = true
        }
    }
    LaunchedEffect(chat.sessionId) { stickToBottom = true }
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
                // 悬浮胶囊操作组：新对话 / 历史 / 设置
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(MochiTheme.colorScheme.surfaceContainerHigh)
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    CapsuleAction(
                        icon = R.drawable.ic_new_chat,
                        label = "新对话",
                        enabled = !chat.running,
                        onClick = { ChatController.newSession() },
                    )
                    CapsuleAction(
                        icon = R.drawable.ic_sessions,
                        label = "历史",
                        onClick = onOpenSessions,
                    )
                    CapsuleAction(
                        icon = R.drawable.ic_settings,
                        label = "设置",
                        onClick = onOpenSettings,
                    )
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
                onPickAttachments = { showAttachMenu = true },
                onPickImages = { imagePicker.launch("image/*") },
                onPickFiles = { filePicker.launch("*/*") },
                attachments = attachments,
                onRemoveAttachment = { index -> attachments = attachments.filterIndexed { i, _ -> i != index } },
                onSend = {
                    val text = input.trim()
                    if ((text.isNotEmpty() || attachments.isNotEmpty()) && ChatController.send(text, attachments)) {
                        input = ""
                        attachments = emptyList()
                    }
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
    if (showAttachMenu) {
        MochiSheet(
            rememberMochiSheetState().also { it.show() },
            onDismiss = { showAttachMenu = false },
        ) {
            MochiSheetHeader("添加附件")
            MochiSheetContent {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MochiButton(
                        onClick = { showAttachMenu = false; imagePicker.launch("image/*") },
                        style = MochiButtonStyle.Tonal,
                        modifier = Modifier.fillMaxWidth(),
                    ) { MochiText("发送图片") }
                    MochiButton(
                        onClick = { showAttachMenu = false; filePicker.launch("*/*") },
                        style = MochiButtonStyle.Tonal,
                        modifier = Modifier.fillMaxWidth(),
                    ) { MochiText("发送文件") }
                }
            }
        }
    }
}

private fun formatTokenCount(value: Int): String = when {
    value >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", value / 1_000.0)
    else -> value.toString()
}

@Composable
private fun CapsuleAction(
    icon: Int,
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MochiTheme.colorScheme
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AppIcon(
            icon,
            if (enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
            size = 17.dp,
        )
        MochiText(
            label,
            style = MochiTheme.textStyles.footnote,
            color = if (enabled) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.4f),
        )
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
    onPickAttachments: () -> Unit,
    onPickImages: () -> Unit,
    onPickFiles: () -> Unit,
    attachments: List<AttachmentPayload>,
    onRemoveAttachment: (Int) -> Unit,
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
        // 上下文已用 / 累计 token 用量
        chat.contextUsage?.let { usage ->
            val used = usage.pressureTokens.takeIf { it > 0 } ?: usage.totalTokens
            val label = when {
                usage.contextWindow > 0 -> "上下文 ${formatTokenCount(used)} / ${formatTokenCount(usage.contextWindow)}"
                used > 0 -> "上下文已用 ${formatTokenCount(used)}"
                else -> null
            }
            if (label != null) {
                MochiText(
                    label + " · 输入 ${formatTokenCount(usage.inputTokens)} / 输出 ${formatTokenCount(usage.outputTokens)}",
                    style = MochiTheme.textStyles.footnote,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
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

        if (attachments.isNotEmpty()) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                attachments.forEachIndexed { index, item ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceContainerHigh)
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MochiText(
                            item.name + " · ${item.size / 1024} KB",
                            style = MochiTheme.textStyles.footnote,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        MochiText(
                            "✕",
                            style = MochiTheme.textStyles.footnote,
                            color = colors.error,
                            modifier = Modifier.clickable { onRemoveAttachment(index) },
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(MochiTheme.colorScheme.surfaceContainerHigh)
                    .clickable(enabled = canChat && !running, onClick = onPickAttachments)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    R.drawable.ic_add,
                    if (canChat && !running) MochiTheme.colorScheme.onSurface
                    else MochiTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                    size = 22.dp,
                )
            }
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
                enabled = canChat && !running && (input.isNotBlank() || attachments.isNotEmpty()),
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.padding(bottom = 2.dp),
                ) {
                    MochiText("发送")
                }
            }
        }
    }
}

private fun readAttachment(context: android.content.Context, uri: Uri): AttachmentPayload? {
    return try {
        val name = queryDisplayName(context, uri) ?: "attachment"
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            input.copyTo(out)
            out.toByteArray()
        } ?: return null
        if (bytes.isEmpty() || bytes.size > 8 * 1024 * 1024) return null
        AttachmentPayload(
            name = name,
            mimeType = mime,
            base64 = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP),
            size = bytes.size.toLong(),
        )
    } catch (_: Throwable) {
        null
    }
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    return context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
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
