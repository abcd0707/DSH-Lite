# Runtime build

`build-m0.sh` 生成 App 启动所需的运行时资产：

- `app/src/main/assets/runtime/husk-arm64.tar`
- `app/src/main/assets/runtime/rootfs.tar`

它会下载 Husk 0.0.55 和 Ubuntu base 24.04.5，并安装 DSH 0.3.0-rc.2。生成后的文件较大（rootfs 约 1.1 GB），不会提交到 Git 仓库。

构建前需要准备 Node.js 24 二进制文件，并通过 `NODE_SRC` 指定：

```bash
NODE_SRC=/path/to/node24 bash runtime-build/build-m0.sh
```

`build-m0.sh` 本身需要能执行 aarch64 二进制的 Linux 环境。构建完成后再执行 Android Gradle 构建。
