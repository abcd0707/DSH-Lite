package com.example.dshlite

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiConfirmationDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.MochiSearchBar
import ui.feice.mochi.basic.MochiSheet
import ui.feice.mochi.basic.MochiSheetContent
import ui.feice.mochi.basic.MochiSheetHeader
import ui.feice.mochi.basic.MochiTextField
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.basic.rememberMochiSheetState
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.list.mochiListSection
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLazyCompactTitleScaffold
import ui.feice.mochi.theme.MochiTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SessionsScreen(
    onBack: () -> Unit,
    onOpenChat: () -> Unit,
) {
    val runtime by RuntimeController.state.collectAsState()
    val chat by ChatController.state.collectAsState()
    val listState by SessionController.state.collectAsState()
    val ready = runtime.ready
    var query by remember { mutableStateOf("") }
    var includeArchived by remember { mutableStateOf(false) }
    var actionTarget by remember { mutableStateOf<SessionRow?>(null) }
    var pendingImport by remember { mutableStateOf<Uri?>(null) }
    var backupBusy by remember { mutableStateOf(false) }
    var backupMessage by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val backupScope = rememberCoroutineScope()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        if (uri != null) {
            backupScope.launch {
                backupBusy = true
                backupMessage = "正在导出会话备份…"
                val error = SessionBackup.export(context.applicationContext, uri)
                backupBusy = false
                backupMessage = error ?: "会话备份已导出"
            }
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        pendingImport = uri
    }

    LaunchedEffect(ready?.port, ready?.token, query, includeArchived) {
        val current = ready ?: return@LaunchedEffect
        if (query.isNotBlank()) delay(350)
        SessionController.refresh(current, query, includeArchived)
    }

    MochiLazyCompactTitleScaffold(
        title = "会话",
        subtitle = "本机 DSH 历史对话",
        navigationIcon = { MochiBackButton(onClick = onBack) },
        actions = {
            MochiButton(
                onClick = { ready?.let { SessionController.refresh(it, query, includeArchived) } },
                style = MochiButtonStyle.Text,
            ) {
                MochiText("刷新")
            }
        },
        searchBar = {
            MochiSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = "搜索会话标题和内容",
                onSearch = {
                    ready?.let { SessionController.refresh(it, query, includeArchived) }
                },
            )
        },
    ) {
        if (ready == null) {
            item(key = "no-engine") {
                MochiText(
                    "引擎尚未就绪。先回到对话页启动本机引擎。",
                    color = MochiTheme.colorScheme.onSurfaceVariant,
                    style = MochiTheme.textStyles.footnote,
                )
            }
        } else {
            item(key = "filters") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MochiChip(
                        label = "显示已归档",
                        selected = includeArchived,
                        onClick = { includeArchived = !includeArchived },
                    )
                }
            }
            item(key = "backup") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MochiButton(
                            onClick = {
                                exportLauncher.launch(
                                    "dsh-lite-sessions-${
                                        SimpleDateFormat("yyyyMMdd-HHmm", Locale.getDefault())
                                            .format(Date())
                                    }.zip",
                                )
                            },
                            enabled = ready != null && !backupBusy,
                            style = MochiButtonStyle.Tonal,
                        ) {
                            MochiText("导出备份")
                        }
                        MochiButton(
                            onClick = {
                                importLauncher.launch(
                                    arrayOf("application/zip", "application/octet-stream"),
                                )
                            },
                            enabled = ready != null && !backupBusy,
                            style = MochiButtonStyle.Tonal,
                        ) {
                            MochiText("导入备份")
                        }
                    }
                    MochiText(
                        "备份包含会话日志，不包含模型密钥。导入时会停止并重启引擎，同名会话会被覆盖；请先确认已保存需要的内容。",
                        style = MochiTheme.textStyles.footnote,
                        color = MochiTheme.colorScheme.onSurfaceVariant,
                    )
                    backupMessage?.let { message ->
                        MochiText(
                            message,
                            style = MochiTheme.textStyles.footnote,
                            color = if (message.contains("失败") || message.contains("非法")) {
                                MochiTheme.colorScheme.error
                            } else {
                                MochiTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                    if (backupBusy) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            MochiProgressRing(progress = null, size = 16.dp, strokeWidth = 2.dp)
                            MochiText(
                                "请勿离开此页面",
                                style = MochiTheme.textStyles.footnote,
                                color = MochiTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            if (listState.error != null) {
                item(key = "error") {
                    MochiText(
                        listState.error.orEmpty(),
                        color = MochiTheme.colorScheme.error,
                        style = MochiTheme.textStyles.footnote,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                }
            }
            if (listState.loading && listState.items.isEmpty()) {
                item(key = "loading") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MochiProgressRing(progress = null, size = 20.dp, strokeWidth = 2.dp)
                        MochiText(
                            "正在读取会话…",
                            style = MochiTheme.textStyles.footnote,
                            color = MochiTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 10.dp),
                        )
                    }
                }
            }
            if (listState.items.isEmpty() && !listState.loading && listState.error == null) {
                item(key = "empty") {
                    MochiText(
                        if (query.isBlank()) "还没有会话。回到对话页发送第一条消息吧。" else "没有找到匹配的会话。",
                        style = MochiTheme.textStyles.footnote,
                        color = MochiTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            if (listState.items.isNotEmpty()) {
                mochiListSection(
                    key = "sessions",
                    header = if (query.isBlank()) "最近会话" else "搜索结果",
                ) {
                    listState.items.forEach { item ->
                        row(key = item.id) {
                            SessionListRow(
                                item = item,
                                current = item.id == chat.sessionId,
                                onClick = if (item.archived) null else {
                                    {
                                        ChatController.openSession(item.id)
                                        onOpenChat()
                                    }
                                },
                                onMore = { actionTarget = item },
                            )
                        }
                    }
                }
            }
        }
    }

    actionTarget?.let { item ->
        SessionActionSheet(
            item = item,
            ready = ready,
            isCurrent = item.id == chat.sessionId,
            onDismiss = { actionTarget = null },
            onChanged = {
                actionTarget = null
                ready?.let { SessionController.refresh(it, query, includeArchived) }
            },
            onNeedSwitch = {
                // 归档当前会话前先让用户回到对话页新建对话。
                actionTarget = null
                onOpenChat()
            },
        )
    }

    pendingImport?.let { uri ->
        MochiConfirmationDialog(
            visible = true,
            onDismissRequest = { if (!backupBusy) pendingImport = null },
            title = "导入会话备份？",
            message = "导入会先停止引擎，把备份里的会话日志合并到本机；同名会话会被覆盖，其他会话保留。完成后会自动重启引擎。",
            actions = listOf(
                MochiDialogAction(
                    "取消",
                    role = MochiDialogActionRole.Cancel,
                    enabled = !backupBusy,
                ) {
                    pendingImport = null
                },
                MochiDialogAction(
                    "导入",
                    role = MochiDialogActionRole.Destructive,
                    enabled = !backupBusy,
                ) {
                    pendingImport = null
                    backupScope.launch {
                        backupBusy = true
                        backupMessage = "正在停止引擎并导入备份…"
                        val error = SessionBackup.restore(context.applicationContext, uri)
                        backupBusy = false
                        backupMessage = error ?: "会话备份已恢复"
                        RuntimeController.state.value.ready?.let { newReady ->
                            SessionController.refresh(newReady, query, includeArchived)
                        }
                    }
                },
            ).toImmutableList(),
        )
    }
}

@Composable
private fun SessionListRow(
    item: SessionRow,
    current: Boolean,
    onClick: (() -> Unit)?,
    onMore: () -> Unit,
) {
    val parts = mutableListOf<String>()
    if (current) parts += "当前"
    if (item.running) parts += "运行中"
    if (item.archived) parts += "已归档"
    parts += formatTime(item.updatedAt)
    item.snippet?.takeIf { it.isNotBlank() }?.let { parts += it.take(72) }
    MochiListRow(
        title = item.title,
        subtitle = parts.joinToString(" · "),
        onClick = onClick,
        trailing = {
            MochiButton(
                onClick = onMore,
                style = MochiButtonStyle.Text,
            ) {
                MochiText("⋯")
            }
        },
    )
}

@Composable
private fun SessionActionSheet(
    item: SessionRow,
    ready: ReadyInfo?,
    isCurrent: Boolean,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
    onNeedSwitch: () -> Unit,
) {
    val sheet = rememberMochiSheetState()
    val scope = rememberCoroutineScope()
    var title by remember(item.id) { mutableStateOf(item.title) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirmArchive by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { sheet.show() }

    MochiSheet(sheet, onDismiss = onDismiss) {
        MochiSheetHeader(if (item.archived) "已归档会话" else "会话操作")
        MochiSheetContent {
            if (!item.archived) {
                MochiTextField(
                    value = title,
                    onValueChange = { title = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = "会话标题",
                    singleLine = true,
                )
                MochiButton(
                    onClick = {
                        val readyValue = ready ?: return@MochiButton
                        val clean = title.trim()
                        if (clean.isEmpty()) {
                            message = "标题不能为空"
                            return@MochiButton
                        }
                        scope.launch {
                            busy = true
                            message = null
                            val error = SessionController.rename(readyValue, item.id, clean)
                            busy = false
                            if (error == null) onChanged() else message = error
                        }
                    },
                    enabled = !busy && ready != null,
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MochiText("保存标题")
                }
            }
            if (item.archived) {
                MochiButton(
                    onClick = {
                        val readyValue = ready ?: return@MochiButton
                        scope.launch {
                            busy = true
                            message = null
                            val error = SessionController.archive(readyValue, item.id, restore = true)
                            busy = false
                            if (error == null) onChanged() else message = error
                        }
                    },
                    enabled = !busy && ready != null,
                    style = MochiButtonStyle.Filled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MochiText("恢复到会话列表")
                }
            } else if (isCurrent) {
                MochiText(
                    "当前打开的会话不能直接归档。先创建一个新对话，再回来归档这段会话。",
                    style = MochiTheme.textStyles.footnote,
                    color = MochiTheme.colorScheme.onSurfaceVariant,
                )
                MochiButton(
                    onClick = onNeedSwitch,
                    style = MochiButtonStyle.Tonal,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MochiText("去对话页")
                }
            } else {
                MochiButton(
                    onClick = { confirmArchive = true },
                    enabled = !busy && ready != null,
                    style = MochiButtonStyle.Outlined,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    MochiText("归档此会话")
                }
                MochiText(
                    "归档后会话会从列表隐藏，但日志仍保留，可以在“显示已归档”里恢复。",
                    style = MochiTheme.textStyles.footnote,
                    color = MochiTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!message.isNullOrBlank()) {
                MochiText(
                    message.orEmpty(),
                    style = MochiTheme.textStyles.footnote,
                    color = MochiTheme.colorScheme.error,
                )
            }
            if (busy) {
                MochiProgressRing(progress = null, size = 18.dp, strokeWidth = 2.dp)
            }
            MochiConfirmationDialog(
                visible = confirmArchive,
                onDismissRequest = { confirmArchive = false },
                title = "归档这个会话？",
                message = "如果会话正在运行，归档会先停止当前任务。归档不会删除持久化日志，之后可以恢复。",
                actions = listOf(
                    MochiDialogAction("取消", role = MochiDialogActionRole.Cancel),
                    MochiDialogAction("归档", role = MochiDialogActionRole.Destructive) {
                        confirmArchive = false
                        val readyValue = ready ?: return@MochiDialogAction
                        scope.launch {
                            busy = true
                            message = null
                            val error = SessionController.archive(readyValue, item.id, restore = false)
                            busy = false
                            if (error == null) {
                                onChanged()
                            } else {
                                message = error
                            }
                        }
                    },
                ).toImmutableList(),
            )
        }
    }
}

private fun formatTime(epochMs: Long): String {
    if (epochMs <= 0) return "时间未知"
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))
}
