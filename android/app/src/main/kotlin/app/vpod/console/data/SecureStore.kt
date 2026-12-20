package app.vpod.console.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Защищённое хранилище паролей (ТЗ раздел 10, З.1, З.5):
 * EncryptedSharedPreferences в файле `vpod_secure`, мастер-ключ AES-256-GCM
 * в Android Keystore с alias `vpod_master_key` (префикс `vpod_` по З.1).
 *
 * Пароль привязан к hostKey (host:port) и используется только для
 * session.connect в фоне/после перезапуска процесса. Пароли не попадают
 * в Room, DataStore, audit_log, логи и бэкапы (android:allowBackup="false").
 *
 * Ключ шифрования создаётся один раз и не ротируется; при недоступности
 * Keystore/повреждении данных хранилище считается недоступным (available=false),
 * пароль не сохраняется — миграция ключа не выполняется молча (З.5).
 *
 * EncryptedSharedPreferences/MasterKey помечены Google как deprecated, но
 * ТЗ (раздел 10) прямо требует EncryptedSharedPreferences / Android Keystore.
 */
@Suppress("DEPRECATION")
class SecureStore(context: Context) {

    private val prefs: SharedPreferences? = runCatching { open(context.applicationContext) }.getOrNull()

    /** true — хранилище открыто и готово к записи; false — Keystore недоступен. */
    val available: Boolean get() = prefs != null

    private fun open(ctx: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(ctx, MASTER_KEY_ALIAS)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            ctx,
            FILE_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    /** Сохранённый пароль хоста или null (нет пароля / хранилище недоступно). */
    fun password(hostKey: String): String? = runCatching {
        prefs?.getString(pwdKey(hostKey), null)?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun hasPassword(hostKey: String): Boolean = password(hostKey) != null

    /** Сохранить пароль хоста. true — запись подтверждена чтением. */
    fun savePassword(hostKey: String, password: String): Boolean {
        val p = prefs ?: return false
        if (hostKey.isBlank() || password.isEmpty()) return false
        val ok = runCatching { p.edit().putString(pwdKey(hostKey), password).commit() }.getOrDefault(false)
        return ok && password(hostKey) == password
    }

    /** Удалить сохранённый пароль хоста. true — записи больше нет. */
    fun deletePassword(hostKey: String): Boolean {
        val p = prefs ?: return true
        runCatching { p.edit().remove(pwdKey(hostKey)).commit() }
        return !hasPassword(hostKey)
    }

    companion object {
        const val FILE_NAME = "vpod_secure"
        const val MASTER_KEY_ALIAS = "vpod_master_key"

        fun pwdKey(hostKey: String): String = "pwd_$hostKey"
    }
}
