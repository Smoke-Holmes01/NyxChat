package io.nyxchat.android

import android.content.Context
import android.content.res.AssetManager
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.io.FileNotFoundException

const val NYX_GUIDE_SKILL_ID = "nyx-chat-guide"

internal object BuiltinSkills {
    private const val ASSETS_ROOT = "builtin_skills"
    private const val PREFS_NAME = "nyx_builtin_skills"

    val revision = MutableStateFlow(0L)

    @Volatile
    private var cached: List<SkillPack>? = null

    // Fallback toggle state when running pure JVM unit tests without an Android Context.
    private val jvmDisabled = mutableMapOf<String, Set<String>>()

    fun all(context: Context? = null): List<SkillPack> {
        cached?.let { return it }
        val loaded = if (context != null) {
            loadFromAssets(context.assets)
        } else {
            loadFromWorkspaceAssets()
        }
        if (loaded.isNotEmpty()) cached = loaded
        return loaded
    }

    fun isEnabled(context: Context?, assistantId: String, skillId: String): Boolean {
        val disabled = if (context != null) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getStringSet(prefKey(assistantId), emptySet())
                .orEmpty()
        } else {
            synchronized(jvmDisabled) { jvmDisabled[assistantId].orEmpty() }
        }
        return skillId !in disabled
    }

    fun setEnabled(context: Context?, assistantId: String, skillId: String, enabled: Boolean) {
        if (context != null) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = prefs.getStringSet(prefKey(assistantId), emptySet()).orEmpty().toMutableSet()
            if (enabled) current.remove(skillId) else current.add(skillId)
            prefs.edit().putStringSet(prefKey(assistantId), current).apply()
        } else {
            synchronized(jvmDisabled) {
                val current = jvmDisabled[assistantId].orEmpty().toMutableSet()
                if (enabled) current.remove(skillId) else current.add(skillId)
                jvmDisabled[assistantId] = current
            }
        }
        revision.value = revision.value + 1
    }

    /**
     * Returns built-in skills enabled for [assistant], excluding any shadowed by a user skill
     * with the same ID or name.
     */
    fun effectiveFor(context: Context?, assistant: Assistant): List<SkillPack> {
        val userSkills = assistant.skills()
        val shadowedIds = userSkills.mapTo(HashSet()) { it.id.lowercase() }
        val shadowedNames = userSkills.mapTo(HashSet()) { it.name.lowercase() }
        return all(context).mapNotNull { builtin ->
            if (builtin.id.lowercase() in shadowedIds || builtin.name.lowercase() in shadowedNames) {
                null
            } else if (!isEnabled(context, assistant.id, builtin.id)) {
                null
            } else {
                builtin.copy(enabled = true)
            }
        }
    }

    fun systemHint(builtins: List<SkillPack>): String? {
        if (builtins.isEmpty()) return null
        return buildString {
            append("可用内置官方技能（无需审批，涉及本软件操作方法或功能无法使用/报错排障时请先调用对应工具读取手册再作答）：")
            builtins.forEach { skill ->
                append("\n- ${skill.spec().name}（${skill.name}）：${skill.description}")
            }
        }
    }

    private fun prefKey(assistantId: String) = "disabled:$assistantId"

    private fun loadFromAssets(assets: AssetManager): List<SkillPack> {
        val dirs = runCatching { assets.list(ASSETS_ROOT).orEmpty() }.getOrDefault(emptyArray())
        return dirs.sorted().mapNotNull { dir ->
            runCatching {
                val rootPath = "$ASSETS_ROOT/$dir"
                val files = linkedMapOf<String, String>()
                collectAssetFiles(assets, rootPath, "", files)
                val main = files.remove("SKILL.md") ?: return@mapNotNull null
                SkillPack.parse(main, files).copy(id = dir, enabled = true).also { it.validate() }
            }.getOrNull()
        }
    }

    private fun collectAssetFiles(
        assets: AssetManager,
        assetPath: String,
        relativePath: String,
        out: MutableMap<String, String>,
    ) {
        val children = assets.list(assetPath).orEmpty()
        if (children.isNotEmpty()) {
            for (child in children.sorted()) {
                val nextRel = if (relativePath.isEmpty()) child else "$relativePath/$child"
                collectAssetFiles(assets, "$assetPath/$child", nextRel, out)
            }
            return
        }
        if (relativePath.isEmpty()) return
        try {
            assets.open(assetPath).use { stream ->
                out[relativePath] = stream.readBytes().decodeToString()
            }
        } catch (_: FileNotFoundException) {
            // Empty asset directory; ignore.
        }
    }

    private fun loadFromWorkspaceAssets(): List<SkillPack> {
        val candidates = listOf(
            File("src/main/assets/$ASSETS_ROOT"),
            File("app/src/main/assets/$ASSETS_ROOT"),
            File("../app/src/main/assets/$ASSETS_ROOT"),
        )
        val root = candidates.firstOrNull { it.isDirectory } ?: return emptyList()
        return root.listFiles().orEmpty()
            .filter { it.isDirectory }
            .sortedBy { it.name }
            .mapNotNull { dir ->
                runCatching {
                    val mainFile = File(dir, "SKILL.md")
                    if (!mainFile.isFile) return@mapNotNull null
                    val files = linkedMapOf<String, String>()
                    dir.walkTopDown()
                        .filter { it.isFile && it != mainFile }
                        .sortedBy { it.path }
                        .forEach { file ->
                            val rel = file.relativeTo(dir).invariantSeparatorsPath
                            files[rel] = file.readText(Charsets.UTF_8)
                        }
                    SkillPack.parse(mainFile.readText(Charsets.UTF_8), files)
                        .copy(id = dir.name, enabled = true)
                        .also { it.validate() }
                }.getOrNull()
            }
    }
}

private val knownToolFamilies = Regex(
    """^(?:gpt-4|gpt-5|chatgpt|o1|o3|o4|claude|gemini|deepseek-(?:chat|v3)|qwen|qwq|glm|chatglm|kimi|moonshot|minimax|abab|doubao|ep-|grok|mistral|ministral|pixtral|codestral|command-r|yi-|hunyuan|step-|llama-[34]|gemma-[34]|nova-)""",
    RegexOption.IGNORE_CASE,
)

internal fun Model.supportsToolsForBuiltin(provider: Provider, webMode: WebMode?): Boolean {
    val detected = canTools()
    if (detected == false) return false
    if (!chatCandidate()) return false
    if (webMode?.native == true && provider.protocol.geminiFormat) return false
    if (detected == true) return true
    if (provider.protocol == Protocol.CHATGPT || provider.managedNyx) return true
    val bare = remote.substringAfterLast('/')
    return knownToolFamilies.containsMatchIn(bare)
}
