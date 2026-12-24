# NyxChat for Android

[中文](README.md) · [Download the signed APK](https://github.com/Smoke-Holmes01/NyxChat/releases/download/v0.9.7/NyxChat-0.9.7.apk) · [Release notes](https://github.com/Smoke-Holmes01/NyxChat/releases/tag/v0.9.7)

NyxChat is a native Kotlin and Jetpack Compose client for Android 8.0 and later. The interface is in Chinese. Bring your own provider credentials, configure different assistants, and switch models from the bottom left of the composer.

<p align="center">
  <img src="docs/images/conversation.png" alt="A reading plan in chat" width="31%">
  <img src="docs/images/providers.png" alt="Provider presets" width="31%">
  <img src="docs/images/extensions.png" alt="Per-assistant extensions" width="31%">
</p>

### Get started

1. Install the APK from Releases. No companion app is needed.
2. Open **设置 → 模型服务商**. Choose a preset or add a compatible endpoint, enter your own credentials and save. Fetch models or enter a model ID manually.
3. Pick a chat model and make it the default. Use the star button beside the model to adjust reasoning effort where supported.

The client supports OpenAI-compatible APIs, Anthropic Messages, Gemini and Vertex AI. You can also set up web search, generated images, skills and MCP servers. Model support and charges depend on your provider. NyxAI is optional.

### Before using tools

- History is stored on your device. Requests, context, attachments and tool results may be sent to the configured providers. MCP accounts are shared across assistants. Enable each service per assistant.
- Full backup ZIPs are unencrypted and can contain API keys. Never share them in an issue. The public APK cannot directly replace a debug build signed with another key. Back up data before switching. Terminal files need a separate backup.
- The optional Ubuntu Base terminal supports arm64-v8a and x86_64. Assistant commands require approval. PRoot shares the app’s Android identity and network access. Only run trusted code.

### Build and license

Install JDK 17, Android SDK 37.2 and Build Tools 37.0.0, set <code>ANDROID_HOME</code>, then run <code>./gradlew :app:assembleDebug</code>. See the [build guide](docs/build.md) for verification details.

The source is public. No project-wide license has been selected for NyxChat’s own code. [Third-party components](THIRD_PARTY_NOTICES.md) retain their respective licenses.
