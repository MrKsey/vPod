package app.vpod.console.ui

import app.vpod.console.data.DatastoreRowData
import app.vpod.console.data.HostDashboardData
import app.vpod.console.data.HostMetrics
import app.vpod.console.data.HostOverview
import app.vpod.console.data.VmRowData
import app.vpod.console.data.db.HostEntity
import app.vpod.console.data.db.PollStateEntity
import app.vpod.console.data.db.SamplePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты чистых функций этапа 5 (DashboardMath): статусы хостов, заголовок,
 * фильтрация ВМ, нормализация спарклайнов, проценты, аптайм, форматирование,
 * маппинг данных Room в UI-модели.
 */
class DashboardMathTest {

    // ------------------------------------------------------------- статусы

    @Test
    fun statusOf_priorityDisabledThenErrorThenNoDataThenStaleThenOk() {
        // Отключённый хост важнее ошибки.
        assertEquals(HostStatus.DISABLED, DashboardMath.statusOf(false, "AUTH_FAILED", true, true))
        // Ошибка последней попытки важнее отсутствия успехов.
        assertEquals(HostStatus.ERROR, DashboardMath.statusOf(true, "NETWORK_UNREACHABLE", true, false))
        // Пустая строка кода ошибки — не ошибка.
        assertEquals(HostStatus.OK, DashboardMath.statusOf(true, "  ", false, true))
        // Успехов ещё не было.
        assertEquals(HostStatus.NO_DATA, DashboardMath.statusOf(true, null, true, false))
        // Данные устарели.
        assertEquals(HostStatus.STALE, DashboardMath.statusOf(true, null, true, true))
        // Всё в порядке.
        assertEquals(HostStatus.OK, DashboardMath.statusOf(true, null, false, true))
        // Нет активной сессии (Disconnect) — статус Disconnected, а не Online.
        assertEquals(HostStatus.DISCONNECTED, DashboardMath.statusOf(true, null, false, true, connected = false))
        // Ошибка важнее отключения.
        assertEquals(HostStatus.ERROR, DashboardMath.statusOf(true, "AUTH_FAILED", false, true, connected = false))
    }

    @Test
    fun connecting_overridesDisplayStatusExceptDisabled() {
        // Во время подключения показываем CONNECTING вместо stale/disconnected/no data.
        assertEquals(HostStatus.CONNECTING, HostStatus.STALE.withConnecting(true))
        assertEquals(HostStatus.CONNECTING, HostStatus.DISCONNECTED.withConnecting(true))
        assertEquals(HostStatus.CONNECTING, HostStatus.NO_DATA.withConnecting(true))
        // Без активного подключения статус не меняется.
        assertEquals(HostStatus.STALE, HostStatus.STALE.withConnecting(false))
        // Отключённый в БД хост остаётся Disabled.
        assertEquals(HostStatus.DISABLED, HostStatus.DISABLED.withConnecting(true))
    }

    // ------------------------------------------------------------- заголовок

    @Test
    fun hostTitle_aliasThenHostFromUrlThenDash() {
        assertEquals("Prod ESXi", DashboardMath.hostTitle("Prod ESXi", "https://192.0.2.10/"))
        assertEquals("Prod ESXi", DashboardMath.hostTitle("  Prod ESXi  ", "https://192.0.2.10/"))
        assertEquals("192.0.2.10", DashboardMath.hostTitle("", "https://192.0.2.10/"))
        assertEquals("esxi.local", DashboardMath.hostTitle("   ", "https://esxi.local/sdk/vimService"))
        // Некорректный URL — возвращается как есть, без исключения.
        assertEquals("not a url", DashboardMath.hostTitle("", "not a url"))
        assertEquals("—", DashboardMath.hostTitle("", "   "))
    }

    // ------------------------------------------------------------------- ВМ

    private fun vm(
        name: String,
        state: String,
        guest: String = "",
        ip: String? = null,
    ) = VmRowUi(
        morId = "vm-$name",
        name = name,
        powerState = state,
        numCpu = 2,
        memoryMB = 4096,
        guestFullName = guest,
        toolsStatus = "toolsOk",
        guestIp = ip,
        snapshotCount = null,
    )

    @Test
    fun vmStateHelpers() {
        val on = vm("a", "poweredOn")
        val off = vm("b", "poweredOff")
        val susp = vm("c", "suspended")
        assertTrue(on.isRunning)
        assertFalse(on.isStopped)
        assertTrue(off.isStopped)
        assertFalse(off.isRunning)
        assertTrue(susp.isSuspended)
        assertFalse(susp.isStopped)
        assertFalse(susp.isRunning)
    }

    @Test
    fun filterVms_byState() {
        val vms = listOf(
            vm("web-01", "poweredOn", "Ubuntu Linux (64-bit)", "10.0.0.5"),
            vm("db-01", "poweredOff", "CentOS 7 (64-bit)", "10.0.0.6"),
            vm("test-01", "suspended", "Windows 10 (64-bit)", null),
            vm("WEB-02", "poweredOn", "Debian GNU/Linux (64-bit)", null),
        )
        assertEquals(4, DashboardMath.filterVms(vms, "", VmFilter.ALL).size)
        assertEquals(listOf("web-01", "WEB-02"), DashboardMath.filterVms(vms, "", VmFilter.RUNNING).map { it.name })
        assertEquals(listOf("db-01"), DashboardMath.filterVms(vms, "", VmFilter.STOPPED).map { it.name })
        assertEquals(listOf("test-01"), DashboardMath.filterVms(vms, "", VmFilter.SUSPENDED).map { it.name })
        // Поиск без учёта регистра по имени.
        assertEquals(listOf("web-01", "WEB-02"), DashboardMath.filterVms(vms, " web ", VmFilter.ALL).map { it.name })
        // Поиск по гостевой ОС.
        assertEquals(listOf("db-01"), DashboardMath.filterVms(vms, "centos", VmFilter.ALL).map { it.name })
        // Поиск по IP.
        assertEquals(listOf("web-01"), DashboardMath.filterVms(vms, "10.0.0.5", VmFilter.ALL).map { it.name })
        // Поиск + фильтр состояния вместе.
        assertEquals(listOf("web-01"), DashboardMath.filterVms(vms, "10.0.0", VmFilter.RUNNING).map { it.name })
        // Ничего не найдено.
        assertTrue(DashboardMath.filterVms(vms, "nomatch", VmFilter.ALL).isEmpty())
    }

    // ---------------------------------------------------------- спарклайны

    @Test
    fun normalizePoints_emptyFlatAndLinear() {
        assertTrue(DashboardMath.normalizePoints(emptyList()).isEmpty())
        // Одна точка — середина шкалы.
        assertEquals(listOf(0.5f), DashboardMath.normalizePoints(listOf(SamplePoint(1L, 42.0))))
        // Плоская серия (min == max) — середина шкалы.
        assertEquals(
            listOf(0.5f, 0.5f, 0.5f),
            DashboardMath.normalizePoints(listOf(SamplePoint(1L, 7.0), SamplePoint(2L, 7.0), SamplePoint(3L, 7.0))),
        )
        // Линейная 10..20 → 0, 0.5, 1.
        val norm = DashboardMath.normalizePoints(
            listOf(SamplePoint(1L, 10.0), SamplePoint(2L, 15.0), SamplePoint(3L, 20.0)),
        )
        assertEquals(3, norm.size)
        assertEquals(0f, norm[0], 1e-6f)
        assertEquals(0.5f, norm[1], 1e-6f)
        assertEquals(1f, norm[2], 1e-6f)
    }

    @Test
    fun lastValue_returnsLastPointOrNull() {
        assertNull(DashboardMath.lastValue(emptyList()))
        assertEquals(12.5, DashboardMath.lastValue(listOf(SamplePoint(1L, 3.0), SamplePoint(2L, 12.5)))!!, 1e-9)
    }

    // ------------------------------------------------------------ проценты

    @Test
    fun clampPct_handlesNullNanAndBounds() {
        assertNull(DashboardMath.clampPct(null))
        assertNull(DashboardMath.clampPct(Double.NaN))
        assertNull(DashboardMath.clampPct(Double.POSITIVE_INFINITY))
        assertEquals(0.0, DashboardMath.clampPct(-5.0)!!, 1e-9)
        assertEquals(100.0, DashboardMath.clampPct(150.0)!!, 1e-9)
        assertEquals(42.5, DashboardMath.clampPct(42.5)!!, 1e-9)
    }

    @Test
    fun datastoreAndDiskUsedPct() {
        assertNull(DashboardMath.datastoreUsedPct(0, 0))
        assertEquals(60.0, DashboardMath.datastoreUsedPct(1000, 400)!!, 1e-9)
        // free > capacity не даёт отрицательной занятости.
        assertEquals(0.0, DashboardMath.datastoreUsedPct(1000, 1500)!!, 1e-9)

        val ds = listOf(
            DatastoreRowUi("ds1", "VMFS", capacityBytes = 1000, freeBytes = 400, accessible = true),
            DatastoreRowUi("ds2", "VMFS", capacityBytes = 3000, freeBytes = 1000, accessible = true),
            // Недоступное хранилище не участвует в расчёте.
            DatastoreRowUi("ds3", "NFS", capacityBytes = 9000, freeBytes = 0, accessible = false),
        )
        // (1000+3000 - 400-1000) / 4000 = 2600/4000 = 65 %.
        assertEquals(65.0, DashboardMath.diskUsedPct(ds)!!, 1e-9)
        assertNull(DashboardMath.diskUsedPct(emptyList()))
    }

    // --------------------------------------------------------------- аптайм

    @Test
    fun uptimeParts_convertsSeconds() {
        assertNull(DashboardMath.uptimeParts(null))
        assertNull(DashboardMath.uptimeParts(-1.0))
        assertNull(DashboardMath.uptimeParts(Double.NaN))
        assertEquals(UptimeParts(0, 0, 0), DashboardMath.uptimeParts(0.0))
        assertEquals(UptimeParts(0, 0, 1), DashboardMath.uptimeParts(90.0))
        assertEquals(UptimeParts(0, 1, 1), DashboardMath.uptimeParts(3661.0))
        // 1 сутки 2 часа 3 минуты.
        assertEquals(UptimeParts(1, 2, 3), DashboardMath.uptimeParts((86_400 + 2 * 3600 + 3 * 60).toDouble()))
        // 10 суток ровно.
        assertEquals(UptimeParts(10, 0, 0), DashboardMath.uptimeParts(10 * 86_400.0))
    }

    // ------------------------------------------------------- форматирование

    @Test
    fun formatBytes_units() {
        assertEquals("—", DashboardMath.formatBytes(-1))
        assertEquals("0 B", DashboardMath.formatBytes(0))
        assertEquals("1023 B", DashboardMath.formatBytes(1023))
        assertEquals("1.0 KB", DashboardMath.formatBytes(1024))
        assertEquals("1.5 KB", DashboardMath.formatBytes(1536))
        assertEquals("1.0 MB", DashboardMath.formatBytes(1024L * 1024))
        assertEquals("1.00 GB", DashboardMath.formatBytes(1024L * 1024 * 1024))
        assertEquals("2.50 TB", DashboardMath.formatBytes((2.5 * 1024 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun formatPct_roundsAndClamps() {
        assertEquals("—", DashboardMath.formatPct(null))
        assertEquals("0%", DashboardMath.formatPct(0.0))
        assertEquals("13%", DashboardMath.formatPct(12.6))
        assertEquals("100%", DashboardMath.formatPct(150.0))
        assertEquals("0%", DashboardMath.formatPct(-1.0))
    }

    // ---------------------------------------------------- маппинг UI-моделей

    @Test
    fun toHostCardUi_mapsFieldsAndStatus() {
        val host = HostEntity(
            id = "192.0.2.10:443",
            alias = "",
            url = "https://192.0.2.10/",
            user = "root",
            apiVersion = "6.7.3",
            productVersion = "6.7.0",
            build = "17167734",
            pollIntervalSec = 60,
            lastSuccessAt = 1_000_000L,
            enabled = 1,
        )
        val poll = PollStateEntity(
            hostId = host.id,
            lastPollAt = 1_000_000L,
            lastEventKey = null,
            lastPerfTs = 1_000_000L,
            lastInventoryAt = 1_000_000L,
            failCount = 2,
            backoffUntil = 1_500_000L,
        )
        val metrics = HostMetrics(
            cpuPct = 12.5,
            memPct = 61.0,
            uptimeSec = 90_061.0,
            diskPct = 40.0,
            datastoreTotalBytes = 4_000_000_000_000L,
            datastoreFreeBytes = 1_000_000_000_000L,
            vmsTotal = 5,
            vmsRunning = 3,
        )
        val card = DashboardMath.toHostCardUi(HostOverview(host, poll, stale = false, metrics = metrics))
        assertEquals(host.id, card.hostId)
        assertEquals("192.0.2.10", card.title)
        assertEquals(HostStatus.OK, card.status)
        assertEquals("6.7.0", card.productVersion)
        assertEquals("17167734", card.build)
        assertEquals(12.5, card.cpuPct!!, 1e-9)
        assertEquals(61.0, card.memPct!!, 1e-9)
        assertEquals(90_061.0, card.uptimeSec!!, 1e-9)
        assertEquals(1_000_000_000_000L, card.datastoreFreeBytes)
        assertEquals(4_000_000_000_000L, card.datastoreTotalBytes)
        assertEquals(5, card.vmsTotal)
        assertEquals(3, card.vmsRunning)
        assertEquals(2, card.failCount)
        assertEquals(1_500_000L, card.backoffUntil)
        assertTrue(card.enabled)

        // Хост с ошибкой последней попытки → ERROR; нулевой backoff скрывается.
        val failed = DashboardMath.toHostCardUi(
            HostOverview(
                host.copy(lastErrorCode = "AUTH_FAILED", enabled = 0),
                poll.copy(backoffUntil = 0L),
                stale = true,
                metrics = metrics.copy(cpuPct = 250.0),
            ),
        )
        assertEquals(HostStatus.DISABLED, failed.status)
        assertEquals("AUTH_FAILED", failed.errorCode)
        assertEquals(100.0, failed.cpuPct!!, 1e-9)
        assertNull(failed.backoffUntil)
        assertFalse(failed.enabled)
    }

    @Test
    fun toDashboardUi_notFoundAndFoundMapping() {
        val missing = DashboardMath.toDashboardUi(
            data = HostDashboardData(
                host = null,
                poll = null,
                stale = true,
                metrics = HostMetrics(null, null, null, null, 0, 0, 0, 0),
                vms = emptyList(),
                datastores = emptyList(),
                cpuSeries = emptyList(),
                memSeries = emptyList(),
                netSeries = emptyList(),
                diskSeries = emptyList(),
            ),
            hostId = "gone",
            connected = false,
            pollingActive = false,
            summary = null,
            vmQuery = "web",
            vmFilter = VmFilter.RUNNING,
            refreshing = true,
        )
        assertFalse(missing.found)
        assertEquals("gone", missing.hostId)
        assertEquals("web", missing.vmQuery)
        assertEquals(VmFilter.RUNNING, missing.vmFilter)
        assertTrue(missing.refreshing)

        val host = HostEntity(
            id = "h1",
            alias = "Lab",
            url = "https://lab.local/",
            productVersion = "7.0.3",
            build = "12345",
            apiVersion = "7.0.3.0",
            role = "Administrator",
            lastSuccessAt = 5000L,
        )
        val poll = PollStateEntity("h1", 5000L, null, 5000L, 5000L, 0, null)
        val data = HostDashboardData(
            host = host,
            poll = poll,
            stale = false,
            metrics = HostMetrics(10.0, 20.0, 3600.0, 30.0, 1000, 700, 2, 1),
            vms = listOf(
                VmRowData(
                    entityId = 1,
                    morId = "vm-1",
                    name = "web",
                    powerState = "poweredOn",
                    numCpu = 4,
                    memoryMB = 8192,
                    guestFullName = "Ubuntu",
                    toolsStatus = "toolsOk",
                    guestIp = "10.0.0.5",
                    snapshotCount = 1,
                ),
            ),
            datastores = listOf(
                DatastoreRowData(2, "datastore1", "VMFS", 1000, 400, true),
            ),
            cpuSeries = listOf(SamplePoint(1L, 10.0)),
            memSeries = emptyList(),
            netSeries = emptyList(),
            diskSeries = emptyList(),
        )
        val ui = DashboardMath.toDashboardUi(
            data = data,
            hostId = "h1",
            connected = true,
            pollingActive = true,
            summary = null,
        )
        assertTrue(ui.found)
        assertEquals("Lab", ui.title)
        assertEquals(HostStatus.OK, ui.status)
        assertEquals("Administrator", ui.role)
        assertTrue(ui.connected)
        assertTrue(ui.pollingActive)
        assertEquals(1, ui.vms.size)
        val vm = ui.vms.single()
        assertEquals("vm-1", vm.morId)
        assertEquals("web", vm.name)
        assertTrue(vm.isRunning)
        assertEquals(4, vm.numCpu)
        assertEquals(8192L, vm.memoryMB)
        assertEquals("10.0.0.5", vm.guestIp)
        assertEquals(1, vm.snapshotCount)
        val ds = ui.datastores.single()
        assertEquals("datastore1", ds.name)
        assertNotNull(ds.usedPct)
        assertEquals(60.0, ds.usedPct!!, 1e-9)
        assertEquals(1, ui.cpuSeries.size)
        assertTrue(ui.memSeries.isEmpty())
        assertEquals(VmFilter.ALL, ui.vmFilter)
    }
}
