package io.nyxchat.android

import android.util.JsonReader
import android.util.JsonToken
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

internal val Protocol.supportsImagesApi: Boolean
    get() = this == Protocol.CHAT || this == Protocol.RESPONSES

fun Target.imageEndpoint(edit: Boolean): okhttp3.HttpUrl {
    if (!provider.protocol.supportsImagesApi) throw Problem("绘图需选择兼容 OpenAI Images 的服务商")
    return endpoint(provider, if (edit) "images/edits" else "images/generations")
}

suspend fun OpenAI.draw(target: Target, drawing: Drawing, pictures: Pictures): Pair<String, Delta> {
    val url = target.imageEndpoint(drawing.refs.isNotEmpty())
    val body = if (drawing.refs.isEmpty()) {
        buildJsonObject {
            put("model", target.model.remote)
            put("prompt", drawing.prompt)
            put("n", 1)
        }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
    } else {
        val parts = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", target.model.remote)
            .addFormDataPart("prompt", drawing.instructions())
            .addFormDataPart("n", "1")
        for ((index, pair) in drawing.refs.withIndex()) {
            val photo = image(pair.first.file)
            if (!photo.isFile) throw Problem("参考图缺失，请重新上传")
            parts.addFormDataPart("image[]", "reference-${index + 1}.jpg", photo.asRequestBody("image/jpeg".toMediaType()))
        }
        parts.build()
    }
    val request = authorized(target.provider, url, Vault.open(target.provider)).post(body).build()
    return perform(request) { response ->
        val limit = 16L * 1024 * 1024
        if (response.contentLength() > limit || response.source().request(limit + 1)) throw Problem("绘图响应超过 16 MiB")
        var data: String? = null
        var input: Long? = null
        var output: Long? = null
        var total: Long? = null
        JsonReader(response.charStream()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) when (reader.nextName()) {
                "data" -> {
                    reader.beginArray()
                    if (reader.hasNext()) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            if (reader.nextName() == "b64_json" && reader.peek() == JsonToken.STRING)
                                data = reader.nextString()
                            else reader.skipValue()
                        }
                        reader.endObject()
                    }
                    while (reader.hasNext()) reader.skipValue()
                    reader.endArray()
                }
                "usage" -> if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val field = reader.nextName()
                        if (reader.peek() != JsonToken.NUMBER) reader.skipValue()
                        else when (field) {
                            "input_tokens" -> input = reader.nextLong()
                            "output_tokens" -> output = reader.nextLong()
                            "total_tokens" -> total = reader.nextLong()
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                } else reader.skipValue()
                else -> reader.skipValue()
            }
            reader.endObject()
        }
        val encoded = data ?: throw Problem("没有收到图片，请确认绘图服务返回 b64_json 格式")
        val bytes = try { Base64.getDecoder().decode(encoded) } catch (_: IllegalArgumentException) {
            throw Problem("绘图响应中的图片编码无效")
        }
        pictures.generated(bytes) to Delta(tokens = total, input = input, output = output)
    }
}
