package io.nyxchat.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

@Composable
fun UpdateDialog(updater: AppUpdater) {
    val state by updater.state.collectAsState()
    val manifest = when (val s = state) {
        is UpdateUiState.Available -> s.manifest
        is UpdateUiState.Downloading -> s.manifest
        is UpdateUiState.ReadyToInstall -> s.manifest
        else -> return
    }

    val context = LocalContext.current
    val tokens = LocalNyxTokens.current
    val scheme = MaterialTheme.colorScheme
    val lifecycleOwner = LocalLifecycleOwner.current

    var canInstall by remember {
        mutableStateOf(runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false))
    }
    var resumeAutoInstall by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, state) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val allowed = runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
                canInstall = allowed
                val ready = state as? UpdateUiState.ReadyToInstall
                if (allowed && resumeAutoInstall && ready != null) {
                    resumeAutoInstall = false
                    updater.installApk(context, ready.apkFile)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val canDismiss = !manifest.forceUpdate && state !is UpdateUiState.Downloading

    Dialog(
        onDismissRequest = { if (canDismiss) updater.dismiss() },
        properties = DialogProperties(
            dismissOnBackPress = canDismiss,
            dismissOnClickOutside = canDismiss,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp)
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(26.dp),
            color = tokens.glassSheetBg,
            border = BorderStroke(1.dp, glassBorderBrush(tokens, emphasized = true)),
            shadowElevation = 12.dp,
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(tokens.lavender.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = NyxIcons.RocketUpdate,
                            contentDescription = "发现新版本",
                            tint = tokens.lavender,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "发现新版本 v${manifest.versionName}",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = scheme.onSurface,
                        )
                        val metaParts = buildList {
                            add("v${updater.currentVersionName} → v${manifest.versionName}")
                            if (manifest.apkSize > 0L) add(formatUpdateBytes(manifest.apkSize))
                            if (manifest.publishedAt.isNotBlank()) add(manifest.publishedAt)
                        }
                        Text(
                            text = metaParts.joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = tokens.glassSurface,
                    border = BorderStroke(1.dp, tokens.cardBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp, max = 230.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "更新内容",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.lavender,
                        )
                        Markdown(
                            text = manifest.changelog.ifBlank { "- 优化对话与系统稳定性，修复已知问题。" },
                        )
                    }
                }

                when (val current = state) {
                    is UpdateUiState.Available -> {
                        if (!current.error.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = scheme.errorContainer.copy(alpha = 0.55f),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = current.error,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }

                    is UpdateUiState.Downloading -> {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val progress = current.progress
                            if (progress != null) {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(50)),
                                    color = tokens.lavender,
                                    trackColor = scheme.surfaceContainerHighest,
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(50)),
                                    color = tokens.lavender,
                                    trackColor = scheme.surfaceContainerHighest,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                val label = if (progress != null) {
                                    "正在下载更新包 ${(progress * 100).toInt()}%"
                                } else {
                                    "正在下载更新包…"
                                }
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                                val sizeText = if (current.totalBytes > 0L) {
                                    "${formatUpdateBytes(current.downloadedBytes)} / ${formatUpdateBytes(current.totalBytes)}"
                                } else {
                                    formatUpdateBytes(current.downloadedBytes)
                                }
                                Text(
                                    text = sizeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                    }

                    is UpdateUiState.ReadyToInstall -> {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = tokens.lavender.copy(alpha = 0.12f),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (canInstall) {
                                    "安装包已通过 SHA-256 完整性校验，点击下方按钮即可安装。"
                                } else {
                                    "安装包已校验完成。首次应用内更新需授权「安装未知应用」，授权返回后将自动拉起安装。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            )
                        }
                    }

                    else -> Unit
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (val current = state) {
                        is UpdateUiState.Available -> {
                            Button(
                                onClick = { updater.startDownload(manifest) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = tokens.lavender),
                            ) {
                                Icon(
                                    imageVector = NyxIcons.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(if (current.error == null) "立即更新" else "重试下载")
                            }
                        }

                        is UpdateUiState.Downloading -> {
                            OutlinedButton(
                                onClick = { updater.cancelDownload() },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Text("取消下载")
                            }
                        }

                        is UpdateUiState.ReadyToInstall -> {
                            Button(
                                onClick = {
                                    if (!canInstall) resumeAutoInstall = true
                                    updater.installApk(context, current.apkFile)
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = tokens.lavender),
                            ) {
                                Text(if (canInstall) "立即安装" else "授权并安装")
                            }
                        }

                        else -> Unit
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(
                            onClick = { updater.openInBrowser(context, manifest.apkUrl) },
                        ) {
                            Text("浏览器下载")
                        }
                        if (canDismiss) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(
                                    onClick = { updater.ignoreVersion(manifest.versionCode) },
                                ) {
                                    Text("忽略此版本", color = scheme.onSurfaceVariant)
                                }
                                TextButton(
                                    onClick = { updater.dismiss() },
                                ) {
                                    Text("稍后")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
