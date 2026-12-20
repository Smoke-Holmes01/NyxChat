<div align="center">

<img src="docs/images/nyx.svg" width="84" alt="NyxChat">

# NyxChat

**在 Android 上切换模型，为每个助手选择工具，把对话留在本机。**

Android 8.0+　·　Kotlin　·　Jetpack Compose　·　中文界面

[**下载 v0.9.6 APK**](https://github.com/Smoke-Holmes01/NyxChat/releases/download/v0.9.6/NyxChat-0.9.6.apk)　·　[发布说明](https://github.com/Smoke-Holmes01/NyxChat/releases/tag/v0.9.6)　·　[首次使用](#首次使用)　·　[English](README.en.md)

</div>

NyxChat 是一款原生 Android AI 聊天客户端。你可以在同一个会话里换模型，也可以为写作、编程和阅读分别建立助手，给它们不同的提示词、记忆和工具权限。日常对话只需配置一个模型服务，不用另外部署 NyxChat 后端。

<div align="center">
  <img src="docs/images/conversation.png" alt="和阅读助手一起安排下周计划" width="31%">
  <img src="docs/images/chart.png" alt="在回复里查看每天的阅读时长折线图" width="31%">
  <img src="docs/images/extensions.png" alt="按助手选择技能、MCP 服务和本地工具" width="31%">
</div>

<p align="center"><sub>对话与工具状态　·　交互图表　·　助手扩展选择</sub></p>

## 首次使用

1. 在 [Releases](https://github.com/Smoke-Holmes01/NyxChat/releases) 下载名为 <code>NyxChat-0.9.6.apk</code> 的文件。安装一个 APK 即可，终端按需启用。
2. 打开侧栏，进入 **设置 → 模型服务商**。选一个品牌模板，填写自己的 API 密钥。使用自建网关时，点右上角「添加」，选择匹配的协议并核对 HTTPS 地址。
3. 保存服务商配置，在模型列表中拉取模型，或按服务商给出的模型 ID 手动添加。选择一个对话模型，设为全局默认。
4. 回到聊天页，点输入框左下角切换模型。旁边的星形按钮可以调整思考强度，松手即保存。具体可用档位取决于模型。

也可以从侧栏左上角的个人资料登录 NyxAI。使用其他服务商无需登录 NyxAI。**应用不附带通用 API 密钥或免费额度**，费用、地区限制和模型可用性由你选择的服务决定。

> [!IMPORTANT]
> 首次公开版使用独立的正式签名。此前安装过同包名调试版的用户无法直接覆盖安装。请先阅读[迁移与备份说明](docs/privacy.md#从调试版迁移)，不要直接卸载存有重要数据的应用。

## 可以用它做什么

| 场景 | 操作 |
| --- | --- |
| 比较两个模型的回答 | 从左下角切换模型。历史消息保留来源，可设置跨服务商切换时是否继承上下文。 |
| 阅读长回复 | 流式显示标题、列表和代码，展开思考或工具步骤。支持公式、Mermaid、代码复制、会话搜索和上下文压缩。 |
| 处理图片与文档 | 添加附件、提取文字，或单独指定生图模型。使用参考图编辑前可核对将要发送的图片。 |
| 核对资料 | 选择模型自带联网或配置独立搜索与网页读取服务，在回答中展开来源。详见[联网与网页阅读](docs/web.md)。 |
| 给助手分工 | 在设置中维护 Skill 和 MCP，随后按助手勾选。可配置本地计算、绘图、日历等工具。详见[工具使用说明](docs/tools.md)。 |
| 运行命令 | 从「设置 → Linux 终端」安装 Ubuntu Base 24.04，使用 Bash 和 APT。仅支持 ARM64 和 x86_64，助手运行命令需逐次批准。详见[终端指南](docs/terminal.md)。 |
| 整理与迁移 | 搜索、置顶和批量管理会话，导出 Markdown、图片或完整 ZIP。按助手调整壁纸缩放和取景，设置字体及气泡样式。 |

<div align="center">
  <img src="docs/images/providers.png" alt="内置服务商模板" width="31%">
  <img src="docs/images/effort.png" alt="思考强度抽屉与渐变滑块" width="31%">
  <img src="docs/images/settings.png" alt="设置中的模型、工作区和数据入口" width="31%">
</div>

<p align="center"><sub>服务商模板　·　思考强度　·　设置。所有截图均在模拟器中使用示例数据拍摄。</sub></p>

### 试试做一份阅读周报

为助手勾选「JavaScript 计算」和「绘制图表」，选择支持工具调用的模型，发送下面的问题。

> 这周每天读了 15、25、20、35、30、50、35 分钟。请画一张折线图，比较工作日和周末的平均阅读时间。如果下周想读满 4 小时，该怎样分配？

收到工具请求时，先检查计算表达式和图表数据，再决定是否批准。点回复里的工具状态行，可以回看每一步的输入和结果。示例中的一周共 210 分钟，工作日平均 25 分钟，周末平均 42.5 分钟。

### 模型和服务商

支持 OpenAI Chat Completions、Responses、Anthropic Messages、Google Gemini 和 Vertex AI 等接口。内置 OpenAI、Anthropic、Google、DeepSeek、SiliconFlow、MiniMax、智谱 GLM、通义千问、Kimi、豆包、Grok 和 OpenRouter 等模板，也提供 ChatGPT 账号授权入口。

模板仅提供配置起点。视觉、工具、推理参数和生图能力取决于具体接口、模型及账号权限。某些服务不提供模型列表，请手动填写模型 ID。

## 数据与权限

- 对话历史保存在设备上。发送消息时，所选服务商会收到请求所需的上下文、附件和工具结果。使用联网搜索、NyxAI 或远程 MCP 时，相关服务也会收到对应的数据。
- 完整备份 ZIP 可能包含**明文 API 密钥、请求头和聊天内容**。请单独加密保管，勿上传至 Issues。
- 无障碍设备协助、日历、摄像头等功能按需使用。普通聊天无需启用设备协助。终端与应用共享 Android 身份，PRoot 无法隔离恶意指令。请只执行可信命令。

[数据流、权限与备份](docs/privacy.md) · [更新记录](CHANGELOG.md) · [报告问题](https://github.com/Smoke-Holmes01/NyxChat/issues/new/choose)

## 从源码构建

使用 JDK 17、Android SDK 37.2 和 Build Tools 37.0.0。设置 <code>ANDROID_HOME</code> 后，使用仓库内的 Gradle Wrapper。

```sh
# macOS / Linux
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

```powershell
# Windows
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

调试包位于 <code>app/build/outputs/apk/debug/app-debug.apk</code>。项目包含构建所需的终端原生库及阅读组件。正式签名私钥不随仓库发布。[开发、测试和校验说明](docs/build.md)

## 致谢与许可

交互设计参考了 [app-9527](https://github.com/Smoke-Holmes01/app-9527)、[RikkaHub](https://github.com/rikkahub/rikkahub) 和 [Cherry Studio](https://github.com/CherryHQ/cherry-studio)。感谢为阅读、图标及终端提供基础组件的项目。

NyxChat 自有代码已公开，暂未指定项目许可证。第三方代码、字体、图标及原生组件沿用各自许可。品牌及商标归各自权利人所有。详见[第三方组件与源码](THIRD_PARTY_NOTICES.md)。
