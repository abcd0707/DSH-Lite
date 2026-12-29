# DSH Lite

> **项目状态：早期测试阶段（Early Testing / Pre-release）**
>
> DSH Lite 目前是一个实验性项目，功能和界面都在快速变化，**不建议用于生产环境或重要数据**。测试版可能出现对话丢失、工具执行异常、运行环境崩溃或数据损坏，请先备份并在可接受的测试设备上使用。
>
> 本项目是独立实现，**不是 DSH Go 的官方版本，也不是 DSH Go 的分支**，没有复制 DSH Go 的源码。详见 [与 DSH Go 的区别](COMPARISON.md)。

## 这是什么

DSH Lite 是一个运行在 Android 上的本地 AI 编程智能体客户端。它在 Android 应用内启动一个没有桌面环境的 Ubuntu 环境，在 Ubuntu 中运行 **DSH（DeepSeek Harness）**，再用一个原生 Android 界面与 DSH 对话。

它适合用来：

- 在手机上离线或本地运行 DSH；
- 使用 DeepSeek API Key 或自己的 OpenAI/Anthropic/Gemini 兼容接口；
- 在手机上执行终端命令、读写文件、修改代码，并查看工具执行过程；
- 试验 Android 本地 Linux 运行环境与 AI 智能体的结合方式。

> 说明：DSH Lite 不是 DSH Go。DSH Go 的功能和产品完整度远高于当前测试版。功能对照请看 [COMPARISON.md](COMPARISON.md)。

## 当前功能（测试阶段）

- **环境初始化**：首次打开后有欢迎页和运行环境安装页，显示安装进度、预计时间与日志；安装完成后自动启动引擎。
- **本地引擎管理**：可以启动、停止、重启本机 DSH；查看引擎状态、Node/DSH 信息和日志，也可以卸载运行环境。
- **对话**：流式回复、Markdown 文本、代码复制、思考内容折叠、token 用量、停止生成、新建对话。
- **工具卡**：显示终端命令与输出、read/grep/glob/web 等工具结果，以及 write/edit/apply_patch 的行级 diff。
- **模型渠道**：支持 DeepSeek API Key；支持自定义 OpenAI-compatible、OpenAI Responses、Anthropic Messages、Google Gemini 兼容渠道；支持发现模型、选择模型和设置新对话默认模型。
- **恢复与重试**：网络请求失败会重试；WebSocket 断线会自动重连；引擎被后台重启后会尝试接管新实例并恢复最近的非空主会话。
- **模型请求重试**：使用 DSH 自带的重试机制；自定义渠道会使用较短的流空闲超时，并在界面显示重试状态。
- **GPU 调用**：设备支持时，运行环境会向 Ubuntu 暴露 Mali/Adreno GPU 节点并加载 Husk 提供的 Vulkan 驱动；无界面程序可以调用设备 GPU 做图形或计算加速。

当前界面和功能还在不断调整，以上列表不是最终产品范围。

## 与 DSH Go 的区别

一句话：**DSH Go 是功能完整、产品成熟度高的手机客户端；DSH Lite 是一个独立、轻量、以本地 DSH 和手机 Linux 环境为重点的实验性实现。**

几个主要区别：

| 方面 | DSH Lite（本项目，测试阶段） | DSH Go（独立项目） |
| --- | --- | --- |
| 界面 | Kotlin + Jetpack Compose + Mochi Compose | Flutter 原生界面 |
| 运行环境 | Husk + 无桌面 Ubuntu + Node + DSH | 以 DSH Go 自身实现为准 |
| 模型接入 | DeepSeek API Key + 自定义 API Key 渠道 | 更完整的官方渠道、自定义渠道和登录/订阅能力 |
| 环境与扩展 | 本机运行环境；功能范围较小 | 远程主机、目录共享、语音、生图、插件、主题等更完整 |
| 会话与交互 | 自动恢复最近主会话；基础工具卡 | 会话列表、审批、提问卡片、工具分组等更丰富 |
| 代码关系 | 独立实现，不复用 DSH Go 源码 | AGPL-3.0；本项目未包含其代码 |

详细对照、测试阶段说明和路线图见 [COMPARISON.md](COMPARISON.md)。

## 架构

```text
Android App
  Kotlin + Jetpack Compose / Mochi Compose
        │
        ▼
Husk（Android 上的 Linux 会话/进程运行时）
        │
        ▼
无桌面 Ubuntu 24.04 rootfs
  Node 24 + DSH 0.3.0-rc.2
        │
        ▼
preload 桥：127.0.0.1 HTTP + WebSocket
  DSH session / tools / model providers
```

- `Husk` 负责在 Android 应用内持有 Linux 用户态环境并监督引擎进程。
- `DSH` 使用官方 npm 包；`preload.mjs` 和 `dsh-lite-bridge` 是本项目自己的连接层，负责把 App 的请求交给 DSH，并把 DSH 事件送回界面。
- 运行环境、Node、DSH 和 1.1 GB 左右的 rootfs 不放在 Git 仓库里，由构建脚本生成。

## GPU 支持

- 设备支持时，Husk 会向 Ubuntu 暴露 Mali（`/dev/mali0`）或 Adreno（`/dev/kgsl-3d0`）GPU 节点；运行环境包含 PanVK/Turnip 等 Vulkan 驱动，并通过 `/etc/husk/gpu-env` 配置驱动环境。
- 因此，DSH 执行的无界面程序（例如图形或计算任务）可以调用手机 GPU。
- 这里说的是**本地工具调用 GPU 做图形/计算加速**，不是在手机 GPU 上运行大模型；对话模型的推理仍然发送到用户配置的模型服务。
- 当前测试版没有打包完整桌面 OpenGL/EGL 图形栈，也没有 Blender；GPU 路径受设备型号、驱动和内核限制，尚未完成全机型验证。

## 从源码构建

### 环境要求

- Linux aarch64 环境（例如 Ubuntu 24.04 arm64，或能运行 aarch64 用户态的 Android proot 环境）；
- Node.js 24 二进制文件；
- Android SDK 36、JDK 17、Gradle 9.9.x；
- 首次构建需要联网下载 Husk、Ubuntu base 和 DSH 依赖。

### 构建步骤

```bash
git clone https://github.com/abcd0707/DSH-Lite.git
cd DSH-Lite

# 生成运行时资产（会下载 Husk 0.0.55 与 Ubuntu base 24.04.5，并安装 DSH 0.3.0-rc.2）
NODE_SRC=/path/to/node bash runtime-build/build-m0.sh

# 生成 Android 调试包
gradle assembleDebug --no-daemon
```

构建产物位于 `app/build/outputs/apk/debug/app-debug.apk`。由于 APK 内包含 Ubuntu/Node/DSH 运行环境，体积会达到数百 MB。

### 设备要求

- Android 9 及以上；
- arm64-v8a；
- 需要约 1.1 GB 以上可用空间来安装运行环境，另需空间保存会话和缓存；
- 当前使用 `com.example.dshlite` 作为开发用包名，正式发布前会更换；
- 当前没有正式发布签名和自动发布流程；仓库不包含预编译 APK。

## 安全与隐私

- 本地桥只监听 `127.0.0.1`，并使用每次启动生成的随机 token；它不是对外公开的服务。
- 模型 API Key 和会话记录保存在 App 私有的运行环境目录中，不会随源码提交到仓库。
- **当前对话默认使用 `danger-full-access` 权限**。这意味着智能体可以在本地 Linux 环境中执行命令、读写文件，测试版可能因此修改或删除数据。请只在可接受的测试设备上使用。
- 模型请求会发送到用户自己配置的模型服务；使用第三方 API 时，数据会按该服务的条款处理。
- 项目尚未经过安全审计，不接受任何关于适销性或特定用途适用性的担保。

## 已知限制与路线图

当前测试版的主要缺口：

- 没有完整的审批、提问和权限确认交互；
- 没有完整会话列表、会话搜索、任意会话切换或对话备份恢复；
- 没有官方账号 OAuth/订阅登录；模型渠道的 headers、推理强度等界面还不完整；
- 没有远程主机、Ubuntu 目录共享、语音通话、图片/视频生成、手机操控、插件、主题、Live2D/3D 小屋等扩展；
- 没有 Blender 或桌面环境；GPU 调用只覆盖设备支持的 Vulkan/无界面路径，未做全机型验证，也没有完整桌面图形栈；
- 工具卡还没有完整的图片、ANSI 颜色、工具分组折叠、`dsh-ui` 动态卡和完整 Markdown；
- 还没有正式包名、正式签名、应用图标、自动更新和前台服务。

欢迎通过 GitHub Issues 反馈测试结果、兼容性问题和功能建议。当前阶段优先保证本地运行环境、对话和模型接入的稳定性。

## 仓库结构

```text
app/src/main/kotlin/               Android/Kotlin 界面与控制器
app/src/main/assets/engine/        本地桥、启动脚本与 DSH 补丁
runtime-build/build-m0.sh          生成 Husk + Ubuntu + DSH 运行时资产
runtime-build/dsh/                 DSH 依赖清单
README.md                          项目介绍与构建说明
COMPARISON.md                      与 DSH Go 的功能对比、测试阶段说明
```

## 许可证与第三方组件

本项目自己的代码**尚未选定开源许可证**；在许可证确定之前，默认保留所有权利。如果你希望复用或再分发本项目代码，请先通过 Issue 联系作者。

第三方组件：

- **DSH（DeepSeek Harness）**：MIT；
- **Husk**：Apache-2.0；
- **Mochi Compose**：Apache-2.0；
- **DSH Go**：AGPL-3.0，是一个独立项目；本项目没有包含、复制或修改其源代码。

运行环境中还会包含 Ubuntu、Node.js 等组件，它们分别遵循自己的许可证。

## English summary

**DSH Lite is an experimental Android client that runs DSH inside a headless Ubuntu environment on a phone using Husk, with a Kotlin/Jetpack Compose and Mochi Compose UI.** When the device provides a supported GPU, the Linux environment can use it (Mali/Adreno GPU nodes and Vulkan drivers) for headless graphics or compute; large-model inference still runs on the configured model service. It is in an early testing stage and is not production-ready. DSH Lite is an independent project and is not DSH Go; no DSH Go source code is included. See [COMPARISON.md](COMPARISON.md) for the feature comparison and known limitations.
