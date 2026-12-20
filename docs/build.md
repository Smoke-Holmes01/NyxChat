# 构建与验证

[首页](../README.md) · [组件来源](../THIRD_PARTY_NOTICES.md)

## 工程结构

| 目录 | 内容 |
| --- | --- |
| [app](../app) | Android 应用、Room 数据库和测试。聊天请求、模型协议与 Compose 界面在 <code>io.nyxchat.android</code> 下。 |
| [终端运行时](../app/src/main/java/io/nyxchat/terminal) | 在主应用的独立进程中管理 Ubuntu 安装、会话和伪终端。 |
| [terminal](../terminal) | 保留旧独立终端工程及原生构建输入。主模块直接使用其中的 jniLibs 和 assets，安装时只需要主 APK。 |
| [tools](../tools) | 终端原生库构建、APK 页对齐检查及本地阅读组件准备工具。 |

## 使用 Gradle Wrapper

本次使用 JDK 17、Android SDK 37.2、Build Tools 37.0.0 以及 Gradle 9.6.0。将 <code>ANDROID_HOME</code> 指向 SDK 根目录。首次构建需访问 Google Maven、Maven Central 和 Gradle Plugin Portal。Windows 可将下面命令中的 <code>./gradlew</code> 换为 <code>.\gradlew.bat</code>。

```sh
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew :app:assembleRelease
python tools/check_pages.py app/build/outputs/apk/release/app-release-unsigned.apk
```

- 调试版使用本机调试证书，路径为 <code>app/build/outputs/apk/debug/app-debug.apk</code>。
- Release 构建默认不签名。自行发布需使用自己的证书和 Android SDK 的 <code>apksigner</code>。不要提交私钥、口令文件和本地备份。
- [重建终端库](terminal.md#构建与源码)需要 Android NDK 28.2.13676358 和 Python 3.13。日常编译可以直接使用仓库内的库文件。

## 验证下载

在 [v0.9.6 发布页](https://github.com/Smoke-Holmes01/NyxChat/releases/tag/v0.9.6) 下载 APK 和 SHA256SUMS.txt。将计算出的 APK 散列与校验文件中的对应行比较。

```powershell
Get-FileHash .\NyxChat-0.9.6.apk -Algorithm SHA256
```

```sh
sha256sum NyxChat-0.9.6.apk
apksigner verify --print-certs NyxChat-0.9.6.apk
```

公开版签名证书 SHA-256 指纹

```text
b68a3b5401c67808a9ec1caba539f2a123de88e1ab95e5a98ff4777a02ad6a38
```

## v0.9.6 验证范围

通过 142 项 JVM 单元测试和 25 项针对性 Android 界面测试。覆盖模型切换、思考档位保存、流式回复、工具审批、图表、消息操作、附件和摘要。调试版 Lint 为 0 个错误、8 条警告。正式 APK 已通过 v2/v3 签名验证、原生库页对齐检查和 Android 15 x86_64 模拟器冷启动测试。

界面回归使用本地模拟接口和示例数据。没有逐一验证所有线上账号、收费套餐、厂商 ROM 和服务商的实际响应。运行设备测试请使用独立测试模拟器，部分用例会写入或清理测试数据。
