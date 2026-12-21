package app.vpod.console.work

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.vpod.console.R
import app.vpod.console.data.MonitorPolicy
import app.vpod.console.data.MonitorRepository
import app.vpod.console.data.PollingEngine
import app.vpod.console.data.SecureStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground-сервис мониторинга открытого экрана хоста (Е.4).
 *
 * Пока экран хоста открыт (Activity на переднем плане):
 * - базовый опрос каждые pollIntervalSec (по умолчанию 60 с): perf всех
 *   ключевых счётчиков, инкрементальные события, инвентарь раз в 5 минут;
 * - быстрый опрос каждые 20 с: только cpu/mem/net.usage.average
 *   (Collector.collectFast), пока с последнего полного опроса прошло < 60 с.
 *
 * Сервис останавливается при onStop Activity (экран свёрнут/закрыт); в фоне
 * опрос выполняет VpodWorker (WorkManager, раз в 15 минут). Состояние сессии
 * восстанавливается PollingEngine из сохранённого пароля (vpod_secure).
 */
class PollingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private var hostId: String = ""
    private var lastText: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val id = intent?.getStringExtra(EXTRA_HOST_ID)?.trim().orEmpty()
        if (id.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val changed = id != hostId || job?.isActive != true
        hostId = id
        VpodNotifications.ensureChannel(this)
        val notification = VpodNotifications.monitoring(this, getString(R.string.notif_monitoring_starting))
        val started = runCatching {
            ServiceCompat.startForeground(
                this,
                VpodNotifications.NOTIF_ID_MONITORING,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        }.isSuccess
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (changed) {
            lastText = ""
            job?.cancel()
            job = scope.launch { loop() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        if (_connectingHostId.value == hostId) _connectingHostId.value = null
        job?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    /** Android 15+: исчерпан лимит времени dataSync FGS — корректно останавливаемся. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    private suspend fun loop() {
        val repo = MonitorRepository.create(this)
        val engine = PollingEngine(repo, SecureStore(this))
        var lastFullAt = 0L
        try {
            while (scope.isActive) {
                val now = System.currentTimeMillis()
                val host = runCatching { repo.getHost(hostId) }.getOrNull()
                if (host == null || host.enabled == 0) break
                val poll = runCatching { repo.getPollState(hostId) }.getOrNull()
                val backoff = poll?.backoffUntil ?: 0L
                if (now >= backoff) {
                    val intervalMs = host.pollIntervalSec.coerceAtLeast(10) * 1000L
                    val fast = lastFullAt > 0L && now - lastFullAt < intervalMs
                    // Первый цикл после запуска сервиса — это подключение к ESXi
                    // и первичный сбор данных; UI показывает «Connecting to ESXi…».
                    val first = lastFullAt == 0L
                    if (first) _connectingHostId.value = hostId
                    val outcome = runCatching { engine.poll(hostId, fast = fast) }.getOrNull()
                    if (first) _connectingHostId.value = null
                    // Этап 8: локальная оценка алертов после каждого опроса (включая
                    // неуспешный — для правила «Host unreachable»).
                    runCatching { AlertNotifier.process(this, hostId) }
                    if (!fast) lastFullAt = System.currentTimeMillis()
                    if (outcome != null) {
                        val text = if (outcome.ok) {
                            getString(R.string.notif_monitoring_ok, timeText(outcome.collectedAtMs))
                        } else {
                            getString(
                                R.string.notif_monitoring_error,
                                outcome.errorCode ?: "—",
                                timeText(outcome.collectedAtMs),
                            )
                        }
                        if (text != lastText) {
                            lastText = text
                            runCatching { VpodNotifications.notifyMonitoring(this, text) }
                        }
                    }
                }
                delay(MonitorPolicy.fastTickIntervalMs())
            }
        } finally {
            if (_connectingHostId.value == hostId) _connectingHostId.value = null
        }
        stopSelf()
    }

    private fun timeText(ts: Long): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(ts))

    companion object {
        const val ACTION_STOP = "app.vpod.console.action.STOP_POLLING"
        const val EXTRA_HOST_ID = "hostId"

        /** Статус сервиса в процессе приложения (для индикатора в UI). */
        @Volatile
        var running: Boolean = false
            private set

        private val _connectingHostId = MutableStateFlow<String?>(null)

        /**
         * Хост, для которого сервис сейчас подключается к ESXi и выполняет
         * первый (полный) опрос. UI показывает для него анимацию подключения.
         */
        val connectingHostId: StateFlow<String?> = _connectingHostId.asStateFlow()

        fun start(context: Context, hostId: String) {
            val app = context.applicationContext
            val intent = Intent(app, PollingService::class.java).putExtra(EXTRA_HOST_ID, hostId)
            runCatching { ContextCompat.startForegroundService(app, intent) }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching { app.stopService(Intent(app, PollingService::class.java)) }
            running = false
        }
    }
}
