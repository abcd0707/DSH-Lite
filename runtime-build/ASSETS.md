# 完整构建 APK 所需资产

源码仓库默认不含大体积运行时资产（见 `.gitignore`）。它们已作为 Release 附件上传：

**Release**：https://github.com/abcd0707/DSH-Lite/releases/tag/v0.4.38-assets
（标题：DSH Lite v0.4.41-m3 第一个测试版 + 完整构建资产）

## 资产清单

| Release 附件 | 本地路径 | 说明 |
|---|---|---|
| `husk-arm64.tar` | `app/src/main/assets/runtime/husk-arm64.tar` | Husk 0.0.55 发布包（解压后） |
| `rootfs.tar` | `app/src/main/assets/runtime/rootfs.tar` | 预装 Ubuntu 24.04 + Node 24 + DSH 0.3.0-rc.2 |
| `runtime-extras.tar` | `app/src/main/assets/engine/runtime-extras.tar` | GPU/PanVK/Mesa OpenGL、诊断工具、编译链、python3/npm/rg |
| `DSH-Lite-M3.41.apk` | — | 第一个测试版安装包（v0.4.41-m3，versionCode 51，可直接安装） |

## 构建步骤

1. 从上述 Release 下载前三个 tar 文件，放到对应路径（目录不存在就创建）；
2. 根目录执行 `gradle9 assembleDebug --no-daemon`（或 `./gradlew assembleDebug`）；
3. 产物在 `app/build/outputs/apk/debug/app-debug.apk`。

若要从零重新生成 `rootfs.tar` / `husk-arm64.tar`，可执行 `runtime-build/build-m0.sh`；需先准备 Node 24 二进制与 `runtime-build/dsh/package.json`、`package-lock.json`（已随源码提供），脚本会自动下载 Husk 与 Ubuntu base 并校验 SHA-256。
