package com.example.dshlite

import android.content.Context
import java.io.File

const val EXPECTED_BRIDGE_VERSION = "m2.3-0.1.0"

/**
 * App 私有目录里的运行时布局。
 *
 * files/linux/husk       Husk dist（libld.so、install-husk.sh、husk-init、...）
 * files/linux/rootfs     guest 根
 * files/linux/husk-session-init.sh   install-husk.sh 复制到 rootfs 父目录
 * files/linux/install.json           安装成功的标记
 */
class RuntimePaths(context: Context) {
    val filesDir: File = context.filesDir
    val linuxDir = File(filesDir, "linux")
    val huskDir = File(linuxDir, "husk")
    val rootfsDir = File(linuxDir, "rootfs")
    // 资产在 APK 里就是未压缩 tar；AAPT 会把 .tar.gz 改名/解压，反而容易对不上。
    val huskTar = File(linuxDir, "husk-arm64.tar")
    val rootfsTar = File(linuxDir, "rootfs.tar")
    val loader = File(huskDir, "libld.so")
    val installScript = File(huskDir, "install-husk.sh")
    val sessionInit = File(linuxDir, "husk-session-init.sh")
    val installMarker = File(linuxDir, "install.json")
    val tmpDir = File(filesDir, "tmp")
    val logsDir = File(filesDir, "logs")

    val readyFile = File(rootfsDir, "run/app/ready.json")
    val initPidFile = File(rootfsDir, "run/husk/init.pid")
    val initStatusFile = File(rootfsDir, "run/husk/init.status")
    val engineLogFile = File(rootfsDir, "var/log/husk/engine.log")
    val engineDir = File(rootfsDir, "opt/app")
    val dshDir = File(rootfsDir, "opt/dsh")
    val dshCli = File(dshDir, "node_modules/@deepseek-ai/dsh/lib/bin.js")
    val dshPackageJson = File(dshDir, "node_modules/@deepseek-ai/dsh/package.json")
    val servicesConf = File(rootfsDir, "etc/husk/services.conf")
    val osRelease = File(rootfsDir, "etc/os-release")

    /**
     * Husk loader 的 NR_LIBRARY_PATH 要的是**绝对宿主路径**。它会原样传给嵌套
     * exec；如果这里用相对路径，DSH 进程 `cd /root/work` 后动态加载器就会去
     * `/root/work/lib/...` 找 libdl.so.2，真机表现为 Node 启动失败。LinuxHub 也是
     * 用 rootfs 前缀的绝对路径，并把 guest 的 `/etc/ld.so.husk-path` 一并拼进来。
     */
    val libraryPath: String
        get() {
            val known = listOf(
                "lib/aarch64-linux-gnu",
                "usr/lib/aarch64-linux-gnu",
                "lib",
                "usr/lib",
                "usr/lib/aarch64-linux-gnu/systemd",
                "usr/lib/aarch64-linux-gnu/mutter-14",
                "usr/lib/gnome-shell",
                "usr/lib/aarch64-linux-gnu/gvfs",
            )
            val declared = runCatching {
                File(rootfsDir, "etc/ld.so.husk-path")
                    .takeIf { it.isFile }
                    ?.readLines()
                    .orEmpty()
            }.getOrDefault(emptyList())
            val declaredDirs = declared
                .map { it.trim() }
                .filter { it.startsWith("/") && !it.startsWith("#") }
                .map { File(rootfsDir, it.trimStart('/')) }
            val all = known.map { File(rootfsDir, it) } + declaredDirs
            return all.map { it.absolutePath }.distinct().joinToString(":")
        }

    val installed: Boolean
        get() = installMarker.isFile && loader.isFile && osRelease.isFile &&
            sessionInit.isFile && dshCli.isFile && dshPackageJson.isFile
}
