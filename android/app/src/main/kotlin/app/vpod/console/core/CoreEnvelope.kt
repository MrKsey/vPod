package app.vpod.console.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

@Serializable
data class ResponseMeta(
    val hostApiVersion: String? = null,
    val durationMs: Long = 0,
)

/** Успешный ответ ядра: data, warnings, meta и сырой JSON (для копирования/шаринга). */
class CoreCallResult(
    val data: JsonObject,
    val warnings: List<String>,
    val meta: ResponseMeta?,
    val raw: String,
) {
    val durationMs: Long get() = meta?.durationMs ?: 0
    val bytes: Int get() = raw.toByteArray(Charsets.UTF_8).size
}

/**
 * Конверт фасада Б.2: сборка запроса, разбор успеха и ошибки.
 * Не зависит от gomobile-класса, поэтому тестируется на JVM.
 */
object CoreEnvelope {
    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    fun buildRequest(
        method: String,
        args: JsonObject = JsonObject(emptyMap()),
        hostId: String? = null,
        opId: String? = null,
        timeoutSec: Int? = null,
    ): String = buildJsonObject {
        put("v", 1)
        put("method", method)
        if (!hostId.isNullOrBlank()) put("hostId", hostId)
        if (!opId.isNullOrBlank()) put("opId", opId)
        if (timeoutSec != null) put("timeoutSec", timeoutSec)
        put("args", args)
    }.toString()

    /** Разбор успешного конверта. Если конверт содержит ошибку — бросает [AppError]. */
    fun parseSuccess(raw: String): CoreCallResult {
        val obj = try {
            json.parseToJsonElement(raw).jsonObject
        } catch (e: Exception) {
            throw AppError.Internal("invalid core response: ${e.message ?: raw.take(200)}")
        }
        val ok = (obj["ok"] as? JsonPrimitive)?.booleanOrNull == true
        if (!ok) {
            throw parseErrorObject(obj) ?: AppError.Internal(raw.take(1000))
        }
        val data = (obj["data"] as? JsonObject) ?: JsonObject(emptyMap())
        val warnings = (obj["warnings"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?: emptyList()
        val meta = (obj["meta"] as? JsonObject)?.let {
            runCatching { json.decodeFromJsonElement<ResponseMeta>(it) }.getOrNull()
        }
        return CoreCallResult(data = data, warnings = warnings, meta = meta, raw = raw)
    }

    /**
     * Разбор message из Java Exception (gomobile): message — JSON-конверт ошибки.
     * Если message не JSON или код неизвестен — INTERNAL (Б.7).
     */
    fun parseError(message: String?): AppError {
        if (message.isNullOrBlank()) return AppError.Internal("empty core response")
        val obj = runCatching { json.parseToJsonElement(message).jsonObject }.getOrNull()
            ?: return AppError.Internal(message.take(1000))
        return parseErrorObject(obj) ?: AppError.Internal(message.take(1000))
    }

    private fun parseErrorObject(obj: JsonObject): AppError? {
        val err = obj["error"] as? JsonObject ?: return null
        val codeRaw = (err["code"] as? JsonPrimitive)?.contentOrNull
        val code = ErrorCode.fromWire(codeRaw) ?: return null
        val message = (err["message"] as? JsonPrimitive)?.contentOrNull ?: ""
        val hint = (err["hint"] as? JsonPrimitive)?.contentOrNull ?: ""
        val retryable = (err["retryable"] as? JsonPrimitive)?.booleanOrNull ?: false
        val details = err["details"] as? JsonObject
        return AppError.Coded(code, message, hint, retryable, details)
    }

    fun jsonObjectOf(vararg pairs: Pair<String, JsonElement>): JsonObject =
        JsonObject(pairs.toMap())
}
