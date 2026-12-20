package app.vpod.console.ui

import app.vpod.console.core.AppError

/**
 * Этапы 10–13 ТЗ: модели UI экрана управления ВМ (питание, снапшоты,
 * конфигурация, скриншот и логи vmware.log). Без зависимостей от ViewModel —
 * экран получает состояние и колбэки снаружи.
 */
data class TaskUi(
    val state: String = "",
    val progress: Int = 0,
    val errorMsg: String = "",
    val durationMs: Long = 0,
    val action: String = "",
)

data class SnapshotRowUi(
    val id: String,
    val name: String,
    val description: String,
    val createTimeMs: Long,
    val state: String,
    val quiesced: Boolean,
    val depth: Int,
    val current: Boolean,
)

data class VmDeviceUi(
    val key: Int,
    val kind: String,
    val label: String,
    val summary: String,
    val removable: Boolean,
)

data class VmConfigUi(
    val numCpus: Int,
    val memoryMB: Long,
    val cpuHotAddEnabled: Boolean,
    val memoryHotAddEnabled: Boolean,
    val guestFullName: String,
    val powerState: String,
    val extraConfig: List<Pair<String, String>>,
    val devices: List<VmDeviceUi>,
    val datastoreName: String,
    val datastoreFreeBytes: Long,
    val datastoreCapacityBytes: Long,
)

/** Вариант datastore для выпадающего списка при добавлении диска. */
data class DatastoreOptionUi(
    val name: String,
    val freeBytes: Long,
    val capacityBytes: Long,
)

data class VmScreenshotUi(
    val dataBase64: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val capturedAt: Long,
)

data class VmLogsUi(
    val file: String,
    val lines: List<String>,
    val totalBytes: Long,
    val truncated: Boolean,
    val loadedAt: Long,
)

data class VmManageUi(
    val hostId: String = "",
    val morId: String = "",
    val found: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val vmName: String = "",
    val powerState: String = "",
    val toolsStatus: String = "",
    val task: TaskUi? = null,
    val busyAction: String? = null,
    val snapshots: List<SnapshotRowUi> = emptyList(),
    val currentSnapshotId: String = "",
    val snapshotsLoading: Boolean = false,
    val config: VmConfigUi? = null,
    val configLoading: Boolean = false,
    val datastores: List<DatastoreOptionUi> = emptyList(),
    val screenshot: VmScreenshotUi? = null,
    val screenshotError: String? = null,
    val screenshotLoading: Boolean = false,
    val screenshotAuto: Boolean = false,
    val logs: VmLogsUi? = null,
    val logsLoading: Boolean = false,
    val logsError: String? = null,
    val logsLines: Int = 200,
    val message: String? = null,
    val error: AppError? = null,
)

data class VmManageActions(
    val refresh: () -> Unit,
    val loadSnapshots: () -> Unit,
    val loadConfig: () -> Unit,
    val powerOn: () -> Unit,
    val powerOff: () -> Unit,
    val suspendVm: () -> Unit,
    val resetVm: () -> Unit,
    val shutdownGuest: () -> Unit,
    val rebootGuest: () -> Unit,
    val snapshotCreate: (name: String, description: String, memory: Boolean, quiesce: Boolean) -> Unit,
    val snapshotRevert: (snapshotId: String) -> Unit,
    val snapshotRemove: (snapshotId: String, removeChildren: Boolean) -> Unit,
    val snapshotRemoveAll: () -> Unit,
    val configSet: (numCpus: Int?, memoryMB: Long?, extraConfig: Map<String, String>, extraConfigRemove: List<String>) -> Unit,
    val diskAdd: (capacityGB: Long, thin: Boolean, datastore: String) -> Unit,
    val deviceRemove: (deviceKey: Int) -> Unit,
    val screenshotRefresh: () -> Unit,
    val screenshotSetAuto: (Boolean) -> Unit,
    val logsLoad: (lines: Int) -> Unit,
    val clearMessage: () -> Unit,
)
