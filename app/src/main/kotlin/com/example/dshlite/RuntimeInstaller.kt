package com.example.dshlite

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * 首次安装：解出 Husk 运行时与「已经预装好的 rootfs」。
 *
 * rootfs 是构建期用官方 install-husk.sh 装好的（libc 补丁、符号链接、ldconfig、
 * guest 工具都已完成），设备上不再跑安装器。原因见 README：install-husk 的
 * pass 2 在 env -i 里嵌套 exec，部分 Android seccomp 策略下会被 SIGSYS 打死；
 * LinuxHub 本身也是用预装 rootfs，设备侧只做少量收尾。
 */
class RuntimeInstaller(
    private val context: Context,
    private val paths: RuntimePaths,
    private val log: (String) -> Unit,
) {
    fun install(progress: ((Float, String) -> Unit)? = null) {
        if (paths.installed) {
            log("运行时已安装，跳过")
            return
        }

        report(progress, 0.01f, "正在准备运行环境")
        log("清理旧的运行时目录…")
        paths.rootfsDir.deleteRecursively()
        paths.huskDir.deleteRecursively()
        paths.huskTar.delete()
        paths.rootfsTar.delete()
        paths.linuxDir.mkdirs()
        paths.huskDir.mkdirs()
        paths.tmpDir.mkdirs()
        paths.installMarker.delete()

        log("解压 Husk 运行时…")
        copyAsset(
            assetPath = "runtime/husk-arm64.tar",
            dest = paths.huskTar,
            progress = progress,
            label = "正在写入 Husk 运行时",
            base = 0.02f,
            span = 0.04f,
        )
        extractTar(
            tar = paths.huskTar,
            dest = paths.huskDir,
            tag = "husk-tar",
            progress = progress,
            label = "正在解压 Husk 运行时",
            base = 0.06f,
            span = 0.06f,
        )
        paths.huskTar.delete()
        check(paths.loader.isFile) { "Husk 包里没有 libld.so" }
        paths.loader.setExecutable(true, false)

        val sessionSrc = File(paths.huskDir, "husk-session-init.sh")
        check(sessionSrc.isFile) { "Husk 包里没有 husk-session-init.sh" }
        sessionSrc.copyTo(paths.sessionInit, overwrite = true)
        paths.sessionInit.setExecutable(true, false)

        log("解压预安装的 rootfs…")
        copyAsset(
            assetPath = "runtime/rootfs.tar",
            dest = paths.rootfsTar,
            progress = progress,
            label = "正在写入运行环境",
            base = 0.12f,
            span = 0.13f,
        )
        extractTar(
            tar = paths.rootfsTar,
            dest = paths.rootfsDir,
            tag = "rootfs-tar",
            progress = progress,
            label = "正在解压运行环境",
            base = 0.25f,
            span = 0.70f,
        )
        paths.rootfsTar.delete()

        check(paths.osRelease.isFile) { "rootfs 里没有 /etc/os-release" }
        check(File(paths.rootfsDir, "usr/bin/husk-init").isFile) { "rootfs 里没有 usr/bin/husk-init" }
        check(File(paths.rootfsDir, "usr/bin/husk-ldconfig").isFile) { "rootfs 里没有 usr/bin/husk-ldconfig" }
        check(paths.dshCli.isFile) { "rootfs 里没有 DSH（需要 0.3.0-rc.2）" }
        val dshVersion = runCatching {
            JSONObject(paths.dshPackageJson.readText()).optString("version")
        }.getOrNull()
        check(dshVersion == "0.3.0-rc.2") {
            "DSH 版本不匹配：$dshVersion（需要 0.3.0-rc.2）"
        }
        log("DSH 版本：$dshVersion")

        listOf(
            "usr/bin/husk-init",
            "usr/bin/husk-ldconfig",
            "usr/bin/husk-su",
            "usr/bin/husk-usermgr",
            "usr/bin/husk-symlinks",
            "usr/bin/husk-logd",
            "opt/node/bin/node",
        ).forEach { rel ->
            File(paths.rootfsDir, rel).takeIf { it.isFile }?.setExecutable(true, false)
        }
        listOf("run/husk", "run/app", "var/log/husk", "tmp").forEach { rel ->
            File(paths.rootfsDir, rel).mkdirs()
        }
        File(paths.rootfsDir, "root/work").mkdirs()
        File(paths.rootfsDir, "root/.dsh").mkdirs()

        File(paths.rootfsDir, "usr/lib/aarch64-linux-gnu/libc.so.6").let { libc ->
            log("rootfs libc sha256=${sha256(libc)}")
        }
        File(paths.rootfsDir, "etc/husk/gpu-env").takeIf { it.isFile }?.let { gpu ->
            log("GPU 环境：${gpu.readLines().firstOrNull().orEmpty()}")
        }

        // 这一步同时验证 loader / 补丁版 libc / seccomp 处理是否真的能在本机跑起来。
        // 直连探针失败时直接中止，给 App 一个明确的失败点，而不是等启动 engine 才挂。
        report(progress, 0.95f, "正在校验运行环境")
        probeLoader()

        report(progress, 0.98f, "正在准备本机引擎")
        syncEngine()

        val marker = JSONObject()
            .put("packId", "m1-1-preinstalled-dsh")
            .put("huskVersion", "0.0.55")
            .put("dshVersion", "0.3.0-rc.2")
            .put("installedAt", System.currentTimeMillis())
        paths.installMarker.writeText(marker.toString(2))
        report(progress, 1f, "运行环境已就绪")
        log("运行时安装完成")
    }

    /**
     * 重新安装运行环境：保留 /root/work 工作区、对话与模型配置，
     * 重新解压 Husk + Ubuntu + DSH 并同步当前 APK 的 engine/ 载荷。
     * 调用方需先停止引擎。
     */
    fun reinstall(progress: ((Float, String) -> Unit)? = null) {
        log("开始重新安装运行环境（保留工作区与配置）")
        paths.rootfsDir.deleteRecursively()
        paths.huskDir.deleteRecursively()
        paths.huskTar.delete()
        paths.rootfsTar.delete()
        paths.installMarker.delete()
        paths.linuxDir.mkdirs()
        paths.huskDir.mkdirs()
        install(progress)
        syncEngine()
    }

    /**
     * 把 APK 的 engine/ 载荷同步到 rootfs/opt/app，并把 services.conf 写到 /etc/husk。
     * 每次启动前都会调用，所以改桥/改脚本只需要更新 APK。
     */
    fun syncEngine() {
        val names = context.assets.list("engine") ?: emptyArray()
        if (names.isEmpty()) error("APK 里没有 engine/ 载荷（先运行 runtime-build）")
        paths.engineDir.mkdirs()
        for (name in names) {
            if (name.endsWith("/")) continue
            // 子目录单独同步到 /opt/app/bridge，供 profile patch 用绝对路径加载。
            if (name == "bridge") continue
            copyAsset("engine/$name", File(paths.engineDir, name))
        }
        File(paths.engineDir, "engine-start.sh").setExecutable(true, false)

        val bridgeNames = context.assets.list("engine/bridge") ?: emptyArray()
        if (bridgeNames.isNotEmpty()) {
            // DSH 的 profile 按包名解析不到外部插件；dsh-Go 的 Android 运行时也用
            // 绝对路径加载自己的 Cordis 插件，这里沿用同一做法。
            val bridgeDir = File(paths.engineDir, "bridge")
            bridgeDir.mkdirs()
            for (name in bridgeNames) {
                if (name.endsWith("/")) continue
                copyAsset("engine/bridge/$name", File(bridgeDir, name))
            }
            log("已同步 DSH 桥插件")
        }

        val src = File(paths.engineDir, "services.conf")
        check(src.isFile) { "engine/services.conf 不存在" }
        paths.servicesConf.parentFile?.mkdirs()
        src.copyTo(paths.servicesConf, overwrite = true)

        // apt 在 Android 非 Root 的 Husk 用户态下不能降权到 _apt；
        // 每次启动都同步，已装好 rootfs 的设备覆盖安装后即可直接 apt install。
        val aptConf = File(paths.engineDir, "99dshlite-apt.conf")
        if (aptConf.isFile) {
            val aptConfDir = File(paths.rootfsDir, "etc/apt/apt.conf.d")
            aptConfDir.mkdirs()
            aptConf.copyTo(File(aptConfDir, "99dshlite-apt.conf"), overwrite = true)
        }

        // 覆盖安装的增量运行时：已装好的 rootfs 不会重新解包，这里把新增的
        // GPU 依赖库和 PATH 工具链补进现有 rootfs，只在标记不存在时执行一次。
        // v8：强制重新同步带 wl_fixes_interface 的 libwayland-client.so.0 等
        // GPU 库，修复 Mali-G1-Ultra PanVK CSF 报 undefined symbol 的问题。
        val extrasMarker = File(paths.rootfsDir, "var/lib/dsh-lite/runtime-extras-v8")
        if (!extrasMarker.isFile) {
            for (old in listOf("v1", "v2", "v3", "v4", "v5", "v6", "v7")) {
                File(paths.rootfsDir, "var/lib/dsh-lite/runtime-extras-$old").delete()
            }
        }
        if (!extrasMarker.isFile) {
            val extrasTar = File(paths.engineDir, "runtime-extras.tar")
            if (extrasTar.isFile) {
                log("同步增量运行时依赖（GPU 库、python3、npm、rg）…")
                val code = runProcess(
                    command = listOf(
                        "/system/bin/sh", "-c",
                        "tar -xf '${extrasTar.absolutePath}' -C '${paths.rootfsDir.absolutePath}'",
                    ),
                    workingDir = paths.linuxDir,
                    environment = mapOf("PATH" to "/system/bin:/system/xbin:/product/bin"),
                    tag = "runtime-extras",
                )
                if (code == 0) {
                    extrasMarker.parentFile?.mkdirs()
                    extrasMarker.writeText("ok\n")
                    log("增量运行时依赖已同步")
                } else {
                    log("增量运行时依赖同步失败（exit=$code），下次启动会重试")
                }
            }
        }
    }

    private fun extractTar(
        tar: File,
        dest: File,
        tag: String,
        progress: ((Float, String) -> Unit)? = null,
        label: String = "正在解压运行环境",
        base: Float = 0f,
        span: Float = 1f,
    ) {
        dest.mkdirs()
        val total = if (progress != null) countTarEntries(tar) else 0
        if (progress != null && total > 0) {
            val cmd = listOf(
                "/system/bin/sh", "-c",
                "tar -xvf '${tar.absolutePath}' -C '${dest.absolutePath}'",
            )
            val code = runProcessWithProgress(
                command = cmd,
                workingDir = paths.linuxDir,
                environment = mapOf("PATH" to "/system/bin:/system/xbin:/product/bin"),
                tag = tag,
                total = total,
                progress = progress,
                label = label,
                base = base,
                span = span,
            )
            if (code != 0) error("解压 tar 失败（exit=$code，见日志）")
            return
        }
        val cmd = listOf(
            "/system/bin/sh", "-c",
            "tar -xf '${tar.absolutePath}' -C '${dest.absolutePath}'",
        )
        val code = runProcess(
            command = cmd,
            workingDir = paths.linuxDir,
            environment = mapOf("PATH" to "/system/bin:/system/xbin:/product/bin"),
            tag = tag,
        )
        if (code != 0) error("解压 tar 失败（exit=$code，见日志）")
    }

    private fun countTarEntries(tar: File): Int = try {
        val pb = ProcessBuilder(
            "/system/bin/sh", "-c",
            "tar -tf '${tar.absolutePath}' | wc -l",
        )
        pb.directory(paths.linuxDir)
        pb.redirectErrorStream(true)
        pb.environment().clear()
        pb.environment()["PATH"] = "/system/bin:/system/xbin:/product/bin"
        val p = pb.start()
        val text = p.inputStream.bufferedReader().use { it.readText() }.trim()
        val code = p.waitFor()
        if (code == 0) text.toIntOrNull()?.takeIf { it > 0 } ?: 0 else 0
    } catch (_: Throwable) {
        0
    }

    private fun runProcessWithProgress(
        command: List<String>,
        workingDir: File,
        environment: Map<String, String>,
        tag: String,
        total: Int,
        progress: (Float, String) -> Unit,
        label: String,
        base: Float,
        span: Float,
    ): Int {
        val pb = ProcessBuilder(command)
        pb.directory(workingDir)
        pb.redirectErrorStream(true)
        pb.environment().clear()
        pb.environment().putAll(environment)
        val p = pb.start()
        var count = 0
        var lastPercent = -1
        var lastLogged = -1
        p.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { line ->
                count += 1
                if (line.startsWith("tar:")) log("[$tag] $line")
                val fraction = (count.toFloat() / total).coerceIn(0f, 1f)
                val percent = (fraction * 100).toInt()
                if (percent >= lastPercent + 2 || percent == 100) {
                    lastPercent = percent
                    progress(base + span * fraction, label)
                    if (percent / 10 != lastLogged / 10) {
                        lastLogged = percent
                        log("$label：$percent%")
                    }
                }
            }
        }
        return p.waitFor()
    }

    private fun probeLoader() {
        val logsDir = File(paths.filesDir, "logs").apply { mkdirs() }
        val sigsysLog = File(logsDir, "nr-sigsys.log")
        sigsysLog.delete()

        // 这些是 LinuxHub 启动 Husk 时必须给的变量；尤其是 GLIBC_TUNABLES，
        // 它让 glibc 在 loader 的 _dl_init 之前就跳过被 Android seccomp TRAP 的 rseq 探测。
        val env = mapOf(
            "PATH" to "/system/bin:/system/xbin:/product/bin",
            "TMPDIR" to "/tmp",
            "HOME" to "/root",
            "NR_ROOTFS" to paths.rootfsDir.absolutePath,
            "NR_LD" to paths.loader.absolutePath,
            "NR_LIBRARY_PATH" to paths.libraryPath,
            "NR_SIGSYS" to "table",
            "NR_SIGSYS_LOG" to sigsysLog.absolutePath,
            "GLIBC_TUNABLES" to "glibc.pthread.rseq=0",
        )

        val direct = runProcess(
            command = listOf(
                paths.loader.absolutePath,
                "--library-path", paths.libraryPath,
                "usr/bin/true",
            ),
            workingDir = paths.rootfsDir,
            environment = env,
            tag = "probe",
        )
        log("loader 直连探针：exit=$direct")

        val nested = runProcess(
            command = listOf(
                paths.loader.absolutePath,
                "--library-path", paths.libraryPath,
                "usr/bin/env", "-i",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "HOME=/root",
                "NR_ROOTFS=${paths.rootfsDir.absolutePath}",
                "NR_LD=${paths.loader.absolutePath}",
                "NR_LIBRARY_PATH=${paths.libraryPath}",
                "NR_SIGSYS=table",
                "GLIBC_TUNABLES=glibc.pthread.rseq=0",
                "/bin/true",
            ),
            workingDir = paths.rootfsDir,
            environment = env,
            tag = "probe-nested",
        )
        log("loader 嵌套探针：exit=$nested")

        sigsysLog.takeIf { it.isFile && it.length() > 0 }?.let { f ->
            log("[sigsys] " + f.readText().take(2000))
        }

        if (direct != 0) {
            error("loader 直连探针失败（exit=$direct）：请把上面的日志发给开发者")
        }
    }

    private fun runProcess(
        command: List<String>,
        workingDir: File,
        environment: Map<String, String>,
        tag: String,
    ): Int {
        val pb = ProcessBuilder(command)
        pb.directory(workingDir)
        pb.redirectErrorStream(true)
        // 不继承 App 进程环境：宿主可能带着 NODE_OPTIONS / LD_PRELOAD 等，
        // guest 里没有对应的路径，Node 会被这些变量直接搞崩。
        pb.environment().clear()
        pb.environment().putAll(environment)
        val p = pb.start()
        p.inputStream.bufferedReader().useLines { lines ->
            lines.forEach { log("[$tag] $it") }
        }
        return p.waitFor()
    }

    private fun sha256(file: File): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    } catch (_: Throwable) {
        "?"
    }

    private fun copyAsset(assetPath: String, dest: File) {
        dest.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input ->
            FileOutputStream(dest).use { out ->
                input.copyTo(out, 128 * 1024)
            }
        }
    }

    private fun copyAsset(
        assetPath: String,
        dest: File,
        progress: ((Float, String) -> Unit)?,
        label: String,
        base: Float,
        span: Float,
    ) {
        dest.parentFile?.mkdirs()
        val total = if (progress != null) assetSize(assetPath) else 0L
        var done = 0L
        var lastReported = 0L
        context.assets.open(assetPath).use { input ->
            FileOutputStream(dest).use { out ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (progress != null && total > 0 && done - lastReported >= (total / 100).coerceAtLeast(1)) {
                        lastReported = done
                        progress(base + span * (done.toFloat() / total), label)
                    }
                }
            }
        }
        if (progress != null) progress(base + span, label)
    }

    private fun assetSize(assetPath: String): Long = runCatching {
        ZipFile(context.applicationInfo.sourceDir).use { zip ->
            zip.getEntry("assets/$assetPath")?.size ?: -1L
        }
    }.getOrDefault(-1L)

    private fun report(progress: ((Float, String) -> Unit)?, fraction: Float, label: String) {
        progress?.invoke(fraction, label)
    }
}
