package app.vpod.console.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.vpod.console.R
import app.vpod.console.core.DatastoreDto
import app.vpod.console.core.EventDto
import app.vpod.console.core.HostAboutDto
import app.vpod.console.core.PerfQueryResultDto
import app.vpod.console.core.SensorDto
import app.vpod.console.core.SeriesDto
import app.vpod.console.core.TaskDto
import app.vpod.console.core.VmDto
import app.vpod.console.data.EntityTypes
import app.vpod.console.data.MonitorRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose UI-тесты ключевых экранов этапов 5–7 (раздел 12 ТЗ): «Хосты», мастер
 * добавления (поля, показ пароля, опция сохранения), дашборд (плитки, кольца,
 * спарклайны, поиск и фильтр ВМ), графики (касание и удержание с перетаскиванием,
 * в том числе для ВМ), карточка ВМ, события/задачи и датчики оборудования.
 * ViewModel и Room — настоящие, БД очищается перед каждым тестом.
 */
@RunWith(AndroidJUnit4::class)
class UiScreensTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var app: Application
    private lateinit var repo: MonitorRepository

    private val hostId = "ui-host-1"

    @Before
    fun setUp() = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        repo = MonitorRepository.create(app)
        // Чистое состояние: удаляем хосты (каскадно данные) и сохранённые пароли.
        repo.listHosts().forEach { repo.deleteHost(it.id) }
    }

    private fun points(vararg pts: Pair<Long, Double>): List<List<JsonPrimitive>> =
        pts.map { listOf(JsonPrimitive(it.first), JsonPrimitive(it.second)) }

    /** Наполняет Room тестовым хостом: about, ВМ, хранилище, метрики, успешный опрос. */
    private suspend fun seedHost(now: Long = System.currentTimeMillis()) {
        repo.ensureHost(
            hostId = hostId,
            url = "https://ui.esxi.local/",
            tlsMode = "tofu",
            pinSha256 = "aa",
            alias = "UI Lab",
        )
        repo.saveHostAbout(
            hostId,
            HostAboutDto(
                name = "ui-esxi",
                version = "6.7.0",
                build = "17167734",
                apiVersion = "6.7.3",
                productLineId = "embeddedEsx",
                osType = "vmkernel",
                morId = "ha-host",
            ),
            now = now,
        )
        repo.saveDatastores(
            hostId,
            listOf(
                DatastoreDto(
                    morId = "ds-1",
                    name = "datastore1",
                    type = "VMFS",
                    capacityBytes = 1000L * 1024 * 1024 * 1024,
                    freeBytes = 400L * 1024 * 1024 * 1024,
                    accessible = true,
                ),
            ),
            now = now,
        )
        repo.saveVms(
            hostId,
            listOf(
                VmDto(
                    morId = "vm-1",
                    name = "web-01",
                    powerState = "poweredOn",
                    connectionState = "connected",
                    numCpu = 2,
                    memoryMB = 4096,
                    guestFullName = "Ubuntu Linux (64-bit)",
                    toolsStatus = "toolsOk",
                    guestIp = "10.0.0.5",
                    hostMor = "ha-host",
                    snapshotCount = 0,
                    cpuUsageMhz = 1200.0,
                    memoryUsageMb = 2048.0,
                ),
                VmDto(
                    morId = "vm-2",
                    name = "db-01",
                    powerState = "poweredOff",
                    numCpu = 4,
                    memoryMB = 8192,
                    guestFullName = "CentOS 7 (64-bit)",
                    toolsStatus = "toolsOld",
                ),
            ),
            now = now,
        )
        repo.savePerf(
            hostId,
            EntityTypes.HOST_SYSTEM,
            "ha-host",
            "ui-esxi",
            PerfQueryResultDto(
                series = listOf(
                    SeriesDto(
                        counter = "cpu.usage.average",
                        unit = "percent",
                        points = points(now - 20_000L to 12.0, now - 10_000L to 14.0),
                    ),
                    SeriesDto(
                        counter = "mem.usage.average",
                        unit = "percent",
                        points = points(now - 20_000L to 34.0, now - 10_000L to 36.0),
                    ),
                    SeriesDto(
                        counter = "sys.uptime.latest",
                        unit = "second",
                        points = points(now - 10_000L to 90_061.0),
                    ),
                ),
            ),
            now = now,
        )
        // Этап 7: метрики ВМ vm-1 (VirtualMachine) за последний час.
        repo.savePerf(
            hostId,
            EntityTypes.VIRTUAL_MACHINE,
            "vm-1",
            "web-01",
            PerfQueryResultDto(
                series = listOf(
                    SeriesDto(
                        counter = "cpu.usage.average",
                        unit = "percent",
                        points = points(now - 20_000L to 20.0, now - 10_000L to 22.0),
                    ),
                    SeriesDto(
                        counter = "mem.usage.average",
                        unit = "percent",
                        points = points(now - 20_000L to 38.0, now - 10_000L to 40.0),
                    ),
                    SeriesDto(
                        counter = "disk.usage.average",
                        unit = "kbps",
                        points = points(now - 10_000L to 5.0),
                    ),
                    SeriesDto(
                        counter = "net.usage.average",
                        unit = "kbps",
                        points = points(now - 10_000L to 100.0),
                    ),
                ),
            ),
            now = now,
        )
        repo.markPollSuccess(hostId, now)
        repo.markInventoryDone(hostId, now)
    }

    @Test
    fun hostsScreen_emptyState_showsHintAndAddButton() {
        val vm = MainViewModel(app)
        var addClicks = 0
        rule.setContent {
            VpodTheme {
                HostsScreen(
                    state = vm.state,
                    viewModel = vm,
                    onAddHost = { addClicks++ },
                    onOpenHost = {},
                )
            }
        }
        rule.waitUntil(10_000) { vm.state.hosts.isEmpty() }
        rule.onNodeWithText(app.getString(R.string.hosts_empty_title)).assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.hosts_empty_hint)).assertIsDisplayed()
        // Кнопка «Добавить хост» есть и в пустом состоянии, и в FAB.
        rule.onAllNodesWithText(app.getString(R.string.btn_add_host)).onFirst().performClick()
        rule.waitForIdle()
        assertEquals(1, addClicks)
    }

    @Test
    fun hostsScreen_showsHostCardFromRoom_andOpensDashboard() {
        runBlocking { seedHost() }
        val vm = MainViewModel(app)
        var opened: String? = null
        rule.setContent {
            VpodTheme {
                HostsScreen(
                    state = vm.state,
                    viewModel = vm,
                    onAddHost = {},
                    onOpenHost = { opened = it },
                )
            }
        }
        rule.waitUntil(10_000) { vm.state.hosts.any { it.hostId == hostId } }
        // Заголовок, версия+build, статус и метрики карточки.
        rule.onNodeWithText("UI Lab").assertIsDisplayed()
        rule.onNodeWithText(app.getString(R.string.host_version_line, "6.7.0", "17167734"))
            .assertExists()
        rule.onNodeWithText(app.getString(R.string.host_status_ok)).assertExists()
        // Последние точки серий: CPU 14 %, RAM 36 %.
        rule.onNodeWithText("14%").assertExists()
        rule.onNodeWithText("36%").assertExists()
        // 90061 с = 1 сутки 1 час.
        rule.onNodeWithText(app.getString(R.string.uptime_days_hours, 1L, 1L)).assertExists()
        rule.onNodeWithText(app.getString(R.string.metric_cpu)).assertExists()
        rule.onNodeWithText(app.getString(R.string.metric_ram)).assertExists()
        rule.onNodeWithText(app.getString(R.string.metric_free_space)).assertExists()
        // Этап 15: на карточке есть кнопки редактирования; отключение — только
        // для подключённого хоста (в тесте сессия не установлена).
        rule.onNodeWithTag("host_edit_$hostId").assertExists()
        rule.onNodeWithTag("host_disconnect_$hostId").assertDoesNotExist()
        // Клик по карточке открывает дашборд хоста.
        rule.onNodeWithTag("host_card_$hostId").performClick()
        rule.waitForIdle()
        assertEquals(hostId, opened)
    }

    @Test
    fun addHostScreen_wizardDefaultsPasswordToggleAndRememberOption() {
        val vm = MainViewModel(app)
        var backClicks = 0
        // Этап 15: мастер открывается с адресом «https://», сохранением пароля и legacy TLS.
        vm.openAddHost()
        rule.setContent {
            VpodTheme {
                AddHostScreen(state = vm.state, viewModel = vm, onBack = { backClicks++ })
            }
        }
        rule.onNodeWithText(app.getString(R.string.add_title)).assertIsDisplayed()
        rule.onNodeWithTag("field_url").assertExists()
        assertEquals(app.getString(R.string.host_default_url), vm.state.url)
        rule.onNodeWithTag("field_user").assertExists()
        rule.onNodeWithTag("field_password").performTextInput("Secret123")
        // Пароль скрыт: иконка «показать»; после клика — «скрыть».
        rule.onNodeWithContentDescription(app.getString(R.string.cd_show_password)).assertExists()
        rule.onNodeWithContentDescription(app.getString(R.string.cd_show_password)).performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription(app.getString(R.string.cd_hide_password)).assertExists()
        // Этап 15: имя карточки и акцентный цвет задаются сразу в мастере.
        rule.onNodeWithTag("field_alias").performTextInput("Lab stand")
        rule.waitForIdle()
        assertEquals("Lab stand", vm.state.addAlias)
        rule.onNodeWithText(app.getString(R.string.field_accent_color)).assertExists()
        rule.onNodeWithTag("add_host_colors").assertExists()
        rule.onNodeWithTag("accent_color_default").assertExists()
        rule.onNodeWithTag("accent_color_0").performClick()
        rule.waitForIdle()
        assertEquals(0, vm.state.addAccentColor)
        // Чекбокс «Сохранить пароль» включён по умолчанию: клик снимает галочку.
        // performScrollTo — на случай, если открытая клавиатура сдвинула форму.
        rule.onNodeWithText(app.getString(R.string.field_remember_password)).assertExists()
        assertTrue(vm.state.rememberPassword)
        assertTrue(vm.state.legacyTls)
        rule.onNodeWithTag("remember_password").performScrollTo().performClick()
        rule.waitForIdle()
        assertFalse(vm.state.rememberPassword)
        // Кнопки мастера.
        rule.onNodeWithText(app.getString(R.string.btn_probe)).assertExists()
        rule.onNodeWithText(app.getString(R.string.btn_test_connection)).assertExists()
        rule.onNodeWithText(app.getString(R.string.btn_save_and_open)).assertExists()
        // Назад.
        rule.onNodeWithContentDescription(app.getString(R.string.cd_back)).performClick()
        rule.waitForIdle()
        assertEquals(1, backClicks)
    }

    @Test
    fun dashboardScreen_showsTilesRingsSparklines_andFiltersVms() {
        runBlocking { seedHost() }
        val vm = MainViewModel(app)
        var openedGraphs = 0
        var openedVm: String? = null
        var openedEvents = 0
        var openedSensors = 0
        rule.setContent {
            VpodTheme {
                DashboardScreen(
                    state = vm.state,
                    viewModel = vm,
                    hostId = hostId,
                    onBack = {},
                    onOpenGraph = { openedGraphs++ },
                    onOpenVm = { openedVm = it },
                    onOpenEvents = { openedEvents++ },
                    onOpenSensors = { openedSensors++ },
                )
            }
        }
        rule.waitUntil(10_000) {
            vm.state.dashboard?.hostId == hostId && vm.state.dashboard?.found == true
        }
        // Заголовок — alias хоста.
        rule.onNodeWithText("UI Lab").assertIsDisplayed()
        // Секции: плитки, кольца, спарклайны.
        rule.onNodeWithText(app.getString(R.string.dashboard_tiles)).assertExists()
        rule.onNodeWithText(app.getString(R.string.dashboard_rings)).assertExists()
        rule.onNodeWithText(app.getString(R.string.dashboard_sparklines)).assertExists()
        // Плитка ВМ: 1 включена из 2.
        rule.onNodeWithText("1 / 2").assertExists()
        // CPU 14 % (последняя точка серии) есть в плитке, кольце и спарклайне.
        assertTrue(rule.onAllNodesWithText("14%").fetchSemanticsNodes().isNotEmpty())
        // Список ВМ: обе машины.
        rule.onNodeWithText(app.getString(R.string.dashboard_vms) + " (2)").assertExists()
        rule.onNodeWithText("web-01").assertExists()
        rule.onNodeWithText("db-01").assertExists()
        // Хранилище.
        rule.onNodeWithText("datastore1 · VMFS", substring = true).assertExists()

        // Прокручиваем вертикальный список к первой ВМ: чипы фильтра и поле
        // поиска находятся непосредственно над списком ВМ и станут видимыми.
        rule.onNodeWithText("web-01").performScrollTo()
        rule.waitForIdle()

        // Фильтр «Включены»: остаётся только web-01.
        rule.onNodeWithTag("vm_filter_RUNNING").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("web-01").assertExists()
        rule.onAllNodesWithText("db-01").assertCountEquals(0)

        // Фильтр «Все» + поиск «db»: остаётся только db-01.
        rule.onNodeWithTag("vm_filter_ALL").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("vm_search").performTextInput("db")
        rule.waitForIdle()
        rule.onNodeWithText("db-01").assertExists()
        rule.onAllNodesWithText("web-01").assertCountEquals(0)

        // Нет совпадений — пустое состояние списка ВМ.
        rule.onNodeWithTag("vm_search").performTextReplacement("nomatch")
        rule.waitForIdle()
        rule.onNodeWithText(app.getString(R.string.dashboard_vms_empty)).assertExists()

        // Кнопка «Графики» в шапке дашборда открывает экран графиков (этап 6).
        rule.onNodeWithContentDescription(app.getString(R.string.btn_graphs)).performClick()
        rule.waitForIdle()
        assertEquals(1, openedGraphs)

        // Этап 7: кнопки «События» и «Датчики» в шапке дашборда.
        rule.onNodeWithContentDescription(app.getString(R.string.btn_events)).performClick()
        rule.onNodeWithContentDescription(app.getString(R.string.btn_sensors)).performClick()
        rule.waitForIdle()
        assertEquals(1, openedEvents)
        assertEquals(1, openedSensors)

        // Этап 7: клик по карточке ВМ открывает карточку ВМ (сбрасываем поиск).
        rule.onNodeWithTag("vm_search").performTextReplacement("")
        rule.waitForIdle()
        rule.onNodeWithTag("vm_card_vm-1").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("vm-1", openedVm)
    }

    @Test
    fun graphsScreen_buildsFromRoom_rangesMetricsTapAndLongPressDrag() {
        runBlocking { seedHost() }
        val vm = MainViewModel(app)
        var backClicks = 0
        rule.setContent {
            VpodTheme {
                GraphsScreen(
                    state = vm.state,
                    viewModel = vm,
                    hostId = hostId,
                    initialMetric = "",
                    onBack = { backClicks++ },
                )
            }
        }
        rule.waitUntil(10_000) {
            val g = vm.state.graph
            g != null && g.hostId == hostId && g.found && !g.loading && g.points.isNotEmpty()
        }
        // По умолчанию — CPU за 1 ч; серия читается из Room (2 точки, без сети).
        assertEquals("cpu.usage.average", vm.state.graph?.metricKey)
        assertEquals(GraphRange.HOUR, vm.state.graph?.range)
        assertEquals(2, vm.state.graph?.points?.size)
        assertEquals("raw", vm.state.graph?.resolution)
        rule.onNodeWithText(app.getString(R.string.graphs_title)).assertExists()
        rule.onNodeWithTag("graph_canvas").assertExists()
        rule.onNodeWithTag("graph_stats").assertExists()
        rule.onNodeWithTag("graph_range_DAY").assertExists()
        rule.onNodeWithTag("graph_range_WEEK").assertExists()
        rule.onNodeWithTag("graph_range_MONTH").assertExists()

        // Диапазон 7 дн (агрегаты 5m ещё не строились) — пустое состояние.
        rule.onNodeWithTag("graph_range_WEEK").performClick()
        rule.waitUntil(10_000) { vm.state.graph?.range == GraphRange.WEEK && vm.state.graph?.loading == false }
        rule.onNodeWithText(app.getString(R.string.graphs_no_data)).assertExists()

        // Возврат на 1 ч — снова raw-точки из Room.
        rule.onNodeWithTag("graph_range_HOUR").performClick()
        rule.waitUntil(10_000) { vm.state.graph?.range == GraphRange.HOUR && vm.state.graph?.points?.size == 2 }

        // Выбор метрики RAM из списка metric_def хоста.
        rule.onNodeWithTag("graph_metric_mem.usage.average").performScrollTo().performClick()
        rule.waitUntil(10_000) {
            vm.state.graph?.metricKey == "mem.usage.average" && vm.state.graph?.loading == false
        }
        // Единица из metric_def — проценты (pct или исходное percent).
        assertTrue(GraphMath.isPercent(vm.state.graph?.unit.orEmpty()))
        assertEquals(2, vm.state.graph?.points?.size)

        // Касание в правой части области построения (после отступа 64 dp под
        // подписи оси Y) попадает в последние секунды часа и выбирает точку 36.0.
        // Доля X считается от области построения, а не от всей ширины Canvas,
        // поэтому выделяется точка под пальцем, а не левее него.
        rule.onNodeWithTag("graph_canvas").performScrollTo().performTouchInput {
            val leftPx = 64f * density
            val rightPx = 8f * density
            val plotW = (width - leftPx - rightPx).coerceAtLeast(1f)
            click(Offset(leftPx + plotW * 0.999f, center.y))
        }
        rule.waitUntil(3_000) { vm.state.graph?.selectedTs != null }
        var graph = vm.state.graph!!
        var selPoint = graph.points.first { it.ts == graph.selectedTs }
        assertEquals(36.0, selPoint.value, 1e-9)
        rule.onNodeWithTag("graph_selected").assertExists()
        rule.onNodeWithTag("graph_selected_time").assertExists()
        rule.onNodeWithTag("graph_selected_value").assertExists()
        var valueText = app.getString(
            R.string.graphs_point_value,
            GraphMath.formatValue(selPoint.value, graph.unit),
        )
        rule.onNodeWithText(valueText, substring = true).assertExists()

        // Удерживание и перетаскивание по полотну: выделение динамически
        // переходит к точке под пальцем (в левой части часа — более ранняя 34.0).
        rule.onNodeWithTag("graph_canvas").performTouchInput {
            val leftPx = 64f * density
            val rightPx = 8f * density
            val plotW = (width - leftPx - rightPx).coerceAtLeast(1f)
            val y = center.y
            down(Offset(leftPx + plotW * 0.999f, y))
            advanceEventTime(800L)
            moveTo(Offset(leftPx + plotW * 0.2f, y), delayMillis = 50L)
            advanceEventTime(50L)
            up()
        }
        rule.waitUntil(3_000) {
            val g = vm.state.graph ?: return@waitUntil false
            g.selectedTs != null && g.points.firstOrNull { it.ts == g.selectedTs }?.value == 34.0
        }
        graph = vm.state.graph!!
        selPoint = graph.points.first { it.ts == graph.selectedTs }
        assertEquals(34.0, selPoint.value, 1e-9)
        valueText = app.getString(
            R.string.graphs_point_value,
            GraphMath.formatValue(selPoint.value, graph.unit),
        )
        rule.onNodeWithText(valueText, substring = true).assertExists()

        // Масштабирование жестами убрано: кнопки сброса масштаба нет.
        rule.onNodeWithTag("graph_reset_zoom").assertDoesNotExist()

        // Возврат назад.
        rule.onNodeWithContentDescription(app.getString(R.string.cd_back)).performClick()
        rule.waitForIdle()
        assertEquals(1, backClicks)
    }

    @Test
    fun vmDetailScreen_showsCardConsumptionAndOpensGraphs() {
        runBlocking { seedHost() }
        val vm = MainViewModel(app)
        var openedMetric: String? = null
        var backClicks = 0
        rule.setContent {
            VpodTheme {
                VmDetailScreen(
                    state = vm.state,
                    viewModel = vm,
                    hostId = hostId,
                    morId = "vm-1",
                    onBack = { backClicks++ },
                    onOpenGraph = { openedMetric = it },
                )
            }
        }
        rule.waitUntil(10_000) {
            val v = vm.state.vmDetail
            v != null && v.hostId == hostId && v.morId == "vm-1" && v.found && !v.loading
        }
        rule.onNodeWithTag("vm_detail_content").assertExists()
        rule.onNodeWithText(app.getString(R.string.vm_detail_title)).assertExists()
        // Шапка и ресурсы ВМ из Room: имя, гостевая ОС, Tools, IP, снапшоты, хост.
        rule.onNodeWithText("web-01").assertExists()
        rule.onNodeWithText("Ubuntu Linux (64-bit)").assertExists()
        rule.onNodeWithTag("vm_resources").assertExists()
        rule.onNodeWithText(app.getString(R.string.vm_tools_ok)).assertExists()
        rule.onNodeWithText("10.0.0.5").assertExists()
        rule.onNodeWithText(app.getString(R.string.vm_snapshots_none)).assertExists()
        rule.onNodeWithText("UI Lab").assertExists()
        rule.onNodeWithText(app.getString(R.string.vm_memory_mb, 4096L)).assertExists()
        // Потребление: последние значения серий ВМ и quickStats.
        rule.onNodeWithText("22.0%").assertExists()
        rule.onNodeWithText("40.0%").assertExists()
        rule.onNodeWithText("5.0%").assertExists()
        // Network usage: значение в строке потребления и в спарклайне сети.
        rule.onAllNodesWithText("100.0 KB/s").assertCountEquals(2)
        rule.onNodeWithText("1200 MHz").assertExists()
        rule.onNodeWithText("2048.0 MB").assertExists()
        rule.onNodeWithText(app.getString(R.string.vm_graphs_hint)).assertExists()

        // Клик по спарклайну CPU открывает графики ВМ с этой метрикой.
        rule.onNodeWithTag("vm_spark_cpu").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("cpu.usage.average", openedMetric)
        // Кнопка «Графики» в шапке — все графики ВМ.
        rule.onNodeWithTag("vm_btn_graphs").performClick()
        rule.waitForIdle()
        assertEquals("", openedMetric)

        // Возврат назад.
        rule.onNodeWithContentDescription(app.getString(R.string.cd_back)).performClick()
        rule.waitForIdle()
        assertEquals(1, backClicks)
    }

    @Test
    fun graphsScreen_vm_usesVmMetricsFromRoom() {
        runBlocking { seedHost() }
        val vm = MainViewModel(app)
        rule.setContent {
            VpodTheme {
                GraphsScreen(
                    state = vm.state,
                    viewModel = vm,
                    hostId = hostId,
                    initialMetric = "",
                    vmMor = "vm-1",
                    onBack = {},
                )
            }
        }
        rule.waitUntil(10_000) {
            val g = vm.state.graph
            g != null && g.entityType == EntityTypes.VIRTUAL_MACHINE && g.found && !g.loading &&
                g.points.isNotEmpty()
        }
        val g = vm.state.graph!!
        assertEquals("vm-1", g.entityMorId)
        assertEquals("web-01", g.title)
        assertEquals("cpu.usage.average", g.metricKey)
        assertEquals(2, g.points.size)
        // В списке метрик — серии ВМ (CPU/RAM/диск/сеть), а не счётчики хоста.
        assertTrue(g.metrics.any { it.key == "mem.usage.average" })
        assertTrue(g.metrics.any { it.key == "disk.usage.average" })
        assertTrue(g.metrics.any { it.key == "net.usage.average" })
        assertTrue(g.metrics.none { it.key == "sys.uptime.latest" })
        rule.onNodeWithText("web-01").assertExists()

        // Переключение на RAM: две точки из Room.
        rule.onNodeWithTag("graph_metric_mem.usage.average").performScrollTo().performClick()
        rule.waitUntil(10_000) {
            vm.state.graph?.metricKey == "mem.usage.average" && vm.state.graph?.loading == false
        }
        assertEquals(2, vm.state.graph?.points?.size)

        // Касание правого края области построения выделяет последнюю точку 40.0 %.
        rule.onNodeWithTag("graph_canvas").performScrollTo().performTouchInput {
            val leftPx = 64f * density
            val rightPx = 8f * density
            val plotW = (width - leftPx - rightPx).coerceAtLeast(1f)
            click(Offset(leftPx + plotW * 0.999f, center.y))
        }
        rule.waitUntil(3_000) { vm.state.graph?.selectedTs != null }
        val selected = vm.state.graph!!.let { gg -> gg.points.first { it.ts == gg.selectedTs } }
        assertEquals(40.0, selected.value, 1e-9)
    }

    @Test
    fun eventsScreen_showsEventsFilterSearchAndTasks() {
        val now = System.currentTimeMillis()
        runBlocking {
            seedHost(now)
            repo.saveEvents(
                hostId,
                listOf(
                    EventDto(
                        key = 101L,
                        tsMs = now - 60_000L,
                        type = "HostSyncFailedEvent",
                        severity = "error",
                        message = "Host sync failed on web-01",
                        vmMor = "vm-1",
                        userName = "root",
                    ),
                    EventDto(
                        key = 102L,
                        tsMs = now - 120_000L,
                        type = "VmPoweredOnEvent",
                        severity = "warning",
                        message = "CPU ready warning",
                        vmMor = "vm-1",
                        userName = "root",
                    ),
                    EventDto(
                        key = 103L,
                        tsMs = now - 180_000L,
                        type = "TaskEvent",
                        severity = "info",
                        message = "Task completed",
                        vmMor = null,
                        userName = "admin",
                    ),
                ),
                now,
            )
            repo.saveTasks(
                hostId,
                listOf(
                    TaskDto(
                        key = "task-1",
                        tsMs = now - 60_000L,
                        description = "Reconfigure virtual machine",
                        state = "success",
                        progress = 100,
                        entityName = "web-01",
                    ),
                    TaskDto(
                        key = "task-2",
                        tsMs = now - 120_000L,
                        description = "Clone virtual machine",
                        state = "error",
                        progress = 40,
                        errorMsg = "not enough disk space",
                        entityName = "db-01",
                    ),
                ),
                now,
            )
        }
        val vm = MainViewModel(app)
        rule.setContent {
            VpodTheme {
                EventsScreen(state = vm.state, viewModel = vm, hostId = hostId, onBack = {})
            }
        }
        rule.waitUntil(10_000) {
            val ev = vm.state.events
            ev != null && ev.hostId == hostId && ev.found && !ev.loading &&
                ev.events.size == 3 && ev.tasks.size == 2
        }
        rule.onNodeWithTag("events_content").assertExists()
        rule.onNodeWithText(app.getString(R.string.events_tab_events, 3)).assertExists()
        rule.onNodeWithText(app.getString(R.string.events_tab_tasks, 2)).assertExists()
        // Лента событий: сообщение, важность, имя ВМ из entity и пользователь.
        rule.onNodeWithText("Host sync failed on web-01").assertExists()
        rule.onNodeWithText("CPU ready warning").assertExists()
        rule.onNodeWithText("Task completed").assertExists()
        // Имя ВМ из entity подставлено в оба события web-01.
        rule.onAllNodesWithText("VM: web-01", substring = true).assertCountEquals(2)
        rule.onAllNodesWithText("User: root", substring = true).assertCountEquals(2)

        // Фильтр «Errors»: остаётся только ошибка.
        rule.onNodeWithTag("event_filter_ERROR").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Host sync failed on web-01").assertExists()
        rule.onAllNodesWithText("CPU ready warning").assertCountEquals(0)
        rule.onAllNodesWithText("Task completed").assertCountEquals(0)

        // «All» + поиск по пользователю admin: остаётся только info-событие.
        rule.onNodeWithTag("event_filter_ALL").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("event_search").performTextInput("admin")
        rule.waitForIdle()
        rule.onNodeWithText("Task completed").assertExists()
        rule.onAllNodesWithText("Host sync failed on web-01").assertCountEquals(0)

        // Нет совпадений — пустое состояние фильтра.
        rule.onNodeWithTag("event_search").performTextReplacement("nomatch")
        rule.waitForIdle()
        rule.onNodeWithTag("events_empty_filtered").assertExists()
        rule.onNodeWithTag("event_search").performTextReplacement("")
        rule.waitForIdle()

        // Вкладка «Tasks»: описание, состояние, прогресс и ошибка задачи.
        rule.onNodeWithTag("events_tab_tasks").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Reconfigure virtual machine").assertExists()
        rule.onNodeWithText("Clone virtual machine").assertExists()
        rule.onNodeWithText(app.getString(R.string.task_state_success)).assertExists()
        rule.onNodeWithText(app.getString(R.string.task_state_error)).assertExists()
        rule.onNodeWithText("not enough disk space").assertExists()
    }

    @Test
    fun sensorsScreen_emptyStateAndSensorsList() {
        runBlocking { seedHost() }
        val vm = MainViewModel(app)
        rule.setContent {
            VpodTheme {
                SensorsScreen(state = vm.state, viewModel = vm, hostId = hostId, onBack = {})
            }
        }
        rule.waitUntil(10_000) {
            val s = vm.state.sensors
            s != null && s.hostId == hostId && s.found && !s.loading
        }
        // На 6.7 без IPMI список пуст — показывается пояснение.
        rule.onNodeWithTag("sensors_empty").assertExists()
        rule.onNodeWithText(app.getString(R.string.sensors_empty_title)).assertExists()
        rule.onNodeWithText(app.getString(R.string.sensors_empty_hint)).assertExists()

        // Добавляем датчики в Room и перечитываем экран (без сети).
        runBlocking {
            repo.saveSensors(
                hostId,
                listOf(
                    SensorDto(
                        id = "t1",
                        name = "CPU Temp",
                        sensorType = "Temperature",
                        value = 45.0,
                        unit = "degrees C",
                        status = "Green",
                    ),
                    SensorDto(
                        id = "f1",
                        name = "Fan 1",
                        sensorType = "Fan",
                        value = 3200.0,
                        unit = "RPM",
                        status = "Yellow",
                    ),
                ),
                System.currentTimeMillis(),
            )
        }
        rule.runOnIdle { vm.onSensorsScreenShown() }
        rule.waitUntil(10_000) { vm.state.sensors?.sensors?.size == 2 }
        rule.onNodeWithTag("sensors_empty").assertDoesNotExist()
        rule.onNodeWithTag("sensors_summary").assertExists()
        rule.onNodeWithText(app.getString(R.string.sensors_summary, 2, 1, 1, 0)).assertExists()
        rule.onNodeWithText("CPU Temp").assertExists()
        rule.onNodeWithText("45 °C").assertExists()
        rule.onNodeWithText("Fan 1").assertExists()
        rule.onNodeWithText("3200 rpm").assertExists()
        rule.onNodeWithText(app.getString(R.string.sensors_status_ok)).assertExists()
        rule.onNodeWithText(app.getString(R.string.sensors_status_warning)).assertExists()
    }

    /** Этап 15: экран «О программе» вместо диалога (секции Donate, Update, About). */
    @Test
    fun aboutScreen_showsDonationsUpdateAndVersion() {
        val vm = MainViewModel(app)
        var backClicks = 0
        rule.setContent {
            VpodTheme {
                AboutScreen(state = vm.state, viewModel = vm, onBack = { backClicks++ })
            }
        }
        rule.onNodeWithTag("about_screen").assertExists()
        // Секции видны сразу (заголовок секции About дублируется подписью строки версии).
        rule.onNodeWithText(app.getString(R.string.about_section_donate)).assertExists()
        rule.onNodeWithText(app.getString(R.string.about_section_update)).assertExists()
        rule.onAllNodesWithText(app.getString(R.string.about_section_about)).onFirst().assertExists()
        // Адреса донатов (копируются по нажатию).
        vm.donations().forEach { donation ->
            rule.onNodeWithTag("donate_${donation.name.lowercase()}").assertExists()
        }
        rule.onNodeWithTag("about_check_updates").assertExists()
        rule.onNodeWithTag("about_update_auto").assertExists()

        // Данные о программе подгружаются асинхронно (версия APK, ядро, подпись).
        rule.runOnIdle { vm.openAboutScreen() }
        rule.waitUntil(10_000) { vm.state.about != null }
        val about = vm.state.about!!
        // Версия без versionCode: подпись «Version» и значение версии.
        rule.onNodeWithText(app.getString(R.string.about_version_label)).assertExists()
        rule.onNodeWithText(about.versionName).assertExists()
        rule.onNodeWithTag("about_source_code").performScrollTo().assertExists()

        // Назад.
        rule.onNodeWithContentDescription(app.getString(R.string.cd_back)).performClick()
        rule.waitForIdle()
        assertEquals(1, backClicks)
    }
}
