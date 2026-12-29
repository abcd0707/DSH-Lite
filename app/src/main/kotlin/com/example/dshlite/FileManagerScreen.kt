package com.example.dshlite

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.SupervisorJob
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import ui.feice.mochi.basic.MochiButton
import ui.feice.mochi.basic.MochiButtonStyle
import ui.feice.mochi.basic.MochiDialog
import ui.feice.mochi.basic.MochiDialogAction
import ui.feice.mochi.basic.MochiDialogActionRole
import kotlinx.collections.immutable.persistentListOf
import ui.feice.mochi.basic.Text as MochiText
import ui.feice.mochi.list.MochiListRow
import ui.feice.mochi.navigation.MochiBackButton
import ui.feice.mochi.navigation.MochiLazyCompactTitleScaffold
import ui.feice.mochi.theme.MochiDefaults
import ui.feice.mochi.theme.MochiTheme
import java.io.File
import kotlin.collections.isNotEmpty

data class FmEntry(val name: String, val path: String, val directory: Boolean, val size: Long)

@Composable
fun FileManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val runtime by RuntimeController.state.collectAsState()
    val colors = MochiTheme.colorScheme
    var current by remember { mutableStateOf("/root/work") }
    var entries by remember { mutableStateOf<List<FmEntry>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Pair<String, String>?>(null) }
    var confirmDelete by remember { mutableStateOf<FmEntry?>(null) }
    var newDir by remember { mutableStateOf<String?>(null) }
    var newDirName by remember { mutableStateOf("") }

    fun load(path: String) {
        val r = runtime.ready ?: return
        loading = true
        error = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    BridgeClient.get(r, "/v1/files?path=${java.net.URLEncoder.encode(path, "UTF-8")}", attempts = 1)
                }
                if (result.code == 200 && result.json != null) {
                    current = result.json.optString("path", path)
                    val list = mutableListOf<FmEntry>()
                    result.json.optJSONArray("entries")?.let { arr ->
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            list += FmEntry(
                                name = o.optString("name"),
                                path = o.optString("path"),
                                directory = o.optBoolean("directory"),
                                size = o.optLong("size"),
                            )
                        }
                    }
                    entries = list
                } else {
                    error = result.message()
                }
            } catch (t: Throwable) {
                error = t.message
            } finally {
                loading = false
            }
        }
    }

    val uploadLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        val r = runtime.ready ?: return@rememberLauncherForActivityResult
        scope.launch {
            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    runCatching {
                        val name = context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                            val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                        } ?: "upload-${System.currentTimeMillis()}"
                        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: continue
                        val json = JSONObject().put("path", "$current/$name").put("base64", android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP))
                        BridgeClient.post(r, "/v1/files/write", json, attempts = 1)
                    }
                }
            }
            load(current)
        }
    }

    MochiLazyCompactTitleScaffold(
        title = "文件管理",
        subtitle = current,
        navigationIcon = { MochiBackButton(onClick = onBack) },
        actions = {
            MochiButton(onClick = { load(current) }, style = MochiButtonStyle.Text) { MochiText("刷新") }
        },
    ) {
        item(key = "shortcuts") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MochiDefaults.PageHorizontalPadding, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MochiButton(onClick = { load("/root/work") }, style = MochiButtonStyle.Tonal) { MochiText("工作区") }
                MochiButton(onClick = { load("/sdcard/Download") }, style = MochiButtonStyle.Tonal) { MochiText("下载") }
                MochiButton(onClick = { newDir = current }, style = MochiButtonStyle.Tonal) { MochiText("新建文件夹") }
                MochiButton(onClick = { uploadLauncher.launch("*/*") }, style = MochiButtonStyle.Tonal) { MochiText("上传") }
            }
        }
        if (current != "/root/work" && current != "/sdcard") {
            item(key = "parent") {
                MochiListRow(
                    title = "… 返回上级",
                    onClick = { load(current.substringBeforeLast('/').ifEmpty { "/" }) },
                )
            }
        }
        error?.let { msg ->
            item(key = "error") {
                MochiText(msg, color = colors.error, style = MochiTheme.textStyles.footnote,
                    modifier = Modifier.padding(horizontal = MochiDefaults.PageHorizontalPadding, vertical = 6.dp))
            }
        }
        items(entries, key = { it.path }) { entry ->
            MochiListRow(
                leading = { AppIcon(if (entry.directory) R.drawable.ic_engine else R.drawable.ic_file, colors.primary) },
                title = entry.name,
                subtitle = if (entry.directory) "文件夹" else "${entry.size / 1024} KB",
                onClick = {
                    if (entry.directory) load(entry.path)
                    else openEntry(context, entry.path, onPreview = { text -> preview = entry.name to text })
                },
                trailing = {
                    MochiText("删除", color = colors.error, style = MochiTheme.textStyles.footnote,
                        modifier = Modifier.clickable { confirmDelete = entry })
                },
            )
        }
    }

    if (preview != null) {
        MochiDialog(
            visible = true,
            onDismissRequest = { preview = null },
            title = preview!!.first,
            message = preview!!.second.take(4000),
            actions = persistentListOf(MochiDialogAction("关闭", MochiDialogActionRole.Cancel)),
        )
    }
    if (confirmDelete != null) {
        MochiDialog(
            visible = true,
            onDismissRequest = { confirmDelete = null },
            title = "删除 ${confirmDelete!!.name}？",
            message = "此操作不可恢复。",
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction(
                    label = "删除",
                    role = MochiDialogActionRole.Destructive,
                    onClick = {
                        val r = runtime.ready
                        val target = confirmDelete!!.path
                        confirmDelete = null
                        if (r != null) scope.launch {
                            withContext(Dispatchers.IO) {
                                BridgeClient.post(r, "/v1/files/delete", JSONObject().put("path", target), attempts = 1)
                            }
                            load(current)
                        }
                    },
                ),
            ),
        )
    }
    if (newDir != null) {
        MochiDialog(
            visible = true,
            onDismissRequest = { newDir = null },
            title = "新建文件夹",
            message = "在当前目录创建文件夹：${newDir}",
            actions = persistentListOf(
                MochiDialogAction("取消", MochiDialogActionRole.Cancel),
                MochiDialogAction(
                    label = "创建",
                    role = MochiDialogActionRole.Primary,
                    onClick = {
                        val name = newDirName.trim()
                        val r = runtime.ready
                        val parent = newDir
                        newDir = null
                        newDirName = ""
                        if (name.isNotBlank() && r != null && parent != null) scope.launch {
                            withContext(Dispatchers.IO) {
                                BridgeClient.post(r, "/v1/files/mkdir", JSONObject().put("path", "$parent/$name"), attempts = 1)
                            }
                            load(parent)
                        }
                    },
                ),
            ),
        )
    }
}

private fun openEntry(context: android.content.Context, guestPath: String, onPreview: (String) -> Unit) {
    val r = RuntimeController.state.value.ready ?: return
    scopeGlobal.launch {
        val result = withContext(Dispatchers.IO) {
            BridgeClient.get(r, "/v1/files/read?path=${java.net.URLEncoder.encode(guestPath, "UTF-8")}", attempts = 1)
        }
        if (result.code != 200) {
            withContext(Dispatchers.Main) { onPreview("无法预览：${result.message()}") }
            return@launch
        }
        val content = result.json?.optString("content").orEmpty()
        val hostFile = File(RuntimePaths(context).rootfsDir, guestPath.trimStart('/'))
        withContext(Dispatchers.Main) {
            if (hostFile.isFile && content.length < 100 &&
                (guestPath.endsWith(".png", true) || guestPath.endsWith(".jpg", true) ||
                    guestPath.endsWith(".pdf", true) || guestPath.endsWith(".mp4", true))
            ) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", hostFile)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "*/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(intent, "用其他应用打开 ${hostFile.name}")
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(chooser) }
            } else {
                onPreview(content)
            }
        }
    }
}

private val scopeGlobal = kotlinx.coroutines.CoroutineScope(SupervisorJob() + Dispatchers.IO)
