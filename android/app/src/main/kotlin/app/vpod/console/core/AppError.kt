package app.vpod.console.core

import kotlinx.serialization.json.JsonObject

/** Закрытый список кодов ошибок Go-ядра (Б.2). Расширять только добавлением. */
enum class ErrorCode(val wire: String) {
    NETWORK_UNREACHABLE("NETWORK_UNREACHABLE"),
    TLS_UNTRUSTED("TLS_UNTRUSTED"),
    TLS_HANDSHAKE("TLS_HANDSHAKE"),
    TLS_PIN_MISMATCH("TLS_PIN_MISMATCH"),
    AUTH_FAILED("AUTH_FAILED"),
    AUTH_LOCKED("AUTH_LOCKED"),
    SESSION_EXPIRED("SESSION_EXPIRED"),
    NO_PERMISSION("NO_PERMISSION"),
    LICENSE_RESTRICTED("LICENSE_RESTRICTED"),
    UNSUPPORTED_VERSION("UNSUPPORTED_VERSION"),
    PROPERTY_NOT_FOUND("PROPERTY_NOT_FOUND"),
    TIMEOUT("TIMEOUT"),
    CANCELLED("CANCELLED"),
    SSH_DISABLED("SSH_DISABLED"),
    SSH_AUTH_FAILED("SSH_AUTH_FAILED"),
    SSH_HOSTKEY_MISMATCH("SSH_HOSTKEY_MISMATCH"),
    COMMAND_FAILED("COMMAND_FAILED"),
    TASK_FAILED("TASK_FAILED"),
    NOT_IMPLEMENTED("NOT_IMPLEMENTED"),
    INTERNAL("INTERNAL"),
    ;

    companion object {
        private val byWire = entries.associateBy { it.wire }
        fun fromWire(raw: String?): ErrorCode? = raw?.let { byWire[it] }
    }
}

/**
 * Ошибка вызова ядра. Конверт ошибки из Go-ядра разбирается в [Coded];
 * если message не является JSON-конвертом — [Internal] (Б.7).
 */
sealed class AppError(
    open val code: ErrorCode,
    override val message: String,
    open val hint: String = "",
    open val retryable: Boolean = false,
    open val details: JsonObject? = null,
) : Exception(message) {

    class Coded(
        code: ErrorCode,
        message: String,
        hint: String,
        retryable: Boolean,
        details: JsonObject?,
    ) : AppError(code, message, hint, retryable, details)

    class Internal(message: String) : AppError(ErrorCode.INTERNAL, message)
}
