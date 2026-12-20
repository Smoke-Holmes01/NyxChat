package io.nyxchat.android

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import java.util.zip.ZipInputStream

internal fun validSkillPath(path: String) = path.length in 1..180 && path.none { it.isISOControl() || it == '\\' || it == ':' } &&
    path.split('/').all { it.isNotBlank() && it !in listOf(".", "..") }

data class SkillExcerpt(val path: String, val offset: Int, val output: String)

@Serializable
data class SkillPack(
    val name: String, val description: String, val body: String, val files: Map<String, String> = emptyMap(),
    val enabled: Boolean = false, val id: String = uid(),
) {
    fun validate() {
        if (!id.matches(Regex("[a-zA-Z0-9-]{1,40}")) || name.isBlank() || name.length > 64 ||
            description.isBlank() || description.length > 1024 || body.isBlank() || body.length > 80000 ||
            files.size > 30 || files.any { !validSkillPath(it.key) || it.key.equals("SKILL.md",true) || it.value.length > 80000 })
            throw Problem("请核对技能名称、简介、正文和文件名。单个文件最多 8 万字符")
    }

    fun spec() = ToolSpec("nyx_skill_" + id.replace("-", "_"),
        "按需读取技能 $name。$description。默认读取 SKILL.md，附属文件 ${files.keys.joinToString()}。offset 从 0 开始，分页请使用结果末尾给出的位置。",
        buildJsonObject {
            put("type","object")
            putJsonObject("properties") {
                putJsonObject("path") { put("type","string") }
                putJsonObject("offset") { put("type","integer") }
            }
        })

    fun read(args: JsonObject): String = excerpt(args).output

    fun excerpt(args: JsonObject): SkillExcerpt {
        if (args.keys.any { it != "path" && it != "offset" }) throw Problem("技能读取只支持 path 和 offset")
        val path = if ("path" in args) args.textArgument("path") else "SKILL.md"
        val text = if (path == "SKILL.md") body else files[path] ?: throw Problem("技能文件不存在")
        val start = if ("offset" in args) args.intArgument("offset", 0..text.length) else 0
        if (text.getOrNull(start)?.isLowSurrogate() == true) throw Problem("文件位置不能在字符中间")
        var end = minOf(start + 7600, text.length)
        if (text.getOrNull(end)?.isLowSurrogate() == true) end--
        val more = if (end < text.length) "\n后续内容请从 offset=$end 继续读取。" else ""
        return SkillExcerpt(path, start, text.substring(start, end) + more)
    }

    companion object {
        fun author() = SkillPack("skill-author", "为当前任务编写或改进可复用技能",
            """先询问目标、输入、期望输出和约束。给出可直接导入的 SKILL.md，使用以 --- 包围的 name、description 元数据和 Markdown 正文。
正文写明适用条件、必要输入、逐步流程、何时暂停询问、结果格式和可验证的完成标准。不要索取密钥，不要要求绕过用户审批。
提供一个典型示例和一个边界案例。将长参考资料拆到附属文件并说明何时读取。请用户在助手扩展页检查并导入。""")

        fun parse(raw: String, files: Map<String,String> = emptyMap()): SkillPack {
            val text = raw.removePrefix("\uFEFF").replace("\r\n","\n").trim()
            val lines = text.lines()
            val end = lines.indices.firstOrNull { it > 0 && lines[it].trim() == "---" }
            if (lines.first() != "---" || end == null) throw Problem("SKILL.md 开头需要用 --- 包围 name 和 description")
            val meta = lines.subList(1,end)
            fun value(field: String): String {
                val i = meta.indexOfFirst { it.startsWith("$field:") }
                if (i < 0) throw Problem("缺少 $field")
                val v = meta[i].substringAfter(':').trim()
                return if (v.startsWith(">") || v.startsWith("|"))
                    meta.drop(i+1).takeWhile { it.startsWith(" ") }.joinToString(" ") { it.trim() }
                else v.removeSurrounding("\"").removeSurrounding("'")
            }
            return SkillPack(value("name"), value("description"), lines.drop(end+1).joinToString("\n").trim(), files)
                .also { it.validate() }
        }
    }
}

fun Assistant.skills(): List<SkillPack> = skillsJson?.let { Json.decodeFromString<List<SkillPack>>(it) }.orEmpty()
fun Assistant.skills(items: List<SkillPack>): Assistant {
    items.forEach { it.validate() }
    val data = items.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) }
    if ((data?.length ?: 0) > 180000 || items.size > 30 || items.distinctBy { it.id }.size != items.size ||
        items.distinctBy { it.name }.size != items.size) throw Problem("技能名称重复或超出每个助手 30 项、合计 18 万字符限制")
    return copy(skillsJson = data)
}

private fun ByteArray.skillText(): String {
    val text = decodeToString(throwOnInvalidSequence = true)
    if ('\u0000' in text) throw Problem("技能仅支持 UTF-8 文本文件")
    return text
}

private fun InputStream.limitedBytes(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (out.size() + n > max) throw Problem("技能文件超过容量限制")
        out.write(buffer,0,n)
    }
    return out.toByteArray()
}

internal fun importSkill(input: InputStream): SkillPack {
    val bytes = input.limitedBytes(1024 * 1024)
    if (bytes.take(2) != listOf(80.toByte(), 75.toByte())) return SkillPack.parse(bytes.skillText())
    val items = mutableMapOf<String,String>()
    var remaining = 600000
    ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) {
            val item = zip.nextEntry ?: break
            if (item.isDirectory) {
                if (!validSkillPath(item.name.dropLast(1)) || zip.read() != -1) throw Problem("ZIP 目录无效或带有文件内容")
                continue
            }
            if (!validSkillPath(item.name) || items.containsKey(item.name) || items.size >= 31)
                throw Problem("ZIP 中存在无效路径、重复文件或文件过多")
            val data = zip.limitedBytes(remaining)
            remaining -= data.size
            items[item.name] = data.skillText()
        }
    }
    val main = items.keys.singleOrNull { it.substringAfterLast('/') == "SKILL.md" } ?: throw Problem("ZIP 中须有且仅有一个 SKILL.md")
    val prefix = main.removeSuffix("SKILL.md")
    val body = items.remove(main)!!
    if (items.keys.any { !it.startsWith(prefix) }) throw Problem("所有文件都要放在技能目录内")
    return SkillPack.parse(body, items.mapKeys { it.key.removePrefix(prefix) })
}

internal suspend fun OpenAI.githubSkill(link: String): SkillPack {
    val url = link.trim().toHttpUrlOrNull() ?: throw Problem("请填写 GitHub 目录链接")
    val parts = url.pathSegments.filter { it.isNotEmpty() }
    if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.host != "github.com" || parts.size < 4 || parts[2] != "tree" || parts.any { !validSkillPath(it) || '/' in it })
        throw Problem("仅支持公开仓库的 github.com/作者/仓库/tree/分支/目录 链接")
    val root = parts.drop(4).joinToString("/")
    val items = mutableMapOf<String,String>()
    var remaining = 600000
    var count = 0
    suspend fun collect(path: String, folder: Boolean) {
        if (++count > 48) throw Problem("技能目录过大")
        val target = "https://api.github.com/repos".toHttpUrl().newBuilder()
            .addPathSegment(parts[0]).addPathSegment(parts[1]).addPathSegment("contents")
        if (path.isNotEmpty()) target.addPathSegments(path)
        target.addQueryParameter("ref", parts[3])
        val request = Request.Builder().url(target.build()).header("Accept","application/vnd.github+json").build()
        val data = perform(request) {
            if (it.source().request(1048577)) throw Problem("目录或文件过大")
            Json.parseToJsonElement(it.string())
        }
        if (folder) {
            for (entry in data.jsonArray) {
                val obj = entry.jsonObject
                val name = obj.string("name") ?: throw Problem("目录格式异常")
                if (!validSkillPath(name) || '/' in name || obj.string("type") !in listOf("file","dir"))
                    throw Problem("仅支持常规文件和目录")
                collect(if (path.isEmpty()) name else "$path/$name", obj.string("type") == "dir")
            }
        } else {
            val file = data.jsonObject
            if (file.string("type") != "file" || file.string("encoding") != "base64" || "submodule_git_url" in file)
                throw Problem("仅支持普通文本文件")
            val content = file.string("content") ?: throw Problem("无法读取技能文件")
            val decoded = Base64.getMimeDecoder().decode(content)
            remaining -= decoded.size
            if (remaining < 0) throw Problem("技能文件超过容量限制")
            val relative = path.removePrefix("$root/")
            if (relative in items) throw Problem("目录包含重复文件")
            items[relative] = decoded.skillText()
        }
    }
    collect(root, true)
    return SkillPack.parse(items.remove("SKILL.md") ?: throw Problem("目录缺少 SKILL.md"), items)
}
