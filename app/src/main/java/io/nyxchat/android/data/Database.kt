package io.nyxchat.android

import androidx.room.*
import kotlinx.serialization.Serializable
import kotlinx.coroutines.flow.Flow
import java.util.UUID

fun uid(): String = UUID.randomUUID().toString()

@Entity(foreignKeys = [ForeignKey(entity = Assistant::class, parentColumns = ["id"],
    childColumns = ["owner"], onDelete = ForeignKey.CASCADE)], indices = [Index("owner")])
data class McpLogin(@PrimaryKey val id: String, val owner: String, val sealed: String)

@Entity(foreignKeys = [ForeignKey(entity = Provider::class, parentColumns = ["id"],
    childColumns = ["id"], onDelete = ForeignKey.CASCADE)])
data class ChatGptLogin(@PrimaryKey val id: String, val sealed: String)

@Entity
@Serializable
data class Provider(
    @PrimaryKey val id: String = uid(),
    val name: String = "",
    val base: String = "https://api.openai.com/v1",
    val chatPath: String = "chat/completions",
    val modelsPath: String = "models",
    val encryptedKey: String = "",
    val enabled: Boolean = true,
    @ColumnInfo(defaultValue = "'CHAT'") val protocol: Protocol = Protocol.CHAT,
    val cacheTtl: String? = null,
    val sealedHeaders: String? = null,
    val balancePath: String? = null,
    val balanceField: String? = null,
    val balanceUnit: String? = null,
)

@Entity(indices = [Index(value = ["provider", "remote"], unique = true)])
@Serializable
data class Model(
    @PrimaryKey val id: String = uid(),
    val provider: String,
    val remote: String = "",
    val alias: String = "",
    val window: Int = 0,
    val vision: Boolean? = null,
    val reasoning: Boolean? = null,
    val tools: Boolean? = null,
    val autoVision: Boolean? = null,
    val autoReasoning: Boolean? = null,
    val autoTools: Boolean? = null,
    val audio: Boolean? = null,
    val video: Boolean? = null,
    val autoAudio: Boolean? = null,
    val autoVideo: Boolean? = null,
    val kind: ModelKind? = null,
    val output: ReplyFormat? = null,
) {
    fun label() = alias.ifBlank { remote }
    fun canSee() = vision ?: autoVision ?: knownVision(remote)
}

@Entity
@Serializable
data class Assistant(
    @PrimaryKey val id: String = uid(),
    val name: String = "新助手",
    val avatar: String = "✦",
    val prompt: String = "",
    val model: String? = null,
    val limit: Int = 0,
    val stream: Boolean = true,
    val effort: String? = null,
    val temperature: Double? = null,
    val topP: Double? = null,
    val maxTokens: Int? = null,
    val tag: String? = null,
    val memory: String? = null,
    val enabledTools: String? = null,
    val mcp: String? = null,
    val skillsJson: String? = null,
    val portrait: String? = null,
    val wallpaper: String? = null,
    val wallpaperZoom: Float? = null,
    val wallpaperX: Float? = null,
    val wallpaperY: Float? = null,
    val wallpaperFit: Boolean? = null,
    val animated: Boolean? = null,
    val opacity: Int? = null,
    val memoryTools: Boolean? = null,
    val autoMemory: Boolean? = null,
    val memoryEpoch: String? = null,
    val timeHint: Boolean? = null,
    val drawing: Boolean? = null,
    val imageModel: String? = null,
)

@Entity(indices = [Index("assistant")])
@Serializable
data class Chat(
    @PrimaryKey val id: String = uid(),
    val assistant: String,
    val title: String = "",
    val updated: Long = System.currentTimeMillis(),
    val model: String? = null,
    val provider: String? = null,
    val boundary: Long = 0,
    val summary: String = "",
    val through: Long = 0,
    val draft: String = "",
    val pictures: String = "",
    val revision: Long = 0,
    val queue: String? = null,
    val pinned: Boolean? = null,
    val created: Long? = updated,
    val customTitle: String? = null,
    val webMode: WebMode? = null,
    val memoryFailure: String? = null,
    val pasted: String? = null,
    val media: String? = null,
    val prompt: String? = null,
    val effort: String? = null,
)

const val USER = "user"
const val BOT = "assistant"
const val COMPLETE = "done"
const val RUNNING = "running"
const val STOPPED = "stopped"
const val FAILED = "failed"

@Entity(
    indices = [Index(value = ["chat", "seq"], unique = true), Index("status")],
    foreignKeys = [ForeignKey(entity = Chat::class, parentColumns = ["id"],
        childColumns = ["chat"], onDelete = ForeignKey.CASCADE)]
)
@Serializable
data class Message(
    @PrimaryKey override val id: String = uid(),
    override val chat: String,
    override val seq: Long,
    override val role: String,
    val body: String = "",
    override val pictures: String = "",
    override val status: String = COMPLETE,
    val error: String = "",
    val source: String = "",
    override val tokens: Long? = null,
    val thought: String? = null,
    override val sentAt: Long? = null,
    val sources: String? = null,
    val trace: String? = null,
    val pendingLibrary: String? = null,
    val pasted: String? = null,
    override val media: String? = null,
    override val imageReview: Boolean? = null,
) : HistoryItem {
    override fun hasStoppedText() = status == STOPPED && body.isNotEmpty()
}

@Entity
@Serializable
data class Usage(
    @PrimaryKey val request: String,
    val chat: String,
    val source: String,
    val purpose: String,
    val tokens: Long?,
    val time: Long = System.currentTimeMillis(),
    val input: Long? = null,
    val output: Long? = null,
    val cached: Long? = null,
    val elapsed: Long? = null,
    val replyId: String? = null,
)

@Serializable
@Entity(indices = [Index("owner")])
data class Memory(
    @PrimaryKey val id: String = uid(),
    val owner: String,
    val category: String = "个人信息",
    val title: String = "",
    val summary: String = "",
    val aliases: String = "",
    val detail: String = "",
    val updated: Long = System.currentTimeMillis(),
)

data class PendingTurns(val id: String, val label: String, val count: Int, val failure: String?)

@Dao
interface Store {
    @Query("SELECT * FROM WorkArea ORDER BY title") fun areas(): Flow<List<WorkArea>>
    @Query("SELECT * FROM WorkArea WHERE id=:id") fun area(id: String): WorkArea?
    @Query("SELECT * FROM AreaGrant WHERE owner=:id") fun grant(id: String): AreaGrant?
    @Query("SELECT * FROM AreaGrant") fun grants(): Flow<List<AreaGrant>>
    @Query("SELECT * FROM WorkDirectory WHERE chat=:id") fun directory(id: String): WorkDirectory?
    @Query("SELECT * FROM WorkDirectory WHERE chat=:id") fun observeDirectory(id: String): Flow<WorkDirectory?>
    @Query("SELECT * FROM WorkArea WHERE tree=:uri") fun byTree(uri: String): WorkArea?
    @Insert fun addArea(area: WorkArea)
    @Update fun updateArea(area: WorkArea)
    @Query("DELETE FROM WorkArea WHERE id=:id") fun dropArea(id: String)
    @Query("DELETE FROM AreaGrant WHERE owner=:owner") fun unbind(owner: String)
    @Upsert fun saveGrant(grant: AreaGrant)
    @Upsert fun saveFolder(folder: WorkDirectory)
    @Transaction
    fun bind(owner: String, area: String?) {
        unbind(owner)
        if (area != null) saveGrant(AreaGrant(owner, area))
    }
    @Transaction
    fun fileAccess(owner: String, chatId: String): FileAccess? {
        val grant = grant(owner) ?: return null
        val space = area(grant.area) ?: return null
        val directory = directory(chatId)
        if (directory != null && directory.owner != owner) throw Problem("会话工作区已变更")
        return FileAccess(space, grant, directory)
    }
    @Transaction
    fun chooseDirectory(initial: Chat, areaId: String, path: String) {
        val current = chat(initial.id) ?: initial
        if (current.assistant != initial.assistant || grant(initial.assistant)?.area != areaId)
            throw Problem("请先为当前助手绑定此工作区")
        put(current)
        saveFolder(WorkDirectory(current.id, current.assistant, path))
    }

    @Query("""SELECT c.id, coalesce(c.customTitle,c.title) AS label, count(m.id) AS count, c.memoryFailure AS failure
        FROM Chat c JOIN Message m ON m.chat=c.id WHERE c.assistant=:assistant
        AND m.pendingLibrary=:library AND m.role='assistant' AND m.status='done'
        GROUP BY c.id ORDER BY c.updated DESC""")
    fun pendingTurns(assistant: String, library: String): Flow<List<PendingTurns>>
    @Query("UPDATE Message SET pendingLibrary=NULL WHERE chat IN (SELECT id FROM Chat WHERE assistant=:owner)")
    fun releasePending(owner: String)
    @Query("UPDATE Chat SET memoryFailure=NULL WHERE assistant=:owner")
    fun clearMemoryErrors(owner: String)
    @Query("UPDATE Message SET pendingLibrary=NULL WHERE chat=:chat AND pendingLibrary=:library")
    fun dismissPending(chat: String, library: String)
    @Query("SELECT * FROM Memory WHERE owner=:owner ORDER BY updated DESC") fun memories(owner: String): Flow<List<Memory>>
    @Query("SELECT * FROM Memory WHERE owner=:owner ORDER BY updated DESC") fun library(owner: String): List<Memory>
    @Query("SELECT * FROM Memory ORDER BY rowid") fun allMemories(): List<Memory>
    @Upsert fun put(value: Memory)
    @Query("DELETE FROM Memory WHERE owner=:owner") fun removePrivate(owner: String)
    @Query("DELETE FROM Memory WHERE id=:id AND owner=:owner") fun forget(id: String, owner: String)
    @Query("DELETE FROM Memory") fun clearMemories()
    @Query("SELECT * FROM Usage ORDER BY time DESC") fun usage(): Flow<List<Usage>>
    @Query("SELECT * FROM Usage WHERE request=:id") fun metrics(id: String): Usage?
    @Query("SELECT * FROM Usage WHERE request=:id OR replyId=:id ORDER BY time") fun turnMetrics(id: String): List<Usage>
    @Query("SELECT COUNT(*) FROM Message") fun messageCount(): Flow<Int>
    @Query("DELETE FROM Assistant WHERE id=:id AND id!='main'") fun removeAssistant(id: String)
    @Query("UPDATE Chat SET assistant='main' WHERE assistant=:id") fun reassign(id: String)
    @Query("SELECT id FROM Chat WHERE assistant=:id") fun owned(id: String): List<String>
    @Query("SELECT * FROM Options WHERE slot=0") fun options(): Flow<Options?>
    @Query("UPDATE Options SET myPortrait=NULL WHERE slot=0") fun removeMyPortrait()
    @Upsert suspend fun saveOptions(value: Options)
    @Upsert fun restoreOptions(value: Options)
    @Query("SELECT * FROM Assistant ORDER BY rowid") fun allAssistants(): List<Assistant>
    @Query("SELECT * FROM Provider ORDER BY rowid") fun allProviders(): List<Provider>
    @Query("SELECT * FROM Model ORDER BY rowid") fun allModels(): List<Model>
    @Query("UPDATE Model SET `window`=0 WHERE `window`<0") fun repairInvalidWindows()
    @Query("SELECT * FROM Chat ORDER BY rowid") fun allChats(): List<Chat>
    @Query("SELECT * FROM Message WHERE rowid > :after ORDER BY rowid LIMIT 16")
    fun backupMessages(after: Long): List<Message>
    @Query("SELECT rowid FROM Message WHERE id=:id") fun messageRowId(id: String): Long
    @Query("SELECT * FROM Usage WHERE rowid > :after ORDER BY rowid LIMIT 16")
    fun backupUsage(after: Long): List<Usage>
    @Query("SELECT rowid FROM Usage WHERE request=:id") fun usageRowId(id: String): Long
    @Insert fun stageMessages(rows: List<Message>)
    @Insert fun stageUsage(rows: List<Usage>)
    @Query("SELECT * FROM Usage ORDER BY rowid") fun allUsage(): List<Usage>
    @Query("DELETE FROM Chat") fun clearChats()
    @Query("DELETE FROM Assistant") fun clearAssistants()
    @Query("DELETE FROM Provider") fun clearProviders()
    @Query("DELETE FROM Model") fun clearModels()
    @Query("DELETE FROM Usage") fun clearUsage()

    @Query("SELECT * FROM Assistant ORDER BY rowid") fun assistants(): Flow<List<Assistant>>
    @Query("SELECT * FROM Provider ORDER BY rowid") fun providers(): Flow<List<Provider>>
    @Query("SELECT * FROM Model ORDER BY rowid") fun models(): Flow<List<Model>>
    @Query("SELECT * FROM Chat WHERE title != '' OR queue IS NOT NULL OR customTitle IS NOT NULL OR draft != '' OR pictures != '' OR pasted IS NOT NULL OR media IS NOT NULL ORDER BY updated DESC")
    fun chats(): Flow<List<Chat>>
    @Query("SELECT * FROM HistoryVersion WHERE chat=:id") fun historyVersion(id: String): HistoryVersion?
    @Query("SELECT * FROM Message WHERE chat=:id ORDER BY seq DESC LIMIT 1") fun lastMessage(id: String): Message?
    @Query("SELECT * FROM Message WHERE chat=:id ORDER BY seq DESC LIMIT :count")
    fun recentMessages(id: String, count: Int): List<Message>
    @Query("SELECT * FROM Message WHERE chat=:id AND seq BETWEEN :low AND :high ORDER BY seq")
    fun messageRange(id: String, low: Long, high: Long): List<Message>
    @Query("""SELECT id,chat,seq,role,body,pictures,status,error,source,tokens,
        CASE WHEN :thoughts THEN thought ELSE NULL END AS thought,sentAt,sources,
        NULL AS trace,NULL AS pendingLibrary,pasted,media,imageReview
        FROM Message WHERE chat=:chat AND seq IN (:positions) ORDER BY seq""")
    fun exportRows(chat: String, positions: List<Long>, thoughts: Boolean): List<Message>
    @Query("""SELECT id,source,substr(error,1,120) AS error,
        CASE WHEN :preview THEN substr(body,1,120) ELSE body END AS body,
        CASE WHEN :preview THEN substr(pasted,1,120) ELSE pasted END AS pasted,
        CASE WHEN thought IS NULL THEN 0 ELSE thought!='' END AS hasThought
        FROM Message WHERE chat=:id AND seq BETWEEN :low AND :high ORDER BY seq""")
    fun mapText(id: String, low: Long, high: Long, preview: Boolean): List<MapText>
    @Query("SELECT " + HISTORY_COLUMNS + " FROM Message WHERE chat=:id AND seq<:before ORDER BY seq")
    fun earlierRows(id: String, before: Long): List<HistoryEntry>
    @Query("SELECT " + HISTORY_COLUMNS + " FROM Message WHERE chat=:id ORDER BY seq")
    fun historyIndex(id: String): List<HistoryEntry>
    @Query("SELECT " + HISTORY_COLUMNS + " FROM Message WHERE chat=:id ORDER BY seq DESC LIMIT 3")
    fun recentIndex(id: String): List<HistoryEntry>
    @Query("SELECT EXISTS(SELECT 1 FROM Message WHERE chat=:id AND role='user' AND pictures!='')")
    fun hasUserPictures(id: String): Boolean
    @Query("SELECT " + HISTORY_COLUMNS + " FROM Message WHERE chat=:id AND pictures!='' ORDER BY seq")
    fun imageIndex(id: String): List<HistoryEntry>
    @Query("""SELECT * FROM Message WHERE chat=:id AND seq>:after AND seq<:before
        AND (status='done' OR (status='stopped' AND body!='')) ORDER BY seq DESC LIMIT :count""")
    fun contextRows(id: String, after: Long, before: Long, count: Int): List<Message>
    @Query("SELECT * FROM Message WHERE chat=:id ORDER BY seq") fun history(id: String): List<Message>
    @Query("SELECT * FROM Chat WHERE id=:id") fun chat(id: String): Chat?
    @Query("SELECT assistant FROM Chat WHERE id=:id") fun chatOwner(id: String): String?
    @Query("SELECT * FROM Chat WHERE id=:id") fun observe(id: String): Flow<Chat?>
    @Query("SELECT * FROM Assistant WHERE id=:id") fun assistant(id: String): Assistant?
    @Query("SELECT * FROM Model WHERE id=:id") fun model(id: String): Model?
    @Query("SELECT * FROM Provider WHERE id=:id") fun provider(id: String): Provider?
    @Query("SELECT * FROM Model WHERE provider=:provider") fun forProvider(provider: String): List<Model>
    // Project only the text around each match. Large attachments, thoughts and tool traces
    // should never be materialized just to render the drawer.
    @Query("""SELECT Message.id, Message.chat,
        CASE WHEN instr(lower(body),lower(:term)) > 0 THEN
            CASE WHEN instr(lower(body),lower(:term)) > 17 THEN '…' ELSE '' END ||
            substr(body, max(1, instr(lower(body),lower(:term)) - 16), 120)
        ELSE
            CASE WHEN instr(lower(Message.pasted),lower(:term)) > 17 THEN '…' ELSE '' END ||
            substr(Message.pasted, max(1, instr(lower(Message.pasted),lower(:term)) - 16), 120)
        END AS preview
        FROM Message JOIN Chat ON Chat.id=Message.chat
        WHERE Message.id IN (
            SELECT SearchDocument.message FROM MessageFts
              JOIN SearchDocument ON SearchDocument.rowid = MessageFts.rowid
              WHERE MessageFts MATCH :tokens
            UNION ALL SELECT id FROM Message WHERE status='running'
        ) AND (:owner IS NULL OR Chat.assistant=:owner)
        AND (instr(lower(body),lower(:term))>0 OR instr(lower(Message.pasted),lower(:term))>0)
        ORDER BY CASE WHEN :rank THEN
            length(body) - length(replace(lower(body), lower(:term), '')) +
            coalesce(length(Message.pasted) - length(replace(lower(Message.pasted), lower(:term), '')), 0)
            ELSE 0 END DESC, Chat.updated DESC, Message.seq DESC, Message.id""")
    fun indexedSearch(tokens: String, term: String, owner: String?, rank: Boolean): Flow<List<SearchHit>>
    fun search(term: String, owner: String?, rank: Boolean = false): Flow<List<SearchHit>> = if (term.isEmpty())
        kotlinx.coroutines.flow.flowOf(emptyList()) else indexedSearch(searchQuery(term), term, owner, rank)
    @Upsert fun put(value: Provider)
    @Upsert fun put(value: Model)
    @Query("SELECT * FROM McpLogin WHERE id=:id AND owner=:owner") fun login(id: String, owner: String): McpLogin?
    @Query("SELECT * FROM ChatGptLogin WHERE id=:id") fun chatGptLogin(id: String): ChatGptLogin?
    @Query("SELECT * FROM ChatGptLogin WHERE id=:id") fun watchChatGpt(id: String): Flow<ChatGptLogin?>
    @Query("SELECT * FROM ChatGptLogin") fun chatGptLogins(): List<ChatGptLogin>
    @Upsert fun saveChatGpt(login: ChatGptLogin)
    @Insert fun addLogin(login: McpLogin)
    @Query("DELETE FROM McpLogin WHERE id=:id AND owner=:owner") fun removeLogin(id: String, owner: String)
    @Query("UPDATE McpLogin SET sealed=:next WHERE id=:id AND owner=:owner AND sealed=:before")
    fun renewLogin(id: String, owner: String, before: String, next: String): Int
    @Upsert fun put(value: Assistant)
    @Upsert fun put(value: Chat)
    @Upsert fun saveMessage(value: Message)
    @Query("DELETE FROM SearchDocument WHERE message=:id") fun removeSearchEntry(id: String)
    @Insert fun indexDocument(document: SearchDocument)
    @Transaction
    fun put(value: Message) {
        saveMessage(value)
        removeSearchEntry(value.id)
        if (value.status != RUNNING) indexDocument(SearchDocument(value.id, searchTerms(value.body, value.pasted)))
    }
    @Insert fun record(value: Usage)
    @Query("DELETE FROM Chat WHERE id=:id") fun removeChat(id: String)
    @Query("DELETE FROM Model WHERE id=:id") fun removeModel(id: String)
    @Query("DELETE FROM Model WHERE provider=:provider") fun removeModelsForProvider(provider: String)
    @Query("DELETE FROM Provider WHERE id=:id") fun removeProvider(id: String)
    @Query("DELETE FROM Message WHERE id=:id") fun remove(id: String)
    @Query("DELETE FROM Message WHERE chat=:chat AND seq>=:seq") fun truncate(chat: String, seq: Long)
    @Query("SELECT * FROM Message WHERE status='running'") fun unfinished(): List<Message>
    @Transaction
    fun interrupt() {
        unfinished().forEach { put(it.copy(status = STOPPED, error = "应用退出，生成已中断")) }
    }
    @Query("DELETE FROM Chat WHERE title='' AND queue IS NULL AND customTitle IS NULL AND draft='' AND pictures='' AND pasted IS NULL AND media IS NULL AND NOT EXISTS (SELECT 1 FROM Message WHERE Message.chat=Chat.id)")
    fun clearEmpty()
    @Query("SELECT pictures FROM Message WHERE pictures!='' UNION SELECT pictures FROM Chat WHERE pictures!='' UNION SELECT media FROM Chat WHERE media IS NOT NULL UNION SELECT media FROM Message WHERE media IS NOT NULL UNION SELECT portrait FROM Assistant WHERE portrait IS NOT NULL UNION SELECT wallpaper FROM Assistant WHERE wallpaper IS NOT NULL UNION SELECT myPortrait FROM Options WHERE myPortrait IS NOT NULL")
    fun attachments(): List<String>
    @Query("SELECT * FROM Message WHERE id=:id") fun message(id: String): Message?
    @Query("""SELECT m.id AS id, CASE WHEN m.role='user' THEN '提问' ELSE '回答' END AS origin,
        coalesce(c.customTitle,c.title) AS title, m.pictures||','||coalesce(m.media,'') AS files
        FROM Message m JOIN Chat c ON c.id=m.chat WHERE m.pictures!='' OR m.media IS NOT NULL
        UNION ALL SELECT id, '草稿', coalesce(customTitle,title), pictures||','||coalesce(media,'')
        FROM Chat WHERE pictures!='' OR media IS NOT NULL
        UNION ALL SELECT id, '助手', name, coalesce(portrait,'') FROM Assistant WHERE portrait IS NOT NULL
        UNION ALL SELECT id, '背景', name, coalesce(wallpaper,'') FROM Assistant WHERE wallpaper IS NOT NULL
        UNION ALL SELECT 'self', '个人头像', coalesce(nickname,'我'), coalesce(myPortrait,'') FROM Options WHERE myPortrait IS NOT NULL
        ORDER BY origin,id""")
    fun attachmentLinks(): List<AttachmentLink>
}

@Database(entities = [Provider::class, Model::class, Assistant::class, Chat::class, Message::class, Usage::class, Options::class, Memory::class, SearchDocument::class, MessageFts::class, WorkArea::class, AreaGrant::class, WorkDirectory::class, McpLogin::class, ChatGptLogin::class, HistoryVersion::class],
    version = 18, autoMigrations = [AutoMigration(from = 17, to = 18), AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4), AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6), AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8), AutoMigration(from = 8, to = 9), AutoMigration(from = 9, to = 10), AutoMigration(from = 10, to = 11, spec = BuildSearchIndex::class), AutoMigration(from = 11, to = 12), AutoMigration(from = 12, to = 13), AutoMigration(from = 13, to = 14), AutoMigration(from = 14, to = 15), AutoMigration(from = 15, to = 16), AutoMigration(from = 16, to = 17, spec = SeedHistoryVersions::class)])
abstract class NyxDatabase : RoomDatabase() {
    abstract fun store(): Store
}

