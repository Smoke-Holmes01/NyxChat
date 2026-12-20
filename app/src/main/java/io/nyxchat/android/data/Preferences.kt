package io.nyxchat.android

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
@Entity
data class Options(
    val global: String? = null,
    val inherit: Boolean = true,
    val auto: Boolean = true,
    val threshold: Int = 80,
    val background: Boolean = false,
    val notify: Boolean = false,
    val theme: Int = 0,
    val pasteLimit: Int? = null,
    val enterSend: Boolean? = null,
    val showTime: Boolean? = null,
    val showModel: Boolean? = null,
    val showTokens: Boolean? = null,
    val showAvatar: Boolean? = null,
    val fontScale: Int? = null,
    val replayThought: Boolean? = null,
    val nickname: String? = null,
    val avatar: String? = null,
    val showUser: Boolean? = null,
    val myPortrait: String? = null,
    val fontFace: String? = null,
    val modelIcon: Boolean? = null,
    val identity: String? = null,
    val bubbles: Boolean? = null,
    val bubbleOpacity: Int? = null,
    val splitParagraphs: Boolean? = null,
    val highlightQuotes: Boolean? = null,
    val showWindow: Boolean? = null,
    val showCount: Boolean? = null,
    val stepCards: Boolean? = null,
    val foldThought: Boolean? = null,
    val glassInput: Boolean? = null,
    val navigation: String? = null,
    val swipeMap: Boolean? = null,
    val followAnswer: Boolean? = null,
    val quickModel: String? = null,
    val ocrModel: String? = null,
    val memoryModel: String? = null,
    val imageModel: String? = null,
    val titlePrompt: String? = null,
    val ocrPrompt: String? = null,
    val autoTitle: Boolean? = null,
    val proxyType: String? = null,
    val proxyHost: String? = null,
    val proxyPort: Int? = null,
    val userAgent: String? = null,
    val retryConnect: Boolean? = null,
    val web: String? = null,
    @PrimaryKey val slot: Int = 0,
)

private val Context.prefs by preferencesDataStore("settings")

class PreferencesStore(context: Context, private val dao: Store) {
    private val store = context.prefs
    private val model = stringPreferencesKey("model")
    private val inherit = booleanPreferencesKey("inherit")
    private val auto = booleanPreferencesKey("auto")
    private val threshold = intPreferencesKey("threshold")
    private val background = booleanPreferencesKey("background")
    private val notify = booleanPreferencesKey("notify")
    private val theme = intPreferencesKey("theme")
    private val legacy = store.data.map {
        Options(it[model]?.ifBlank { null }, it[inherit] ?: true, it[auto] ?: true, it[threshold] ?: 80,
            it[background] ?: false, it[notify] ?: false, it[theme] ?: 0)
    }
    // Older installations read DataStore until the first edit or atomic restore.
    val values = dao.options().map { it ?: legacy.first() }
    suspend fun save(options: Options) = dao.saveOptions(options)
}

object Vault {
    private const val alias = "nyx.providers.v1"
    private val key: SecretKey by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        ks.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    fun seal(secret: String, id: String): String {
        if (secret.isBlank()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(id.toByteArray())
        return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(secret.toByteArray()))
    }

    // The generic API-key flow (including plain ZIP exports) never receives a signing key.
    fun open(provider: Provider) = if (provider.protocol.localAccount) "" else open(provider.encryptedKey, provider.id)

    fun open(secret: String, id: String): String {
        if (secret.isBlank()) return ""
        return try {
            val data = Base64.getDecoder().decode(secret)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
            cipher.updateAAD(id.toByteArray())
            cipher.doFinal(data, 12, data.size - 12).decodeToString()
        } catch (_: Exception) {
            throw Problem("无法读取本机凭据，请重新填写 API 密钥")
        }
    }
}

