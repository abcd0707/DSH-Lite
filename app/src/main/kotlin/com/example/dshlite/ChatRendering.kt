package com.example.dshlite

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiChip
import ui.feice.mochi.basic.MochiProgressRing
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.theme.MochiTheme

/**
 * 把 guest 绝对路径映射到 App 私有 rootfs 里的真实文件，并用 ACTION_VIEW
 * 弹出系统「用其他应用打开」选择面板。
 */
private fun resolveDeliverableFile(context: Context, guestPath: String): File? {
    val normalized = guestPath.trim().trimStart('/')
    if (normalized.isEmpty() || normalized.startsWith("..")) {
        Toast.makeText(context, "无效的文件路径", Toast.LENGTH_SHORT).show()
        return null
    }
    val paths = RuntimePaths(context)
    val hostFile = File(paths.rootfsDir, normalized)
    val file = when {
        hostFile.isFile -> hostFile
        guestPath.startsWith("/sdcard/") -> File(guestPath)
        else -> null
    }
    if (file == null || !file.isFile) {
        Toast.makeText(context, "文件已不存在：$guestPath", Toast.LENGTH_SHORT).show()
        return null
    }
    return file
}

/** 把交付文件保存到手机公共下载目录，绕开 /sdcard 工具写入限制。 */
private fun saveDeliverableToDownloads(context: Context, guestPath: String) {
    val file = resolveDeliverableFile(context, guestPath) ?: return
    val downloads = android.os.Environment.getExternalStoragePublicDirectory(
        android.os.Environment.DIRECTORY_DOWNLOADS,
    )
    val dest = File(downloads, file.name)
    runCatching {
        downloads.mkdirs()
        file.inputStream().use { input -> dest.outputStream().use { output -> input.copyTo(output) } }
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, file.name)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, guessMimeType(file.name))
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
        }
        context.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        Toast.makeText(context, "已保存到下载目录：${dest.name}", Toast.LENGTH_LONG).show()
    }.onFailure { error ->
        Toast.makeText(context, "保存失败：${error.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
    }
}

private fun openDeliverable(context: Context, guestPath: String) {
    val file = resolveDeliverableFile(context, guestPath) ?: return
    val uri = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()
    if (uri == null) {
        Toast.makeText(context, "无法创建文件访问授权", Toast.LENGTH_SHORT).show()
        return
    }
    val mime = guessMimeType(file.name)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val chooser = Intent.createChooser(intent, "用其他应用打开 ${file.name}")
    // createChooser 返回的新 Intent 不会继承 FLAG_ACTIVITY_NEW_TASK；
    // 从 applicationContext 启动它需要显式补上，否则直接抛 AndroidRuntimeException 闪退。
    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(chooser)
    } catch (error: Throwable) {
        Toast.makeText(context, "无法打开文件：${error.message ?: "没有可用的应用"}", Toast.LENGTH_LONG).show()
    }
}

private fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "pdf" -> "application/pdf"
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "svg" -> "image/svg+xml"
    "txt", "md", "log", "csv", "json", "yaml", "yml", "xml", "html", "htm", "css", "js", "ts", "kt", "py", "sh", "c", "h", "cpp", "java", "go", "rs" -> "text/plain"
    "mp3", "wav", "m4a", "ogg" -> "audio/*"
    "mp4", "mkv", "mov", "webm" -> "video/*"
    "zip", "tar", "gz", "7z", "rar" -> "application/zip"
    "doc", "docx" -> "application/msword"
    "xls", "xlsx" -> "application/vnd.ms-excel"
    "ppt", "pptx" -> "application/vnd.ms-powerpoint"
    else -> "*/*"
}

/** AI 通过 present 工具交付的文件卡片，点击直接弹出系统打开方式选择面板。 */
@Composable
fun DeliverableRow(item: ChatItem.Deliverable, context: Context) {
    val colors = MochiTheme.colorScheme
    val name = item.path.substringAfterLast('/').ifBlank { item.path }
    val subtitle = item.description.ifBlank { cleanPath(item.path) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.surfaceContainerHigh)
            .clickable { openDeliverable(context, item.path) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AppIcon(R.drawable.ic_file, colors.primary, size = 22.dp)
        Column(Modifier.weight(1f)) {
            MochiText(
                name,
                style = MochiTheme.textStyles.body.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            MochiText(
                subtitle,
                style = MochiTheme.textStyles.footnote,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        MochiText(
            "保存",
            style = MochiTheme.textStyles.footnote,
            color = colors.primary,
            modifier = Modifier.clickable { saveDeliverableToDownloads(context, item.path) },
        )
        AppIcon(R.drawable.ic_send, colors.primary, size = 18.dp)
    }
}

@Composable
fun UserBubble(text: String) {
    val colors = MochiTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier
                .fillMaxWidth(0.86f)
                .clip(RoundedCornerShape(20.dp))
                .background(colors.surfaceContainerHigh)
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            MochiText(text, style = MochiTheme.textStyles.body, color = colors.onSurface)
        }
    }
}

@Composable
fun AssistantRow(item: ChatItem.Assistant) {
    val colors = MochiTheme.colorScheme
    var showReasoning by remember(item.id) {
        mutableStateOf(item.streaming && item.text.isBlank())
    }
    LaunchedEffect(item.streaming) {
        if (!item.streaming) showReasoning = false
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (item.reasoning.isNotBlank()) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showReasoning = !showReasoning }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MochiText("思考", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                if (item.streaming && item.text.isBlank()) {
                    MochiProgressRing(progress = null, size = 12.dp, strokeWidth = 1.8.dp)
                }
                MochiText(if (showReasoning) "⌃" else "⌄", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
            }
            if (showReasoning) {
                MochiText(
                    item.reasoning,
                    style = MochiTheme.textStyles.footnote,
                    color = colors.onSurfaceVariant,
                )
            }
        }

        if (item.text.isNotBlank()) {
            MarkdownText(
                text = item.text + if (item.streaming) "▍" else "",
                color = colors.onSurface,
            )
        } else if (item.streaming) {
            MochiText("正在生成…", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
        }

        if (item.interrupted) {
            MochiText("已停止", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
        }
        val usage = item.usage
        if (!item.streaming && usage != null && usage.totalTokens > 0) {
            MochiText(
                "输入 ${usage.inputTokens} · 输出 ${usage.outputTokens} tokens",
                style = MochiTheme.textStyles.footnote,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun NoticeRow(item: ChatItem.Notice) {
    val colors = MochiTheme.colorScheme
    val background = if (item.kind == "error") colors.errorContainer else colors.surfaceContainerHigh
    val foreground = if (item.kind == "error") colors.onErrorContainer else colors.onSurfaceVariant
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(background)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        MochiText(item.text, style = MochiTheme.textStyles.footnote, color = foreground)
    }
}

// ---------------------------------------------------------------------------
// 工具卡：DSH Go 的“一行概览 + 点击展开详情”风格。
// ---------------------------------------------------------------------------

private data class DiffHunk(val path: String, val oldText: String?, val newText: String)

private data class ToolAnalysis(
    val args: JSONObject?,
    val hunks: List<DiffHunk>,
    val additions: Int,
    val removals: Int,
)

private fun parseArgs(raw: String): JSONObject? = try {
    if (raw.isBlank()) null else JSONObject(raw)
} catch (_: Throwable) {
    null
}

private fun argString(args: JSONObject?, key: String): String =
    args?.optString(key).orEmpty().takeIf { it.isNotBlank() && it != "null" }.orEmpty()

private fun cleanPath(path: String): String {
    val prefix = "/root/work/"
    return when {
        path == "/root/work" -> "~"
        path.startsWith(prefix) -> path.removePrefix(prefix)
        else -> path
    }
}

private fun truncateSummary(text: String, max: Int = 180): String {
    val oneLine = text.lineSequence().firstOrNull().orEmpty().replace(Regex("\\s+"), " ")
    return if (oneLine.length > max) oneLine.take(max - 1) + "…" else oneLine
}

private fun toolVerb(name: String): String = when (name) {
    "bash", "pwsh" -> "运行"
    "read" -> "读取"
    "read_image" -> "查看图片"
    "write" -> "写入"
    "edit", "str_replace_editor" -> "编辑"
    "apply_patch" -> "应用补丁"
    "grep" -> "搜索"
    "glob" -> "查找文件"
    "web_search" -> "搜索网页"
    "web_fetch" -> "抓取网页"
    "ask_user_question" -> "提问"
    "todo_write" -> "更新清单"
    "create_goal", "get_goal", "update_goal" -> "目标"
    "subagent", "subagent_fork", "send_message", "list_agents", "wait_agent" -> "子代理"
    "workflow" -> "工作流"
    "job_output", "job_list", "job_kill" -> "任务"
    "plugin_manager" -> "插件"
    "cordis_inspect" -> "检查"
    "present" -> "展示"
    else -> name
}

/** 给聊天页活动胶囊用的一行工具摘要。 */
fun toolActivityText(name: String, arguments: String): String {
    val args = parseArgs(arguments)
    val summary = toolSummary(name, args, null)
    val verb = toolVerb(name)
    return if (summary.isBlank()) verb else "$verb · ${truncateSummary(summary, 80)}"
}

private fun toolSummary(name: String, args: JSONObject?, meta: JSONObject?): String {
    val metaPath = meta?.optString("path")?.takeIf { it.isNotBlank() && it != "null" }
    val file = cleanPath(argString(args, "file_path").ifBlank { argString(args, "path").ifBlank { metaPath.orEmpty() } })
    return when (name) {
        "bash", "pwsh" -> argString(args, "command")
        "read" -> buildString {
            append(file)
            val offset = args?.optInt("offset", 0) ?: 0
            if (offset > 0) append(" : $offset")
        }
        "write", "edit", "apply_patch", "read_image" -> file
        "grep" -> listOf(argString(args, "pattern"), file).filter { it.isNotBlank() }.joinToString(" · ")
        "glob" -> listOf(argString(args, "pattern"), file).filter { it.isNotBlank() }.joinToString(" · ")
        "web_search" -> {
            val queries = args?.optJSONArray("queries")
            if (queries != null) (0 until queries.length()).map { queries.optString(it) }.joinToString(" · ") else ""
        }
        "web_fetch" -> argString(args, "url")
        "ask_user_question" -> {
            val questions = args?.optJSONArray("questions")
            questions?.optJSONObject(0)?.optString("question").orEmpty()
        }
        "todo_write" -> args?.optJSONArray("todos")?.let { "${it.length()} 项" }.orEmpty()
        "subagent", "subagent_fork" -> argString(args, "description").ifBlank { argString(args, "prompt") }
        "send_message" -> listOf(argString(args, "agent"), argString(args, "message")).filter { it.isNotBlank() }.joinToString(" · ")
        "plugin_manager" -> listOf(argString(args, "action"), argString(args, "target")).filter { it.isNotBlank() }.joinToString(" · ")
        else -> listOf(
            argString(args, "command"),
            argString(args, "description"),
            argString(args, "prompt"),
            argString(args, "query"),
            argString(args, "url"),
            argString(args, "pattern"),
            argString(args, "name"),
            argString(args, "agent"),
            argString(args, "job_id"),
            file,
        ).firstOrNull { it.isNotBlank() }
            ?: (args?.let { runCatching { it.toString(2) }.getOrNull() } ?: "")
    }
}

private fun parseMetaHunks(meta: JSONObject?): List<DiffHunk> {
    val diffs = meta?.optJSONArray("diffs") ?: return emptyList()
    val result = mutableListOf<DiffHunk>()
    for (i in 0 until diffs.length()) {
        val d = diffs.optJSONObject(i) ?: continue
        val path = d.optString("path").takeIf { it.isNotBlank() } ?: ""
        val oldText = if (d.isNull("oldText")) null else d.optString("oldText")
        val newText = if (d.isNull("newText")) "" else d.optString("newText")
        result += DiffHunk(path, oldText, newText)
    }
    return result
}

private fun analyzeTool(tool: ChatItem.Tool): ToolAnalysis {
    val args = parseArgs(tool.arguments)
    var hunks = parseMetaHunks(tool.meta)
    if (hunks.isEmpty() && tool.name == "edit") {
        val old = args?.optString("old_string").orEmpty()
        val new = args?.optString("new_string").orEmpty()
        val path = argString(args, "file_path").ifBlank { tool.meta?.optString("path").orEmpty() }
        if (old.isNotEmpty() || new.isNotEmpty()) hunks = listOf(DiffHunk(path, old, new))
    }
    if (hunks.isEmpty() && tool.name == "write") {
        // write 的 meta.diffs 为空表示没有内容变化；只有确实有 diff 才展示 diff 卡。
        val content = args?.optString("content").orEmpty()
        val path = argString(args, "file_path").ifBlank { tool.meta?.optString("path").orEmpty() }
        if (content.isNotEmpty() && tool.meta?.optString("operation") == "create") {
            hunks = listOf(DiffHunk(path, null, content))
        }
    }
    var adds = 0
    var removes = 0
    hunks.forEach { hunk ->
        val diff = diffLines(hunk.oldText.orEmpty(), hunk.newText.orEmpty())
        adds += diff.count { it.kind == DiffKind.ADD }
        removes += diff.count { it.kind == DiffKind.REMOVE }
    }
    return ToolAnalysis(args, hunks, adds, removes)
}

@Composable
fun ToolCard(tool: ChatItem.Tool) {
    val colors = MochiTheme.colorScheme
    val analysis = remember(tool.arguments, tool.meta, tool.name) { analyzeTool(tool) }
    val summary = remember(tool.name, tool.arguments, tool.meta) { toolSummary(tool.name, analysis.args, tool.meta) }
    var expanded by remember(tool.id) { mutableStateOf(tool.status == ToolStatus.FAILED) }
    LaunchedEffect(tool.status) {
        if (tool.status == ToolStatus.FAILED) expanded = true
    }
    // 连续调用工具时自动收起已成功的工具详情，避免长列表占据视野。
    LaunchedEffect(tool.status) {
        if (tool.status == ToolStatus.SUCCEEDED && expanded && !tool.name.startsWith("todo")) {
            expanded = false
        }
    }
    val statusColor = when (tool.status) {
        ToolStatus.RUNNING -> colors.onSurfaceVariant
        ToolStatus.FAILED -> colors.error
        ToolStatus.CANCELLED -> colors.onSurfaceVariant
        ToolStatus.SUCCEEDED -> colors.onSurfaceVariant
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.surfaceContainerHigh)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { expanded = !expanded }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MochiText(
                toolVerb(tool.name),
                style = MochiTheme.textStyles.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            if (summary.isNotBlank()) {
                MochiText(
                    "· " + truncateSummary(summary),
                    style = MochiTheme.textStyles.footnote,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            when {
                tool.status == ToolStatus.RUNNING -> MochiProgressRing(progress = null, size = 14.dp, strokeWidth = 2.dp)
                tool.status == ToolStatus.FAILED -> MochiText("✕", color = colors.error, style = MochiTheme.textStyles.footnote)
                tool.status == ToolStatus.CANCELLED -> MochiText("已取消", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                analysis.additions + analysis.removals > 0 -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (analysis.additions > 0) {
                            MochiText("+${analysis.additions}", style = MochiTheme.textStyles.footnote, color = colors.primary)
                        }
                        if (analysis.removals > 0) {
                            MochiText("−${analysis.removals}", style = MochiTheme.textStyles.footnote, color = colors.error)
                        }
                    }
                }
                else -> MochiText("✓", style = MochiTheme.textStyles.footnote, color = statusColor)
            }
            MochiText(if (expanded) "⌃" else "⌄", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
        }

        if (expanded) {
            ToolDetail(tool, analysis)
        }
    }
}

@Composable
private fun ToolDetail(tool: ChatItem.Tool, analysis: ToolAnalysis) {
    val colors = MochiTheme.colorScheme
    val args = analysis.args
    val output = stripAnsi(tool.resultText)
    val failed = tool.status == ToolStatus.FAILED

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            failed -> {
                MochiText("失败原因", style = MochiTheme.textStyles.footnote, color = colors.error)
                if (output.isNotBlank()) {
                    CodeArea(output, color = colors.error)
                } else {
                    MochiText(tool.error?.optString("message").orEmpty(), style = MochiTheme.textStyles.footnote, color = colors.error)
                }
            }
            tool.name == "bash" || tool.name == "pwsh" -> {
                val command = argString(args, "command")
                if (command.isNotBlank()) {
                    MochiText("命令", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                    CodeArea("$ $command")
                }
                MochiText("输出", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                if (tool.status == ToolStatus.RUNNING) {
                    MochiText("正在执行…", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                } else if (output.isNotBlank()) {
                    CodeArea(output)
                } else {
                    MochiText("无输出", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                }
            }
            tool.name == "write" || tool.name == "edit" || tool.name == "apply_patch" -> {
                val path = argString(args, "file_path").ifBlank { argString(args, "path").ifBlank { tool.meta?.optString("path").orEmpty() } }
                if (path.isNotBlank()) {
                    MochiText(cleanPath(path), style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant, maxLines = 1)
                }
                if (analysis.hunks.isNotEmpty()) {
                    analysis.hunks.forEach { hunk -> DiffBlock(hunk) }
                } else if (tool.name == "write" && args != null) {
                    val content = args.optString("content")
                    if (content.isNotEmpty()) CodeArea(content)
                    else MochiText("无内容变化", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                } else if (tool.name == "apply_patch" && args != null) {
                    val input = args.optString("input")
                    if (input.isNotBlank()) CodeArea(input)
                } else if (tool.status == ToolStatus.RUNNING) {
                    MochiText("正在执行…", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                } else if (output.isNotBlank()) {
                    CodeArea(output)
                } else {
                    MochiText("无输出", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                }
            }
            else -> {
                if (args != null && args.length() > 0) {
                    MochiText("参数", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                    CodeArea(runCatching { args.toString(2) }.getOrDefault(tool.arguments))
                }
                MochiText("结果", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                when {
                    tool.status == ToolStatus.RUNNING -> MochiText("正在执行…", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                    output.isNotBlank() -> CodeArea(output)
                    tool.parts.any { it.optString("type") != "text" } -> MochiText("返回了图片或文件（当前版本暂未渲染）", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                    else -> MochiText("无输出", style = MochiTheme.textStyles.footnote, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun DiffBlock(hunk: DiffHunk) {
    val colors = MochiTheme.colorScheme
    val lines = remember(hunk.oldText, hunk.newText) { diffLines(hunk.oldText.orEmpty(), hunk.newText.orEmpty()) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainer)
            .padding(vertical = 6.dp),
    ) {
        if (hunk.path.isNotBlank()) {
            MochiText(
                cleanPath(hunk.path),
                style = MochiTheme.textStyles.footnote,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        lines.forEach { line ->
            val (prefix, color, bg) = when (line.kind) {
                DiffKind.ADD -> Triple("+", colors.primary, colors.primary.copy(alpha = 0.08f))
                DiffKind.REMOVE -> Triple("-", colors.error, colors.error.copy(alpha = 0.08f))
                DiffKind.CONTEXT -> Triple(" ", colors.onSurfaceVariant, Color.Transparent)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(bg)
                    .padding(horizontal = 8.dp, vertical = 1.dp),
            ) {
                BasicText(
                    text = prefix + " " + line.text,
                    style = MochiTheme.textStyles.footnote.copy(
                        fontFamily = FontFamily.Monospace,
                        color = color,
                        lineHeight = 18.sp,
                    ),
                    softWrap = false,
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                )
            }
        }
    }
}

private enum class DiffKind { CONTEXT, ADD, REMOVE }

private data class DiffLine(val kind: DiffKind, val text: String)

private fun splitDiffLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val lines = text.split('\n')
    return if (lines.size > 1 && lines.last().isEmpty()) lines.dropLast(1) else lines
}

private fun diffLines(oldText: String, newText: String): List<DiffLine> {
    val a = splitDiffLines(oldText)
    val b = splitDiffLines(newText)
    if (a.size * b.size > 200_000) {
        return a.map { DiffLine(DiffKind.REMOVE, it) } + b.map { DiffLine(DiffKind.ADD, it) }
    }
    val dp = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) {
        for (j in b.indices.reversed()) {
            dp[i][j] = if (a[i] == b[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
    }
    val out = mutableListOf<DiffLine>()
    var i = 0
    var j = 0
    while (i < a.size && j < b.size) {
        when {
            a[i] == b[j] -> {
                out += DiffLine(DiffKind.CONTEXT, a[i])
                i++; j++
            }
            dp[i + 1][j] >= dp[i][j + 1] -> {
                out += DiffLine(DiffKind.REMOVE, a[i]); i++
            }
            else -> {
                out += DiffLine(DiffKind.ADD, b[j]); j++
            }
        }
    }
    while (i < a.size) out += DiffLine(DiffKind.REMOVE, a[i++])
    while (j < b.size) out += DiffLine(DiffKind.ADD, b[j++])
    return out
}

private fun stripAnsi(text: String): String =
    text.replace(Regex("\u001B\\[[0-?]*[ -/]*[@-~]"), "")
        .replace(Regex("\u001B\\][^\u0007]*(?:\u0007|\u001B\\\\)"), "")

@Composable
private fun CodeArea(text: String, color: Color = MochiTheme.colorScheme.onSurface) {
    val colors = MochiTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(colors.surfaceContainer)
            .horizontalScroll(rememberScrollState())
            .padding(10.dp),
    ) {
        BasicText(
            text = text,
            style = MochiTheme.textStyles.footnote.copy(
                fontFamily = FontFamily.Monospace,
                color = color,
                lineHeight = 19.sp,
            ),
            softWrap = false,
        )
    }
}

// ---------------------------------------------------------------------------
// 轻量 Markdown：代码块/标题/列表/引用/表格/行内粗体斜体删除线链接。
// ---------------------------------------------------------------------------

private sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
    data class ListItem(val marker: String, val text: String) : MdBlock
    data class Quote(val text: String) : MdBlock
    data class Table(val rows: List<List<String>>) : MdBlock
    data object Rule : MdBlock
}

@Composable
fun MarkdownText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = MochiTheme.colorScheme.onSurface,
) {
    val blocks = remember(text) { parseMarkdown(text) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Paragraph -> InlineText(block.text, color = color)
                is MdBlock.Heading -> {
                    val base = when (block.level) {
                        1 -> MochiTheme.textStyles.headlineSmall
                        2 -> MochiTheme.textStyles.titleLarge
                        3 -> MochiTheme.textStyles.titleMedium
                        else -> MochiTheme.textStyles.navTitle
                    }
                    MochiText(block.text, style = base.copy(fontWeight = FontWeight.Bold), color = color)
                }
                is MdBlock.Code -> MdCodeBlock(block.language, block.code)
                is MdBlock.ListItem -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MochiText(
                            block.marker,
                            style = MochiTheme.textStyles.body,
                            color = MochiTheme.colorScheme.onSurfaceVariant,
                        )
                        Box(Modifier.weight(1f)) { InlineText(block.text, color = color) }
                    }
                }
                is MdBlock.Quote -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            Modifier
                                .width(3.dp)
                                .height(18.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MochiTheme.colorScheme.outlineVariant),
                        )
                        Box(Modifier.weight(1f)) { InlineText(block.text, color = MochiTheme.colorScheme.onSurfaceVariant) }
                    }
                }
                is MdBlock.Table -> MdTable(block.rows)
                MdBlock.Rule -> Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(MochiTheme.colorScheme.outlineVariant),
                )
            }
        }
    }
}

@Composable
private fun InlineText(text: String, color: Color) {
    val colors = MochiTheme.colorScheme
    val annotated = remember(text, colors.primary, colors.surfaceContainerHigh) {
        buildInline(text, colors.primary, colors.surfaceContainerHigh)
    }
    BasicText(
        text = annotated,
        style = MochiTheme.textStyles.body.copy(color = color),
    )
}

private fun buildInline(text: String, primary: Color, codeBg: Color): AnnotatedString =
    buildAnnotatedString { appendInline(this, text, primary, codeBg) }

private fun appendInline(
    builder: AnnotatedString.Builder,
    text: String,
    primary: Color,
    codeBg: Color,
) {
    var i = 0
    while (i < text.length) {
        when {
            text[i] == '\\' && i + 1 < text.length -> {
                builder.append(text[i + 1]); i += 2
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i) {
                    builder.withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg)) {
                        append(text.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    builder.append(text[i]); i += 1
                }
            }
            text.startsWith("**", i) || text.startsWith("__", i) -> {
                val marker = text.substring(i, i + 2)
                val end = text.indexOf(marker, i + 2)
                if (end > i + 2) {
                    builder.withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        appendInline(this, text.substring(i + 2, end), primary, codeBg)
                    }
                    i = end + 2
                } else {
                    builder.append(text[i]); i += 1
                }
            }
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    builder.withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                        appendInline(this, text.substring(i + 2, end), primary, codeBg)
                    }
                    i = end + 2
                } else {
                    builder.append(text[i]); i += 1
                }
            }
            (text.startsWith("![", i) || text[i] == '[') && text.indexOf("](", i) >= 0 -> {
                val open = if (text.startsWith("![", i)) i + 2 else i + 1
                val mid = text.indexOf("](", open)
                val close = if (mid >= 0) text.indexOf(')', mid + 2) else -1
                if (mid >= 0 && close > mid) {
                    val label = text.substring(open, mid)
                    builder.withStyle(SpanStyle(color = primary, textDecoration = TextDecoration.Underline)) {
                        append(label)
                    }
                    i = close + 1
                } else {
                    builder.append(text[i]); i += 1
                }
            }
            (text[i] == '*' || text[i] == '_') && (i == 0 || text[i - 1].isWhitespace()) -> {
                val marker = text[i]
                val end = text.indexOf(marker, i + 1)
                if (end > i + 1) {
                    builder.withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) {
                        appendInline(this, text.substring(i + 1, end), primary, codeBg)
                    }
                    i = end + 1
                } else {
                    builder.append(text[i]); i += 1
                }
            }
            else -> {
                builder.append(text[i]); i += 1
            }
        }
    }
}

private fun parseMarkdown(text: String): List<MdBlock> {
    val lines = text.split('\n')
    val blocks = mutableListOf<MdBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> i += 1
            trimmed.startsWith("```") -> {
                val language = trimmed.removePrefix("```").trim()
                val codeLines = mutableListOf<String>()
                i += 1
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    codeLines += lines[i]
                    i += 1
                }
                if (i < lines.size) i += 1
                blocks += MdBlock.Code(language, codeLines.joinToString("\n"))
            }
            trimmed.matches(Regex("^#{1,6}\\s+.*")) -> {
                val level = trimmed.takeWhile { it == '#' }.length
                blocks += MdBlock.Heading(level, trimmed.removePrefix("#".repeat(level)).trim())
                i += 1
            }
            trimmed.matches(Regex("^([-*_])\\1{2,}$")) -> {
                blocks += MdBlock.Rule
                i += 1
            }
            trimmed.startsWith(">") -> {
                val quoteLines = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines += lines[i].trim().removePrefix(">").trimStart()
                    i += 1
                }
                blocks += MdBlock.Quote(quoteLines.joinToString("\n"))
            }
            isTableStart(lines, i) -> {
                val tableLines = mutableListOf<String>()
                tableLines += lines[i]
                i += 2
                while (i < lines.size && lines[i].contains("|") && lines[i].trim().isNotEmpty()) {
                    tableLines += lines[i]
                    i += 1
                }
                val rows = tableLines.map { row ->
                    row.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }
                }
                blocks += MdBlock.Table(rows)
            }
            listMarker(line) != null -> {
                val (marker, text) = listMarker(line)!!
                blocks += MdBlock.ListItem(marker, text)
                i += 1
            }
            else -> {
                val paragraph = mutableListOf<String>()
                while (i < lines.size) {
                    val current = lines[i]
                    val currentTrimmed = current.trim()
                    if (currentTrimmed.isEmpty() ||
                        currentTrimmed.startsWith("```") ||
                        currentTrimmed.matches(Regex("^#{1,6}\\s+.*")) ||
                        currentTrimmed.startsWith(">") ||
                        isTableStart(lines, i) ||
                        listMarker(current) != null ||
                        currentTrimmed.matches(Regex("^([-*_])\\1{2,}$"))
                    ) break
                    paragraph += current
                    i += 1
                }
                blocks += MdBlock.Paragraph(paragraph.joinToString("\n"))
            }
        }
    }
    return blocks
}

private fun listMarker(line: String): Pair<String, String>? {
    val trimmed = line.trimStart()
    val indent = line.length - trimmed.length
    val bullet = Regex("^([-*+])\\s+(.*)$").matchEntire(trimmed)
    if (bullet != null) {
        var text = bullet.groupValues[2]
        var marker = "•"
        if (text.startsWith("[ ] ")) {
            marker = "☐"; text = text.removePrefix("[ ] ")
        } else if (text.startsWith("[x] ") || text.startsWith("[X] ")) {
            marker = "☑"; text = text.drop(4)
        }
        if (indent > 0) marker = " ".repeat(minOf(indent, 8)) + marker
        return marker to text
    }
    val numbered = Regex("^(\\d+)\\.\\s+(.*)$").matchEntire(trimmed)
    if (numbered != null) return "${numbered.groupValues[1]}." to numbered.groupValues[2]
    return null
}

private fun isTableStart(lines: List<String>, i: Int): Boolean {
    if (i + 1 >= lines.size) return false
    val header = lines[i].trim()
    val separator = lines[i + 1].trim()
    if (!header.contains("|")) return false
    return separator.matches(Regex("^\\|?\\s*:?-{3,}:?\\s*(\\|\\s*:?-{3,}:?\\s*)+\\|?$"))
}

@Composable
private fun MdCodeBlock(language: String, code: String) {
    val colors = MochiTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerHigh),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MochiText(
                language.ifBlank { "代码" },
                style = MochiTheme.textStyles.footnote,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.weight(1f))
            MochiText(
                "复制",
                style = MochiTheme.textStyles.footnote,
                color = colors.primary,
                modifier = Modifier.clickable { clipboard.setText(AnnotatedString(code)) },
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            BasicText(
                text = code,
                style = MochiTheme.textStyles.footnote.copy(
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurface,
                    lineHeight = 20.sp,
                ),
                softWrap = false,
            )
        }
    }
}

@Composable
private fun MdTable(rows: List<List<String>>) {
    val colors = MochiTheme.colorScheme
    if (rows.isEmpty()) return
    val columns = rows.maxOfOrNull { it.size } ?: 0
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerHigh),
    ) {
        rows.forEachIndexed { index, row ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (index == 0) colors.surfaceContainerHighest else Color.Transparent)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                for (c in 0 until columns) {
                    Box(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                        InlineText(
                            row.getOrElse(c) { "" },
                            color = if (index == 0) colors.onSurface else colors.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
