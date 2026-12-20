package app.vpod.console.ui

import app.vpod.console.data.EventRowData
import app.vpod.console.data.SensorRowData
import app.vpod.console.data.TaskRowData
import app.vpod.console.data.VmDetailData
import app.vpod.console.data.db.SamplePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-тесты чистых функций этапа 7 (Stage7Math): состояние VMware Tools,
 * важность и фильтрация событий, статусы задач, датчики (единицы, значения,
 * сортировка, сводка), преобразование данных Room в UI-модели.
 */
class Stage7MathTest {

    // ----------------------------------------------------- VMware Tools

    @Test
    fun toolsState_mapsKnownStatuses() {
        assertEquals(Stage7Math.ToolsState.OK, Stage7Math.toolsState("toolsOk"))
        assertEquals(Stage7Math.ToolsState.OLD, Stage7Math.toolsState("toolsOld"))
        assertEquals(Stage7Math.ToolsState.NOT_RUNNING, Stage7Math.toolsState("toolsNotRunning"))
        assertEquals(Stage7Math.ToolsState.NOT_INSTALLED, Stage7Math.toolsState("toolsNotInstalled"))
        assertEquals(Stage7Math.ToolsState.UNMANAGED, Stage7Math.toolsState("toolsUnmanaged"))
        // Регистр не важен, пробелы обрезаются.
        assertEquals(Stage7Math.ToolsState.OK, Stage7Math.toolsState(" TOOLSOK "))
        assertEquals(Stage7Math.ToolsState.UNKNOWN, Stage7Math.toolsState(""))
        assertEquals(Stage7Math.ToolsState.UNKNOWN, Stage7Math.toolsState("weird"))
    }

    // ----------------------------------------------------- события

    private fun ev(
        key: String,
        severity: String,
        message: String,
        type: String = "Event",
        vmName: String? = null,
        userName: String = "",
    ) = EventRowUi(
        eventKey = key,
        ts = 1_700_000_000_000L,
        type = type,
        severity = Stage7Math.severityOf(severity),
        message = message,
        vmMor = if (vmName != null) "vm-1" else null,
        vmName = vmName,
        userName = userName,
    )

    @Test
    fun severityOf_mapsRawValues() {
        assertEquals(Stage7Math.Severity.ERROR, Stage7Math.severityOf("error"))
        assertEquals(Stage7Math.Severity.ERROR, Stage7Math.severityOf("ERROR"))
        assertEquals(Stage7Math.Severity.WARNING, Stage7Math.severityOf("warning"))
        assertEquals(Stage7Math.Severity.INFO, Stage7Math.severityOf("info"))
        assertEquals(Stage7Math.Severity.INFO, Stage7Math.severityOf(""))
    }

    @Test
    fun filterEvents_bySeverity() {
        val list = listOf(
            ev("1", "error", "Host error occurred", userName = "root"),
            ev("2", "warning", "CPU ready warning", vmName = "web-01"),
            ev("3", "info", "VM powered on", vmName = "db-01"),
        )
        assertEquals(3, Stage7Math.filterEvents(list, Stage7Math.EventFilter.ALL, "").size)
        assertEquals(listOf("1"), Stage7Math.filterEvents(list, Stage7Math.EventFilter.ERROR, "").map { it.eventKey })
        assertEquals(listOf("2"), Stage7Math.filterEvents(list, Stage7Math.EventFilter.WARNING, "").map { it.eventKey })
        assertEquals(listOf("3"), Stage7Math.filterEvents(list, Stage7Math.EventFilter.INFO, "").map { it.eventKey })
    }

    @Test
    fun filterEvents_byQueryAcrossFields() {
        val list = listOf(
            ev("1", "error", "Host error occurred", type = "HostSyncFailedEvent", userName = "root"),
            ev("2", "warning", "CPU ready warning", vmName = "web-01", userName = "admin"),
            ev("3", "info", "VM powered on", vmName = "db-01", userName = "root"),
        )
        // Поиск по сообщению (регистр не важен).
        assertEquals(listOf("2"), Stage7Math.filterEvents(list, Stage7Math.EventFilter.ALL, "READY").map { it.eventKey })
        // Поиск по имени ВМ.
        assertEquals(listOf("3"), Stage7Math.filterEvents(list, Stage7Math.EventFilter.ALL, "db-").map { it.eventKey })
        // Поиск по пользователю.
        assertEquals(listOf("2"), Stage7Math.filterEvents(list, Stage7Math.EventFilter.ALL, "admin").map { it.eventKey })
        // Поиск по типу события.
        assertEquals(listOf("1"), Stage7Math.filterEvents(list, Stage7Math.EventFilter.ALL, "syncfailed").map { it.eventKey })
        // Фильтр важности + поиск вместе.
        assertEquals(
            listOf("1"),
            Stage7Math.filterEvents(list, Stage7Math.EventFilter.ERROR, "root").map { it.eventKey },
        )
        // Нет совпадений.
        assertTrue(Stage7Math.filterEvents(list, Stage7Math.EventFilter.ALL, "nomatch").isEmpty())
        // Пустой запрос и пробелы — фильтр по важности не меняется.
        assertEquals(3, Stage7Math.filterEvents(list, Stage7Math.EventFilter.ALL, "   ").size)
    }

    // ----------------------------------------------------- задачи

    @Test
    fun taskState_mapsVsphereStates() {
        assertEquals(Stage7Math.TaskState.SUCCESS, Stage7Math.taskState("success"))
        assertEquals(Stage7Math.TaskState.ERROR, Stage7Math.taskState("error"))
        assertEquals(Stage7Math.TaskState.RUNNING, Stage7Math.taskState("running"))
        assertEquals(Stage7Math.TaskState.QUEUED, Stage7Math.taskState("queued"))
        assertEquals(Stage7Math.TaskState.SUCCESS, Stage7Math.taskState(" SUCCESS "))
        assertEquals(Stage7Math.TaskState.UNKNOWN, Stage7Math.taskState(""))
    }

    @Test
    fun toTaskRowUi_clampsProgressAndDropsBlankError() {
        val running = Stage7Math.toTaskRowUi(
            TaskRowData("t1", 100L, "Reconfigure VM", "running", 150, "  "),
        )
        assertEquals(Stage7Math.TaskState.RUNNING, running.state)
        assertEquals("running", running.rawState)
        assertEquals(100, running.progress)
        assertNull(running.errorMsg)

        val failed = Stage7Math.toTaskRowUi(
            TaskRowData("t2", 200L, "Clone VM", "error", -5, "not enough space"),
        )
        assertEquals(Stage7Math.TaskState.ERROR, failed.state)
        assertEquals(0, failed.progress)
        assertEquals("not enough space", failed.errorMsg)

        val noProgress = Stage7Math.toTaskRowUi(TaskRowData("t3", 300L, "Task", "success", null, null))
        assertNull(noProgress.progress)
        assertNull(noProgress.errorMsg)
    }

    // ----------------------------------------------------- датчики

    private fun sensor(
        id: String,
        name: String,
        type: String,
        value: Double? = 1.0,
        unit: String = "",
        status: String = "Green",
    ) = SensorRowUi(id, name, type, value, unit, status, Stage7Math.healthKind(status))

    @Test
    fun healthKind_mapsVsphereColorsAndWords() {
        assertEquals(Stage7Math.HealthKind.OK, Stage7Math.healthKind("Green"))
        assertEquals(Stage7Math.HealthKind.WARNING, Stage7Math.healthKind("Yellow"))
        assertEquals(Stage7Math.HealthKind.CRITICAL, Stage7Math.healthKind("Red"))
        assertEquals(Stage7Math.HealthKind.OK, Stage7Math.healthKind("ok"))
        assertEquals(Stage7Math.HealthKind.WARNING, Stage7Math.healthKind("warning"))
        assertEquals(Stage7Math.HealthKind.CRITICAL, Stage7Math.healthKind("critical"))
        assertEquals(Stage7Math.HealthKind.UNKNOWN, Stage7Math.healthKind(""))
        assertEquals(Stage7Math.HealthKind.UNKNOWN, Stage7Math.healthKind("blue"))
    }

    @Test
    fun normalizeSensorUnit_mapsBaseUnits() {
        assertEquals("°C", Stage7Math.normalizeSensorUnit("degrees C"))
        assertEquals("°C", Stage7Math.normalizeSensorUnit("Degrees C"))
        assertEquals("%", Stage7Math.normalizeSensorUnit("Percent"))
        assertEquals("rpm", Stage7Math.normalizeSensorUnit("RPM"))
        assertEquals("V", Stage7Math.normalizeSensorUnit("Volts"))
        assertEquals("W", Stage7Math.normalizeSensorUnit("Watts"))
        assertEquals("A", Stage7Math.normalizeSensorUnit("Amps"))
        assertEquals("MHz", Stage7Math.normalizeSensorUnit("Megahertz"))
        assertEquals("", Stage7Math.normalizeSensorUnit("  "))
        // Неизвестная единица сохраняется как есть.
        assertEquals("Weird Unit", Stage7Math.normalizeSensorUnit("Weird Unit"))
    }

    @Test
    fun formatSensorValue_formatsNumberAndUnit() {
        assertEquals("45 °C", Stage7Math.formatSensorValue(45.0, "degrees C"))
        assertEquals("36.5 °C", Stage7Math.formatSensorValue(36.5, "degrees C"))
        assertEquals("1.25 V", Stage7Math.formatSensorValue(1.25, "Volts"))
        assertEquals("3200 rpm", Stage7Math.formatSensorValue(3200.0, "RPM"))
        assertEquals("12%", Stage7Math.formatSensorValue(12.0, "Percent"))
        assertEquals("0", Stage7Math.formatSensorValue(0.0, ""))
        assertEquals("7", Stage7Math.formatSensorValue(7.0, "  "))
        // Нет данных — не ноль.
        assertEquals("—", Stage7Math.formatSensorValue(null, "degrees C"))
        assertEquals("—", Stage7Math.formatSensorValue(Double.NaN, "RPM"))
        assertEquals("—", Stage7Math.formatSensorValue(Double.POSITIVE_INFINITY, "Watts"))
    }

    @Test
    fun sortSensors_groupsByTypeThenNameIgnoringCase() {
        val list = listOf(
            sensor("f2", "fan 2", "Fan"),
            sensor("t1", "CPU Temp", "Temperature"),
            sensor("f1", "Fan 1", "Fan"),
            sensor("t2", "board temp", "Temperature"),
        )
        val sorted = Stage7Math.sortSensors(list)
        assertEquals(listOf("f1", "f2", "t2", "t1"), sorted.map { it.sensorId })
    }

    @Test
    fun sensorSummary_countsByHealth() {
        val list = listOf(
            sensor("1", "a", "Temperature", status = "Green"),
            sensor("2", "b", "Fan", status = "Yellow"),
            sensor("3", "c", "Fan", status = "Red"),
            sensor("4", "d", "Fan", status = "Green"),
            sensor("5", "e", "Fan", status = "?"),
        )
        val s = Stage7Math.sensorSummary(list)
        assertEquals(5, s.total)
        assertEquals(2, s.ok)
        assertEquals(1, s.warning)
        assertEquals(1, s.critical)

        val empty = Stage7Math.sensorSummary(emptyList())
        assertEquals(0, empty.total)
        assertEquals(0, empty.ok)
        assertEquals(0, empty.warning)
        assertEquals(0, empty.critical)
    }

    // ----------------------------------------------------- преобразования

    @Test
    fun toVmDetailUi_mapsFieldsAndClampsPercent() {
        val data = VmDetailData(
            entityId = 7L,
            morId = "vm-101",
            name = "web-01",
            powerState = "poweredOn",
            connectionState = "connected",
            numCpu = 2,
            memoryMB = 4096L,
            guestFullName = "Ubuntu Linux (64-bit)",
            toolsStatus = "toolsOk",
            guestIp = "10.0.0.5",
            hostMor = "ha-host",
            snapshotCount = 1,
            cpuMhz = 1234.0,
            memUsageMb = 2048.0,
            cpuPct = 14.0,
            memPct = 140.0,
            diskPct = -3.0,
            netKbps = 512.0,
            cpuSeries = listOf(SamplePoint(1L, 12.0), SamplePoint(2L, 14.0)),
            memSeries = emptyList(),
            netSeries = emptyList(),
            diskSeries = emptyList(),
            hostAlias = "UI Lab",
            hostUrl = "https://192.0.2.10/",
            stale = false,
            lastSuccessAt = 1_700_000_000_000L,
        )
        val ui = Stage7Math.toVmDetailUi(data, hostId = "h1", connected = true, refreshing = false)
        assertEquals("h1", ui.hostId)
        assertEquals("vm-101", ui.morId)
        assertTrue(ui.found)
        assertFalse(ui.loading)
        assertEquals("web-01", ui.name)
        assertTrue(ui.isRunning)
        assertFalse(ui.isSuspended)
        assertFalse(ui.isStopped)
        assertEquals("UI Lab", ui.hostTitle)
        assertEquals(14.0, ui.cpuPct!!, 1e-9)
        // Проценты зажимаются в 0..100, null остаётся null.
        assertEquals(100.0, ui.memPct!!, 1e-9)
        assertEquals(0.0, ui.diskPct!!, 1e-9)
        assertEquals(512.0, ui.netKbps!!, 1e-9)
        assertEquals(2, ui.cpuSeries.size)
        assertTrue(ui.hasMetrics)
    }

    @Test
    fun toVmDetailUi_withoutMetricsAndHostTitleFallsBackToUrl() {
        val data = VmDetailData(
            entityId = 1L,
            morId = "vm-1",
            name = "db-01",
            powerState = "poweredOff",
            connectionState = "connected",
            numCpu = null,
            memoryMB = null,
            guestFullName = "",
            toolsStatus = "",
            guestIp = null,
            hostMor = null,
            snapshotCount = null,
            cpuMhz = null,
            memUsageMb = null,
            cpuPct = null,
            memPct = null,
            diskPct = null,
            netKbps = null,
            cpuSeries = emptyList(),
            memSeries = emptyList(),
            netSeries = emptyList(),
            diskSeries = emptyList(),
            hostAlias = " ",
            hostUrl = "https://esxi.example.local/",
            stale = true,
            lastSuccessAt = null,
        )
        val ui = Stage7Math.toVmDetailUi(data, hostId = "h1", connected = false, refreshing = true)
        assertTrue(ui.isStopped)
        assertEquals("esxi.example.local", ui.hostTitle)
        assertFalse(ui.hasMetrics)
        assertTrue(ui.stale)
        assertTrue(ui.refreshing)
        assertNull(ui.cpuPct)
    }

    @Test
    fun toEventRowUi_andToSensorRowUi_mapFields() {
        val e = Stage7Math.toEventRowUi(
            EventRowData(
                eventKey = "k1",
                ts = 42L,
                type = "VmPoweredOnEvent",
                severity = "warning",
                message = "VM powered on",
                vmMor = "vm-1",
                vmName = "web-01",
                userName = "root",
            ),
        )
        assertEquals("k1", e.eventKey)
        assertEquals(42L, e.ts)
        assertEquals(Stage7Math.Severity.WARNING, e.severity)
        assertEquals("web-01", e.vmName)
        assertEquals("root", e.userName)

        val s = Stage7Math.toSensorRowUi(
            SensorRowData("t1", "CPU Temp", "Temperature", 45.0, "degrees C", "Yellow"),
        )
        assertEquals("t1", s.sensorId)
        assertEquals(Stage7Math.HealthKind.WARNING, s.health)
        assertEquals("45 °C", Stage7Math.formatSensorValue(s.value, s.unit))
    }

    @Test
    fun formatEventTime_hasDateAndTime() {
        val text = Stage7Math.formatEventTime(1_700_000_000_000L)
        assertTrue(text, Regex("""\d{2}\.\d{2} \d{2}:\d{2}:\d{2}""").matches(text))
    }
}
