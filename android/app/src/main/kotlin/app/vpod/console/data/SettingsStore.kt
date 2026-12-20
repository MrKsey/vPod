package app.vpod.console.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.net.URI

// Имя DataStore зафиксировано идентичностью приложения (З.1): vpod_settings.
private val Context.vpodSettings by preferencesDataStore(name = "vpod_settings")

data class AppSettings(
    val url: String,
    val user: String,
    val legacyTls: Boolean,
    val pinSha256: String?,
    // Настройки этапа 3 (Е.9): интервалы, ретеншен, «только чтение», raw_payload.
    val pollIntervalSec: Int = MonitorPolicy.DEFAULT_POLL_INTERVAL_SEC,
    val retention: RetentionConfig = RetentionConfig(),
    val readOnly: Boolean = true,
    val rawPayloadEnabled: Boolean = false,
    // Этап 5 (раздел 9 ТЗ): тема и динамические цвета Material You.
    val themeMode: String = "system",
    val dynamicColor: Boolean = true,
    // Экран «О программе»: автоматическая проверка обновлений при запуске.
    val updateCheckEnabled: Boolean = false,
)

/**
 * Настройки подключения, TOFU-пины сертификатов и параметры хранения (Е.9).
 * Пароль здесь не хранится — только в [SecureStore] (vpod_secure).
 */
class SettingsStore(private val context: Context) {

    private object Keys {
        val URL = stringPreferencesKey("url")
        val USER = stringPreferencesKey("user")
        val LEGACY = booleanPreferencesKey("legacy_tls")
        fun pin(hostKey: String) = stringPreferencesKey("pin_$hostKey")

        val POLL_INTERVAL_SEC = intPreferencesKey("poll_interval_sec")
        val RAW_HOURS = intPreferencesKey("retention_raw_hours")
        val ROLLUP_5M_DAYS = intPreferencesKey("retention_5m_days")
        val ROLLUP_1H_DAYS = intPreferencesKey("retention_1h_days")
        val EVENT_DAYS = intPreferencesKey("retention_event_days")
        val TASK_DAYS = intPreferencesKey("retention_task_days")
        val AUDIT_DAYS = intPreferencesKey("retention_audit_days")
        val RAW_PAYLOAD_DAYS = intPreferencesKey("retention_raw_payload_days")
        val DB_SIZE_LIMIT_MB = intPreferencesKey("db_size_limit_mb")
        val READ_ONLY = booleanPreferencesKey("read_only")
        val RAW_PAYLOAD_ENABLED = booleanPreferencesKey("raw_payload_enabled")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val UPDATE_CHECK_ENABLED = booleanPreferencesKey("update_check_enabled")
        val UPDATE_NOTIFIED_VERSION = stringPreferencesKey("update_notified_version")
    }

    val settingsFlow = context.vpodSettings.data.map { p ->
        val defaults = RetentionConfig()
        AppSettings(
            url = p[Keys.URL] ?: DEFAULT_URL,
            user = p[Keys.USER] ?: "root",
            // Allow legacy TLS включён по умолчанию (требование пользователя).
            legacyTls = p[Keys.LEGACY] ?: true,
            pinSha256 = null,
            pollIntervalSec = (p[Keys.POLL_INTERVAL_SEC] ?: MonitorPolicy.DEFAULT_POLL_INTERVAL_SEC).coerceAtLeast(10),
            retention = RetentionConfig(
                rawHours = (p[Keys.RAW_HOURS] ?: defaults.rawHours.toInt()).toLong().coerceAtLeast(1),
                rollup5mDays = (p[Keys.ROLLUP_5M_DAYS] ?: defaults.rollup5mDays.toInt()).toLong().coerceAtLeast(1),
                rollup1hDays = (p[Keys.ROLLUP_1H_DAYS] ?: defaults.rollup1hDays.toInt()).toLong().coerceAtLeast(1),
                eventDays = (p[Keys.EVENT_DAYS] ?: defaults.eventDays.toInt()).toLong().coerceAtLeast(1),
                taskDays = (p[Keys.TASK_DAYS] ?: defaults.taskDays.toInt()).toLong().coerceAtLeast(1),
                auditDays = (p[Keys.AUDIT_DAYS] ?: defaults.auditDays.toInt()).toLong().coerceAtLeast(1),
                rawPayloadDays = (p[Keys.RAW_PAYLOAD_DAYS] ?: defaults.rawPayloadDays.toInt()).toLong().coerceAtLeast(1),
                dbSizeLimitBytes = (p[Keys.DB_SIZE_LIMIT_MB] ?: (defaults.dbSizeLimitBytes / (1024 * 1024)).toInt()).toLong()
                    .coerceAtLeast(1) * 1024 * 1024,
            ),
            readOnly = p[Keys.READ_ONLY] ?: true,
            rawPayloadEnabled = p[Keys.RAW_PAYLOAD_ENABLED] ?: false,
            themeMode = p[Keys.THEME_MODE] ?: "system",
            dynamicColor = p[Keys.DYNAMIC_COLOR] ?: true,
            updateCheckEnabled = p[Keys.UPDATE_CHECK_ENABLED] ?: false,
        )
    }

    suspend fun load(): AppSettings = settingsFlow.first()

    suspend fun saveConnection(url: String, user: String, legacyTls: Boolean) {
        context.vpodSettings.edit { p ->
            p[Keys.URL] = url.trim()
            p[Keys.USER] = user.trim()
            p[Keys.LEGACY] = legacyTls
        }
    }

    suspend fun pinFor(hostKey: String): String? =
        context.vpodSettings.data.first()[Keys.pin(hostKey)]

    suspend fun savePin(hostKey: String, sha256: String) {
        context.vpodSettings.edit { p ->
            p[Keys.pin(hostKey)] = normalizePin(sha256)
        }
    }

    suspend fun savePollInterval(sec: Int) {
        context.vpodSettings.edit { p ->
            p[Keys.POLL_INTERVAL_SEC] = sec.coerceAtLeast(10)
        }
    }

    suspend fun saveRetention(config: RetentionConfig) {
        context.vpodSettings.edit { p ->
            p[Keys.RAW_HOURS] = config.rawHours.toInt()
            p[Keys.ROLLUP_5M_DAYS] = config.rollup5mDays.toInt()
            p[Keys.ROLLUP_1H_DAYS] = config.rollup1hDays.toInt()
            p[Keys.EVENT_DAYS] = config.eventDays.toInt()
            p[Keys.TASK_DAYS] = config.taskDays.toInt()
            p[Keys.AUDIT_DAYS] = config.auditDays.toInt()
            p[Keys.RAW_PAYLOAD_DAYS] = config.rawPayloadDays.toInt()
            p[Keys.DB_SIZE_LIMIT_MB] = (config.dbSizeLimitBytes / (1024 * 1024)).toInt().coerceAtLeast(1)
        }
    }

    suspend fun saveReadOnly(enabled: Boolean) {
        context.vpodSettings.edit { p -> p[Keys.READ_ONLY] = enabled }
    }

    suspend fun saveRawPayloadEnabled(enabled: Boolean) {
        context.vpodSettings.edit { p -> p[Keys.RAW_PAYLOAD_ENABLED] = enabled }
    }

    suspend fun saveThemeMode(mode: String) {
        context.vpodSettings.edit { p -> p[Keys.THEME_MODE] = mode }
    }

    suspend fun saveDynamicColor(enabled: Boolean) {
        context.vpodSettings.edit { p -> p[Keys.DYNAMIC_COLOR] = enabled }
    }

    suspend fun saveUpdateCheckEnabled(enabled: Boolean) {
        context.vpodSettings.edit { p -> p[Keys.UPDATE_CHECK_ENABLED] = enabled }
    }

    /** Версия, о которой пользователю уже сообщили (авто-проверка не повторяет диалог). */
    suspend fun updateNotifiedVersion(): String =
        context.vpodSettings.data.first()[Keys.UPDATE_NOTIFIED_VERSION].orEmpty()

    suspend fun saveUpdateNotifiedVersion(version: String) {
        context.vpodSettings.edit { p -> p[Keys.UPDATE_NOTIFIED_VERSION] = version }
    }

    companion object {
        const val DEFAULT_URL = "https://"

        /** Идентификатор хоста для ядра и ключ для сохранённого пина: host:port. */
        fun hostKeyOf(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val parsed = runCatching { URI(trimmed) }.getOrNull()?.takeIf { it.host != null }
                // Без схемы ("192.0.2.10", "192.0.2.10:8443") — тот же ключ, что и с https://.
                ?: runCatching { URI("https://$trimmed") }.getOrNull()?.takeIf { it.host != null }
                ?: return trimmed
            val host = parsed.host ?: return trimmed
            val port = if (parsed.port > 0) parsed.port else 443
            return "$host:$port"
        }

        fun normalizePin(raw: String): String =
            raw.replace(":", "").replace(" ", "").lowercase()
    }
}
