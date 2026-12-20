package io.nyxchat.android

import kotlinx.serialization.json.*
import java.math.BigInteger
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64

internal fun verifiedChatGptIdentity(jwt: String, keys: JsonObject, client: String, nonce: String?, now: Long): JsonObject {
    try {
        val decoder = Base64.getUrlDecoder()
        fun parse(encoded: String) = Json.parseToJsonElement(decoder.decode(encoded).decodeToString()).jsonObject
        val parts = jwt.split('.')
        require(parts.size == 3)
        val header = parse(parts[0])
        val kid = header.string("kid")
        require(!kid.isNullOrBlank() && header.string("alg") == "RS256" && "crit" !in header)
        val jwk = keys.getValue("keys").jsonArray.map { it.jsonObject }.single { it.string("kid") == kid }
        require(jwk.string("kty") == "RSA" && jwk.string("use") in listOf(null, "sig") &&
            jwk.string("alg") in listOf(null, "RS256"))
        fun number(name: String) = BigInteger(1, decoder.decode(jwk.getValue(name).jsonPrimitive.content))
        val modulus = number("n")
        require(modulus.bitLength() in 2048..8192)
        val key = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, number("e")))
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(key)
        signature.update((parts[0] + "." + parts[1]).toByteArray())
        require(signature.verify(decoder.decode(parts[2])))
        val claims = parse(parts[1])
        val audience = claims.array("aud") ?: JsonArray(listOf(claims.getValue("aud")))
        require(claims.string("iss") == OPENAI_ISSUER && JsonPrimitive(client) in audience)
        if (audience.size > 1 || "azp" in claims) require(claims.string("azp") == client)
        require(claims.getValue("exp").jsonPrimitive.long > now)
        require(claims.getValue("iat").jsonPrimitive.long <= now + 60)
        claims["nbf"]?.let { require(it.jsonPrimitive.long <= now + 60) }
        if (nonce != null) require(claims["nonce"] == JsonPrimitive(nonce))
        require(claims.getValue("sub").jsonPrimitive.isString && !claims.string("sub").isNullOrBlank())
        return claims
    } catch (_: Exception) {
        throw Problem("ChatGPT 身份签名或声明无效，请检查设备时间并重新登录")
    }
}

internal fun chatGptFailure(code: Int, body: String): Problem {
    val error = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
    val reason = error?.obj("response")?.obj("error") ?: error?.obj("error") ?: error
    val kind = reason?.string("code") ?: reason?.string("type")
    val failure = when (kind) {
        "subscription_sharing_user_not_eligible" -> Problem("所选账号、工作区或地区暂不支持使用 ChatGPT 套餐")
        "subscription_sharing_unsupported_capability" -> Problem("ChatGPT 不支持请求的模型、工具或输入参数")
        "subscription_sharing_route_not_supported" -> Problem("ChatGPT 套餐不支持此接口")
        "subscription_sharing_usage_limit_exceeded" -> Problem("此账号已达用量限制，请点 Manage usage 查看，再到服务商设置恢复请求")
        "subscription_sharing_usage_unavailable" -> Problem("ChatGPT 套餐用量暂不可用，请稍后重试或点 Manage usage 查看")
        else -> when (code) {
            401 -> Problem("ChatGPT 未接受本次授权，请核对所选账号和套餐权限")
            403 -> Problem("ChatGPT 未授权此模型或套餐，请检查权限")
            else -> failure(code, body)
        }
    }
    return Problem(failure.detail, kind?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,100}")) })
}
