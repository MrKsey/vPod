package app.vpod.console.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.vpod.console.R
import app.vpod.console.core.AppError

/** Этап 4–5: баннер офлайн-режима (экран показывает данные из Room). */
@Composable
fun OfflineBanner(modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            stringResource(R.string.offline_banner),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(12.dp),
        )
    }
}

/** Карточка ошибки с кодом, текстом и подсказкой (раздел 8 ТЗ). */
@Composable
fun ErrorCard(err: AppError, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(
                "${err.code.wire}: ${err.message}",
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (err.hint.isNotBlank()) {
                Text(
                    err.hint,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** Заголовок секции дашборда. */
@Composable
fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

/**
 * Цвет статуса хоста для точки и подписи: всё в порядке — зелёный,
 * предупреждение (устаревшие данные/нет данных) — оранжевый,
 * отключён/ошибка/критический — красный.
 */
@Composable
fun statusColor(status: HostStatus): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val green = if (dark) Color(0xFF66BB6A) else Color(0xFF2E7D32)
    val orange = if (dark) Color(0xFFFFA726) else Color(0xFFEF6C00)
    val red = if (dark) Color(0xFFEF5350) else Color(0xFFC62828)
    return when (status) {
        HostStatus.OK -> green
        HostStatus.STALE, HostStatus.NO_DATA -> orange
        HostStatus.ERROR, HostStatus.DISCONNECTED, HostStatus.DISABLED -> red
        HostStatus.CONNECTING -> MaterialTheme.colorScheme.primary
    }
}

/** Статус с учётом активного подключения: отключённый хост остаётся Disabled. */
fun HostStatus.withConnecting(connecting: Boolean): HostStatus =
    if (connecting && this != HostStatus.DISABLED) HostStatus.CONNECTING else this

/** Подпись статуса хоста (локаль пользователя). */
@Composable
fun statusLabel(status: HostStatus, errorCode: String? = null): String = when (status) {
    HostStatus.OK -> stringResource(R.string.host_status_ok)
    HostStatus.STALE -> stringResource(R.string.host_status_stale)
    HostStatus.ERROR -> stringResource(R.string.host_status_error, errorCode ?: "—")
    HostStatus.DISCONNECTED -> stringResource(R.string.host_status_disconnected)
    HostStatus.DISABLED -> stringResource(R.string.host_status_disabled)
    HostStatus.NO_DATA -> stringResource(R.string.host_status_nodata)
    HostStatus.CONNECTING -> stringResource(R.string.host_status_connecting)
}

/** Цветная точка статуса. */
@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(color),
    )
}

/** Индикатор статуса: для CONNECTING — анимированный спиннер вместо точки. */
@Composable
fun StatusIndicator(status: HostStatus, modifier: Modifier = Modifier) {
    if (status == HostStatus.CONNECTING) {
        CircularProgressIndicator(
            modifier = modifier.size(14.dp),
            strokeWidth = 2.dp,
            color = statusColor(status),
        )
    } else {
        StatusDot(statusColor(status), modifier)
    }
}

/** Аптайм в локализованной строке (дни/часы/минуты); «—» без данных. */
@Composable
fun uptimeText(seconds: Double?): String {
    val p = DashboardMath.uptimeParts(seconds) ?: return "—"
    return when {
        p.days > 0 -> stringResource(R.string.uptime_days_hours, p.days, p.hours)
        p.hours > 0 -> stringResource(R.string.uptime_hours_min, p.hours, p.minutes)
        else -> stringResource(R.string.uptime_min, p.minutes)
    }
}

/** Свободное место на хранилищах; «—» если данных нет. */
@Composable
fun freeSpaceText(freeBytes: Long, totalBytes: Long): String =
    if (totalBytes > 0) DashboardMath.formatBytes(freeBytes) else "—"

/** Строка «ESXi <версия> · build <сборка>» или «ESXi · нет данных». */
@Composable
fun versionLine(productVersion: String?, build: String?): String =
    if (!productVersion.isNullOrBlank() && !build.isNullOrBlank()) {
        stringResource(R.string.host_version_line, productVersion, build)
    } else {
        stringResource(R.string.host_version_unknown)
    }
