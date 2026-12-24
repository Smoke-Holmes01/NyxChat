package io.nyxchat.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.os.Build
import androidx.compose.foundation.text.selection.SelectionContainer
import kotlinx.coroutines.*

@Composable
fun AboutScreen(vm: Workspace) {
    val info = remember {
        listOf(
            "NyxChat ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${BuildConfig.BUILD_TYPE}",
            BuildConfig.APPLICATION_ID,
            "Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}",
            "${Build.MANUFACTURER} ${Build.MODEL}",
            Build.SUPPORTED_ABIS.joinToString(),
        ).joinToString("\n")
    }
    val licenses = remember { mapOf("Lobe Icons" to "LobeIcons-LICENSE", "KaTeX" to "katex/LICENSE", "Mermaid" to "mermaid/LICENSE",
        "Marked" to "marked/LICENSE", "DOMPurify" to "dompurify/LICENSE", "DOMPurify · MPL" to "dompurify/LICENSE-MPL") }
    var reading by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    val updateState by vm.app.updater.state.collectAsState()
    val checkingUpdate = updateState is UpdateUiState.Checking
    Column(Modifier.fillMaxSize()) {
        TopBackBar("关于 NyxChat", onBack = vm::navigateBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("NyxChat", style = MaterialTheme.typography.headlineMedium)
            SectionTitle("版本与系统")
            Panel {
                SelectionContainer { Text(info) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton({ copied = copyText(vm.app, info) }) {
                        Text(if (copied) "已复制" else "复制版本与系统信息")
                    }
                    TextButton(
                        onClick = { vm.app.updater.checkManual() },
                        enabled = !checkingUpdate,
                    ) {
                        Text(if (checkingUpdate) "正在检查更新…" else "检查更新")
                    }
                }
            }
            SectionTitle("开源许可")
            Panel {
                for (name in licenses.keys) TextButton({ reading = name }) { Text(name) }
            }
        }
    }
    reading?.let { name ->
        val license by produceState("正在读取…", name) {
            value = withContext(Dispatchers.IO) {
                try { vm.app.assets.open("reader/${licenses.getValue(name)}").bufferedReader().use { it.readText() } }
                catch (_: java.io.IOException) { "许可文件读取失败" }
            }
        }
        Sheet(name, { reading = null }) { SelectionContainer { Text(license) } }
    }
}
