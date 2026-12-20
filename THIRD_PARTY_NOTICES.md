# 第三方组件与源码

NyxChat 暂未为自有代码指定项目许可证。下列组件保留原有作者、版权声明和许可证。

## 阅读与图标

| 组件 | 用途 | 随附声明 |
| --- | --- | --- |
| KaTeX 0.19.1 | 数学公式 | [LICENSE](app/src/main/assets/reader/katex/LICENSE) |
| Mermaid 13.0.0 | 图表预览 | [LICENSE](app/src/main/assets/reader/mermaid/LICENSE) |
| Marked 18.4.2 | Markdown 解析 | [LICENSE](app/src/main/assets/reader/marked/LICENSE) |
| DOMPurify 3.5.1 | HTML 过滤 | [Apache 2.0](app/src/main/assets/reader/dompurify/LICENSE) · [MPL 2.0](app/src/main/assets/reader/dompurify/LICENSE-MPL) |
| Lobe Icons · icons-static-png 2.13.0 | 服务商和模型标识 | [MIT](app/src/main/assets/reader/LobeIcons-LICENSE) |

阅读组件的下载版本和校验值见[资源准备脚本](tools/reader-assets.ps1)。品牌名称和图标归相应权利人所有。客户端内提供模板不表示相关服务商对本项目背书。

## 终端

[下载 v0.9.6 原生组件源码与构建输入](https://github.com/Smoke-Holmes01/NyxChat/releases/download/v0.9.6/NyxChat-0.9.6-native-sources.zip) · [校验值](https://github.com/Smoke-Holmes01/NyxChat/releases/download/v0.9.6/SHA256SUMS.txt)

- [Termux PRoot](https://github.com/termux/proot/tree/313522956f1b189a231ae26e06b345c323eb8f44) 和 talloc 2.4.3 的上游源码位于压缩包内的 <code>build/term/pinned.tar.gz</code> 与 <code>build/term/talloc.tar.gz</code>。对应版权和许可见各自的 COPYING 和 LICENSE。
- 压缩包附有 BusyBox 1.37.0 源码、Alpine 构建配方、Debian 补丁、glibc 2.41 源码和构建脚本。页对齐处理见 [busybox_pages.py](tools/busybox_pages.py)。详见压缩包内的 README.txt。
- [终端许可文件](terminal/src/main/assets/linux)包括 GPL、LGPL、BusyBox 与 glibc 声明。[原生库构建脚本](tools/build_terminal.py)列出组件版本、源地址及散列值。
- [Ubuntu Base](https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/) 在用户选择安装时下载。Ubuntu 文件系统没有打包进应用。

## Android 依赖

Kotlin、AndroidX、Compose、Room、DataStore、CameraX、Coil、OkHttp、ZXing 和其他直接依赖的版本见[应用构建文件](app/build.gradle.kts)和[根构建文件](build.gradle.kts)。客户端使用 Gradle Wrapper 构建。
