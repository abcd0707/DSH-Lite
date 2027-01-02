package com.example.dshlite

import android.os.Process as AndroidProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class RuntimeSession(
    private val paths: RuntimePaths,
    private val log: (String) -> Unit,
    private val scope: CoroutineScope,
) {
    @Volatile
    var process: Process? = null

    @Volatile
    var ready: ReadyInfo? = null

    private var logTailJob: Job? = null
    private var logOffset: Long = 0L

    /** 收养当前已在运行的 husk-init；成功才返回 ready。 */
    fun tryAdopt(): ReadyInfo? {
        val pid = readInitPid() ?: return null
        if (!isOurHuskInit(pid)) return null
        val r = ReadyInfo.parse(paths.readyFile) ?: return null
        if (r.bridge != EXPECTED_BRIDGE_VERSION) {
            log("检测到旧桥（${r.bridge ?: "未知"}），需要重新启动以加载新桥")
            return null
        }
        if (!metaOk(r) || httpGetJson(r, "/v1/probe") == null || httpGetJson(r, "/v1/memory") == null) return null
        ready = r
        startLogTail()
        log("收养已在运行的 husk-init（pid $pid）")
        return r
    }

    /** 启动 husk-init + 引擎，阻塞直到 /v1/meta 校验通过。调用方需在 IO 线程。 */
    fun start(): ReadyInfo {
        tryAdopt()?.let { return it }

        val stalePid = readInitPid()
        if (stalePid != null) {
            if (isOurHuskInit(stalePid)) {
                log("已有旧的 husk-init，先停止…")
                stop()
            } else {
                // pidfile 指向的进程已经不在（或已不是 husk-init），清掉，避免 husk-init 单实例检查误判。
                paths.initPidFile.delete()
                paths.initStatusFile.delete()
            }
        }

        paths.readyFile.delete()
        paths.readyFile.parentFile?.mkdirs()
        // 新会话从空日志开始，避免把上一次失败尝试的 engine.log 当成这次的结果。
        runCatching {
            paths.engineLogFile.parentFile?.mkdirs()
            paths.engineLogFile.writeText("")
        }
        // 官方 wrapper 会做这两件事；我们直接 exec 静态 husk-init，需要自己建目录。
        File(paths.rootfsDir, "run/husk").mkdirs()
        File(paths.rootfsDir, "var/log/husk").mkdirs()
        File(paths.rootfsDir, "run/app").mkdirs()
        val huskInit = File(paths.rootfsDir, "usr/bin/husk-init")
        check(huskInit.isFile && huskInit.canExecute()) { "husk-init 不存在或不可执行" }

        val pb = ProcessBuilder(
            huskInit.absolutePath,
        )
        pb.directory(paths.rootfsDir)
        pb.redirectErrorStream(true)
        pb.environment().apply {
            // 只给 husk-init 一份干净的环境；App 宿主环境里的 NODE_OPTIONS 等不能漏进 guest。
            clear()
            // LinuxHub 的启动环境里这两条是关键：glibc 会在 Husk loader 的 _dl_init
            // 之前探测 rseq，Android 的 untrusted_app seccomp 会把它 TRAP 成 SIGSYS；
            // 这个 tunable 让 glibc 从一开始就走 rseq 关闭路径。NR_SIGSYS=table 让
            // loader 自己处理其余 TRAP（未知的返回 EPERM，不再杀进程）。
            put("GLIBC_TUNABLES", "glibc.pthread.rseq=0")
            put("NR_SIGSYS", "table")
            put("NR_SIGSYS_LOG", File(paths.filesDir, "logs/nr-sigsys.log").apply {
                parentFile?.mkdirs()
            }.absolutePath)
            put("NR_ROOTFS", paths.rootfsDir.absolutePath)
            put("NR_LD", paths.loader.absolutePath)
            put("NR_LIBRARY_PATH", paths.libraryPath)
            put("NR_PERF_CACHE", "0")
            // husk-init 是静态二进制，不需要宿主 PATH；服务必须拿到 guest 的 PATH。
            // 之前传 /system/bin:/system/xbin 导致 guest 里的 mkdir/rm 找不到
            // （真机日志：engine-start.sh: mkdir: not found）。
            put("PATH", "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            put("TMPDIR", "/tmp")
            put("HOME", "/root")
            put("LANG", "C.UTF-8")
        }

        log("启动 husk-init…")
        val p = pb.start()
        process = p
        scope.launch(Dispatchers.IO) {
            try {
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { log("[init] $it") }
                }
            } catch (_: Throwable) {
                // 进程结束时管道关闭，属正常。
            }
        }
        startLogTail()

        val deadline = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < deadline) {
            val r = ReadyInfo.parse(paths.readyFile)
            // 就绪文件出现后还要确认 /v1/meta、/v1/probe、/v1/memory 三个接口都可用，
            // 避免 UI 已进入 RUNNING 但探针/内存仍为空、或模型目录尚未就绪就允许发消息。
            if (r != null && metaOk(r) && httpGetJson(r, "/v1/probe") != null &&
                httpGetJson(r, "/v1/memory") != null
            ) {
                ready = r
                log("引擎 HTTP 已就绪：127.0.0.1:${r.port}")
                return r
            }
            if (!p.isAlive) {
                throw IllegalStateException("husk-init 已退出（exit=${p.exitValue()}），见日志")
            }
            Thread.sleep(500)
        }
        throw IllegalStateException("等待引擎就绪超时（120s）")
    }

    /** 优雅停止 husk-init（它会按 services.conf 停掉引擎进程组）。 */
    fun stop() {
        logTailJob?.cancel()
        logTailJob = null

        val p = process
        if (p != null) {
            p.destroy()
            if (!p.waitFor(15, TimeUnit.SECONDS)) {
                p.destroyForcibly()
                p.waitFor(3, TimeUnit.SECONDS)
            }
            process = null
        }
        // 无论本进程是否持有 Process 句柄（例如冷启动后引擎已由后台运行），
        // 都按 pidfile 清理可能残留的 husk-init，保证「卸载/重装」能真正停掉引擎。
        val pid = readInitPid()
        if (pid != null && isOurHuskInit(pid)) {
            AndroidProcess.sendSignal(pid, 15)
            var waited = 0
            while (isAlive(pid) && waited < 15_000) {
                Thread.sleep(200)
                waited += 200
            }
            if (isAlive(pid)) AndroidProcess.sendSignal(pid, 9)
        }
        paths.readyFile.delete()
        ready = null
        log("会话已停止")
    }

    /**
     * 安装/升级 runtime 前清掉可能还活着的旧 husk-init。
     * 升级（例如 M0 rootfs 换成带 DSH 的 rootfs）时，旧会话可能还在后台跑；
     * 直接删 rootfs 会让它和新的 ready.json / 端口互相干扰。
     */
    fun stopIfRunning() {
        val pid = readInitPid() ?: return
        if (!isOurHuskInit(pid)) return
        log("安装前停止旧的 husk-init（pid $pid）")
        stop()
    }

    fun fetchProbe(): ProbeInfo? {
        val r = ready ?: return null
        val o = httpGetJson(r, "/v1/probe") ?: return null
        return ProbeInfo.fromJson(o)
    }

    fun fetchMemory(): EngineMemoryInfo? {
        val r = ready ?: return null
        val o = httpGetJson(r, "/v1/memory") ?: return null
        return EngineMemoryInfo(
            rssBytes = o.optLong("rssBytes", 0L),
            peakRssBytes = o.optLong("peakRssBytes", 0L),
            heapUsedBytes = o.optLong("heapUsedBytes", 0L),
            heapTotalBytes = o.optLong("heapTotalBytes", 0L),
            externalBytes = o.optLong("externalBytes", 0L),
            maxHeapBytes = o.optLong("maxHeapBytes", 0L),
            limitBytes = o.optLong("limitBytes", 0L),
        )
    }

    /** 给 RuntimeController 的健康检查用；引擎活着但 DSH 卡死时返回 false。 */
    fun healthOk(): Boolean {
        val r = ready ?: return false
        return metaOk(r)
    }

    private fun metaOk(r: ReadyInfo): Boolean {
        val o = httpGetJson(r, "/v1/meta") ?: return false
        val bridge = o.optJSONObject("engine")?.optString("bridge")
        return o.optInt("api", 0) == 1 && bridge == EXPECTED_BRIDGE_VERSION
    }

    private fun httpGetJson(r: ReadyInfo, path: String): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("http://127.0.0.1:${r.port}$path")
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1200
                readTimeout = 1800
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer ${r.token}")
            }
            if (conn.responseCode != 200) {
                conn.errorStream?.close()
                null
            } else {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                JSONObject(text)
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun readInitPid(): Int? {
        if (!paths.initPidFile.isFile) return null
        return try {
            val raw = paths.initPidFile.readText().trim()
            raw.toIntOrNull()
                ?: runCatching { JSONObject(raw).optInt("pid").takeIf { it > 0 } }.getOrNull()
        } catch (_: Throwable) {
            null
        }
    }

    private fun isAlive(pid: Int): Boolean = File("/proc/$pid").exists()

    private fun isOurHuskInit(pid: Int): Boolean {
        if (!isAlive(pid)) return false
        return try {
            val cmd = File("/proc/$pid/cmdline").readBytes().toString(Charsets.UTF_8)
            cmd.contains("husk-init")
        } catch (_: Throwable) {
            false
        }
    }

    private fun startLogTail() {
        logTailJob?.cancel()
        logOffset = 0L
        logTailJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val file = paths.engineLogFile
                if (file.isFile) {
                    val len = file.length()
                    if (len < logOffset) logOffset = 0L
                    if (len > logOffset) {
                        val count = minOf(len - logOffset, 64L * 1024L).toInt()
                        try {
                            RandomAccessFile(file, "r").use { raf ->
                                raf.seek(logOffset)
                                val buf = ByteArray(count)
                                val n = raf.read(buf)
                                if (n > 0) {
                                    logOffset += n
                                    val text = String(buf, 0, n, Charsets.UTF_8)
                                    text.split('\n')
                                        .dropLastWhile { it.isEmpty() }
                                        .forEach { line -> log("[engine] $line") }
                                }
                            }
                        } catch (_: Throwable) {
                            // 文件可能正被轮转，下一轮再试。
                        }
                    }
                }
                delay(700)
            }
        }
    }
}
