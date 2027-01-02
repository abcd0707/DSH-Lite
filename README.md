# DSH Lite

<p align="center"><img src="docs/icon.svg" width="96" alt="DSH Lite 应用图标" /></p>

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
- **apt 安装兼容**：启动时自动同步 `APT::Sandbox::User "root"`，避免 Android 非 Root 环境下 apt 降权到 `_apt` 失败，可直接 `apt install vkmark/ssh` 等 Ubuntu 软件包。
- **对话**：流式回复、Markdown 文本、代码复制、思考内容折叠、token 用量、停止生成、新建对话。
- **工具卡**：显示终端命令与输出、read/grep/glob/web 等工具结果，以及 write/edit/apply_patch 的行级 diff。
- **模型渠道**：支持 DeepSeek API Key；支持自定义 OpenAI-compatible、OpenAI Responses、Anthropic Messages、Google Gemini 兼容渠道；支持发现模型、选择模型和设置新对话默认模型。
- **恢复与重试**：网络请求失败会重试；WebSocket 断线会自动重连；引擎被后台重启后会尝试接管新实例并恢复最近的非空主会话。
- **模型请求重试**：使用 DSH 自带的重试机制；自定义渠道会使用较短的流空闲超时，并在界面显示重试状态。
- **GPU 支持（CSF 新代 Mali，默认启用）**：内置 Mesa 26.3.1 通用 PanVK，直连 `/dev/mali0` CSF UAPI；已在**天玑 9500（Mali-G1-Ultra MC12）**真机验证 Vulkan 设备枚举与队列提交全部跑通；详见「GPU 支持」。
- **后台保活**：使用前台服务和常驻通知保持引擎与连接；设置页提供通知权限、忽略电池优化和系统后台设置入口，服务本身会做引擎 `/v1/meta` 健康检查并在无响应时自动重启。
- **审批与提问**：工具越权时显示审批卡（允许一次/拒绝），`ask_user_question` 显示选项和自定义回答；设置会话权限时可选择权限档位，完全权限需要二次确认。
- **会话管理**：会话列表、全文搜索、切换、重命名、归档/恢复；支持把所有会话日志导出为 ZIP，并从备份导入，导入时会停止并重启引擎。
- **内存监控与上限**：本机引擎页显示当前 RSS、峰值 RSS、JS 堆占用，并可设置引擎最大内存（2–6 GB 或不限制）；设置保存在 rootfs 内，重启引擎后通过 `ulimit -v` 与 V8 堆上限生效。
- **阅读体验**：手动向上滑动查看历史时，模型流式输出不再强制把列表拉回底部；滚回底部后恢复自动跟随。
- **绝对路径搜索修复**：`glob`/`grep` 传入绝对路径时，桥会把 ripgrep 的搜索目标按 guest/host cwd 差值转成相对路径，绕开 Husk 对绝对路径的 stat 限制。
- **重新安装引擎**：「本机引擎」页提供「重新安装引擎」，可在保留 `/root/work`、对话与模型配置的前提下重新解压 Ubuntu / Husk / DSH 并同步当前安装包；另有「卸载运行环境」用于彻底清除。
- **交付文件卡片**：AI 调用 `present` 交付的文件会在聊天中显示为文件卡片，点击直接弹出系统「用其他应用打开」选择面板。
- **主题切换**：「设置」页提供跟随系统 / 浅色 / 深色三种 Mochi 主题，选择会持久化保存。
- **思考深度调节**：输入框上方新增「思考：」入口，可直接切换当前模型的 `reasoningEffort` 档位，无需重选模型；模型选择面板和独立面板的选择都会保存为新对话默认；只显示 DSH 实际支持的档位（如 DeepSeek 的 关闭/低/高/极高），避免选择无效档位。
- **界面优化**：启用 Mochi 液态玻璃材质（栏、菜单、弹窗与面板），页面切换带淡入淡出与滑动动画；设置/引擎/交付文件使用 Python 生成的矢量图标替代纯文字标识。
- **插件与技能管理**：「设置 → 插件与技能」列出已安装的 DSH 插件（可启停）与技能；引擎启动时自动把 DSH 内置技能（来自官方 MIT npm 包）安装到用户技能目录。
- **上传文件与图片**：输入框左侧的「+」可选择文件/图片，发送时图片以 base64 内联传给模型，其它文件落到 `/root/work/uploads` 并把路径附在消息中供工具读取（单个文件上限 8 MB）。
- **上下文用量**：输入框上方显示当前上下文已用 token（含窗口上限）与输入/输出累计 token；连续工具调用成功后自动收起工具详情。
- **图形诊断与编译工具链**：增量运行时（v4）包含 `vulkaninfo`、`eglinfo`、`glxinfo`、`es2_info` 以及最小 `gcc`/`make`/`pkg-config`/C 标准库头文件，便于验证 OpenGL/Vulkan 与编译原生扩展。
- **交付文件保存到下载目录**：交付文件卡片除「用其他应用打开」外，新增「保存」按钮直接把文件复制到 `/sdcard/Download`。
- **内置文件管理器**：「设置 → 文件管理」可浏览 `/root/work` 与 `/sdcard/Download`，支持返回上级、新建文件夹、上传文件、预览文本、打开文件与删除。
- **本机终端**：「设置 → 终端」通过 node-pty 启动 Ubuntu 24.04 的交互式 bash，界面使用 ConnectBot termlib（libvterm）的原生 Compose 终端渲染，支持 ANSI 颜色、窗口调整、滚动回看和移动端 Ctrl-C/Esc/Tab 快捷键；退出终端页后会话保持，重新进入继续同一个 shell；键盘收起后点击终端可再次弹出。终端依赖本机引擎运行。引擎启动失败时，引擎页仍可直接使用「卸载运行环境」和「重新安装引擎」恢复。
- **旧 Android 兼容**：Android 11 及以下自动关闭 Mochi 的 GLSL 模糊效果，避免旧 HWUI 在 `HardwareRenderer.setSurface(null)` 处空指针崩溃。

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
| 会话与交互 | 会话列表/搜索/重命名/归档、最近会话自动恢复、审批和提问卡、基础工具卡 | 更丰富，并包含更多工具分组、权限和会话管理能力 |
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
- 运行环境、Node、DSH 和 1.1 GB 左右的 rootfs 不放在 Git 仓库里：可直接从 [v0.4.38-assets Release](https://github.com/abcd0707/DSH-Lite/releases/tag/v0.4.38-assets) 下载预构建资产，或用 `runtime-build/build-m0.sh` 生成；详见 [runtime-build/ASSETS.md](runtime-build/ASSETS.md)。

### 覆盖安装时的增量运行时

已装好 rootfs 的设备不会在覆盖安装 APK 时重新解包整个 Ubuntu。`engine/runtime-extras.tar` 携带增量依赖（当前约 115 MB），首次启动新版本时由 `RuntimeInstaller.syncEngine()` 解进现有 rootfs，并写入 `var/lib/dsh-lite/runtime-extras-v2` 标记，只执行一次。它包含 Mesa 26.3.1 通用 PanVK CSF 驱动及依赖库、Python 3.12 与标准库、npm 以及 PATH 中的 `node`/`npm`/`python3`/`rg` 符号链接。

## GPU 支持

- **CSF 新代 Mali GPU（默认启用，已实测通过）**：真机诊断显示 Husk 0.0.55 内嵌 DRM shim 只发旧版 JM 的 `KBASE_VERSION_CHECK`（`EPERM`），而新代 Mali 的 CSF ioctl 成功。因此默认使用 Linuxhub 的 Mesa 26.3.1 universal PanVK（`libvulkan_panfrost_newgen.so` + `libSPIRV-Tools.so` + `husk_panvk_newgen.json`，MIT）配合 `PANVK_KBASE_DRI3=false`，直连 `/dev/mali0` 的 kbase CSF UAPI，绕过 `/dev/dri/*`。
- **OpenGL / EGL / GLES 图形栈（M3.31 新增）**：增量运行时补入 Mesa 27.0.0-devel 的 `libEGL`/`libGLESv2`/`libGL`/`libgbm`、`zink_dri.so` 与 `swrast_dri.so`（软件渲染兜底），默认走 `MESA_LOADER_DRIVER_OVERRIDE=zink`、`GALLIUM_DRIVER=zink`，Zink 把 OpenGL 转译到已验证的 PanVK CSF 路径；所有动态库依赖自包含于 rootfs。
- **CUDA**：Android 非 Root 应用无法加载 NVIDIA 内核驱动与 `/dev/nvidia*`，也无法在 ARM64 设备上运行 x86_64 CUDA 工具链，因此**不支持 CUDA**；GPU 计算请使用 Vulkan（含 `VK_KHR_compute_shader_derivatives` 等扩展）。
- **真机验证通过：天玑 9500（Dimensity 9500，Mali-G1-Ultra MC12，arch v14）**，Vulkan 1.4.363：
  - `vkCreateInstance` 成功，`vkEnumeratePhysicalDevices` 返回 1 个设备；
  - `vkGetPhysicalDeviceProperties` 报告 `Mali-G1-Ultra MC12`，187 个设备扩展（含 swapchain、cooperative matrix、dynamic rendering 等）；
  - 队列族支持 GRAPHICS + COMPUTE + TRANSFER，`vkCreateDevice`、`vkCreateCommandPool`、`vkBeginCommandBuffer`、`vkQueueSubmit`、`vkQueueWaitIdle` 全部返回 `VK_SUCCESS`；
  - 驱动日志确认走 `kbase: CSF driver, uAPI version 1.38` 与 `panvk: arch v14`，未依赖 `/dev/dri/renderD128`。
- 引擎页提供「GPU 后端」恢复默认配置，以及「GPU 路径诊断」/「复制 GPU 诊断」复测入口。
- **骁龙 Adreno（KGSL）**：检测到 `/dev/kgsl-3d0` 且无 `/dev/mali0` 时自动切换到 `adreno-kgsl`（Turnip `TURNIP_KMD=kgsl` + Zink → OpenGL），沿用 Husk 的 KGSL 路径；尚未在骁龙真机实测。
- 旧代 Mali（JM）或 ROM 直接拒绝 kbase ioctl 的设备仍无法使用 GPU；`/dev/dri/*` 节点的 `EPERM` 不影响上述 CSF/KGSL 路径。
- 已打包 Mesa 27.0.0-devel 的 EGL/GLES/GBM/Zink OpenGL 栈与诊断工具；**Blender 已实测可用，并可通过设备 GPU 渲染**（天玑 9500 / Mali-G1-Ultra CSF，Zink → PanVK → kbase 路径）；对话模型推理仍由用户配置的模型服务完成，不在手机 GPU 上运行。CUDA 在 Android 非 Root 环境下不受支持。

## 从源码构建

### 环境要求

- Linux aarch64 环境（例如 Ubuntu 24.04 arm64，或能运行 aarch64 用户态的 Android proot 环境）；
- Node.js 24 二进制文件；
- Android SDK 36、JDK 17、Gradle 9.9.x；
- 首次构建需要联网下载 Husk、Ubuntu base 和 DSH 依赖。

### 构建步骤

**方式一（推荐，最快）**：从 [v0.4.38-assets Release](https://github.com/abcd0707/DSH-Lite/releases/tag/v0.4.38-assets) 下载三个 tar 资产（`husk-arm64.tar`、`rootfs.tar`、`runtime-extras.tar`），按 [runtime-build/ASSETS.md](runtime-build/ASSETS.md) 放到 `app/src/main/assets/` 对应目录：

```bash
git clone https://github.com/abcd0707/DSH-Lite.git
cd DSH-Lite
# 按 ASSETS.md 放置三个 tar 文件后：
gradle assembleDebug --no-daemon
```

**方式二（从零生成）**：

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
- 新会话默认使用 `workspace-write` 权限，并在需要更大范围访问时请求审批；`danger-full-access` 需要在权限选择器中再次确认才会启用。升级前已有的会话会保留原权限，可以手动切换回更安全的档位。
- 模型请求会发送到用户自己配置的模型服务；使用第三方 API 时，数据会按该服务的条款处理。
- 项目尚未经过安全审计，不接受任何关于适销性或特定用途适用性的担保。

## 已知限制与路线图

当前测试版的主要缺口：

- 审批和提问交互是基础版：还没有跨会话记住审批选择、完整的自动审查配置和审批过期后的后续流程；
- 会话管理目前面向主会话；暂无附件备份、会话分享或并行对话视图；
- 没有官方账号 OAuth/订阅登录；模型渠道的 headers、推理强度等界面还不完整；
- `glob`/`grep` 的绝对路径已通过桥的 ripgrep shim 修复（含工作区外的 `/opt/app` 等目录）；
- Android 共享存储（`/sdcard`）受 FUSE uid 映射影响：App 启动时会自动申请「所有文件访问」权限（Android 11+ 跳转系统设置页，低版本弹运行时权限）。即便如此，工具层的 `write`/`edit` 在 `workspace-write` 沙箱下仍可能被拒绝或报 `permission denied`（V6 实测确认：即使 `/etc/passwd` 已对齐 uid，Husk 的 fake-root 身份并不改变宿主进程真实凭证）。需要写 `/sdcard` 时用 `bash` 最稳妥；`present` 交付 `/root/work` 中的文件不受影响。
- 没有远程主机、Ubuntu 目录共享、语音通话、图片/视频生成、手机操控、插件、主题、Live2D/3D 小屋等扩展；
- 无桌面环境；Blender 已实测可用且可 GPU 渲染，GPU 走 CSF 新代 Mali 的 Vulkan/Zink 路径；Adreno/KGSL 已配置自动切换但尚未真机验证；CUDA 不支持。
- 工具卡还没有完整的图片、ANSI 颜色、工具分组折叠、`dsh-ui` 动态卡和完整 Markdown；
- 还没有正式包名、正式签名、自动更新；后台保活仍受不同手机系统的省电策略影响，不能保证所有机型都不被回收。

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

本项目自己的代码采用 **MIT 许可证**（见 [LICENSE](LICENSE)），允许自由复用、修改与再分发，只需保留版权与许可声明。

第三方组件：

- **DSH（DeepSeek Harness）**：MIT；
- **Husk**：Apache-2.0；
- **Mochi Compose**：Apache-2.0；
- **DSH Go**：AGPL-3.0，是一个独立项目；本项目没有包含、复制或修改其源代码。
- **Mesa PanVK / Linuxhub GPU 资产**：MIT（随增量运行时打包，仅含用户态驱动库）。

运行环境中还会包含 Ubuntu、Node.js 等组件，它们分别遵循自己的许可证。

## English summary

**DSH Lite is an experimental Android client that runs DSH inside a headless Ubuntu environment on a phone using Husk, with a Kotlin/Jetpack Compose and Mochi Compose UI.** On supported devices — verified on the Dimensity 9500 (Mali-G1-Ultra MC12, CSF) — the Linux environment can use the GPU via Mesa PanVK for headless Vulkan graphics or compute; large-model inference still runs on the configured model service. It is in an early testing stage and is not production-ready. DSH Lite is an independent project and is not DSH Go; no DSH Go source code is included. See [COMPARISON.md](COMPARISON.md) for the feature comparison and known limitations.
