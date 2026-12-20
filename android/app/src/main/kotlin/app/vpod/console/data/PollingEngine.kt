package app.vpod.console.data

import app.vpod.console.core.AppError
import app.vpod.console.core.ConnectResultDto
import app.vpod.console.core.CoreClient
import app.vpod.console.core.CoreEnvelope
import app.vpod.console.core.ErrorCode
import app.vpod.console.core.VpodCoreClient
import app.vpod.console.data.db.HostEntity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Ядро сбора этапа 4 (Е.4, Е.8): используется foreground-сервисом (открытый
 * экран хоста) и WorkManager (фон).
 *
 * - Восстановление сессии после перезапуска процесса: если сессии в Go-ядре
 *   нет, но пользователь сохранил пароль (vpod_secure), выполняется
 *   session.connect с URL/логином/пином из hosts. Пароль не логируется.
 * - Базовый опрос: perf всех KEY_COUNTERS, события инкрементально, инвентарь
 *   раз в 5 минут (Collector).
 * - Быстрый опрос (fast=true): 20 с, только cpu/mem/net.usage.average —
 *   вызывается только при открытом экране хоста (foreground service).
 * - Ошибки не стирают данные: markPollFailure поднимает failCount/backoff.
 */
class PollingEngine(
    private val repo: MonitorRepository,
    private val secure: SecureStore,
    private val core: CoreClient = VpodCoreClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class SessionState(
        val connected: Boolean,
        val restored: Boolean = false,
        val info: ConnectResultDto? = null,
        val errorCode: String? = null,
        val errorMessage: String? = null,
        val noPassword: Boolean = false,
    )

    /**
     * Убедиться, что сессия хоста жива; при необходимости восстановить её
     * из сохранённого пароля. noPassword=true — пароль не сохранён, восстановить
     * нельзя (это не ошибка опроса).
     */
    suspend fun ensureSession(host: HostEntity): SessionState {
        val status = runCatching {
            core.call("session.status", JsonObject(emptyMap()), host.id, 10)
        }.getOrNull()
        if (status != null && (status.data["connected"] as? JsonPrimitive)?.booleanOrNull == true) {
            return SessionState(connected = true)
        }

        val hostKey = SettingsStore.hostKeyOf(host.url)
        val pwd = secure.password(hostKey)
        if (pwd.isNullOrEmpty()) {
            return SessionState(connected = false, noPassword = true)
        }

        val pin = host.pinSha256?.takeIf { it.isNotBlank() }
        val mode = host.tlsMode?.takeIf { it.isNotBlank() } ?: "tofu"
        val user = host.user.ifBlank { "root" }
        val args = buildJsonObject {
            put("hostId", host.id)
            put("url", host.url)
            put("user", user)
            put("password", pwd)
            put("tls", buildJsonObject {
                put("mode", mode)
                if (pin != null) put("pinSha256", pin)
            })
            put("locale", Locale.getDefault().language)
        }
        val started = clock()
        return try {
            val res = core.call("session.connect", args, host.id, 30)
            val info = CoreEnvelope.json.decodeFromJsonElement<ConnectResultDto>(res.data)
            // В audit_log — только факт вызова, без аргументов (пароль не пишется).
            repo.appendAudit(host.id, "wsapi", "session.connect", "{}", "OK", clock() - started)
            Collector(repo, core, clock).onConnected(host.id, host.url, mode, pin, info, user)
            SessionState(connected = true, restored = true, info = info)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            repo.appendAudit(host.id, "wsapi", "session.connect", "{}", e.code.wire, clock() - started)
            repo.markPollFailure(host.id, e.code.wire, clock())
            SessionState(connected = false, errorCode = e.code.wire, errorMessage = e.message)
        } catch (e: Exception) {
            repo.markPollFailure(host.id, ErrorCode.INTERNAL.wire, clock())
            SessionState(
                connected = false,
                errorCode = ErrorCode.INTERNAL.wire,
                errorMessage = e.message ?: "internal error",
            )
        }
    }

    /**
     * Один цикл опроса. fast=true — быстрый опрос ключевых серий (20 с, только
     * открытый экран хоста); forceInventory=true — принудительный инвентарь
     * (pull-to-refresh).
     */
    suspend fun poll(
        hostId: String,
        fast: Boolean = false,
        forceInventory: Boolean = false,
    ): Collector.Outcome {
        val now = clock()
        val host = runCatching { repo.getHost(hostId) }.getOrNull()
            ?: return Collector.Outcome(
                ok = false,
                hostId = hostId,
                collectedAtMs = now,
                errorMessage = "host not found",
            )
        val session = ensureSession(host)
        if (!session.connected) {
            return Collector.Outcome(
                ok = false,
                hostId = hostId,
                collectedAtMs = now,
                errorCode = session.errorCode,
                errorMessage = if (session.noPassword) {
                    "session not restored: password is not saved"
                } else {
                    session.errorMessage
                },
                raw = buildJsonObject {
                    put("hostId", hostId)
                    put("restored", false)
                    if (session.errorCode != null) put("errorCode", session.errorCode)
                },
            )
        }
        val collector = Collector(repo, core, clock)
        if (fast) return collector.collectFast(hostId)
        if (forceInventory) runCatching { repo.markInventoryDone(hostId, 0L) }
        return collector.collect(hostId, incremental = true)
    }
}
