package com.example.dshlite

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object RuntimeController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(RuntimeUiState())
    val state: StateFlow<RuntimeUiState> = _state

    private val busy = AtomicBoolean(false)
    private val autoStartAttempted = AtomicBoolean(false)
    @Volatile private var monitorJob: Job? = null

    @Volatile private var paths: RuntimePaths? = null
    @Volatile private var installer: RuntimeInstaller? = null
    @Volatile private var session: RuntimeSession? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var healthFailures = 0
    @Volatile private var lastHealthCheckAt = 0L
    @Volatile private var readySinceAt = 0L

    fun attach(context: Context) {
        if (paths != null) return
        synchronized(this) {
            if (paths != null) return
            val appContext = context.applicationContext
            val p = RuntimePaths(appContext)
            val s = RuntimeSession(p, ::log, scope)
            this.appContext = appContext
            paths = p
            installer = RuntimeInstaller(appContext, p, ::log)
            session = s
            _state.update {
                it.copy(
                    installed = p.installed,
                    maxMemoryMb = readMaxMemoryMb(p),
                )
            }
        }
        runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            log("App ${info.versionName} (${info.versionCode})")
        }
        if (monitorJob?.isActive != true) {
            monitorJob = scope.launch {
                while (isActive) {
                    delay(2500)
                    checkEngineRestart()
                    checkEngineHealth()
                    refreshMemory()
                }
            }
        }
        refresh()
    }

    private fun markEngineReady() {
        readySinceAt = System.currentTimeMillis()
        lastHealthCheckAt = readySinceAt
        lastMemoryCheckAt = 0L
        healthFailures = 0
    }

    /** 引擎进程被 husk-init 自动重启后会写新的 ready.json；这里自动收养新实例。 */
    private fun checkEngineRestart() {
        val p = paths ?: return
        val s = session ?: return
        if (!p.installed || busy.get()) return
        val now = _state.value
        if (now.phase == Phase.INSTALLING || now.phase == Phase.STARTING || now.phase == Phase.STOPPING) return
        val parsed = ReadyInfo.parse(p.readyFile) ?: return
        if (parsed.bridge != EXPECTED_BRIDGE_VERSION) return
        if (now.ready?.port == parsed.port && now.ready?.token == parsed.token) return
        val adopted = s.tryAdopt() ?: return
        val probe = s.fetchProbe()
        markEngineReady()
        _state.update {
            it.copy(
                phase = Phase.RUNNING,
                message = "引擎已重启，已自动重连",
                installed = true,
                ready = adopted,
                probe = probe,
                progress = null,
            )
        }
        log("检测到新的引擎实例（端口 ${adopted.port}），已自动重连")
    }

    /**
     * 进程在并不代表 DSH 还能响应。每 12 秒访问一次 /v1/meta；
     * 连续 4 次失败就自动重启引擎（大约 50 秒）。
     */
    private fun checkEngineHealth() {
        val s = session ?: return
        if (busy.get()) return
        val now = _state.value
        if (now.phase != Phase.RUNNING || now.ready == null) {
            healthFailures = 0
            return
        }
        val clock = System.currentTimeMillis()
        if (clock - lastHealthCheckAt < HEALTH_CHECK_INTERVAL_MS) return
        // 引擎刚就绪的宽限期内不做健康判定，避免启动抖动误触发重启。
        if (readySinceAt > 0L && clock - readySinceAt < HEALTH_GRACE_MS) return
        lastHealthCheckAt = clock
        val ok = runCatching { s.healthOk() }.getOrDefault(false)
        if (ok) {
            healthFailures = 0
            lastHealthCheckAt = clock
            // 引擎健康但聊天事件流断开：由唯一事实源主动拉起事件流恢复，
            // 避免 HTTP 正常、WS 永久掉线的死角。
            if (!ChatController.state.value.connected) ChatController.attach(now.ready)
            return
        }
        healthFailures += 1
        log("引擎健康检查失败（${healthFailures}/$HEALTH_MAX_FAILURES）")
        if (healthFailures >= HEALTH_MAX_FAILURES) {
            healthFailures = 0
            val ctx = appContext ?: return
            log("引擎无响应，自动重启")
            restart(ctx)
        }
    }

    fun refresh() {
        val p = paths ?: return
        if (!busy.compareAndSet(false, true)) return
        _state.update { it.copy(maxMemoryMb = readMaxMemoryMb(p)) }
        scope.launch {
            try {
                val installed = p.installed
                if (!installed) {
                    _state.update {
                        it.copy(
                            phase = Phase.NOT_INSTALLED,
                            message = "尚未安装运行时",
                            installed = false,
                            ready = null,
                            probe = null,
                        )
                    }
                    return@launch
                }
                val adopted = session?.tryAdopt()
                if (adopted != null) {
                    val probe = session?.fetchProbe()
                    markEngineReady()
                    _state.update {
                        it.copy(
                            phase = Phase.RUNNING,
                            message = "引擎已在运行",
                            installed = true,
                            ready = adopted,
                            probe = probe,
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            phase = Phase.READY,
                            message = "运行时已安装，可以启动",
                            installed = true,
                            ready = null,
                            probe = null,
                        )
                    }
                }
            } catch (t: Throwable) {
                log("刷新状态失败：${t.message}")
                _state.update {
                    it.copy(phase = Phase.READY, message = "运行时已安装，可以启动", installed = true)
                }
            } finally {
                _state.update { it.copy(installed = p.installed, initialized = true) }
                busy.set(false)
            }
        }
    }

    /**
     * 打开 App 后只自动启动一次。用户手动停止引擎后，本次进程内不再抢着启动；
     * 下一次打开 App（或安装完成后）仍会自动启动。
     */
    fun ensureStarted(context: Context) {
        attach(context)
        val p = paths ?: return
        if (!p.installed) return
        if (!autoStartAttempted.compareAndSet(false, true)) return
        val st = _state.value
        if (st.ready != null || st.phase == Phase.RUNNING || st.phase == Phase.STARTING || st.phase == Phase.INSTALLING) return
        start(context)
    }

    fun install(context: Context) {
        attach(context)
        val p = paths ?: return
        val ins = installer ?: return
        val s = session
        if (!busy.compareAndSet(false, true)) return
        _state.update {
            it.copy(
                phase = Phase.INSTALLING,
                message = "正在解压并安装运行时…",
                progress = RuntimeProgress(0f, "正在准备运行环境"),
            )
        }
        log("开始安装运行时")
        scope.launch {
            try {
                s?.stopIfRunning()
                ins.install { fraction, label ->
                    _state.update { it.copy(progress = RuntimeProgress(fraction, label)) }
                }
                _state.update {
                    it.copy(
                        phase = Phase.READY,
                        message = "安装完成，正在准备启动引擎",
                        installed = true,
                        progress = RuntimeProgress(1f, "运行环境已就绪"),
                    )
                }
            } catch (t: Throwable) {
                log("安装失败：${t.message}")
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        message = "安装失败：${t.message}",
                        installed = p.installed,
                        progress = null,
                    )
                }
            } finally {
                busy.set(false)
            }
        }
    }

    fun start(context: Context) {
        attach(context)
        val p = paths ?: return
        val ins = installer ?: return
        val s = session ?: return
        if (!p.installed) {
            log("还没有安装运行时")
            return
        }
        if (!busy.compareAndSet(false, true)) return
        _state.update {
            it.copy(
                phase = Phase.STARTING,
                message = "正在启动 husk-init 与引擎…",
                ready = null,
                probe = null,
                progress = null,
            )
        }
        log("开始启动引擎")
        scope.launch {
            try {
                // 上次启动失败可能留下半死的 husk-init；新启动前先清掉，
                // 避免它持有旧 ready.json 或端口导致再次失败。
                runCatching { s.stop() }
                ins.syncEngine()
                val r = s.start()
                val probe = s.fetchProbe()
                markEngineReady()
                _state.update {
                    it.copy(
                        phase = Phase.RUNNING,
                        message = "引擎已就绪",
                        installed = true,
                        ready = r,
                        probe = probe,
                    )
                }
                log("引擎已运行")
            } catch (t: Throwable) {
                log("启动失败：${t.message}")
                // 不在这里强杀：让用户能在引擎页查看日志，并直接点「卸载/重装」。
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        message = "启动失败：${t.message}",
                        installed = p.installed,
                        ready = null,
                        probe = null,
                    )
                }
            } finally {
                busy.set(false)
            }
        }
    }

    fun stop(context: Context) {
        attach(context)
        val p = paths ?: return
        val s = session ?: return
        if (!busy.compareAndSet(false, true)) return
        _state.update { it.copy(phase = Phase.STOPPING, message = "正在停止引擎…", progress = null) }
        log("正在停止引擎")
        scope.launch {
            try {
                s.stop()
                _state.update {
                    it.copy(
                        phase = if (p.installed) Phase.READY else Phase.NOT_INSTALLED,
                        message = "引擎已停止",
                        installed = p.installed,
                        ready = null,
                        probe = null,
                    )
                }
            } catch (t: Throwable) {
                log("停止失败：${t.message}")
                _state.update {
                    it.copy(phase = Phase.FAILED, message = "停止失败：${t.message}", installed = p.installed)
                }
            } finally {
                busy.set(false)
            }
        }
    }

    fun probe() {
        val s = session ?: return
        if (busy.get()) return
        scope.launch {
            val p = runCatching { s.fetchProbe() }.getOrNull()
            if (p != null) {
                _state.update { it.copy(probe = p) }
            } else {
                log("探测失败：引擎没有返回 /v1/probe")
            }
        }
    }

    /** 引擎页的“重启”：先停再启动，一次 busy 周期内完成。 */
    fun restart(context: Context) {
        attach(context)
        val p = paths ?: return
        val ins = installer ?: return
        val s = session ?: return
        if (!p.installed) return
        if (!busy.compareAndSet(false, true)) return
        _state.update {
            it.copy(
                phase = Phase.STARTING,
                message = "正在重启引擎…",
                ready = null,
                probe = null,
                progress = null,
            )
        }
        log("正在重启引擎")
        scope.launch {
            try {
                runCatching { s.stop() }
                ins.syncEngine()
                val r = s.start()
                val probe = s.fetchProbe()
                markEngineReady()
                _state.update {
                    it.copy(
                        phase = Phase.RUNNING,
                        message = "引擎已就绪",
                        installed = true,
                        ready = r,
                        probe = probe,
                    )
                }
                log("引擎已重启")
            } catch (t: Throwable) {
                log("重启失败：${t.message}")
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        message = "重启失败：${t.message}",
                        installed = p.installed,
                        ready = null,
                        probe = null,
                    )
                }
            } finally {
                busy.set(false)
            }
        }
    }

    /** 删除 App 私有的 Husk/rootfs。会同时停掉引擎；下次进入对话会重新走安装引导。 */

    /**
     * 重新安装引擎运行环境，保留 /root/work 工作区、对话与模型配置。
     * 重装后自动启动引擎。
     */
    fun reinstall(context: Context) {
        attach(context)
        val p = paths ?: return
        val ins = installer ?: return
        val s = session ?: return
        if (!busy.compareAndSet(false, true)) return
        _state.update {
            it.copy(
                phase = Phase.INSTALLING,
                message = "正在重新安装引擎…",
                ready = null,
                probe = null,
                progress = RuntimeProgress(0f, "正在停止引擎并清理运行环境"),
            )
        }
        log("开始重新安装引擎")
        scope.launch {
            try {
                runCatching { s.stop() }
                ins.reinstall { fraction, label ->
                    _state.update { it.copy(progress = RuntimeProgress(fraction, label)) }
                }
                val r = s.start()
                val probe = s.fetchProbe()
                markEngineReady()
                _state.update {
                    it.copy(
                        phase = Phase.RUNNING,
                        message = "引擎已重新安装并启动",
                        installed = true,
                        ready = r,
                        probe = probe,
                        progress = RuntimeProgress(1f, "运行环境已就绪"),
                    )
                }
                autoStartAttempted.set(false)
                log("引擎重新安装完成")
            } catch (t: Throwable) {
                log("重新安装失败：${t.message}")
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        message = "重新安装失败：${t.message}",
                        installed = p.installed,
                        ready = null,
                        probe = null,
                        progress = null,
                    )
                }
            } finally {
                busy.set(false)
            }
        }
    }

    fun uninstall(context: Context) {
        attach(context)
        val p = paths ?: return
        val s = session ?: return
        if (!busy.compareAndSet(false, true)) return
        _state.update {
            it.copy(
                phase = Phase.STOPPING,
                message = "正在移除运行环境…",
                ready = null,
                probe = null,
                progress = null,
            )
        }
        log("正在卸载运行环境")
        scope.launch {
            try {
                runCatching { s.stop() }
                p.linuxDir.deleteRecursively()
                _state.update {
                    it.copy(
                        phase = Phase.NOT_INSTALLED,
                        message = "运行环境已移除",
                        installed = false,
                        ready = null,
                        probe = null,
                        progress = null,
                    )
                }
                autoStartAttempted.set(false)
                log("运行环境已移除")
            } catch (t: Throwable) {
                log("卸载失败：${t.message}")
                _state.update {
                    it.copy(
                        phase = Phase.FAILED,
                        message = "卸载失败：${t.message}",
                        installed = p.installed,
                    )
                }
            } finally {
                busy.set(false)
            }
        }
    }

    fun log(line: String) {
        val stamped = "${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} $line"
        _state.update {
            val next = it.logs + stamped
            it.copy(logs = if (next.size > 400) next.takeLast(400) else next)
        }
    }

    /**
     * 设置引擎最大内存（MB），0 表示不限制。立即写入 rootfs 内的配置文件，
     * 下次启动/重启引擎时由 engine-start.sh 读取并设置 ulimit -v 与 V8 堆上限。
     */
    fun setMaxMemoryMb(context: Context, mb: Int) {
        val value = if (mb == 0) 0 else mb.coerceIn(2048, 32768)
        attach(context)
        val p = paths ?: return
        val file = File(p.rootfsDir, "root/.dsh/dsh-lite-max-memory-mb")
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText("$value\n")
            log("引擎最大内存已设为 ${if (value == 0) "不限制" else "$value MB"}，重启引擎后生效")
        }.onFailure {
            log("保存内存限制失败：${it.message}")
        }
        _state.update { it.copy(maxMemoryMb = value) }
    }

    private fun readMaxMemoryMb(p: RuntimePaths): Int {
        val file = File(p.rootfsDir, "root/.dsh/dsh-lite-max-memory-mb")
        return runCatching {
            file.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull()
                ?.let { if (it == 0) 0 else it.coerceIn(2048, 32768) } ?: 0
        }.getOrDefault(0)
    }

    private var lastMemoryCheckAt = 0L

    private fun refreshMemory() {
        val s = session ?: return
        if (busy.get()) return
        val now = _state.value
        if (now.phase != Phase.RUNNING || now.ready == null) {
            if (now.memory != null) _state.update { it.copy(memory = null) }
            return
        }
        val clock = System.currentTimeMillis()
        if (clock - lastMemoryCheckAt < 3000L) return
        lastMemoryCheckAt = clock
        val memory = runCatching { s.fetchMemory() }.getOrNull() ?: return
        _state.update { it.copy(memory = memory) }
    }

    private const val HEALTH_CHECK_INTERVAL_MS = 12_000L
    private const val HEALTH_GRACE_MS = 20_000L
    private const val HEALTH_MAX_FAILURES = 4
}
