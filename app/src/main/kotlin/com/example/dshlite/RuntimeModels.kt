package com.example.dshlite

import org.json.JSONObject
import java.io.File

enum class Phase(val title: String, val short: String) {
    NOT_INSTALLED("未安装", "—"),
    INSTALLING("安装中", "…"),
    READY("已就绪", "就绪"),
    STARTING("启动中", "…"),
    RUNNING("运行中", "运行"),
    STOPPING("停止中", "…"),
    FAILED("失败", "!"),
}

data class RuntimeUiState(
    val phase: Phase = Phase.NOT_INSTALLED,
    val message: String = "尚未安装运行时",
    val logs: List<String> = emptyList(),
    val installed: Boolean = false,
    val ready: ReadyInfo? = null,
    val probe: ProbeInfo? = null,
    val initialized: Boolean = false,
    val progress: RuntimeProgress? = null,
    val memory: EngineMemoryInfo? = null,
    val maxMemoryMb: Int = 0,
)

data class EngineMemoryInfo(
    val rssBytes: Long = 0,
    val peakRssBytes: Long = 0,
    val heapUsedBytes: Long = 0,
    val heapTotalBytes: Long = 0,
    val externalBytes: Long = 0,
    val maxHeapBytes: Long = 0,
    val limitBytes: Long = 0,
)

data class RuntimeProgress(
    val fraction: Float? = null,
    val label: String = "正在准备运行环境",
)

data class ReadyInfo(
    val port: Int,
    val token: String,
    val pid: Int? = null,
    val engine: String? = null,
    val bridge: String? = null,
) {
    companion object {
        fun parse(file: File): ReadyInfo? {
            if (!file.isFile) return null
            return try {
                val o = JSONObject(file.readText())
                val port = o.optInt("port", -1)
                val token = o.optString("token", "")
                if (port <= 0 || token.isEmpty()) null else ReadyInfo(
                    port = port,
                    token = token,
                    pid = if (o.has("pid")) o.optInt("pid") else null,
                    engine = if (o.has("engine")) o.optString("engine") else null,
                    bridge = if (o.has("bridge")) o.optString("bridge") else null,
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

data class ProbeInfo(
    val os: String? = null,
    val kernel: String? = null,
    val arch: String? = null,
    val node: String? = null,
    val mali: Boolean = false,
    val kgsl: Boolean = false,
    val blender: String? = null,
    val uid: String? = null,
    val dsh: String? = null,
    val dshRunning: Boolean? = null,
) {
    companion object {
        fun fromJson(o: JSONObject): ProbeInfo = ProbeInfo(
            os = o.optString("os").takeIf { it.isNotEmpty() && it != "null" },
            kernel = o.optString("kernel").takeIf { it.isNotEmpty() && it != "null" },
            arch = o.optString("arch").takeIf { it.isNotEmpty() && it != "null" },
            node = o.optString("node").takeIf { it.isNotEmpty() && it != "null" },
            mali = o.optBoolean("mali", false),
            kgsl = o.optBoolean("kgsl", false),
            blender = o.optString("blender").takeIf { it.isNotEmpty() && it != "null" },
            uid = o.optString("uid").takeIf { it.isNotEmpty() && it != "null" },
            dsh = o.optString("dsh").takeIf { it.isNotEmpty() && it != "null" },
            dshRunning = if (o.has("dshRunning")) o.optBoolean("dshRunning") else null,
        )
    }
}
