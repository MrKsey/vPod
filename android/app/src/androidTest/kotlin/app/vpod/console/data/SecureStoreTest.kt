package app.vpod.console.data

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/**
 * Проверка защищённого хранилища паролей (раздел 10, З.1, З.5) на устройстве:
 * файл vpod_secure, мастер-ключ vpod_master_key в AndroidKeyStore,
 * пароль не хранится открытым текстом.
 */
@RunWith(AndroidJUnit4::class)
class SecureStoreTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val hostKey = "secure-test.local:443"
    private val secret = "Vpod-Secure-Test-123!"
    private lateinit var store: SecureStore

    @Before
    fun setUp() {
        store = SecureStore(ctx)
        store.deletePassword(hostKey)
    }

    @After
    fun tearDown() {
        store.deletePassword(hostKey)
    }

    @Test
    fun saveReadDeletePassword() {
        assertTrue("хранилище должно открываться", store.available)
        assertNull(store.password(hostKey))
        assertFalse(store.hasPassword(hostKey))

        assertTrue(store.savePassword(hostKey, secret))
        assertEquals(secret, store.password(hostKey))
        assertTrue(store.hasPassword(hostKey))

        assertTrue(store.deletePassword(hostKey))
        assertNull(store.password(hostKey))
        assertFalse(store.hasPassword(hostKey))
    }

    @Test
    fun masterKeyAliasHasVpodPrefixInAndroidKeyStore() {
        // Открытие хранилища создаёт мастер-ключ в AndroidKeyStore.
        SecureStore(ctx).password(hostKey)
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertTrue(ks.containsAlias(SecureStore.MASTER_KEY_ALIAS))
        assertTrue(SecureStore.MASTER_KEY_ALIAS.startsWith("vpod_"))
    }

    @Test
    fun passwordIsNotStoredInPlainText() {
        assertTrue(store.savePassword(hostKey, secret))
        val prefsFile = File(File(ctx.applicationInfo.dataDir, "shared_prefs"), SecureStore.FILE_NAME + ".xml")
        assertTrue("файл ${SecureStore.FILE_NAME}.xml должен существовать", prefsFile.exists())
        val xml = prefsFile.readText()
        assertFalse("пароль не должен лежать открытым текстом", xml.contains(secret))
        // EncryptedSharedPreferences шифрует и значения, и имена ключей (AES256-SIV/GCM):
        // в XML нет ни пароля, ни открытого имени pwd_<hostKey>.
        assertTrue("значение должно быть сохранено", xml.contains("<string name="))
        assertFalse("имена ключей тоже зашифрованы", xml.contains(SecureStore.pwdKey(hostKey)))
    }
}
