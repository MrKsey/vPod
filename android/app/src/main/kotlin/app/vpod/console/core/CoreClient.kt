package app.vpod.console.core

import kotlinx.serialization.json.JsonObject

/** Абстракция вызова Go-ядра: позволяет подменять ядро в тестах Collector. */
interface CoreClient {
    suspend fun call(
        method: String,
        args: JsonObject = JsonObject(emptyMap()),
        hostId: String? = null,
        timeoutSec: Int? = null,
        opId: String? = null,
    ): CoreCallResult
}

/** Боевая реализация — поверх gomobile-фасада [VpodCore]. */
object VpodCoreClient : CoreClient {
    override suspend fun call(
        method: String,
        args: JsonObject,
        hostId: String?,
        timeoutSec: Int?,
        opId: String?,
    ): CoreCallResult = VpodCore.call(method, args, hostId, timeoutSec, opId)
}
