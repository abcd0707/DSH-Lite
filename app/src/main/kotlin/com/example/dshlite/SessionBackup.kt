package com.example.dshlite

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * 会话备份只包含 DSH 的会话目录（会话日志），不包含模型密钥。
 * 恢复时会先停止引擎、合并写入，再重新启动引擎，让 DSH 重新发现会话。
 */
object SessionBackup {
    private const val FORMAT = "dsh-lite-session-backup"
    private const val VERSION = 1
    private const val MAX_SINGLE_FILE = 64L * 1024L * 1024L
    private const val MAX_TOTAL_SIZE = 512L * 1024L * 1024L
    private const val ENGINE_STOP_TIMEOUT_MS = 60_000L
    private const val ENGINE_START_TIMEOUT_MS = 180_000L

    suspend fun export(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val paths = RuntimePaths(context)
            if (!paths.installed) return@withContext "运行环境尚未安装"
            val sessionsDir = File(paths.rootfsDir, "root/.dsh/sessions")
            val output = context.contentResolver.openOutputStream(uri)
                ?: return@withContext "无法打开备份文件"
            ZipOutputStream(BufferedOutputStream(output)).use { zip ->
                val manifest = JSONObject()
                    .put("format", FORMAT)
                    .put("version", VERSION)
                    .put("createdAt", System.currentTimeMillis())
                    .put("engine", "dsh-0.3.0-rc.2")
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest)
                zip.closeEntry()
                if (sessionsDir.isDirectory) {
                    val files = sessionsDir.walkTopDown()
                        .filter { it.isFile && !it.name.equals("session.lock", ignoreCase = true) }
                        .toList()
                    for (file in files) {
                        val relative = file.relativeTo(sessionsDir).invariantSeparatorsPath
                        zip.putNextEntry(ZipEntry("sessions/$relative"))
                        file.inputStream().use { input -> input.copyTo(zip) }
                        zip.closeEntry()
                    }
                }
            }
            null
        } catch (t: Throwable) {
            "导出备份失败：${t.message ?: t.javaClass.simpleName}"
        }
    }

    suspend fun restore(context: Context, uri: Uri): String? {
        val entries = withContext(Dispatchers.IO) {
            readEntries(context, uri)
        }
        if (entries.error != null) return entries.error
        if (entries.files.isEmpty()) return "备份文件中没有会话"

        val paths = RuntimePaths(context)
        if (!paths.installed) return "运行环境尚未安装"
        RuntimeController.attach(context)

        val stopped = ensureStopped(context)
        if (stopped != null) return stopped

        val writeError = withContext(Dispatchers.IO) {
            try {
                paths.rootfsDir.mkdirs()
                val sessionsDir = File(paths.rootfsDir, "root/.dsh/sessions")
                sessionsDir.mkdirs()
                val canonicalRoot = sessionsDir.canonicalFile
                for ((relative, bytes) in entries.files) {
                    val target = File(canonicalRoot, relative).canonicalFile
                    if (target != canonicalRoot && !target.path.startsWith(canonicalRoot.path + File.separator)) {
                        return@withContext "备份中有非法路径：$relative"
                    }
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                }
                null
            } catch (t: Throwable) {
                "写入备份失败：${t.message ?: t.javaClass.simpleName}"
            }
        }
        if (writeError != null) {
            // 写失败也要尽量把引擎拉回来。
            RuntimeController.start(context)
            return writeError
        }

        RuntimeController.start(context)
        val started = withTimeoutOrNull(ENGINE_START_TIMEOUT_MS) {
            RuntimeController.state.first { it.phase == Phase.RUNNING || it.phase == Phase.FAILED }
        }
        if (started == null) return "会话已恢复，但引擎启动超时"
        if (started.phase == Phase.FAILED) return "会话已恢复，但引擎启动失败：${started.message}"
        return null
    }

    private suspend fun ensureStopped(context: Context): String? {
        var phase = RuntimeController.state.value.phase
        if (phase == Phase.INSTALLING) return "正在准备运行环境，请稍后再导入"
        if (phase == Phase.STARTING) {
            val wait = withTimeoutOrNull(ENGINE_START_TIMEOUT_MS) {
                RuntimeController.state.first {
                    it.phase == Phase.RUNNING || it.phase == Phase.FAILED || it.phase == Phase.READY
                }
            } ?: return "等待引擎启动超时"
            phase = wait.phase
        }
        if (phase == Phase.STOPPING) {
            val wait = withTimeoutOrNull(ENGINE_STOP_TIMEOUT_MS) {
                RuntimeController.state.first {
                    it.phase == Phase.READY || it.phase == Phase.FAILED || it.phase == Phase.NOT_INSTALLED
                }
            } ?: return "等待引擎停止超时"
            phase = wait.phase
        }
        if (phase == Phase.RUNNING) {
            RuntimeController.stop(context)
            val wait = withTimeoutOrNull(ENGINE_STOP_TIMEOUT_MS) {
                RuntimeController.state.first {
                    it.phase == Phase.READY || it.phase == Phase.FAILED || it.phase == Phase.NOT_INSTALLED
                }
            } ?: return "停止引擎超时，未导入备份"
            phase = wait.phase
        }
        if (phase == Phase.NOT_INSTALLED) return "运行环境尚未安装"
        return null
    }

    private data class BackupEntries(
        val files: List<Pair<String, ByteArray>>,
        val error: String? = null,
    )

    private fun readEntries(context: Context, uri: Uri): BackupEntries {
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return BackupEntries(emptyList(), "无法打开备份文件")
            val files = mutableListOf<Pair<String, ByteArray>>()
            var total = 0L
            var manifestSeen = false
            BufferedInputStream(input).use { buffered ->
                ZipInputStream(buffered).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        if (entry.isDirectory) continue
                        val name = entry.name.replace('\\', '/')
                        if (name == "manifest.json") {
                            val text = zip.readBytes().toString(Charsets.UTF_8)
                            val manifest = runCatching { JSONObject(text) }.getOrNull()
                            if (manifest == null || manifest.optString("format") != FORMAT) {
                                return BackupEntries(emptyList(), "不是 DSH Lite 会话备份")
                            }
                            manifestSeen = true
                            continue
                        }
                        if (!name.startsWith("sessions/")) {
                            return BackupEntries(emptyList(), "备份中包含不支持的文件：$name")
                        }
                        val relative = name.removePrefix("sessions/")
                        if (relative.isBlank() || relative.split('/').any { it == ".." || it == "." || it.isEmpty() }) {
                            return BackupEntries(emptyList(), "备份中包含非法路径：$name")
                        }
                        if (relative.endsWith("/session.lock") || relative == "session.lock") continue
                        val bytes = zip.readBytes()
                        if (bytes.size > MAX_SINGLE_FILE) {
                            return BackupEntries(emptyList(), "单个备份文件过大：$name")
                        }
                        total += bytes.size
                        if (total > MAX_TOTAL_SIZE) {
                            return BackupEntries(emptyList(), "备份文件过大，超过 512 MB")
                        }
                        files += relative to bytes
                    }
                }
            }
            if (!manifestSeen) {
                return BackupEntries(emptyList(), "备份缺少 manifest.json")
            }
            return BackupEntries(files)
        } catch (t: Throwable) {
            return BackupEntries(emptyList(), "读取备份失败：${t.message ?: t.javaClass.simpleName}")
        }
    }
}
