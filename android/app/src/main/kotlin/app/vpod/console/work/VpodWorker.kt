package app.vpod.console.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.vpod.console.data.MonitorRepository
import app.vpod.console.data.PollingEngine
import app.vpod.console.data.RetentionConfig
import app.vpod.console.data.SecureStore
import app.vpod.console.data.SettingsStore
import java.util.concurrent.TimeUnit

/**
 * Периодическая фоновая работа (Е.4, Е.5): раз в 15 минут.
 *
 * 1. Инкрементальный опрос всех включённых хостов (enabled=1) через
 *    [PollingEngine]: если сессии в Go-ядре нет, она восстанавливается из
 *    сохранённого пароля (vpod_secure); хосты без сохранённого пароля и с
 *    активным backoff пропускаются. Инвентарь — раз в 5 минут (Collector).
 * 2. Даунсэмплинг 5m/1h.
 * 3. Ретеншен по настройкам (батчами по 5000 + incremental_vacuum).
 * 4. Предохранитель размера БД (по умолчанию 300 МБ).
 */
class VpodWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val repo = MonitorRepository.create(ctx)
        val settings = runCatching { SettingsStore(ctx).load() }.getOrNull()
        val retention = settings?.retention ?: RetentionConfig()
        val engine = PollingEngine(repo, SecureStore(ctx))
        val started = System.currentTimeMillis()

        val hosts = runCatching { repo.listHosts() }.getOrDefault(emptyList())
            .filter { it.enabled != 0 }
        for (host in hosts) {
            val state = runCatching { repo.getPollState(host.id) }.getOrNull()
            if ((state?.backoffUntil ?: 0L) > started) continue
            // Фон: базовый опрос (без 20-секундного быстрого режима).
            runCatching { engine.poll(host.id, fast = false) }
            // Этап 8: локальная оценка алертов и уведомления о новых срабатываниях.
            runCatching { AlertNotifier.process(ctx, host.id) }
        }

        val now = System.currentTimeMillis()
        runCatching { repo.downsample(now) }
        runCatching { repo.applyRetention(now, retention) }
        runCatching { repo.enforceSizeLimit(now, retention.dbSizeLimitBytes) }
        return Result.success()
    }
}

/** Планировщик периодической работы: единственная задача vpod-maintenance, период 15 минут. */
object VpodWorkScheduler {
    const val WORK_NAME = "vpod-maintenance"
    const val PERIOD_MINUTES = 15L

    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<VpodWorker>(PERIOD_MINUTES, TimeUnit.MINUTES)
            .setInitialDelay(PERIOD_MINUTES, TimeUnit.MINUTES)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** Внеочередной разовый запуск фонового опроса (debug-проверка/ручной триггер). */
    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<VpodWorker>().build()
        WorkManager.getInstance(context.applicationContext).enqueue(request)
    }
}
