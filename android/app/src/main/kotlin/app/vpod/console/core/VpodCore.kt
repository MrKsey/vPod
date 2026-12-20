package app.vpod.console.core

import app.vpod.core.mobile.Mobile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * Kotlin-обёртка над gomobile-фасадом app.vpod.core.mobile.Mobile (Б.7).
 * Все вызовы ядра выполняются в Dispatchers.IO.
 */
object VpodCore {
    @Volatile
    private var initialized = false
    @Volatile
    private var sessionDir: String? = null

    @Synchronized
    private fun ensureInit() {
        if (!initialized) {
            val cfg = sessionDir?.let { dir ->
                val escaped = dir.replace("\\", "\\\\").replace("\"", "\\\"")
                "{\"sessionDir\":\"$escaped\"}"
            } ?: "{}"
            Mobile.init(cfg)
            initialized = true
        }
    }

    /**
     * Явная инициализация ядра (Mobile.init) — вызывается один раз при старте приложения.
     * [dir] — приватный каталог приложения для персистентной SOAP-сессии (cookie),
     * чтобы после перезапуска процесса не создавать новый Login на хосте.
     */
    fun init(dir: String? = null) {
        if (!dir.isNullOrBlank()) sessionDir = dir
        ensureInit()
    }

    /** Версия Go-ядра (coreVersion), без сетевых вызовов. */
    fun coreVersion(): String = runCatching { Mobile.version() }.getOrDefault("")

    suspend fun call(
        method: String,
        args: JsonObject = JsonObject(emptyMap()),
        hostId: String? = null,
        timeoutSec: Int? = null,
        opId: String? = null,
    ): CoreCallResult = withContext(Dispatchers.IO) {
        ensureInit()
        val request = CoreEnvelope.buildRequest(
            method = method,
            args = args,
            hostId = hostId,
            opId = opId,
            timeoutSec = timeoutSec,
        )
        val raw = try {
            Mobile.call(method, request)
        } catch (e: Exception) {
            throw CoreEnvelope.parseError(e.message)
        }
        CoreEnvelope.parseSuccess(raw)
    }

    suspend fun cancel(opId: String) {
        withContext(Dispatchers.IO) {
            runCatching {
                ensureInit()
                Mobile.cancel(opId)
            }
        }
    }
}
