package app.vpod.console.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.vpod.console.BuildConfig
import app.vpod.console.R
import app.vpod.console.core.AppError
import app.vpod.console.core.ConnectArgs
import app.vpod.console.core.ConnectResultDto
import app.vpod.console.core.CoreCallResult
import app.vpod.console.core.CoreEnvelope
import app.vpod.console.core.CoreVersionInfo
import app.vpod.console.core.ErrorCode
import app.vpod.console.core.HostArgs
import app.vpod.console.core.HostSummaryDto
import app.vpod.console.core.ProbeArgs
import app.vpod.console.core.SshExecDto
import app.vpod.console.core.SshStatusDto
import app.vpod.console.core.TaskResultDto
import app.vpod.console.core.TlsModeDto
import app.vpod.console.core.VmManageConfigDto
import app.vpod.console.core.VmLogsDto
import app.vpod.console.core.VmScreenshotDto
import app.vpod.console.core.TlsProbeInfo
import app.vpod.console.core.VpodCore
import app.vpod.console.data.AlertEngine
import app.vpod.console.data.AlertFormat
import app.vpod.console.data.AlertMath
import app.vpod.console.data.AppSettings
import app.vpod.console.data.Collector
import app.vpod.console.data.DbSummary
import app.vpod.console.data.DebugStats
import app.vpod.console.data.EntityTypes
import app.vpod.console.data.ManageMath
import app.vpod.console.data.ManageRepository
import app.vpod.console.data.MonitorPolicy
import app.vpod.console.data.MonitorRepository
import app.vpod.console.data.NetworkMonitor
import app.vpod.console.data.PollingEngine
import app.vpod.console.data.SecureStore
import app.vpod.console.data.SeriesQueryResult
import app.vpod.console.data.ServiceListParser
import app.vpod.console.data.SettingsStore
import app.vpod.console.data.db.AlertEventEntity
import app.vpod.console.data.db.AppDatabase
import app.vpod.console.data.db.HostEntity
import app.vpod.console.work.AlertNotifier
import app.vpod.console.work.PollingService
import app.vpod.console.work.VpodWorkScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

data class CallStatus(
    val method: String,
    val ok: Boolean,
    val durationMs: Long,
    val bytes: Int,
    val warnings: Int = 0,
    val errorCode: String? = null,
)

data class ProbeUiState(
    val info: TlsProbeInfo,
    val hostKey: String,
    val savedPin: String?,
) {
    val normalizedSha: String get() = SettingsStore.normalizePin(info.sha256)
    val matchesSaved: Boolean get() = savedPin != null && savedPin.equals(normalizedSha, ignoreCase = true)
    val changed: Boolean get() = savedPin != null && !matchesSaved
}

data class AboutInfo(
    val versionName: String,
    val versionCode: Long,
    val certSha256: String,
    val coreVersion: String,
    val govmomi: String,
    val goVersion: String,
)

/** Диалог редактирования подключения к хосту (главный экран, этап 15). */
data class EditHostUi(
    val hostId: String,
    val originalHostKey: String,
    val alias: String,
    val url: String,
    val user: String,
    val password: String,
    val passwordVisible: Boolean = false,
    val rememberPassword: Boolean = true,
    val legacyTls: Boolean = false,
    val accentColor: Int = AccentPalette.NONE,
    val busy: Boolean = false,
    val error: AppError? = null,
)

/** Результат проверки подключения — показывается всплывающим окном (мастер добавления). */
data class ConnectTestUi(
    val ok: Boolean,
    val info: ConnectResultDto? = null,
    val error: AppError? = null,
    val hostId: String? = null,
)

/** Состояние проверки обновлений (экран «О программе»). */
data class UpdateUi(
    val checking: Boolean = false,
    val availableVersion: String = "",
    val notes: String = "",
    val releaseUrl: String = "",
    val message: String = "",
    val error: String = "",
)

/** Пункт раздела Donate на экране «О программе» (адреса как в Y-Node). */
data class DonationUi(val name: String, val address: String, val iconRes: Int = 0)

/** Проверка выборки графика для отладочного экрана (1 ч и 24 ч). */
data class SeriesCheck(
    val metricKey: String,
    val resolution: String,
    val points: Int,
    val rawPoints: Int,
    val hasGaps: Boolean,
    val avg: Double?,
    val min: Double?,
    val max: Double?,
)

data class DebugUiState(
    val stats: DebugStats,
    val series1h: SeriesCheck?,
    val series24h: SeriesCheck?,
    val checkedAt: Long,
)

data class MainUiState(
    val url: String = SettingsStore.DEFAULT_URL,
    val user: String = "root",
    val password: String = "",
    // Этап 4: показ пароля и опция сохранения в vpod_secure (Android Keystore).
    val passwordVisible: Boolean = false,
    val rememberPassword: Boolean = false,
    val legacyTls: Boolean = false,
    val busy: Boolean = false,
    val statuses: List<CallStatus> = emptyList(),
    val error: AppError? = null,
    val infoMessage: String? = null,
    val connected: Boolean = false,
    val connectionInfo: ConnectResultDto? = null,
    val probe: ProbeUiState? = null,
    val pendingConnect: Boolean = false,
    val resultJson: String? = null,
    val about: AboutInfo? = null,
    // Этап 3: хранилище, сводка из Room, настройки, отладка.
    val hostId: String? = null,
    val summary: DbSummary? = null,
    val settings: AppSettings = AppSettings(
        url = SettingsStore.DEFAULT_URL,
        user = "root",
        legacyTls = false,
        pinSha256 = null,
    ),
    val showSettings: Boolean = false,
    val showDebug: Boolean = false,
    val debug: DebugUiState? = null,
    // Этап 4: офлайн-режим и фоновый мониторинг открытого экрана.
    val online: Boolean = true,
    val pollingActive: Boolean = false,
    // Этап 5: тема, список хостов, дашборд, навигация и удаление хоста.
    val themeMode: String = THEME_SYSTEM,
    val dynamicColor: Boolean = true,
    val hosts: List<HostCardUi> = emptyList(),
    val hostsRefreshing: Boolean = false,
    val dashboard: DashboardUi? = null,
    val navigateToDashboard: String? = null,
    val pendingDeleteHost: HostCardUi? = null,
    // Этап 6: графики и история поверх Room (1 ч / 24 ч / 7 дн / 30 дн).
    val graph: GraphUi? = null,
    // Этап 7: карточка ВМ, события и задачи, датчики оборудования.
    val vmDetail: VmDetailUi? = null,
    val events: EventsUi? = null,
    val sensors: SensorsUi? = null,
    // Этап 8: локальные алерты и уведомления.
    val alerts: AlertsUi? = null,
    // Этапы 10–13: управление ВМ (питание, снапшоты, конфигурация, экран/логи).
    val vmManage: VmManageUi? = null,
    // Этап 14: управление хостом и SSH-канал.
    val hostManage: HostManageUi? = null,
    // Этап 15: мастер добавления (имя и цвет карточки), редактирование подключения,
    // всплывающее окно проверки подключения, экран «О программе».
    val addAlias: String = "",
    val addAccentColor: Int = AccentPalette.NONE,
    val editHost: EditHostUi? = null,
    val connectTest: ConnectTestUi? = null,
    val showAboutScreen: Boolean = false,
    val update: UpdateUi = UpdateUi(),
    val updateCheckEnabled: Boolean = false,
    // Хосты, для которых сейчас идёт подключение к ESXi (восстановление сессии
    // или первый опрос после подключения) — UI показывает анимацию.
    val connectingHosts: Set<String> = emptySet(),
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SettingsStore(app)
    private val secure: SecureStore by lazy { SecureStore(app) }
    private val repo: MonitorRepository by lazy { MonitorRepository.create(app) }
    private val collector: Collector by lazy { Collector(repo) }
    private val engine: PollingEngine by lazy { PollingEngine(repo, secure) }
    private val manage: ManageRepository by lazy { ManageRepository.create(app) }
    private var screenshotJob: Job? = null
    private val network: NetworkMonitor = NetworkMonitor(app)
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
        explicitNulls = false
    }
    private var summaryTicker: Job? = null
    private var screenVisible = false
    private var restoring = false
    // Хост, для которого ViewModel сейчас восстанавливает сессию (session.connect).
    private var sessionConnectingHostId: String? = null
    // Мастер добавления: после успешного подключения перейти на дашборд.
    private var navigateAfterConnect = false
    // Редактирование подключения: сохранение после подтверждения нового сертификата (TOFU).
    private var pendingEditSave: EditHostUi? = null

    var state by mutableStateOf(MainUiState())
        private set

    init {
        network.start()
        viewModelScope.launch {
            network.online.collect { online ->
                val wasOffline = !state.online
                if (state.online != online) state = state.copy(online = online)
                if (online && wasOffline) onNetworkRestored()
            }
        }
        // Подключение/первый опрос, который выполняет PollingService: показываем
        // анимацию «Connecting to ESXi…» и обновляем экраны после его завершения.
        viewModelScope.launch {
            var prevService: String? = null
            PollingService.connectingHostId.collect { id ->
                if (id == prevService) return@collect
                prevService = id
                updateConnecting()
                if (id == null && state.connectingHosts.isEmpty()) {
                    loadHosts()
                    val dashId = state.dashboard?.hostId
                    if (dashId != null) {
                        refreshSummary(dashId)
                        loadDashboard(dashId)
                    }
                    state.vmDetail?.takeIf { it.found }?.let { loadVmDetail(it.hostId, it.morId) }
                }
            }
        }
        viewModelScope.launch {
            val s = runCatching { store.load() }.getOrNull()
            if (s != null) {
                state = state.copy(
                    url = s.url,
                    user = s.user,
                    legacyTls = s.legacyTls,
                    settings = s,
                    themeMode = s.themeMode,
                    dynamicColor = s.dynamicColor,
                    updateCheckEnabled = s.updateCheckEnabled,
                )
            }
            // Сохранённый пароль для текущего адреса (если пользователь его сохранял).
            loadSavedPassword(state.url)
            // Е.8: экран из Room мгновенно — при старте показываем последний хост из БД
            // (работает и без сети/сессии, данные могут быть помечены как устаревшие).
            val lastHost = runCatching {
                repo.listHosts().maxByOrNull { it.lastConnectedAt ?: it.createdAt }
            }.getOrNull()
            if (lastHost != null) {
                state = state.copy(hostId = lastHost.id)
                refreshSummary(lastHost.id)
                // После перезапуска процесса сессия Go-ядра потеряна: если пароль
                // сохранён — восстанавливаем сессию автоматически (Е.8, этап 4).
                if (lastHost.enabled != 0 && state.online) restoreSessionOnStart(lastHost)
            }
            // Этап 5: список хостов для стартового экрана (только Room).
            loadHosts()
            // Автоматическая проверка обновлений при запуске (если включена в About).
            if (s?.updateCheckEnabled == true) checkForUpdates(auto = true)
        }
        startSummaryTicker()
    }

    override fun onCleared() {
        network.stop()
        super.onCleared()
    }

    /**
     * Сводка из Room обновляется каждые 5 с даже без сети: экран мгновенно
     * показывает сохранённые данные, а флаг «данные устарели» (3× интервал)
     * пересчитывается от текущего времени (Е.8). Здесь же — статус сервиса.
     */
    private fun startSummaryTicker() {
        if (summaryTicker?.isActive == true) return
        summaryTicker = viewModelScope.launch {
            while (isActive) {
                delay(5_000L)
                val active = PollingService.running
                if (state.pollingActive != active) state = state.copy(pollingActive = active)
                // Список хостов, дашборд, график, ВМ, события и датчики читаются
                // только из Room (без сети).
                loadHosts()
                if (state.graph?.found == true) loadGraph()
                state.vmDetail?.takeIf { it.found && it.hostId == state.hostId }?.let {
                    loadVmDetail(it.hostId, it.morId)
                }
                state.events?.takeIf { it.found && it.hostId == state.hostId }?.let {
                    loadEvents(it.hostId)
                }
                state.sensors?.takeIf { it.found && it.hostId == state.hostId }?.let {
                    loadSensors(it.hostId)
                }
                state.alerts?.takeIf { it.found && it.hostId == state.hostId }?.let {
                    loadAlerts(it.hostId, evaluate = false)
                }
                state.vmManage?.takeIf { it.found && it.hostId == state.hostId }?.let {
                    syncVmManageFromRoom(it)
                }
                val id = state.hostId ?: continue
                refreshSummary(id)
                if (state.dashboard?.hostId == id) loadDashboard(id)
            }
        }
    }

    // ------------------------------------------- этап 5: хосты и дашборд

    /**
     * Синхронизация флагов «идёт подключение» с UI-моделями: ViewModel
     * (восстановление сессии) и PollingService (первый опрос после запуска).
     */
    private fun updateConnecting() {
        val ids = buildSet {
            sessionConnectingHostId?.let { add(it) }
            PollingService.connectingHostId.value?.let { add(it) }
        }
        if (state.connectingHosts == ids) return
        state = state.copy(
            connectingHosts = ids,
            hosts = state.hosts.map { it.copy(connecting = it.hostId in ids) },
            dashboard = state.dashboard?.let { it.copy(connecting = it.hostId in ids) },
            vmDetail = state.vmDetail?.let { it.copy(connecting = it.hostId in ids) },
        )
    }

    /** Карточки хостов из Room (лёгкие запросы, вызывается тикером и после действий). */
    private suspend fun loadHosts() {
        val list = runCatching { repo.hostOverviews() }.getOrElse { e ->
            // Ошибка чтения БД не должна теряться молча (например, сбой миграции схемы).
            state = state.copy(error = AppError.Internal(e.message ?: "failed to load hosts"))
            return
        }
        val connectedId = state.hostId?.takeIf { state.connected }
        // Живость сессии в Go-ядре (без сети): после Disconnect сессия удалена,
        // поэтому карточка и дашборд показывают статус «Disconnected», а не «Online».
        val connectedIds = list.map { o ->
            val id = o.host.id
            if (connectedId == id) {
                id to true
            } else {
                id to runCatching {
                    val res = VpodCore.call("session.status", JsonObject(emptyMap()), hostId = id, timeoutSec = 10)
                    (res.data["connected"] as? JsonPrimitive)?.booleanOrNull == true
                }.getOrDefault(false)
            }
        }.toMap()
        state = state.copy(
            hosts = list.map { o ->
                DashboardMath.toHostCardUi(
                    o,
                    connected = connectedIds[o.host.id] == true,
                    connecting = o.host.id in state.connectingHosts,
                )
            },
        )
    }

    /** Экран «Хосты» показан: перечитать список из Room. */
    fun onHostsScreenShown() {
        viewModelScope.launch { loadHosts() }
    }

    /** Мастер добавления: адрес «https://», legacy TLS и сохранение пароля включены. */
    fun openAddHost() {
        state = state.copy(
            url = getApplication<Application>().getString(R.string.host_default_url),
            user = "root",
            password = "",
            passwordVisible = false,
            rememberPassword = true,
            legacyTls = true,
            addAlias = "",
            addAccentColor = AccentPalette.NONE,
            error = null,
            infoMessage = null,
            connectionInfo = null,
            connectTest = null,
            probe = null,
            pendingConnect = false,
        )
    }

    fun setAddAlias(value: String) {
        state = state.copy(addAlias = value)
    }

    fun setAddAccentColor(index: Int) {
        state = state.copy(addAccentColor = index)
    }

    // --------------------------------- этап 15: редактирование подключения

    /** Открытие диалога редактирования подключения к хосту с карточки главного экрана. */
    fun openEditHost(host: HostCardUi) {
        viewModelScope.launch {
            val entity = runCatching { repo.getHost(host.hostId) }.getOrNull() ?: return@launch
            val hostKey = SettingsStore.hostKeyOf(entity.url)
            val saved = runCatching { secure.password(hostKey) }.getOrNull().orEmpty()
            state = state.copy(
                editHost = EditHostUi(
                    hostId = entity.id,
                    originalHostKey = hostKey,
                    alias = entity.alias,
                    url = entity.url,
                    user = entity.user.ifBlank { "root" },
                    password = saved,
                    rememberPassword = true,
                    legacyTls = entity.tlsMode == "legacy",
                    accentColor = entity.accentColor,
                ),
                error = null,
                infoMessage = null,
            )
        }
    }

    fun closeEditHost() {
        pendingEditSave = null
        state = state.copy(editHost = null)
    }

    private fun updateEdit(block: (EditHostUi) -> EditHostUi) {
        val e = state.editHost ?: return
        state = state.copy(editHost = block(e))
    }

    fun editHostSetAlias(value: String) = updateEdit { it.copy(alias = value) }
    fun editHostSetUrl(value: String) = updateEdit { it.copy(url = value) }
    fun editHostSetUser(value: String) = updateEdit { it.copy(user = value) }
    fun editHostSetPassword(value: String) = updateEdit { it.copy(password = value) }
    fun editHostTogglePassword() = updateEdit { it.copy(passwordVisible = !it.passwordVisible) }
    fun editHostSetRemember(value: Boolean) = updateEdit { it.copy(rememberPassword = value) }
    fun editHostSetLegacy(value: Boolean) = updateEdit { it.copy(legacyTls = value) }
    fun editHostSetAccent(index: Int) = updateEdit { it.copy(accentColor = index) }

    /**
     * Сохранение изменений подключения. Если адрес (host:port) изменился,
     * сначала проверяется сертификат нового адреса (TOFU-диалог), затем
     * сохранение продолжается после подтверждения.
     */
    fun saveEditHost() {
        val e = state.editHost ?: return
        if (e.busy) return
        val url = e.url.trim()
        val user = e.user.trim()
        if (url.isBlank() || url == "https://" || url == "http://") {
            updateEdit { it.copy(error = AppError.Internal("enter host address")) }
            return
        }
        if (user.isBlank()) {
            updateEdit { it.copy(error = AppError.Internal("enter user name")) }
            return
        }
        val newKey = SettingsStore.hostKeyOf(url)
        if (newKey != e.originalHostKey) {
            viewModelScope.launch {
                updateEdit { it.copy(busy = true, error = null) }
                try {
                    val res = runCall("tls.probe", argsOf(ProbeArgs(url, legacy = e.legacyTls)), timeoutSec = 30)
                    if (res == null) {
                        val err = state.error
                        state = state.copy(editHost = state.editHost?.copy(busy = false, error = err), error = null)
                        return@launch
                    }
                    val info = CoreEnvelope.json.decodeFromJsonElement<TlsProbeInfo>(res.data)
                    val saved = store.pinFor(newKey)
                    pendingEditSave = state.editHost
                    state = state.copy(
                        editHost = state.editHost?.copy(busy = false),
                        probe = ProbeUiState(info, newKey, saved),
                        pendingConnect = false,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    state = state.copy(
                        editHost = state.editHost?.copy(busy = false, error = AppError.Internal(e.message ?: "probe failed")),
                    )
                }
            }
        } else {
            viewModelScope.launch {
                updateEdit { it.copy(busy = true, error = null) }
                applyEditHost(e, pin = null, hostKey = newKey)
            }
        }
    }

    /** Применение сохранения редактирования (после TOFU-подтверждения при смене адреса). */
    private suspend fun applyEditHost(e: EditHostUi, pin: String?, hostKey: String) {
        try {
            val oldKey = e.originalHostKey
            val existing = runCatching { repo.getHost(e.hostId) }.getOrNull()
            val mode = if (e.legacyTls) "legacy" else "tofu"
            val finalPin = when {
                pin != null -> pin
                hostKey == oldKey -> existing?.pinSha256
                else -> null
            }
            val oldSavedPassword = runCatching { secure.password(oldKey) }.getOrNull()
            val connectionChanged = existing == null ||
                existing.url.trim() != e.url.trim() ||
                existing.user.trim() != e.user.trim() ||
                existing.tlsMode != mode ||
                existing.pinSha256 != finalPin ||
                (e.rememberPassword && e.password.isNotEmpty() && e.password != oldSavedPassword)
            repo.updateHostConnection(
                hostId = e.hostId,
                url = e.url,
                user = e.user,
                tlsMode = mode,
                pinSha256 = finalPin,
                alias = e.alias,
                accentColor = e.accentColor,
            )
            // Пароль — только в vpod_secure; при смене адреса ключ переезжает.
            if (e.rememberPassword && e.password.isNotEmpty()) {
                runCatching { secure.savePassword(hostKey, e.password) }
                if (oldKey != hostKey) runCatching { secure.deletePassword(oldKey) }
            } else if (!e.rememberPassword) {
                runCatching { secure.deletePassword(oldKey) }
                if (oldKey != hostKey) runCatching { secure.deletePassword(hostKey) }
            } else if (oldKey != hostKey) {
                runCatching { secure.deletePassword(oldKey) }
            }
            if (state.hostId == e.hostId && connectionChanged) {
                // Параметры подключения изменились — текущую сессию закрываем.
                stopPollingService()
                runCatching { VpodCore.call("session.disconnect", argsOf(HostArgs(e.hostId)), hostId = e.hostId, timeoutSec = 30) }
                state = state.copy(connected = false, connectionInfo = null)
                refreshSummary(e.hostId)
                if (state.dashboard?.hostId == e.hostId) loadDashboard(e.hostId)
            }
            state = state.copy(
                editHost = null,
                infoMessage = getApplication<Application>().getString(R.string.edit_host_saved),
            )
            loadHosts()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            state = state.copy(
                editHost = state.editHost?.copy(busy = false, error = AppError.Internal(e.message ?: "save failed")),
            )
        }
    }

    /** Отключение хоста с главного экрана (иконка между редактированием и удалением). */
    fun disconnectHost(hostId: String) {
        if (state.busy) return
        viewModelScope.launch {
            state = state.copy(busy = true, error = null)
            try {
                if (state.hostId == hostId) {
                    stopPollingService()
                    runCall("session.disconnect", argsOf(HostArgs(hostId)), hostId, 30)
                    state = state.copy(
                        connected = false,
                        connectionInfo = null,
                        infoMessage = getApplication<Application>().getString(R.string.host_disconnected),
                    )
                    refreshSummary(hostId)
                    if (state.dashboard?.hostId == hostId) loadDashboard(hostId)
                } else {
                    runCatching {
                        VpodCore.call("session.disconnect", argsOf(HostArgs(hostId)), hostId = hostId, timeoutSec = 30)
                    }
                    state = state.copy(infoMessage = getApplication<Application>().getString(R.string.host_disconnected))
                }
                loadHosts()
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    /** Перетаскивание карточек: локальная перестановка списка (без сети). */
    fun moveHost(from: Int, to: Int) {
        val list = state.hosts.toMutableList()
        if (from !in list.indices || to !in list.indices || from == to) return
        val item = list.removeAt(from)
        list.add(to, item)
        state = state.copy(hosts = list)
        // Сохраняем сразу: фоновый тикер не должен вернуть прежний порядок во время drag.
        saveHostOrder()
    }

    /** Сохранение нового порядка карточек в Room (после отпускания пальца). */
    fun saveHostOrder() {
        val ids = state.hosts.map { it.hostId }
        if (ids.isEmpty()) return
        viewModelScope.launch { runCatching { repo.saveHostOrder(ids) } }
    }

    /**
     * Pull-to-refresh на списке хостов (Е.4: инвентарь по pull-to-refresh):
     * для хостов с сохранённым паролем или активной сессией — принудительный
     * инвентарный опрос через PollingEngine, затем перечитать Room.
     */
    fun refreshHosts() {
        if (state.hostsRefreshing) return
        viewModelScope.launch {
            state = state.copy(hostsRefreshing = true)
            try {
                val hosts = runCatching { repo.listHosts() }.getOrDefault(emptyList())
                if (state.online) {
                    for (h in hosts) {
                        if (h.enabled == 0) continue
                        val hasPwd = runCatching {
                            secure.hasPassword(SettingsStore.hostKeyOf(h.url))
                        }.getOrDefault(false)
                        val connected = state.connected && state.hostId == h.id
                        if (!hasPwd && !connected) continue
                        runCatching { engine.poll(h.id, fast = false, forceInventory = true) }
                    }
                }
                loadHosts()
                val id = state.hostId
                if (id != null && state.dashboard?.hostId == id) {
                    refreshSummary(id)
                    loadDashboard(id)
                }
            } finally {
                state = state.copy(hostsRefreshing = false)
            }
        }
    }

    /** Дашборд хоста из Room (сеть не используется). */
    private suspend fun loadDashboard(hostId: String) {
        val data = runCatching { repo.hostDashboard(hostId) }.getOrElse { e ->
            // Ошибка чтения БД показывается пользователю, а не оставляет экран на спиннере.
            state = state.copy(error = AppError.Internal(e.message ?: "failed to load dashboard"))
            return
        }
        val summary = runCatching { repo.summary(hostId) }.getOrNull()
        val prev = state.dashboard?.takeIf { it.hostId == hostId }
        val ui = DashboardMath.toDashboardUi(
            data = data,
            hostId = hostId,
            connected = state.connected && state.hostId == hostId,
            pollingActive = state.pollingActive,
            summary = summary,
            vmQuery = prev?.vmQuery ?: "",
            vmFilter = prev?.vmFilter ?: VmFilter.ALL,
            refreshing = prev?.refreshing ?: false,
            connecting = hostId in state.connectingHosts,
        )
        state = state.copy(dashboard = ui, summary = summary)
    }

    /**
     * Открытие дашборда хоста: хост становится активным; если сохранён пароль
     * и есть сеть — сессия восстанавливается (PollingEngine), экран — из Room.
     */
    fun openDashboard(hostId: String) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            if (state.hostId != hostId) {
                // Сессия прежнего хоста остаётся в реестре Go-ядра; UI-состояние
                // подключения относится к выбранному хосту.
                state = state.copy(
                    hostId = hostId,
                    connected = false,
                    connectionInfo = null,
                    summary = null,
                    dashboard = null,
                    vmDetail = null,
                    events = null,
                    sensors = null,
                    alerts = null,
                    vmManage = null,
                    hostManage = null,
                )
            }
            refreshSummary(hostId)
            loadDashboard(hostId)
            if (host != null && host.enabled != 0 && state.online) {
                val hasPwd = runCatching {
                    secure.hasPassword(SettingsStore.hostKeyOf(host.url))
                }.getOrDefault(false)
                if (hasPwd) {
                    restoreSessionOnStart(host)
                    loadDashboard(hostId)
                }
            }
            if (screenVisible && state.connected && state.hostId == hostId) startPollingService(hostId)
        }
    }

    /** Pull-to-refresh на дашборде: принудительный инвентарь + перечитать Room. */
    fun refreshDashboard() {
        val hostId = state.hostId ?: return
        if (state.dashboard?.refreshing == true) return
        viewModelScope.launch {
            state = state.copy(dashboard = state.dashboard?.copy(refreshing = true))
            try {
                if (state.online) {
                    runCatching { engine.poll(hostId, fast = false, forceInventory = true) }
                }
                refreshSummary(hostId)
                loadDashboard(hostId)
                loadHosts()
            } finally {
                state = state.copy(dashboard = state.dashboard?.copy(refreshing = false))
            }
        }
    }

    /** Поиск по списку ВМ на дашборде (фильтрация — в DashboardMath.filterVms). */
    fun setVmQuery(query: String) {
        val d = state.dashboard ?: return
        state = state.copy(dashboard = d.copy(vmQuery = query))
    }

    /** Фильтр по состоянию питания ВМ. */
    fun setVmFilter(filter: VmFilter) {
        val d = state.dashboard ?: return
        state = state.copy(dashboard = d.copy(vmFilter = filter))
    }

    /** Подтверждение удаления хоста (диалог). */
    fun askDeleteHost(host: HostCardUi) {
        state = state.copy(pendingDeleteHost = host)
    }

    fun cancelDeleteHost() {
        state = state.copy(pendingDeleteHost = null)
    }

    /**
     * Удаление хоста: каскадно все данные в Room, сохранённый пароль в vpod_secure,
     * разрыв сессии в Go-ядре и остановка мониторинга, если хост активный.
     */
    fun deleteHost() {
        val target = state.pendingDeleteHost ?: return
        state = state.copy(pendingDeleteHost = null)
        viewModelScope.launch {
            state = state.copy(busy = true, error = null)
            try {
                val host = runCatching { repo.getHost(target.hostId) }.getOrNull()
                if (state.hostId == target.hostId) {
                    stopPollingService()
                    runCatching {
                        VpodCore.call(
                            "session.disconnect",
                            argsOf(HostArgs(target.hostId)),
                            hostId = target.hostId,
                            timeoutSec = 30,
                        )
                    }
                    state = state.copy(
                        connected = false,
                        connectionInfo = null,
                        hostId = null,
                        summary = null,
                        dashboard = null,
                        vmDetail = null,
                        events = null,
                        sensors = null,
                        alerts = null,
                        vmManage = null,
                        hostManage = null,
                    )
                }
                if (host != null) {
                    runCatching { secure.deletePassword(SettingsStore.hostKeyOf(host.url)) }
                }
                runCatching { repo.deleteHost(target.hostId) }
                if (state.graph?.hostId == target.hostId) state = state.copy(graph = null)
                if (state.vmDetail?.hostId == target.hostId) state = state.copy(vmDetail = null)
                if (state.events?.hostId == target.hostId) state = state.copy(events = null)
                if (state.sensors?.hostId == target.hostId) state = state.copy(sensors = null)
                loadHosts()
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    /** Мастер добавления: «Сохранить и открыть» — подключиться (если нужно) и открыть дашборд. */
    fun saveAndOpen() {
        if (state.connected && state.hostId != null) {
            state = state.copy(navigateToDashboard = state.hostId)
            return
        }
        if (state.busy) return
        navigateAfterConnect = true
        connect()
    }

    /** Кнопка «Открыть дашборд» на мастере после успешной проверки подключения. */
    fun requestOpenDashboard() {
        val id = state.hostId ?: return
        state = state.copy(navigateToDashboard = id)
    }

    /** Навигационное событие обработано (переход на дашборд выполнен). */
    fun consumeNavigateToDashboard() {
        state = state.copy(navigateToDashboard = null)
    }

    /** Выход с мастера/дашборда на список хостов: перечитать карточки. */
    fun onLeaveScreen() {
        stopScreenshotAuto()
        viewModelScope.launch { loadHosts() }
    }

    // ------------------------------------------- этап 6: графики и история

    /**
     * Открытие экрана графиков (маршрут graphs/{hostId}?metric=...&vm=...):
     * список метрик хоста (HostSystem) или ВМ (VirtualMachine) из Room, выбор
     * переданной метрики (или прежней/первой), загрузка серии.
     */
    fun openGraphs(hostId: String, metricKey: String? = null, vmMor: String? = null) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            if (host == null) {
                state = state.copy(graph = GraphUi(hostId = hostId, found = false))
                return@launch
            }
            val isVm = !vmMor.isNullOrBlank()
            val entityType = if (isVm) EntityTypes.VIRTUAL_MACHINE else EntityTypes.HOST_SYSTEM
            val mor = if (isVm) {
                vmMor!!
            } else {
                runCatching { repo.hostSystemMor(hostId) }.getOrNull().orEmpty()
            }
            val defs = runCatching { repo.listMetricDefs(hostId) }.getOrDefault(emptyList())
                .filter { it.entityType == entityType }
            val keys = GraphMath.orderMetricKeys(defs.map { it.metricKey })
            val metrics = keys.map { key ->
                GraphMetricOption(key, defs.firstOrNull { it.metricKey == key }?.unit.orEmpty())
            }
            val prev = state.graph?.takeIf {
                it.hostId == hostId && it.entityType == entityType && it.entityMorId == mor
            }
            val wanted = metricKey?.takeIf { it.isNotBlank() && it in keys }
                ?: prev?.metricKey?.takeIf { it in keys }
                ?: keys.firstOrNull()
                ?: ""
            val range = prev?.range ?: GraphRange.HOUR
            val unit = metrics.firstOrNull { it.key == wanted }?.unit.orEmpty()
            val title = if (isVm) {
                runCatching { repo.vmName(hostId, mor) }.getOrNull()
                    ?: vmMor ?: DashboardMath.hostTitle(host.alias, host.url)
            } else {
                DashboardMath.hostTitle(host.alias, host.url)
            }
            state = state.copy(
                graph = GraphUi(
                    hostId = hostId,
                    entityType = entityType,
                    entityMorId = mor,
                    found = true,
                    title = title,
                    metricKey = wanted,
                    unit = unit,
                    metrics = metrics,
                    range = range,
                    loading = true,
                ),
            )
            loadGraph(preserveSelection = false)
        }
    }

    /**
     * Перезагрузка серии из Room (сеть не используется): выборка по диапазону
     * (raw ≤ 6 ч, 5m ≤ 14 дн, 1h — больше), сегменты с разрывами по пропускам.
     * Тикер вызывает без сброса выделенной точки.
     */
    private suspend fun loadGraph(preserveSelection: Boolean = true) {
        val g = state.graph ?: return
        if (!g.found) return
        val now = System.currentTimeMillis()
        val from = now - g.range.durationMs
        val to = now
        val host = runCatching { repo.getHost(g.hostId) }.getOrNull()
        val mor = g.entityMorId.ifBlank {
            runCatching { repo.hostSystemMor(g.hostId) }.getOrNull().orEmpty()
        }
        if (g.metricKey.isEmpty() || mor.isEmpty()) {
            state = state.copy(
                graph = g.copy(
                    found = host != null,
                    entityMorId = mor,
                    fromMs = from,
                    toMs = to,
                    points = emptyList(),
                    segments = emptyList(),
                    resolution = "",
                    rawPoints = 0,
                    hasGaps = true,
                    loading = false,
                    selectedTs = null,
                    error = null,
                ),
            )
            return
        }
        val res: SeriesQueryResult? = runCatching {
            repo.querySeries(g.hostId, g.entityType, mor, g.metricKey, from, to)
        }.getOrNull()
        val points = res?.points ?: emptyList()
        val resolution = res?.resolution ?: ""
        val segments = GraphMath.segments(points, resolution)
        // Этап 15: «Network» — одна метрика с двумя сериями received/transmitted.
        // Network — одна метрика с двумя сериями received/transmitted для хоста и ВМ.
        val isNetwork = g.metricKey == GraphMath.NETWORK_METRIC_KEY &&
            (g.entityType == EntityTypes.HOST_SYSTEM || g.entityType == EntityTypes.VIRTUAL_MACHINE)
        val rxPoints = if (isNetwork) {
            runCatching { repo.querySeries(g.hostId, g.entityType, mor, "net.received.average", from, to).points }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val txPoints = if (isNetwork) {
            runCatching { repo.querySeries(g.hostId, g.entityType, mor, "net.transmitted.average", from, to).points }
                .getOrDefault(emptyList())
        } else {
            emptyList()
        }
        val selected = if (preserveSelection) g.selectedTs?.takeIf { ts -> points.any { it.ts == ts } } else null
        val title = if (g.entityType == EntityTypes.VIRTUAL_MACHINE) {
            runCatching { repo.vmName(g.hostId, mor) }.getOrNull() ?: g.title
        } else if (host != null) {
            DashboardMath.hostTitle(host.alias, host.url)
        } else {
            g.title
        }
        state = state.copy(
            graph = g.copy(
                entityMorId = mor,
                found = host != null,
                title = title,
                fromMs = from,
                toMs = to,
                points = points,
                segments = segments,
                resolution = resolution,
                rawPoints = res?.rawPoints ?: 0,
                hasGaps = res?.hasGaps ?: true,
                loading = false,
                selectedTs = selected,
                error = null,
                rxPoints = rxPoints,
                txPoints = txPoints,
            ),
        )
    }

    /** Экран графиков показан: перечитать серию из Room. */
    fun onGraphsScreenShown() {
        viewModelScope.launch {
            if (state.graph?.found == true) loadGraph()
        }
    }

    /** Выбор метрики графика (список — metric_def хоста/ВМ из Room). */
    fun selectGraphMetric(metricKey: String) {
        val g = state.graph ?: return
        if (g.metricKey == metricKey) return
        val unit = g.metrics.firstOrNull { it.key == metricKey }?.unit.orEmpty()
        state = state.copy(
            graph = g.copy(
                metricKey = metricKey,
                unit = unit,
                loading = true,
                selectedTs = null,
            ),
        )
        viewModelScope.launch { loadGraph(preserveSelection = false) }
    }

    /** Выбор диапазона 1 ч / 24 ч / 7 дн / 30 дн. */
    fun selectGraphRange(range: GraphRange) {
        val g = state.graph ?: return
        if (g.range == range) return
        state = state.copy(
            graph = g.copy(
                range = range,
                loading = true,
                selectedTs = null,
            ),
        )
        viewModelScope.launch { loadGraph(preserveSelection = false) }
    }

    /** Выделить точку по времени (null — снять выделение). */
    fun selectGraphPoint(ts: Long?) {
        val g = state.graph ?: return
        val next = if (ts == null) null else g.points.firstOrNull { it.ts == ts }?.ts
        if (next != g.selectedTs) state = state.copy(graph = g.copy(selectedTs = next))
    }

    /**
     * Касание или перетаскивание по графику в доле X области построения 0..1:
     * выделяется ближайшая по времени точка (время и значение обновляются сразу).
     */
    fun selectGraphPointAtFraction(fraction: Float) {
        val g = state.graph ?: return
        val idx = GraphMath.nearestPointIndexAtFraction(g.points, fraction, g.fromMs, g.toMs) ?: return
        selectGraphPoint(g.points[idx].ts)
    }

    /** Pull-to-refresh на графиках: принудительный инвентарь (при сети) + перечитать Room. */
    fun refreshGraphs() {
        val g = state.graph ?: return
        if (!g.found || g.refreshing) return
        viewModelScope.launch {
            state = state.copy(graph = g.copy(refreshing = true))
            try {
                if (state.online) runCatching { engine.poll(g.hostId, fast = false, forceInventory = true) }
                loadGraph()
            } finally {
                state = state.copy(graph = state.graph?.copy(refreshing = false))
            }
        }
    }

    // ------------------------------------------- этап 7: ВМ, события, датчики

    /** Открытие карточки ВМ: снимок, потребление и серии из Room. */
    fun openVm(hostId: String, morId: String) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            if (host == null) {
                state = state.copy(vmDetail = VmDetailUi(hostId = hostId, morId = morId, found = false))
                return@launch
            }
            val prev = state.vmDetail?.takeIf { it.hostId == hostId && it.morId == morId }
            state = state.copy(
                vmDetail = VmDetailUi(
                    hostId = hostId,
                    morId = morId,
                    found = true,
                    loading = true,
                    name = prev?.name.orEmpty(),
                    refreshing = prev?.refreshing ?: false,
                    connecting = hostId in state.connectingHosts,
                ),
            )
            loadVmDetail(hostId, morId)
        }
    }

    private suspend fun loadVmDetail(hostId: String, morId: String) {
        val prev = state.vmDetail?.takeIf { it.hostId == hostId && it.morId == morId }
        val data = runCatching { repo.vmDetail(hostId, morId) }.getOrNull()
        if (data == null) {
            state = state.copy(
                vmDetail = (prev ?: VmDetailUi(hostId, morId)).copy(
                    found = false,
                    loading = false,
                    refreshing = prev?.refreshing ?: false,
                ),
            )
            return
        }
        state = state.copy(
            vmDetail = Stage7Math.toVmDetailUi(
                data = data,
                hostId = hostId,
                connected = state.connected && state.hostId == hostId,
                refreshing = prev?.refreshing ?: false,
                connecting = hostId in state.connectingHosts,
            ),
        )
    }

    /** Экран ВМ показан: перечитать Room. */
    fun onVmScreenShown() {
        viewModelScope.launch {
            val vm = state.vmDetail ?: return@launch
            if (vm.found) loadVmDetail(vm.hostId, vm.morId)
        }
    }

    /** Pull-to-refresh на карточке ВМ: принудительный инвентарь (при сети) + Room. */
    fun refreshVm() {
        val vm = state.vmDetail ?: return
        if (!vm.found || vm.refreshing) return
        viewModelScope.launch {
            state = state.copy(vmDetail = vm.copy(refreshing = true))
            try {
                if (state.online) runCatching { engine.poll(vm.hostId, fast = false, forceInventory = true) }
                refreshSummary(vm.hostId)
                loadVmDetail(vm.hostId, vm.morId)
            } finally {
                state = state.copy(vmDetail = state.vmDetail?.copy(refreshing = false))
            }
        }
    }

    /** Открытие экрана «События и задачи» (лента из Room). */
    fun openEvents(hostId: String) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            if (host == null) {
                state = state.copy(events = EventsUi(hostId = hostId, found = false))
                return@launch
            }
            val prev = state.events?.takeIf { it.hostId == hostId }
            state = state.copy(
                events = EventsUi(
                    hostId = hostId,
                    found = true,
                    loading = true,
                    title = DashboardMath.hostTitle(host.alias, host.url),
                    filter = prev?.filter ?: Stage7Math.EventFilter.ALL,
                    query = prev?.query.orEmpty(),
                ),
            )
            loadEvents(hostId)
        }
    }

    private suspend fun loadEvents(hostId: String) {
        val host = runCatching { repo.getHost(hostId) }.getOrNull()
        val events = runCatching { repo.events(hostId) }.getOrDefault(emptyList())
            .map { Stage7Math.toEventRowUi(it) }
        val tasks = runCatching { repo.tasks(hostId) }.getOrDefault(emptyList())
            .map { Stage7Math.toTaskRowUi(it) }
        val prev = state.events?.takeIf { it.hostId == hostId }
        val now = System.currentTimeMillis()
        state = state.copy(
            events = EventsUi(
                hostId = hostId,
                found = host != null,
                loading = false,
                refreshing = prev?.refreshing ?: false,
                title = if (host != null) {
                    DashboardMath.hostTitle(host.alias, host.url)
                } else {
                    prev?.title.orEmpty()
                },
                events = events,
                tasks = tasks,
                filter = prev?.filter ?: Stage7Math.EventFilter.ALL,
                query = prev?.query.orEmpty(),
                stale = host != null && MonitorPolicy.isStale(now, host.lastSuccessAt, host.pollIntervalSec),
                lastSuccessAt = host?.lastSuccessAt,
                connected = state.connected && state.hostId == hostId,
            ),
        )
    }

    /** Экран событий показан: перечитать Room. */
    fun onEventsScreenShown() {
        viewModelScope.launch {
            val ev = state.events ?: return@launch
            if (ev.found) loadEvents(ev.hostId)
        }
    }

    /** Фильтр важности событий (All / Errors / Warnings / Info). */
    fun setEventFilter(filter: Stage7Math.EventFilter) {
        val ev = state.events ?: return
        state = state.copy(events = ev.copy(filter = filter))
    }

    /** Поиск по ленте событий. */
    fun setEventQuery(query: String) {
        val ev = state.events ?: return
        state = state.copy(events = ev.copy(query = query))
    }

    /** Pull-to-refresh на событиях и задачах: инвентарь (при сети) + Room. */
    fun refreshEvents() {
        val ev = state.events ?: return
        if (!ev.found || ev.refreshing) return
        viewModelScope.launch {
            state = state.copy(events = ev.copy(refreshing = true))
            try {
                if (state.online) runCatching { engine.poll(ev.hostId, fast = false, forceInventory = true) }
                refreshSummary(ev.hostId)
                loadEvents(ev.hostId)
            } finally {
                state = state.copy(events = state.events?.copy(refreshing = false))
            }
        }
    }

    /** Открытие экрана «Датчики оборудования» (данные из Room). */
    fun openSensors(hostId: String) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            if (host == null) {
                state = state.copy(sensors = SensorsUi(hostId = hostId, found = false))
                return@launch
            }
            state = state.copy(
                sensors = SensorsUi(
                    hostId = hostId,
                    found = true,
                    loading = true,
                    title = DashboardMath.hostTitle(host.alias, host.url),
                ),
            )
            loadSensors(hostId)
        }
    }

    private suspend fun loadSensors(hostId: String) {
        val host = runCatching { repo.getHost(hostId) }.getOrNull()
        val list = runCatching { repo.sensors(hostId) }.getOrDefault(emptyList())
            .map { Stage7Math.toSensorRowUi(it) }
        val prev = state.sensors?.takeIf { it.hostId == hostId }
        val now = System.currentTimeMillis()
        state = state.copy(
            sensors = SensorsUi(
                hostId = hostId,
                found = host != null,
                loading = false,
                refreshing = prev?.refreshing ?: false,
                title = if (host != null) {
                    DashboardMath.hostTitle(host.alias, host.url)
                } else {
                    prev?.title.orEmpty()
                },
                sensors = Stage7Math.sortSensors(list),
                stale = host != null && MonitorPolicy.isStale(now, host.lastSuccessAt, host.pollIntervalSec),
                lastSuccessAt = host?.lastSuccessAt,
                connected = state.connected && state.hostId == hostId,
            ),
        )
    }

    /** Экран датчиков показан: перечитать Room. */
    fun onSensorsScreenShown() {
        viewModelScope.launch {
            val s = state.sensors ?: return@launch
            if (s.found) loadSensors(s.hostId)
        }
    }

    /** Pull-to-refresh на датчиках: инвентарь (при сети) + Room. */
    fun refreshSensors() {
        val s = state.sensors ?: return
        if (!s.found || s.refreshing) return
        viewModelScope.launch {
            state = state.copy(sensors = s.copy(refreshing = true))
            try {
                if (state.online) runCatching { engine.poll(s.hostId, fast = false, forceInventory = true) }
                refreshSummary(s.hostId)
                loadSensors(s.hostId)
            } finally {
                state = state.copy(sensors = state.sensors?.copy(refreshing = false))
            }
        }
    }

    // ------------------------------------------- этап 8: алерты и уведомления

    private fun alertEngine(): AlertEngine = AlertEngine(AppDatabase.get(getApplication()))

    /** Открытие экрана «Алерты»: оценка правил локально + чтение из Room. */
    fun openAlerts(hostId: String) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            if (host == null) {
                state = state.copy(alerts = AlertsUi(hostId = hostId, found = false))
                return@launch
            }
            val prev = state.alerts?.takeIf { it.hostId == hostId }
            state = state.copy(
                alerts = AlertsUi(
                    hostId = hostId,
                    found = true,
                    loading = true,
                    title = DashboardMath.hostTitle(host.alias, host.url),
                    refreshing = prev?.refreshing ?: false,
                ),
            )
            loadAlerts(hostId, evaluate = true)
        }
    }

    /**
     * Перечитать правила, активные срабатывания и историю из Room.
     * При evaluate=true сначала выполняется локальная оценка правил
     * (AlertNotifier: AlertEngine + уведомления о новых срабатываниях).
     */
    private suspend fun loadAlerts(hostId: String, evaluate: Boolean) {
        val ctx = getApplication<Application>()
        if (evaluate) runCatching { AlertNotifier.process(ctx, hostId) }
        val host = runCatching { repo.getHost(hostId) }.getOrNull()
        val engine = alertEngine()
        val rules = runCatching { engine.rules(hostId) }.getOrDefault(emptyList())
        val events = runCatching { engine.events(hostId, 200) }.getOrDefault(emptyList())
        val names = runCatching { repo.entityNames(hostId) }.getOrDefault(emptyMap())
        val hostTitle = if (host != null) DashboardMath.hostTitle(host.alias, host.url) else ""
        val ruleMap = rules.associateBy { it.id }
        fun toEventUi(ev: AlertEventEntity): AlertEventUi {
            val rule = ruleMap[ev.ruleId]
            return AlertEventUi(
                id = ev.id,
                ruleId = ev.ruleId,
                title = rule?.let { AlertFormat.ruleTitle(ctx, it) } ?: "#${ev.ruleId}",
                entityName = ev.entityId?.let { names[it] } ?: hostTitle,
                startedAt = ev.startedAt,
                resolvedAt = ev.resolvedAt,
                peakValue = ev.peakValue,
                state = ev.state,
                severity = rule?.severity ?: "warning",
                active = ev.state == AlertMath.STATE_ACTIVE,
                systemRule = rule?.let { AlertMath.isSystemRule(it) } ?: false,
            )
        }
        val ruleUi = rules.map { r ->
            AlertRuleUi(
                id = r.id,
                entityType = r.entityType,
                metricKey = r.metricKey,
                comparator = r.comparator,
                threshold = r.threshold,
                durationSec = r.durationSec,
                severity = r.severity,
                enabled = r.enabled != 0,
                system = AlertMath.isSystemRule(r),
                title = AlertFormat.ruleTitle(ctx, r),
                subtitle = AlertFormat.ruleSubtitle(ctx, r),
            )
        }
        val eventUi = events.map { toEventUi(it) }
        val defs = runCatching { repo.listMetricDefs(hostId) }.getOrDefault(emptyList())
        fun metricKeys(entityType: String): List<String> = defs
            .filter { it.entityType == entityType }
            .map { it.metricKey }
            .filter { !it.startsWith("__") }
            .distinct()
            .sorted()
        val metricOptions = metricKeys(EntityTypes.HOST_SYSTEM)
        val vmMetricOptions = metricKeys(EntityTypes.VIRTUAL_MACHINE)
        val prev = state.alerts?.takeIf { it.hostId == hostId }
        val now = System.currentTimeMillis()
        state = state.copy(
            alerts = AlertsUi(
                hostId = hostId,
                found = host != null,
                loading = false,
                refreshing = prev?.refreshing ?: false,
                title = if (host != null) hostTitle else prev?.title.orEmpty(),
                rules = ruleUi,
                active = eventUi.filter { it.active },
                history = eventUi,
                metricOptions = metricOptions,
                vmMetricOptions = vmMetricOptions,
                stale = host != null && MonitorPolicy.isStale(now, host.lastSuccessAt, host.pollIntervalSec),
                lastSuccessAt = host?.lastSuccessAt,
                connected = state.connected && state.hostId == hostId,
            ),
        )
    }

    /** Экран алертов снова на переднем плане: перечитать Room. */
    fun onAlertsScreenShown() {
        viewModelScope.launch {
            val al = state.alerts ?: return@launch
            if (al.found) loadAlerts(al.hostId, evaluate = false)
        }
    }

    /** Pull-to-refresh на алертах: опрос (при сети) + оценка правил + Room. */
    fun refreshAlerts() {
        val al = state.alerts ?: return
        if (!al.found || al.refreshing) return
        viewModelScope.launch {
            state = state.copy(alerts = al.copy(refreshing = true))
            try {
                if (state.online) runCatching { engine.poll(al.hostId, fast = false, forceInventory = true) }
                refreshSummary(al.hostId)
                loadAlerts(al.hostId, evaluate = true)
            } finally {
                state = state.copy(alerts = state.alerts?.copy(refreshing = false))
            }
        }
    }

    /** Добавление правила порога (валидация — в AlertEngine.addRule). */
    fun addAlertRule(
        entityType: String,
        metricKey: String,
        comparator: String,
        threshold: Double,
        durationSec: Int,
        severity: String,
    ) {
        val hostId = state.alerts?.hostId ?: return
        viewModelScope.launch {
            runCatching {
                alertEngine().addRule(hostId, entityType, metricKey, comparator, threshold, durationSec, severity)
            }.onSuccess {
                state = state.copy(
                    infoMessage = getApplication<Application>().getString(R.string.alert_rule_added),
                    error = null,
                )
            }.onFailure {
                state = state.copy(error = AppError.Internal(it.message ?: "failed to add rule"))
            }
            loadAlerts(hostId, evaluate = true)
        }
    }

    fun setAlertRuleEnabled(ruleId: Long, enabled: Boolean) {
        val hostId = state.alerts?.hostId ?: return
        viewModelScope.launch {
            runCatching { alertEngine().setRuleEnabled(ruleId, enabled) }
            loadAlerts(hostId, evaluate = true)
        }
    }

    fun deleteAlertRule(ruleId: Long) {
        val hostId = state.alerts?.hostId ?: return
        viewModelScope.launch {
            runCatching { alertEngine().deleteRule(ruleId) }
            loadAlerts(hostId, evaluate = true)
        }
    }

    // --------------------------------- этапы 10–13: управление ВМ

    private fun taskUi(res: TaskResultDto, action: String): TaskUi = TaskUi(
        state = res.state,
        progress = res.progress,
        errorMsg = res.errorMsg,
        durationMs = res.durationMs,
        action = action,
    )

    private fun doneMessage(action: String): String =
        getApplication<Application>().getString(R.string.manage_action_done, action)

    /** Открытие экрана управления ВМ (маршрут vm/manage/{hostId}/{morId}). */
    fun openVmManage(hostId: String, morId: String) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            val data = runCatching { repo.vmDetail(hostId, morId) }.getOrNull()
            val prev = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId }
            state = state.copy(
                vmManage = VmManageUi(
                    hostId = hostId,
                    morId = morId,
                    found = host != null && data != null,
                    loading = true,
                    vmName = data?.name ?: prev?.vmName.orEmpty(),
                    powerState = data?.powerState ?: prev?.powerState.orEmpty(),
                    toolsStatus = data?.toolsStatus ?: prev?.toolsStatus.orEmpty(),
                    snapshots = prev?.snapshots.orEmpty(),
                    currentSnapshotId = prev?.currentSnapshotId.orEmpty(),
                    logsLines = prev?.logsLines ?: 200,
                    screenshotAuto = prev?.screenshotAuto ?: false,
                    datastores = prev?.datastores.orEmpty(),
                ),
            )
            if (host != null && data != null) loadVmManage(hostId, morId, prev?.config != null)
        }
    }

    private suspend fun loadVmManage(hostId: String, morId: String, includeConfig: Boolean) {
        val data = runCatching { repo.vmDetail(hostId, morId) }.getOrNull()
        val prev = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId }
        // Список datastore хоста (для выпадающего списка Add disk) — из Room.
        val dsOptions = runCatching {
            repo.hostDashboard(hostId).datastores.map {
                DatastoreOptionUi(name = it.name, freeBytes = it.freeBytes, capacityBytes = it.capacityBytes)
            }
        }.getOrDefault(emptyList())
        state = state.copy(
            vmManage = (prev ?: VmManageUi(hostId = hostId, morId = morId)).copy(
                found = data != null,
                loading = false,
                vmName = data?.name ?: prev?.vmName.orEmpty(),
                powerState = data?.powerState ?: prev?.powerState.orEmpty(),
                toolsStatus = data?.toolsStatus ?: prev?.toolsStatus.orEmpty(),
                datastores = dsOptions,
            ),
        )
        loadVmSnapshots(hostId, morId)
        if (includeConfig) loadVmConfig(hostId, morId)
    }

    /** Тикер 5 с: состояние питания и Tools из Room. */
    private suspend fun syncVmManageFromRoom(ui: VmManageUi) {
        val data = runCatching { repo.vmDetail(ui.hostId, ui.morId) }.getOrNull() ?: return
        val cur = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return
        if (cur.powerState != data.powerState || cur.toolsStatus != data.toolsStatus || cur.vmName != data.name) {
            state = state.copy(
                vmManage = cur.copy(
                    vmName = data.name,
                    powerState = data.powerState,
                    toolsStatus = data.toolsStatus,
                ),
            )
        }
    }

    /** Pull-to-refresh экрана управления ВМ: опрос + снапшоты/конфиг/скриншот. */
    fun refreshVmManage() {
        val ui = state.vmManage ?: return
        if (!ui.found || ui.refreshing) return
        viewModelScope.launch {
            state = state.copy(vmManage = ui.copy(refreshing = true, error = null))
            try {
                if (state.online) runCatching { engine.poll(ui.hostId, fast = false, forceInventory = true) }
                refreshSummary(ui.hostId)
                loadVmManage(ui.hostId, ui.morId, includeConfig = ui.config != null)
                if (state.vmManage?.screenshotAuto == true) fetchScreenshot()
            } finally {
                state = state.copy(vmManage = state.vmManage?.copy(refreshing = false))
            }
        }
    }

    private suspend fun loadVmSnapshots(hostId: String, morId: String) {
        val cur = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
        state = state.copy(vmManage = cur.copy(snapshotsLoading = true))
        try {
            val dto = manage.snapshotList(hostId, morId)
            val flat = ManageMath.flattenSnapshots(dto.snapshots)
            val rows = flat.map { s ->
                SnapshotRowUi(
                    id = s.id,
                    name = s.name,
                    description = s.description,
                    createTimeMs = s.createTimeMs,
                    state = s.state,
                    quiesced = s.quiesced,
                    depth = s.depth,
                    current = s.id == dto.currentId,
                )
            }
            val now = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
            state = state.copy(
                vmManage = now.copy(
                    snapshots = rows,
                    currentSnapshotId = dto.currentId,
                    snapshotsLoading = false,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            val now = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
            state = state.copy(vmManage = now.copy(snapshotsLoading = false, error = e))
        } catch (e: Exception) {
            val now = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
            state = state.copy(vmManage = now.copy(snapshotsLoading = false, error = AppError.Internal(e.message ?: "snapshot list failed")))
        }
    }

    /** Кнопка «Refresh» во вкладке снапшотов. */
    fun loadVmSnapshots() {
        val ui = state.vmManage ?: return
        if (!ui.found || ui.snapshotsLoading) return
        viewModelScope.launch {
            state = state.copy(vmManage = ui.copy(error = null))
            loadVmSnapshots(ui.hostId, ui.morId)
        }
    }

    /** Загрузка конфигурации ВМ (вкладка Config). */
    fun loadVmConfig() {
        val ui = state.vmManage ?: return
        if (!ui.found || ui.configLoading) return
        viewModelScope.launch { loadVmConfig(ui.hostId, ui.morId) }
    }

    private suspend fun loadVmConfig(hostId: String, morId: String) {
        val cur = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
        state = state.copy(vmManage = cur.copy(configLoading = true, error = null))
        try {
            val dto: VmManageConfigDto = manage.configGet(hostId, morId)
            val firstDiskKey = dto.devices.firstOrNull { it.kind == "VirtualDisk" }?.key
            val devices = dto.devices.map { d ->
                VmDeviceUi(
                    key = d.key,
                    kind = d.kind,
                    label = d.label.ifBlank { d.kind },
                    summary = d.summary,
                    removable = d.kind == "VirtualDisk" && d.key != firstDiskKey,
                )
            }
            val cfg = VmConfigUi(
                numCpus = dto.numCpus,
                memoryMB = dto.memoryMB,
                cpuHotAddEnabled = dto.cpuHotAddEnabled,
                memoryHotAddEnabled = dto.memoryHotAddEnabled,
                guestFullName = dto.guestFullName,
                powerState = dto.powerState,
                extraConfig = dto.extraConfig.toList().sortedBy { it.first },
                devices = devices,
                datastoreName = dto.datastoreName,
                datastoreFreeBytes = dto.datastoreFreeBytes,
                datastoreCapacityBytes = dto.datastoreCapacityBytes,
            )
            val now = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
            state = state.copy(
                vmManage = now.copy(
                    config = cfg,
                    configLoading = false,
                    powerState = dto.powerState.ifBlank { now.powerState },
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            val now = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
            state = state.copy(vmManage = now.copy(configLoading = false, error = e))
        } catch (e: Exception) {
            val now = state.vmManage?.takeIf { it.hostId == hostId && it.morId == morId } ?: return
            state = state.copy(vmManage = now.copy(configLoading = false, error = AppError.Internal(e.message ?: "config load failed")))
        }
    }

    /**
     * Общий запуск задачи ВМ: busyAction, TaskUi, перечитывание состояния
     * (опрос fast + карточка ВМ + снапшоты/конфиг) после успеха.
     */
    private fun runVmTask(
        action: String,
        reloadConfig: Boolean = false,
        block: suspend (hostId: String, morId: String) -> TaskResultDto,
    ) {
        val ui = state.vmManage ?: return
        if (!ui.found || ui.busyAction != null) return
        viewModelScope.launch {
            state = state.copy(vmManage = ui.copy(busyAction = action, message = null, error = null))
            try {
                val res = block(ui.hostId, ui.morId)
                val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return@launch
                val ok = res.state == "success"
                state = state.copy(
                    vmManage = now.copy(
                        task = taskUi(res, action),
                        message = if (ok) doneMessage(action) else null,
                        error = if (!ok && res.state == "error") {
                            AppError.Coded(
                                ErrorCode.TASK_FAILED,
                                res.errorMsg.ifBlank { "Task failed" },
                                "",
                                false,
                                null,
                            )
                        } else {
                            null
                        },
                    ),
                )
                if (ok) {
                    if (state.online) runCatching { engine.poll(ui.hostId, fast = true) }
                    refreshSummary(ui.hostId)
                    if (state.hostId == ui.hostId && state.dashboard?.hostId == ui.hostId) {
                        // Дашборд обновится тикером; здесь только карточка ВМ.
                    }
                    loadVmDetail(ui.hostId, ui.morId)
                    loadVmSnapshots(ui.hostId, ui.morId)
                    if (reloadConfig || state.vmManage?.config != null) loadVmConfig(ui.hostId, ui.morId)
                    val after = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId }
                    if (after != null) {
                        state = state.copy(vmManage = after.copy(message = doneMessage(action)))
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId }
                if (now != null) state = state.copy(vmManage = now.copy(error = e))
            } catch (e: Exception) {
                val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId }
                if (now != null) state = state.copy(vmManage = now.copy(error = AppError.Internal(e.message ?: "operation failed")))
            } finally {
                val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId }
                if (now != null) state = state.copy(vmManage = now.copy(busyAction = null))
            }
        }
    }

    fun vmPowerOn() = runVmTask("powerOn") { h, m -> manage.powerOn(h, m) }
    fun vmPowerOff() = runVmTask("powerOff") { h, m -> manage.powerOff(h, m, true) }
    fun vmSuspend() = runVmTask("suspend") { h, m -> manage.suspendVm(h, m) }
    fun vmReset() = runVmTask("reset") { h, m -> manage.reset(h, m, true) }
    fun vmShutdownGuest() = runVmTask("shutdownGuest") { h, m -> manage.shutdownGuest(h, m, true) }
    fun vmRebootGuest() = runVmTask("rebootGuest") { h, m -> manage.rebootGuest(h, m, true) }

    fun vmSnapshotCreate(name: String, description: String, memory: Boolean, quiesce: Boolean) =
        runVmTask("snapshotCreate") { h, m -> manage.snapshotCreate(h, m, name, description, memory, quiesce, true) }

    fun vmSnapshotRevert(snapshotId: String) =
        runVmTask("snapshotRevert") { h, m -> manage.snapshotRevert(h, m, snapshotId, true) }

    fun vmSnapshotRemove(snapshotId: String, removeChildren: Boolean) =
        runVmTask("snapshotRemove") { h, m -> manage.snapshotRemove(h, m, snapshotId, removeChildren, true) }

    fun vmSnapshotRemoveAll() =
        runVmTask("snapshotRemoveAll") { h, m -> manage.snapshotRemoveAll(h, m, true) }

    fun vmConfigSet(
        numCpus: Int?,
        memoryMB: Long?,
        extraConfig: Map<String, String>,
        extraConfigRemove: List<String>,
    ) = runVmTask("configSet", reloadConfig = true) { h, m ->
        manage.configSet(h, m, numCpus, memoryMB, extraConfig, extraConfigRemove, true)
    }

    fun vmDiskAdd(capacityGB: Long, thin: Boolean, datastore: String) =
        runVmTask("diskAdd", reloadConfig = true) { h, m -> manage.diskAdd(h, m, capacityGB, thin, datastore, true) }

    fun vmDeviceRemove(deviceKey: Int) =
        runVmTask("deviceRemove", reloadConfig = true) { h, m -> manage.deviceRemove(h, m, deviceKey, true) }

    /** Снимок экрана ВМ (vm.screenshot); ошибка (например UNSUPPORTED_VERSION) — в screenshotError. */
    private suspend fun fetchScreenshot() {
        val ui = state.vmManage ?: return
        if (!ui.found) return
        state = state.copy(vmManage = ui.copy(screenshotLoading = true, screenshotError = null))
        try {
            val dto: VmScreenshotDto = manage.screenshot(ui.hostId, ui.morId)
            val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return
            state = state.copy(
                vmManage = now.copy(
                    screenshot = VmScreenshotUi(
                        dataBase64 = dto.dataBase64,
                        mimeType = dto.mimeType,
                        width = dto.width,
                        height = dto.height,
                        capturedAt = System.currentTimeMillis(),
                    ),
                    screenshotLoading = false,
                    screenshotError = null,
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: AppError) {
            val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return
            val text = listOf(e.code.wire, e.message, e.hint).filter { it.isNotBlank() }.joinToString(" · ")
            state = state.copy(vmManage = now.copy(screenshotLoading = false, screenshotError = text))
        } catch (e: Exception) {
            val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return
            state = state.copy(
                vmManage = now.copy(screenshotLoading = false, screenshotError = e.message ?: "screenshot failed"),
            )
        }
    }

    fun vmScreenshotRefresh() {
        val ui = state.vmManage ?: return
        if (!ui.found || ui.screenshotLoading) return
        viewModelScope.launch { fetchScreenshot() }
    }

    /** Автообновление скриншота каждые 3 с, пока включён переключатель и экран открыт. */
    fun vmScreenshotSetAuto(enabled: Boolean) {
        val ui = state.vmManage ?: return
        state = state.copy(vmManage = ui.copy(screenshotAuto = enabled, screenshotError = if (enabled) null else ui.screenshotError))
        screenshotJob?.cancel()
        screenshotJob = null
        if (!enabled) return
        screenshotJob = viewModelScope.launch {
            while (isActive) {
                val cur = state.vmManage ?: break
                if (!cur.screenshotAuto) break
                fetchScreenshot()
                delay(3000L)
            }
        }
    }

    private fun stopScreenshotAuto() {
        screenshotJob?.cancel()
        screenshotJob = null
        val ui = state.vmManage
        if (ui != null && ui.screenshotAuto) state = state.copy(vmManage = ui.copy(screenshotAuto = false))
    }

    /** Логи vmware.log (последние lines строк). */
    fun vmLogsLoad(lines: Int) {
        val ui = state.vmManage ?: return
        if (!ui.found || ui.logsLoading) return
        viewModelScope.launch {
            val cur = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return@launch
            state = state.copy(vmManage = cur.copy(logsLines = lines, logsLoading = true, logsError = null))
            try {
                val dto: VmLogsDto = manage.vmLogs(ui.hostId, ui.morId, lines)
                val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return@launch
                state = state.copy(
                    vmManage = now.copy(
                        logs = VmLogsUi(
                            file = dto.file,
                            lines = dto.lines,
                            totalBytes = dto.totalBytes,
                            truncated = dto.truncated,
                            loadedAt = System.currentTimeMillis(),
                        ),
                        logsLoading = false,
                        logsError = null,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return@launch
                val text = listOf(e.code.wire, e.message, e.hint).filter { it.isNotBlank() }.joinToString(" · ")
                state = state.copy(vmManage = now.copy(logsLoading = false, logsError = text))
            } catch (e: Exception) {
                val now = state.vmManage?.takeIf { it.hostId == ui.hostId && it.morId == ui.morId } ?: return@launch
                state = state.copy(vmManage = now.copy(logsLoading = false, logsError = e.message ?: "logs failed"))
            }
        }
    }

    fun vmManageClearMessage() {
        val ui = state.vmManage ?: return
        state = state.copy(vmManage = ui.copy(message = null))
    }

    // --------------------------------- этап 14: управление хостом и SSH

    /** Открытие экрана управления хостом (маршрут host/manage/{hostId}). */
    fun openHostManage(hostId: String) {
        viewModelScope.launch {
            val host = runCatching { repo.getHost(hostId) }.getOrNull()
            val prev = state.hostManage?.takeIf { it.hostId == hostId }
            state = state.copy(
                hostManage = HostManageUi(
                    hostId = hostId,
                    found = host != null,
                    loading = host != null,
                    title = if (host != null) DashboardMath.hostTitle(host.alias, host.url) else prev?.title.orEmpty(),
                    // Режим обслуживания — из host.summary (Collect), а не «unknown».
                    inMaintenanceMode = host?.inMaintenanceMode?.let { it != 0 } ?: prev?.inMaintenanceMode,
                    services = prev?.services.orEmpty(),
                    servicesLoaded = prev?.servicesLoaded ?: false,
                    ntp = prev?.ntp ?: NtpUi(),
                    snmp = prev?.snmp ?: SnmpUi(),
                    ssh = prev?.ssh ?: SshUi(),
                    logs = prev?.logs.orEmpty(),
                    logsFile = prev?.logsFile.orEmpty(),
                    message = prev?.message,
                ),
            )
            if (host != null) refreshHostManageInternal(hostId, forcePoll = false)
        }
    }

    /** Pull-to-refresh экрана управления хостом. */
    fun refreshHostManage() {
        val ui = state.hostManage ?: return
        if (!ui.found || ui.refreshing) return
        viewModelScope.launch { refreshHostManageInternal(ui.hostId, forcePoll = true) }
    }

    private suspend fun refreshHostManageInternal(hostId: String, forcePoll: Boolean) {
        val cur = state.hostManage?.takeIf { it.hostId == hostId } ?: return
        state = state.copy(hostManage = cur.copy(refreshing = true, loading = false, error = null))
        try {
            if (forcePoll && state.online) {
                runCatching { engine.poll(hostId, fast = false, forceInventory = true) }
                refreshSummary(hostId)
            }
            // Режим обслуживания: если Collect ещё не выполнялся, запрашиваем
            // read-only host.summary и сохраняем hardware/runtime в hosts.
            if (state.online) {
                runCatching {
                    val res = VpodCore.call(
                        "host.summary",
                        buildJsonObject { put("hostId", hostId) },
                        hostId = hostId,
                        timeoutSec = 30,
                    )
                    val summary = CoreEnvelope.json.decodeFromJsonElement(HostSummaryDto.serializer(), res.data)
                    repo.saveHostSummary(hostId, summary, System.currentTimeMillis())
                }
            }
            // Режим обслуживания из hosts (обновляется host.summary при Collect/инвентаре).
            val fresh = runCatching { repo.getHost(hostId) }.getOrNull()
            val maintenance = fresh?.inMaintenanceMode?.let { it != 0 }
            // Службы — через SOAP host.service.list (без SSH), чтение разрешено и в read-only.
            var services = state.hostManage?.takeIf { it.hostId == hostId }?.services.orEmpty()
            var servicesLoaded = state.hostManage?.takeIf { it.hostId == hostId }?.servicesLoaded ?: false
            if (state.online && services.isEmpty()) {
                runCatching { manage.hostServiceList(hostId) }.onSuccess { dto ->
                    services = dto.services.map { HostServiceUi(id = it.id, label = it.label.ifBlank { it.id }, running = it.running) }
                    servicesLoaded = true
                }
            }
            // Актуальная конфигурация NTP и SNMP (read-only SOAP).
            if (state.online) loadHostSystemInfo(hostId)
            val now = state.hostManage?.takeIf { it.hostId == hostId } ?: return
            state = state.copy(
                hostManage = now.copy(
                    refreshing = false,
                    inMaintenanceMode = maintenance ?: now.inMaintenanceMode,
                    services = services,
                    servicesLoaded = servicesLoaded,
                ),
            )
        } finally {
            val now = state.hostManage?.takeIf { it.hostId == hostId }
            if (now != null) state = state.copy(hostManage = now.copy(refreshing = false, loading = false))
        }
    }

    /**
     * Чтение текущей конфигурации NTP и SNMP хоста
     * (host.datetime.get / host.snmp.get).
     */
    private suspend fun loadHostSystemInfo(hostId: String) {
        val cur = state.hostManage?.takeIf { it.hostId == hostId } ?: return
        val ntp = runCatching { manage.hostDatetimeGet(hostId) }.getOrNull()?.let { dto ->
            NtpUi(
                loaded = true,
                enabled = dto.enabled,
                ntpdRunning = dto.ntpdRunning,
                servers = dto.servers,
                timeZone = dto.timeZone,
            )
        } ?: cur.ntp
        val snmp = runCatching { manage.hostSnmpGet(hostId) }.getOrNull()?.let { dto ->
            SnmpUi(
                loaded = true,
                enabled = dto.enabled,
                port = dto.port,
                trapTargets = dto.trapTargets.map { t ->
                    if (t.port > 0 && t.port != 162) "${t.hostName}:${t.port}" else t.hostName
                }.filter { it.isNotBlank() },
            )
        } ?: cur.snmp
        val now = state.hostManage?.takeIf { it.hostId == hostId } ?: return
        state = state.copy(hostManage = now.copy(ntp = ntp, snmp = snmp))
    }

    private fun runHostAction(action: String, block: suspend (hostId: String) -> Unit) {
        val ui = state.hostManage ?: return
        if (!ui.found || ui.busyAction != null) return
        viewModelScope.launch {
            state = state.copy(hostManage = ui.copy(busyAction = action, message = null, error = null))
            try {
                block(ui.hostId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId }
                if (now != null) state = state.copy(hostManage = now.copy(error = e))
            } catch (e: Exception) {
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId }
                if (now != null) state = state.copy(hostManage = now.copy(error = AppError.Internal(e.message ?: "host operation failed")))
            } finally {
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId }
                if (now != null) state = state.copy(hostManage = now.copy(busyAction = null))
            }
        }
    }

    private suspend fun applyHostTask(hostId: String, action: String, res: TaskResultDto) {
        val now = state.hostManage?.takeIf { it.hostId == hostId } ?: return
        val ok = res.state == "success"
        state = state.copy(
            hostManage = now.copy(
                task = taskUi(res, action),
                message = if (ok) doneMessage(action) else null,
                error = if (!ok && res.state == "error") {
                    AppError.Coded(ErrorCode.TASK_FAILED, res.errorMsg.ifBlank { "Task failed" }, "", false, null)
                } else {
                    null
                },
            ),
        )
        if (ok && state.online) {
            runCatching { engine.poll(hostId, fast = true) }
            refreshSummary(hostId)
        }
    }

    private suspend fun applyHostJson(hostId: String, action: String) {
        val now = state.hostManage?.takeIf { it.hostId == hostId } ?: return
        state = state.copy(hostManage = now.copy(message = doneMessage(action), error = null))
        if (state.online) {
            runCatching { engine.poll(hostId, fast = true) }
            refreshSummary(hostId)
        }
    }

    fun hostMaintenanceEnter() = runHostAction("maintenanceEnter") { hostId ->
        val res = manage.hostMaintenanceEnter(hostId, 0)
        applyHostTask(hostId, "maintenanceEnter", res)
        if (res.state == "success") {
            val now = state.hostManage?.takeIf { it.hostId == hostId }
            if (now != null) state = state.copy(hostManage = now.copy(inMaintenanceMode = true))
        }
    }

    fun hostMaintenanceExit() = runHostAction("maintenanceExit") { hostId ->
        val res = manage.hostMaintenanceExit(hostId)
        applyHostTask(hostId, "maintenanceExit", res)
        if (res.state == "success") {
            val now = state.hostManage?.takeIf { it.hostId == hostId }
            if (now != null) state = state.copy(hostManage = now.copy(inMaintenanceMode = false))
        }
    }

    fun hostReboot(reason: String) = runHostAction("reboot") { hostId ->
        val res = manage.hostReboot(hostId, true, reason)
        applyHostTask(hostId, "reboot", res)
    }

    fun hostShutdown() = runHostAction("shutdown") { hostId ->
        val res = manage.hostShutdown(hostId, true)
        applyHostTask(hostId, "shutdown", res)
    }

    /** Загрузка списка служб хоста через SOAP (кнопка «Load services»). */
    fun hostLoadServices() {
        val ui = state.hostManage ?: return
        if (!ui.found || ui.busyAction != null) return
        viewModelScope.launch {
            state = state.copy(hostManage = ui.copy(busyAction = "loadServices", error = null))
            try {
                val dto = manage.hostServiceList(ui.hostId)
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
                state = state.copy(
                    hostManage = now.copy(
                        services = dto.services.map { HostServiceUi(it.id, it.label.ifBlank { it.id }, it.running) },
                        servicesLoaded = true,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: AppError) {
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId }
                if (now != null) state = state.copy(hostManage = now.copy(error = e))
            } catch (e: Exception) {
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId }
                if (now != null) state = state.copy(hostManage = now.copy(error = AppError.Internal(e.message ?: "services failed")))
            } finally {
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId }
                if (now != null) state = state.copy(hostManage = now.copy(busyAction = null))
            }
        }
    }

    fun hostServiceSet(id: String, enabled: Boolean) = runHostAction("serviceSet") { hostId ->
        val res = manage.hostServiceSet(hostId, id, enabled)
        val now = state.hostManage?.takeIf { it.hostId == hostId }
        if (now != null) {
            val services = now.services.map { svc ->
                if (svc.id == id) svc.copy(running = res.running) else svc
            }
            state = state.copy(hostManage = now.copy(services = services, servicesLoaded = true))
        }
        applyHostJson(hostId, "serviceSet")
    }

    fun hostNetworkAddVSwitch(name: String) = runHostAction("addVSwitch") { hostId ->
        manage.hostNetworkAddVSwitch(hostId, name)
        applyHostJson(hostId, "addVSwitch")
    }

    fun hostNetworkAddPortgroup(name: String, vswitch: String, vlanId: Int) = runHostAction("addPortgroup") { hostId ->
        manage.hostNetworkAddPortgroup(hostId, name, vswitch, vlanId)
        applyHostJson(hostId, "addPortgroup")
    }

    fun hostNetworkSetDns(hostName: String, domainName: String, servers: List<String>) =
        runHostAction("setDns") { hostId ->
            manage.hostNetworkSetDns(hostId, hostName, domainName, servers)
            applyHostJson(hostId, "setDns")
        }

    fun hostDatetimeSetNtp(enabled: Boolean, servers: List<String>) = runHostAction("setNtp") { hostId ->
        manage.hostDatetimeSetNtp(hostId, enabled, servers)
        applyHostJson(hostId, "setNtp")
        loadHostSystemInfo(hostId)
    }

    fun hostAccountAdd(id: String, password: String, description: String) = runHostAction("accountAdd") { hostId ->
        manage.hostAccountAdd(hostId, id, password, description)
        applyHostJson(hostId, "accountAdd")
    }

    fun hostStorageRescan() = runHostAction("storageRescan") { hostId ->
        manage.hostStorageRescan(hostId)
        applyHostJson(hostId, "storageRescan")
    }

    fun hostSnmpSet(enabled: Boolean, target: String) = runHostAction("snmpSet") { hostId ->
        manage.hostSnmpSet(hostId, enabled, target)
        applyHostJson(hostId, "snmpSet")
        loadHostSystemInfo(hostId)
    }

    /** Обновление SSH-статуса (кнопка Refresh в карточке SSH). */
    fun hostSshStatus() {
        val ui = state.hostManage ?: return
        if (!ui.found || ui.ssh.busy) return
        viewModelScope.launch {
            val cur = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
            state = state.copy(hostManage = cur.copy(ssh = cur.ssh.copy(busy = true, error = null)))
            try {
                val st = manage.sshStatus(ui.hostId)
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
                state = state.copy(
                    hostManage = now.copy(
                        ssh = now.ssh.copy(
                            enabled = st.enabled,
                            reachable = st.reachable,
                            hostKeySha256 = st.hostKeySha256,
                            shellTimeoutSec = st.shellTimeoutSec,
                            busy = false,
                        ),
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = if (e is AppError) {
                    listOf(e.code.wire, e.message, e.hint).filter { it.isNotBlank() }.joinToString(" · ")
                } else {
                    e.message ?: "SSH status failed"
                }
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
                state = state.copy(hostManage = now.copy(ssh = now.ssh.copy(busy = false, error = text)))
            }
        }
    }

    /** Выполнение whitelist-команды SSH (свободная строка не передаётся). */
    fun hostSshExec(command: String, params: Map<String, String>) {
        val ui = state.hostManage ?: return
        if (!ui.found || ui.ssh.busy) return
        viewModelScope.launch {
            val cur = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
            state = state.copy(hostManage = cur.copy(ssh = cur.ssh.copy(busy = true, error = null, result = null)))
            try {
                val dto: SshExecDto = manage.sshExec(
                    ui.hostId,
                    command,
                    params.mapValues { JsonPrimitive(it.value) },
                )
                var now = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
                var host = now.copy(
                    ssh = now.ssh.copy(
                        busy = false,
                        error = null,
                        result = SshResultUi(
                            command = command,
                            stdout = dto.stdout,
                            stderr = dto.stderr,
                            exitCode = dto.exitCode,
                            durationMs = dto.durationMs,
                            mutating = dto.mutating,
                        ),
                    ),
                )
                when (command) {
                    "system.maintenance.enter" -> host = host.copy(inMaintenanceMode = true)
                    "system.maintenance.exit" -> host = host.copy(inMaintenanceMode = false)
                    "system.service.list" -> {
                        val parsed = ServiceListParser.parse(dto.stdout)
                        if (parsed.isNotEmpty()) {
                            host = host.copy(
                                services = parsed.map { HostServiceUi(it.id, it.id, it.running) },
                                servicesLoaded = true,
                            )
                        }
                    }
                    "system.service.set" -> {
                        val id = params["id"].orEmpty()
                        val running = params["enabled"].equals("true", ignoreCase = true)
                        if (id.isNotEmpty()) {
                            host = host.copy(
                                services = host.services.map { if (it.id == id) it.copy(running = running) else it },
                            )
                        }
                    }
                }
                state = state.copy(hostManage = host)
                now = host
                if (now.ssh.result?.mutating == true && state.online) {
                    runCatching { engine.poll(ui.hostId, fast = true) }
                    refreshSummary(ui.hostId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = if (e is AppError) {
                    listOf(e.code.wire, e.message, e.hint).filter { it.isNotBlank() }.joinToString(" · ")
                } else {
                    e.message ?: "SSH command failed"
                }
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
                state = state.copy(hostManage = now.copy(ssh = now.ssh.copy(busy = false, error = text)))
            }
        }
    }

    /** Чтение системного лога хоста через SSH (whitelist файлов). */
    fun hostLogsLoad(file: String, lines: Int) {
        val ui = state.hostManage ?: return
        if (!ui.found || ui.logsLoading) return
        viewModelScope.launch {
            val cur = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
            state = state.copy(hostManage = cur.copy(logsLoading = true, logsError = null, logsFile = file))
            try {
                val dto = manage.hostLogsTail(ui.hostId, file, lines)
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
                state = state.copy(
                    hostManage = now.copy(logs = dto.lines, logsFile = file, logsLoading = false, logsError = null),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val text = if (e is AppError) {
                    listOf(e.code.wire, e.message, e.hint).filter { it.isNotBlank() }.joinToString(" · ")
                } else {
                    e.message ?: "logs failed"
                }
                val now = state.hostManage?.takeIf { it.hostId == ui.hostId } ?: return@launch
                state = state.copy(hostManage = now.copy(logsLoading = false, logsError = text))
            }
        }
    }

    fun hostManageClearMessage() {
        val ui = state.hostManage ?: return
        state = state.copy(hostManage = ui.copy(message = null))
    }

    private fun loadSavedPassword(url: String) {
        val hostKey = SettingsStore.hostKeyOf(url)
        val saved = runCatching { secure.password(hostKey) }.getOrNull()
        state = state.copy(
            password = saved ?: "",
            // Нет сохранённого пароля — оставляем выбор пользователя (в мастере по умолчанию true).
            rememberPassword = if (saved != null) true else state.rememberPassword,
            passwordVisible = false,
        )
    }

    fun setUrl(value: String) {
        val oldKey = SettingsStore.hostKeyOf(state.url)
        val newKey = SettingsStore.hostKeyOf(value)
        if (newKey != oldKey) {
            val oldSaved = runCatching { secure.password(oldKey) }.getOrNull()
            val untouched = state.password.isEmpty() || state.password == oldSaved
            state = state.copy(url = value)
            if (untouched) loadSavedPassword(value)
        } else {
            state = state.copy(url = value)
        }
    }

    fun setUser(value: String) {
        state = state.copy(user = value)
    }

    fun setPassword(value: String) {
        state = state.copy(password = value)
    }

    fun togglePasswordVisible() {
        state = state.copy(passwordVisible = !state.passwordVisible)
    }

    /** Опция «Сохранить пароль»: снятие галочки сразу удаляет пароль из vpod_secure. */
    fun setRememberPassword(value: Boolean) {
        state = state.copy(rememberPassword = value)
        if (!value) {
            val hostKey = SettingsStore.hostKeyOf(state.url)
            viewModelScope.launch { runCatching { secure.deletePassword(hostKey) } }
        }
    }

    fun setLegacyTls(value: Boolean) {
        state = state.copy(legacyTls = value)
    }

    fun clearError() {
        state = state.copy(error = null)
    }

    fun clearInfoMessage() {
        state = state.copy(infoMessage = null)
    }

    fun dismissProbe() {
        pendingEditSave = null
        state = state.copy(probe = null, pendingConnect = false)
    }

    fun dismissAbout() {
        state = state.copy(about = null)
    }

    fun dismissConnectTest() {
        state = state.copy(connectTest = null)
    }

    // --------------------------------- этап 15: экран «О программе»

    /** Открытие полноценного экрана «О программе» (Donate, Update, About). */
    fun openAboutScreen() {
        // Найденное обновление сохраняется при переходе на экран About.
        state = state.copy(
            showAboutScreen = true,
            update = state.update.copy(message = "", error = ""),
        )
        showAbout()
    }

    fun closeAboutScreen() {
        state = state.copy(showAboutScreen = false)
    }

    /** Адреса для донатов — те же, что в Y-Node (с иконками криптовалют). */
    fun donations(): List<DonationUi> = listOf(
        DonationUi("Bitcoin", "bc1qdf9wryj6tnyyr7ed4dkfv03nn0dxjf27xshfcr", R.drawable.ic_donate_bitcoin),
        DonationUi("Ethereum", "0xE22FAB5337A5506D9e7Ef9D4914De4d963Fbbf88", R.drawable.ic_donate_ethereum),
        DonationUi("Solana", "7XcNM2M9rndFbJdjRtyycxkQXq8dPXEP87toiQX4EZfx", R.drawable.ic_donate_solana),
        DonationUi("Tron", "TCYpTxSmdPNp4fmRwtPGk3HHBf77FypeA", R.drawable.ic_donate_tron),
    )

    /** Переключатель «Check for updates automatically» (экран «О программе»). */
    fun setUpdateCheckEnabled(enabled: Boolean) {
        state = state.copy(updateCheckEnabled = enabled)
        viewModelScope.launch { runCatching { store.saveUpdateCheckEnabled(enabled) } }
    }

    /** Сообщение проверки обновлений показано (Snackbar) — очистить. */
    fun clearUpdateMessage() {
        val u = state.update
        if (u.message.isNotEmpty() || u.error.isNotEmpty()) {
            state = state.copy(update = u.copy(message = "", error = ""))
        }
    }

    fun copyDonation(donation: DonationUi) {
        val ctx = getApplication<Application>()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText(donation.name, donation.address))
        state = state.copy(infoMessage = ctx.getString(R.string.about_donation_copied, donation.name))
    }

    fun openSourceCode() {
        openUrl("https://github.com/MrKsey/vpod")
    }

    fun openReleasePage() {
        val url = state.update.releaseUrl.ifBlank { "https://github.com/MrKsey/vpod/releases" }
        openUrl(url)
    }

    private fun openUrl(url: String) {
        val ctx = getApplication<Application>()
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        }
    }

    /**
     * Проверка обновлений на GitHub Releases (репозиторий MrKsey/vpod).
     * [auto] — фоновая проверка при запуске: без сообщений «последняя версия»
     * и ошибок; диалог показывается только для версии, о которой ещё не сообщали.
     */
    fun checkForUpdates(auto: Boolean = false) {
        if (state.update.checking) return
        state = state.copy(
            update = UpdateUi(checking = true),
        )
        viewModelScope.launch {
            try {
                val current = appVersionName(getApplication())
                val body = withContext(Dispatchers.IO) { fetchLatestRelease() }
                val tag = body.first
                val version = tag.trim().removePrefix("v").removePrefix("V")
                val newer = isNewerVersion(version, current)
                var show = newer
                if (newer) {
                    val notified = runCatching { store.updateNotifiedVersion() }.getOrDefault("")
                    if (auto && version == notified) show = false
                    if (show) runCatching { store.saveUpdateNotifiedVersion(version) }
                }
                state = state.copy(
                    update = UpdateUi(
                        checking = false,
                        availableVersion = if (show) version else "",
                        notes = if (show) body.second else "",
                        releaseUrl = if (show) body.third else "",
                        message = if (!newer && !auto) {
                            getApplication<Application>().getString(R.string.about_update_latest)
                        } else {
                            ""
                        },
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(
                    update = UpdateUi(
                        checking = false,
                        error = if (auto) {
                            ""
                        } else {
                            getApplication<Application>().getString(
                                R.string.about_update_failed,
                                e.message ?: "network error",
                            )
                        },
                    ),
                )
            }
        }
    }

    /** GET api.github.com/repos/MrKsey/vpod/releases/latest → (tag_name, body, html_url). */
    private fun fetchLatestRelease(): Triple<String, String, String> {
        val conn = URL("https://api.github.com/repos/MrKsey/vpod/releases/latest").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "vPod-Android")
            val code = conn.responseCode
            if (code != 200) throw IllegalStateException("GitHub returned HTTP $code")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val obj = CoreEnvelope.json.parseToJsonElement(text).jsonObject
            val tag = (obj["tag_name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            if (tag.isEmpty()) throw IllegalStateException("The latest release has no tag")
            val notes = (obj["body"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            val url = (obj["html_url"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?: "https://github.com/MrKsey/vpod/releases"
            return Triple(tag, notes, url)
        } finally {
            conn.disconnect()
        }
    }

    /** Сравнение версий: true, если candidate новее current. */
    private fun isNewerVersion(candidate: String, current: String): Boolean {
        fun parse(v: String): List<Int>? {
            val core = v.trim().removePrefix("v").removePrefix("V").split("+").first().split("-").first()
            if (core.isEmpty()) return null
            val parts = core.split(".").map { it.toIntOrNull() ?: return null }
            return parts
        }
        val next = parse(candidate) ?: return false
        val now = parse(current) ?: return true
        val n = maxOf(next.size, now.size)
        for (i in 0 until n) {
            val a = next.getOrElse(i) { 0 }
            val b = now.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    /** Пароль для подключения: из поля или из vpod_secure (если включено сохранение). */
    private fun currentPassword(): String {
        if (state.password.isNotEmpty()) return state.password
        if (!state.rememberPassword) return ""
        return runCatching { secure.password(SettingsStore.hostKeyOf(state.url)) }.getOrNull().orEmpty()
    }

    /** «Проверить сертификат»: tls.probe без пароля, показать SHA-256/protocol/cipher. */
    fun probe() {
        if (state.busy) return
        viewModelScope.launch {
            state = state.copy(busy = true, error = null, pendingConnect = false)
            try {
                val url = state.url.trim()
                if (url.isBlank() || url == "https://" || url == "http://") {
                    state = state.copy(error = AppError.Internal("enter host address"))
                    return@launch
                }
                probeAndShow(url, pendingConnect = false)
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    /** «Подключиться»: session.connect с сохранённым TOFU-пином; без пина — сначала probe. */
    fun connect() {
        if (state.busy) return
        val url = state.url.trim()
        val user = state.user.trim()
        val pass = currentPassword()
        if (url.isBlank() || url == "https://" || url == "http://") {
            navigateAfterConnect = false
            state = state.copy(connectTest = ConnectTestUi(ok = false, error = AppError.Internal("enter host address")))
            return
        }
        if (user.isBlank()) {
            navigateAfterConnect = false
            state = state.copy(connectTest = ConnectTestUi(ok = false, error = AppError.Internal("enter user name")))
            return
        }
        if (pass.isEmpty()) {
            navigateAfterConnect = false
            state = state.copy(connectTest = ConnectTestUi(ok = false, error = AppError.Internal("enter password")))
            return
        }
        viewModelScope.launch {
            state = state.copy(busy = true, error = null)
            try {
                store.saveConnection(url, user, state.legacyTls)
                val hostKey = SettingsStore.hostKeyOf(url)
                val pin = store.pinFor(hostKey)
                if (pin == null) {
                    // Сертификат ещё не подтверждён: probe и диалог подтверждения (TOFU).
                    probeAndShow(url, pendingConnect = true)
                } else {
                    doConnect(hostKey, url, user, pass, pin)
                }
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    /** Подтверждение отпечатка в диалоге: сохранить пин (TOFU) и, если нужно, подключиться. */
    fun confirmProbe() {
        val p = state.probe ?: return
        if (state.busy) return
        viewModelScope.launch {
            state = state.copy(busy = true, error = null)
            try {
            val pin = SettingsStore.normalizePin(p.info.sha256)
            store.savePin(p.hostKey, pin)
            val pending = state.pendingConnect
            val edit = pendingEditSave
            pendingEditSave = null
            state = state.copy(probe = null, pendingConnect = false)
            if (edit != null) {
                applyEditHost(edit, pin = pin, hostKey = p.hostKey)
            } else if (pending) {
                val url = state.url.trim()
                val user = state.user.trim()
                val pass = currentPassword()
                if (pass.isNotEmpty()) {
                    doConnect(p.hostKey, url, user, pass, pin)
                } else {
                    navigateAfterConnect = false
                }
            }
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    fun disconnect() {
        if (state.busy) return
        viewModelScope.launch {
            state = state.copy(busy = true, error = null)
            try {
                stopPollingService()
                val hostKey = SettingsStore.hostKeyOf(state.url)
                val hostId = state.hostId ?: hostKey
                runCall("session.disconnect", argsOf(HostArgs(hostId)), hostId, 30)
                state = state.copy(
                    connected = false,
                    connectionInfo = null,
                    infoMessage = getApplication<Application>().getString(R.string.host_disconnected),
                )
                refreshSummary(hostId)
                if (state.dashboard?.hostId == hostId) loadDashboard(hostId)
                loadHosts()
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    /**
     * «Собрать»: полный сбор Collector (host.about/summary, inventory.vms/datastores/network,
     * sensors.list, events.query за 24 ч, perf.query за час + interval 300, caps.detect) с
     * сохранением в Room; в JSON результата — методы ядра и предупреждения.
     */
    fun collect() {
        if (state.busy) return
        if (!state.connected) {
            state = state.copy(error = AppError.Internal("connect to the host first"))
            return
        }
        viewModelScope.launch {
            state = state.copy(busy = true, error = null, infoMessage = null)
            try {
                val hostId = state.hostId ?: SettingsStore.hostKeyOf(state.url)
                val outcome = collector.collect(hostId, incremental = false)
                state = state.copy(resultJson = prettyJson.encodeToString(JsonElement.serializer(), outcome.raw))
                if (!outcome.ok) {
                    val code = ErrorCode.fromWire(outcome.errorCode) ?: ErrorCode.INTERNAL
                    state = state.copy(
                        error = AppError.Coded(code, outcome.errorMessage ?: "", "", false, null),
                    )
                }
                runCatching { AlertNotifier.process(getApplication(), hostId) }
                refreshSummary(hostId)
                if (state.dashboard?.hostId == hostId) loadDashboard(hostId)
                loadHosts()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(error = AppError.Internal(e.message ?: "collection failed"))
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    // ------------------------------------------------- этап 4: фон и офлайн

    /** Activity на переднем плане: запускаем PollingService для подключённого хоста. */
    fun onScreenVisible() {
        screenVisible = true
        viewModelScope.launch {
            loadHosts()
            val id = state.hostId
            if (state.connected && id != null) {
                startPollingService(id)
                refreshSummary(id)
                if (state.dashboard?.hostId == id) loadDashboard(id)
            } else if (id != null && state.online) {
                val host = runCatching { repo.getHost(id) }.getOrNull()
                if (host != null && host.enabled != 0 &&
                    runCatching { secure.hasPassword(SettingsStore.hostKeyOf(host.url)) }.getOrDefault(false)
                ) {
                    restoreSessionOnStart(host)
                }
            }
        }
    }

    /** Activity ушла в фон: частый опрос останавливаем (в фоне работает VpodWorker). */
    fun onScreenHidden() {
        screenVisible = false
        stopPollingService()
    }

    private fun startPollingService(hostId: String) {
        PollingService.start(getApplication(), hostId)
        if (!state.pollingActive) state = state.copy(pollingActive = true)
    }

    private fun stopPollingService() {
        PollingService.stop(getApplication())
        if (state.pollingActive) state = state.copy(pollingActive = false)
    }

    /**
     * Восстановление сессии после перезапуска процесса по сохранённому паролю
     * (vpod_secure). Без сохранённого пароля ничего не делает.
     */
    private suspend fun restoreSessionOnStart(host: HostEntity) {
        // init и onScreenVisible могут вызвать восстановление одновременно — один запуск.
        if (state.connected || restoring) return
        val hostKey = SettingsStore.hostKeyOf(host.url)
        val hasPwd = runCatching { secure.hasPassword(hostKey) }.getOrDefault(false)
        if (!hasPwd) return
        restoring = true
        sessionConnectingHostId = host.id
        updateConnecting()
        try {
            val res = runCatching { engine.ensureSession(host) }.getOrNull() ?: return
            if (res.connected) {
                state = state.copy(
                    connected = true,
                    connectionInfo = res.info,
                    hostId = host.id,
                )
                refreshSummary(host.id)
                if (screenVisible) startPollingService(host.id)
            } else {
                refreshSummary(host.id)
            }
            loadHosts()
            if (state.dashboard?.hostId == host.id) loadDashboard(host.id)
        } finally {
            restoring = false
            sessionConnectingHostId = null
            updateConnecting()
        }
    }

    /** Сеть вернулась: сбрасываем сетевой backoff и сразу возобновляем опрос/сессию. */
    private suspend fun onNetworkRestored() {
        val id = state.hostId ?: return
        runCatching { repo.clearBackoff(id) }
        if (!state.connected) {
            val host = runCatching { repo.getHost(id) }.getOrNull()
            if (host != null && host.enabled != 0) restoreSessionOnStart(host)
        } else if (screenVisible) {
            startPollingService(id)
        }
        refreshSummary(id)
        loadHosts()
        if (state.dashboard?.hostId == id) loadDashboard(id)
    }

    /** Отладочная кнопка: внеочередной запуск VpodWorker (проверка фонового опроса). */
    fun runWorkerNow() {
        if (!BuildConfig.DEBUG) return
        VpodWorkScheduler.runNow(getApplication())
        state = state.copy(infoMessage = getApplication<Application>().getString(R.string.worker_started))
    }

    // ------------------------------------------------------------ этап 3: UI

    fun openSettings() {
        state = state.copy(showSettings = true)
    }

    fun closeSettings() {
        state = state.copy(showSettings = false)
    }

    /** Сохранение настроек (Е.9): интервал опроса, ретеншен, лимит БД, «только чтение», тема. */
    fun saveSettings(
        pollSec: Int,
        rawHours: Int,
        days5m: Int,
        days1h: Int,
        sizeMb: Int,
        readOnly: Boolean,
        themeMode: String = state.themeMode,
        dynamicColor: Boolean = state.dynamicColor,
    ) {
        viewModelScope.launch {
            val base = state.settings.retention
            val retention = base.copy(
                rawHours = rawHours.toLong().coerceAtLeast(1),
                rollup5mDays = days5m.toLong().coerceAtLeast(1),
                rollup1hDays = days1h.toLong().coerceAtLeast(1),
                dbSizeLimitBytes = sizeMb.toLong().coerceAtLeast(1) * 1024 * 1024,
            )
            val interval = pollSec.coerceAtLeast(10)
            store.savePollInterval(interval)
            store.saveRetention(retention)
            store.saveReadOnly(readOnly)
            store.saveThemeMode(themeMode)
            store.saveDynamicColor(dynamicColor)
            val settings = state.settings.copy(
                pollIntervalSec = interval,
                retention = retention,
                readOnly = readOnly,
                themeMode = themeMode,
                dynamicColor = dynamicColor,
            )
            state = state.copy(
                settings = settings,
                themeMode = themeMode,
                dynamicColor = dynamicColor,
                showSettings = false,
                infoMessage = getApplication<Application>().getString(R.string.settings_saved),
            )
            state.hostId?.let { id -> runCatching { repo.setPollInterval(id, interval) } }
        }
    }

    /** Экспорт JSON из Room за последние 24 часа + шаринг файла (CSV убран, этап 15). */
    fun exportJson() = export()

    private fun export() {
        val hostId = state.hostId ?: state.summary?.hostId ?: return
        if (state.busy) return
        viewModelScope.launch {
            state = state.copy(busy = true, error = null)
            try {
                val ctx = getApplication<Application>()
                val now = System.currentTimeMillis()
                val outDir = File(ctx.filesDir, "vpod/export")
                val res = repo.exportJson(hostId, now - 24 * 3_600_000L, now, outDir)
                state = state.copy(infoMessage = ctx.getString(R.string.export_done, res.file.name, res.rows))
                shareFile(res.file, "application/json")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = state.copy(error = AppError.Internal(e.message ?: "export failed"))
            } finally {
                state = state.copy(busy = false)
            }
        }
    }

    private fun shareFile(file: File, mime: String) {
        val ctx = getApplication<Application>()
        runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, ctx.getString(R.string.btn_share)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(chooser)
        }
    }

    /** Отладочный экран (только debug-сборка): БД, серии, выборка 1 ч и 24 ч. */
    fun openDebug() {
        if (!BuildConfig.DEBUG) return
        viewModelScope.launch {
            val hostId = state.hostId ?: SettingsStore.hostKeyOf(state.url)
            val stats = runCatching { repo.debugStats(hostId) }.getOrNull() ?: return@launch
            val now = System.currentTimeMillis()
            val mor = runCatching { repo.hostSystemMor(hostId) }.getOrNull()
            val defs = runCatching { repo.listMetricDefs(hostId) }.getOrDefault(emptyList())
            val metricKey = defs.firstOrNull { it.metricKey == "cpu.usage.average" }?.metricKey
                ?: defs.firstOrNull { it.entityType == EntityTypes.HOST_SYSTEM }?.metricKey

            suspend fun check(fromMs: Long): SeriesCheck? {
                if (mor == null || metricKey == null) return null
                val r: SeriesQueryResult = runCatching {
                    repo.querySeries(hostId, EntityTypes.HOST_SYSTEM, mor, metricKey, fromMs, now)
                }.getOrNull() ?: return null
                val values = r.points.map { it.value }
                return SeriesCheck(
                    metricKey = metricKey,
                    resolution = r.resolution,
                    points = r.points.size,
                    rawPoints = r.rawPoints,
                    hasGaps = r.hasGaps,
                    avg = if (values.isEmpty()) null else values.average(),
                    min = values.minOrNull(),
                    max = values.maxOrNull(),
                )
            }

            val s1 = check(now - 3_600_000L)
            val s24 = check(now - 24 * 3_600_000L)
            state = state.copy(debug = DebugUiState(stats, s1, s24, now), showDebug = true)
        }
    }

    fun closeDebug() {
        state = state.copy(showDebug = false)
    }

    fun copyResult() {
        val text = state.resultJson ?: return
        val ctx = getApplication<Application>()
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("vPod JSON", text))
        state = state.copy(infoMessage = ctx.getString(R.string.copied))
    }

    fun shareResult() {
        val text = state.resultJson ?: return
        val ctx = getApplication<Application>()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "vPod JSON")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, ctx.getString(R.string.btn_share)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { ctx.startActivity(chooser) }
    }

    /** «О программе»: versionName, versionCode, SHA-256 подписи, версия Go-ядра (З.4). */
    fun showAbout() {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val coreVersion = VpodCore.coreVersion()
            val coreInfo = runCatching { VpodCore.call("core.version") }.getOrNull()
                ?.let { res ->
                    runCatching { CoreEnvelope.json.decodeFromJsonElement<CoreVersionInfo>(res.data) }.getOrNull()
                }
            state = state.copy(
                about = AboutInfo(
                    versionName = appVersionName(app),
                    versionCode = appVersionCode(app),
                    certSha256 = signatureSha256(app),
                    coreVersion = coreVersion,
                    govmomi = coreInfo?.govmomi ?: "",
                    goVersion = coreInfo?.go ?: "",
                )
            )
        }
    }

    private fun appVersionName(app: Application): String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: ""
    }.getOrDefault("")

    private fun appVersionCode(app: Application): Long = runCatching {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    }.getOrDefault(0L)

    private fun signatureSha256(app: Application): String {
        return try {
            val bytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                info.signatures?.firstOrNull()?.toByteArray()
            }
            if (bytes == null) return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            digest.joinToString(":") { String.format(Locale.US, "%02X", it) }
        } catch (_: Exception) {
            ""
        }
    }

    private suspend fun probeAndShow(url: String, pendingConnect: Boolean) {
        val res = runCall("tls.probe", argsOf(ProbeArgs(url, legacy = state.legacyTls)), timeoutSec = 30)
        if (res == null) {
            navigateAfterConnect = false
            // «Test connection»: ошибка probe показывается всплывающим окном.
            if (pendingConnect) {
                state = state.copy(
                    connectTest = ConnectTestUi(ok = false, error = state.error),
                    error = null,
                )
            }
            return
        }
        val info = CoreEnvelope.json.decodeFromJsonElement<TlsProbeInfo>(res.data)
        val hostKey = SettingsStore.hostKeyOf(url)
        val saved = store.pinFor(hostKey)
        state = state.copy(probe = ProbeUiState(info, hostKey, saved), pendingConnect = pendingConnect)
    }

    private suspend fun doConnect(hostKey: String, url: String, user: String, pass: String, pin: String) {
        // Е.8: смена отпечатка — новый hostId (hostKey#pin8), старый хост помечается.
        val hostId = runCatching { repo.resolveHostId(hostKey, pin) }.getOrDefault(hostKey)
        val mode = if (state.legacyTls) "legacy" else "tofu"
        val args = argsOf(
            ConnectArgs(
                hostId = hostId,
                url = url,
                user = user,
                password = pass,
                tls = TlsModeDto(mode = mode, pinSha256 = pin),
                locale = Locale.getDefault().language,
            )
        )
        val res = runCall("session.connect", args, hostId, 30)
        if (res == null) {
            navigateAfterConnect = false
            // Ошибка подключения показывается всплывающим окном (как Check certificate).
            state = state.copy(
                connectTest = ConnectTestUi(ok = false, error = state.error, hostId = hostId),
                error = null,
            )
            return
        }
        val info = CoreEnvelope.json.decodeFromJsonElement<ConnectResultDto>(res.data)

        // Пароль: при включённой опции — в vpod_secure (EncryptedSharedPreferences),
        // иначе сохранённый ранее пароль удаляется. В Room/логи пароль не пишется.
        var saveFailed = false
        if (state.rememberPassword) {
            val saved = runCatching { secure.savePassword(hostKey, pass) }.getOrDefault(false)
            saveFailed = !saved
        } else {
            runCatching { secure.deletePassword(hostKey) }
        }

        // Пароль в поле не очищаем: после «Test connection» он должен остаться
        // набранным (сессия при этом живёт в Go-ядре).
        state = state.copy(
            connected = true,
            connectionInfo = info,
            infoMessage = if (saveFailed) {
                getApplication<Application>().getString(R.string.password_save_failed)
            } else {
                null
            },
            hostId = hostId,
            connectTest = ConnectTestUi(ok = true, info = info, hostId = hostId),
        )
        runCatching { collector.onConnected(hostId, url, mode, pin, info, user) }
        // Этап 15: имя и акцентный цвет карточки, заданные в мастере добавления.
        runCatching {
            if (state.addAlias.isNotBlank()) repo.setAlias(hostId, state.addAlias.trim())
            if (state.addAccentColor >= 0) repo.setAccentColor(hostId, state.addAccentColor)
        }
        refreshSummary(hostId)
        loadHosts()
        if (state.dashboard?.hostId == hostId) loadDashboard(hostId)
        // Открытый экран хоста: foreground-сервис с базовым (60 с) и быстрым (20 с) опросом.
        if (screenVisible) startPollingService(hostId)
        // Мастер добавления: «Сохранить и открыть» — переходим на дашборд хоста.
        if (navigateAfterConnect) {
            navigateAfterConnect = false
            state = state.copy(navigateToDashboard = hostId)
        }
    }

    private suspend fun refreshSummary(hostId: String?) {
        val id = hostId ?: return
        val summary = runCatching { repo.summary(id) }.getOrNull() ?: return
        state = state.copy(summary = summary)
    }

    private suspend fun runCall(
        method: String,
        args: JsonObject,
        hostId: String? = null,
        timeoutSec: Int? = null,
    ): CoreCallResult? {
        val started = System.nanoTime()
        return try {
            val res = VpodCore.call(method, args, hostId = hostId, timeoutSec = timeoutSec)
            addStatus(CallStatus(method, true, res.durationMs, res.bytes, res.warnings.size))
            res
        } catch (e: AppError) {
            val ms = (System.nanoTime() - started) / 1_000_000
            addStatus(CallStatus(method, false, ms, e.message.toByteArray().size, errorCode = e.code.wire))
            state = state.copy(error = e)
            null
        }
    }

    private fun addStatus(status: CallStatus) {
        state = state.copy(statuses = (listOf(status) + state.statuses).take(20))
    }

    private inline fun <reified T> argsOf(value: T): JsonObject =
        CoreEnvelope.json.encodeToJsonElement(value).jsonObject
}
