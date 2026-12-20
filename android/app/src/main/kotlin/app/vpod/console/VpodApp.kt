package app.vpod.console

import android.app.Application
import app.vpod.console.core.VpodCore
import app.vpod.console.work.VpodNotifications
import app.vpod.console.work.VpodWorkScheduler

class VpodApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Инициализация Go-ядра (Mobile.init) один раз при старте процесса.
        // sessionDir позволяет переиспользовать SOAP-сессию после перезапуска процесса.
        runCatching { VpodCore.init(filesDir.absolutePath) }
        // Канал уведомлений foreground-сервиса мониторинга (этап 4).
        runCatching { VpodNotifications.ensureChannel(this) }
        // Периодическая фоновая работа: опрос (с восстановлением сессии из
        // сохранённого пароля), даунсэмплинг, ретеншен, предохранитель размера БД —
        // раз в 15 минут (Е.4, Е.5).
        runCatching { VpodWorkScheduler.schedule(this) }
    }
}
