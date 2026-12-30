# DSH Lite 与 DSH Go 的区别

> **当前阶段：早期测试阶段（Early Testing / Pre-release）**
>
> DSH Lite 不是 DSH Go 的官方版本、分支或替代品。它是一个独立开发的实验性客户端，功能和产品完整度都还在追赶中。本文档面向所有希望了解两个项目差异的读者；DSH Go 的功能以其当前实际版本为准，本表会随 DSH Lite 的开发更新，可能滞后。

## 先给结论

| 项目 | DSH Lite（本仓库） | DSH Go（独立项目） |
| --- | --- | --- |
| 定位 | 轻量、本地优先、实验性的 DSH 手机客户端 | 功能完整的手机客户端，产品化程度更高 |
| 阶段 | **早期测试，功能仍在变化** | 已具备较完整产品功能 |
| 重点 | 在 Android 上通过 Husk 运行无桌面 Ubuntu + DSH | 更丰富的 AI 手机客户端体验 |
| 代码关系 | 独立实现，不包含 DSH Go 源码 | 独立项目；据其仓库采用 AGPL-3.0 |

如果你需要稳定、功能齐全的日常使用体验，请优先选择 DSH Go 或 DSH 官方客户端；DSH Lite 目前主要用于实验、学习和验证 Android 本地运行环境。

## 详细对比

以下对比基于本项目开发期间对 DSH Go 可见行为的观察，以及 DSH Lite 当前测试版的实际实现。

| 维度 | DSH Lite（当前测试版） | DSH Go |
| --- | --- | --- |
| 平台 | Android（arm64-v8a） | Android；具体平台要求以 DSH Go 为准 |
| 界面技术 | Kotlin + Jetpack Compose + Mochi Compose | Flutter 原生界面 |
| 本地运行环境 | Husk + 无桌面 Ubuntu 24.04 + Node 24 + DSH 0.3.0-rc.2 | DSH Go 自己的运行环境方案；本项目没有复用其代码或资产 |
| 安装引导 | 简化版：欢迎页、运行环境安装、进度、引擎页 | 更完整的首次引导，覆盖模型渠道、运行环境和其他选项 |
| 引擎管理 | 启动、停止、重启、日志、卸载 | 更完整的本机/远程主机与运行环境管理 |
| 模型账号 | DeepSeek API Key | 更完整的官方账号、订阅和渠道体系 |
| 自定义模型 | OpenAI-compatible、OpenAI Responses、Anthropic Messages、Google Gemini 兼容接口；API Key | 自定义渠道更完整，提供更多配置项 |
| 模型发现与选择 | 发现模型、手动模型、选择模型、设置新对话默认模型 | 更完整的渠道和模型管理 |
| 对话界面 | 流式回复、基础 Markdown、代码复制、思考折叠、token 用量、停止生成 | 更丰富的 Markdown、工具展示和交互 |
| 工具执行 | 基础工具卡：bash、read/grep/glob/web、write/edit/apply_patch 的 diff | 更完整的工具卡、分组、折叠和结果展示 |
| 审批与提问 | 支持审批卡（允许一次/拒绝）、`ask_user_question` 交互卡和会话权限切换；新会话默认 `workspace-write`，完全权限需要二次确认 | 更完整的审批、提问和权限体系 |
| 会话 | 会话列表、全文搜索、切换、重命名、归档/恢复，并自动恢复最近主会话 | 提供更完整的会话列表、历史管理和更多会话功能 |
| 会话备份 | 支持会话日志 ZIP 导出/导入（不含模型密钥和附件） | 提供对话备份/恢复能力 |
| 后台保活 | 支持前台服务、常驻通知、忽略电池优化入口和引擎 `/v1/meta` 健康检查 | 以 DSH Go 当前版本和系统策略为准 |
| 远程能力 | 暂无远程主机；仅在本机运行 | 支持远程主机和远程网页等能力 |
| 目录共享 | 暂不支持 Ubuntu 目录共享 | 支持 Ubuntu 目录共享 |
| 语音与多模态 | 不支持语音通话、语音输入输出、拍照/图片生成等 | 提供语音通话、语音交互、图片/视频生成等能力 |
| 手机操控 | 不支持 | 支持手机操控工具与相关能力 |
| 插件与主题 | 暂不支持插件、主题包和界面定制 | 提供原生插件、主题包和界面配置 |
| 扩展体验 | 暂无 Live2D/伙伴、3D 小屋、酒馆等扩展 | 提供更丰富的扩展和娱乐/创作能力 |
| GPU 与图形计算 | 默认启用 Mesa 26.3.1 通用 PanVK，直连 `/dev/mali0` kbase CSF UAPI；**已在天玑 9500（Mali-G1-Ultra MC12，Vulkan 1.4.363，187 扩展，队列提交）真机验证跑通**；未打包完整桌面图形栈 | 以 DSH Go 当前版本和运行环境为准 |
| 桌面与 3D | 无桌面；**Blender 已实测可用，可通过设备 GPU 渲染**（天玑 9500 / Mali-G1-Ultra CSF） | 以 DSH Go 当前版本为准 |
| 发布成熟度 | 开发用包名、无正式签名、无自动更新、无预编译发布 | 已产品化；具体以 DSH Go 发布渠道为准 |
| 许可证 | 自有代码暂未选定开源许可证；依赖分别遵循各自许可证 | 据其仓库采用 AGPL-3.0 |

## 两者相同的地方

- 都运行在 Android 上。
- 都以 DSH 作为智能体运行时。
- 都可以连接模型并执行本地工具调用。
- 都面向“在手机上使用 AI 智能体”的场景。

但它们的实现、产品完整度和代码来源不同。DSH Lite **没有复制、修改或重新分发 DSH Go 的源代码**；DSH Lite 的界面、桥接层和控制器是本项目独立实现的。

## DSH Lite 当前正在测试什么

当前重点验证：

1. Android 本地运行环境能否稳定安装、启动和恢复；
2. DSH 与本地桥接层的连接、流式回复、工具事件和模型渠道是否可靠；
3. 断线、请求失败、引擎重启后是否能给出明确状态并自动恢复；
4. 在较低配置手机上，安装速度、内存占用、后台稳定性、GPU 路径和日志是否可接受。

当前测试版的已知限制包括：

- 审批/提问/权限是基础版：没有跨会话记住审批、完整自动审查或完整的权限细节配置；
- 会话管理面向主会话，暂不支持附件备份、会话分享或并行对话视图；
- 只自动恢复最近一次非空主会话；
- 没有官方账号 OAuth、订阅渠道和完整的自定义请求头配置；
- 工具卡片和 Markdown 显示仍不完整；
- 没有远程主机、目录共享、语音、图片/视频、手机操控等较大功能；Blender 已可用并支持 GPU 渲染。
- GPU 调用面向 CSF 新代 Mali 的 Vulkan/Zink 路径（已在天玑 9500 真机验证跑通，Blender GPU 渲染可用）以及骁龙 Adreno/KGSL 路径（Turnip + Zink，已配置自动切换，尚未真机验证）；旧代 Mali（JM）及其他机型尚未逐一验证；模型推理仍由远端模型服务完成。

这些差异会随着测试推进逐步缩小，但**不承诺何时完成，也不承诺与 DSH Go 完全一致**。

## 为什么有这个项目

DSH Lite 的目标不是复制 DSH Go，而是验证一条不同的实现路线：

- 在 Android 上使用 Husk 提供一个无桌面的 Ubuntu 用户态；
- 把 DSH 作为一个真实的本地引擎运行；
- 用 Mochi Compose 做一个轻量、可直接操作的本地界面；
- 尽量保持桥接层和界面代码可读、可修改，方便继续开发。

它目前仍处于早期阶段，所以文档会明确标出“测试中”以及尚未完成的部分。

## 许可证说明

- **DSH**：MIT。
- **Husk**：Apache-2.0。
- **Mochi Compose**：Apache-2.0。
- **DSH Go**：据其仓库采用 AGPL-3.0；本项目不包含其代码。
- **DSH Lite 自有代码**：MIT（见 [LICENSE](LICENSE)），允许复用、修改与再分发。

## English summary

DSH Lite is an independent, early-testing Android client that runs DSH locally in a headless Ubuntu environment using Husk and presents a Mochi Compose UI. DSH Go is a separate, much more feature-complete Android client. DSH Lite does not include or copy DSH Go source code. This project is not production-ready; features, compatibility, and documentation may change.
