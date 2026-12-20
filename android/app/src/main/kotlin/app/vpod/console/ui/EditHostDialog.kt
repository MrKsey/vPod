package app.vpod.console.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import app.vpod.console.R

/**
 * Этап 15: выбор акцентного цвета карточки хоста (16 цветов; оттенки
 * подстраиваются под светлую/тёмную тему). Используется в мастере добавления
 * и в диалоге редактирования подключения.
 */
@Composable
fun AccentColorRow(
    selected: Int,
    darkTheme: Boolean,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AccentPalette.colors(darkTheme)
    val border = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // «По умолчанию» — цвет темы (primary).
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary)
                .border(
                    width = if (selected == AccentPalette.NONE) 3.dp else 1.dp,
                    color = if (selected == AccentPalette.NONE) border else MaterialTheme.colorScheme.outline,
                    shape = CircleShape,
                )
                .clickable { onSelect(AccentPalette.NONE) }
                .testTag("accent_color_default"),
        )
        colors.forEachIndexed { index, color ->
            val isSelected = selected == index
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(
                        width = if (isSelected) 3.dp else 1.dp,
                        color = if (isSelected) border else color,
                        shape = CircleShape,
                    )
                    .clickable { onSelect(index) }
                    .testTag("accent_color_$index"),
            )
        }
    }
}

/** Цвет акцентной полосы/фона карточки по индексу и теме. */
@Composable
fun accentColorFor(index: Int): Color {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    return AccentPalette.color(index, dark) ?: MaterialTheme.colorScheme.primary
}

/**
 * Диалог редактирования подключения к хосту с главного экрана: адрес, логин,
 * пароль (с показом/скрытием и сохранением), legacy TLS, имя и цвет карточки.
 */
@Suppress("DEPRECATION")
@Composable
fun EditHostDialog(
    edit: EditHostUi,
    darkTheme: Boolean,
    onSetAlias: (String) -> Unit,
    onSetUrl: (String) -> Unit,
    onSetUser: (String) -> Unit,
    onSetPassword: (String) -> Unit,
    onTogglePassword: () -> Unit,
    onSetRemember: (Boolean) -> Unit,
    onSetLegacy: (Boolean) -> Unit,
    onSetAccent: (Int) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    var showAliasError by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!edit.busy) onDismiss() },
        title = { Text(stringResource(R.string.edit_host_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Имя карточки — первым полем (единый порядок с мастером добавления).
                OutlinedTextField(
                    value = edit.alias,
                    onValueChange = {
                        showAliasError = false
                        onSetAlias(it)
                    },
                    label = { Text(stringResource(R.string.edit_host_alias)) },
                    supportingText = { Text(stringResource(R.string.edit_host_alias_hint)) },
                    singleLine = true,
                    enabled = !edit.busy,
                    modifier = Modifier.fillMaxWidth().testTag("edit_host_alias"),
                )
                OutlinedTextField(
                    value = edit.url,
                    onValueChange = onSetUrl,
                    label = { Text(stringResource(R.string.field_url)) },
                    singleLine = true,
                    enabled = !edit.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth().testTag("edit_host_url"),
                )
                OutlinedTextField(
                    value = edit.user,
                    onValueChange = onSetUser,
                    label = { Text(stringResource(R.string.field_user)) },
                    singleLine = true,
                    enabled = !edit.busy,
                    modifier = Modifier.fillMaxWidth().testTag("edit_host_user"),
                )
                OutlinedTextField(
                    value = edit.password,
                    onValueChange = onSetPassword,
                    label = { Text(stringResource(R.string.field_password)) },
                    singleLine = true,
                    enabled = !edit.busy,
                    visualTransformation = if (edit.passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = onTogglePassword) {
                            Icon(
                                painter = painterResource(
                                    if (edit.passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                                ),
                                contentDescription = stringResource(
                                    if (edit.passwordVisible) R.string.cd_hide_password else R.string.cd_show_password,
                                ),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("edit_host_password"),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = edit.rememberPassword,
                        onCheckedChange = onSetRemember,
                        enabled = !edit.busy,
                        modifier = Modifier.testTag("edit_host_remember"),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.field_remember_password))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(
                        checked = edit.legacyTls,
                        onCheckedChange = onSetLegacy,
                        enabled = !edit.busy,
                        modifier = Modifier.testTag("edit_host_legacy"),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.legacy_tls))
                }
                Text(
                    stringResource(R.string.edit_host_color),
                    style = MaterialTheme.typography.labelLarge,
                )
                AccentColorRow(
                    selected = edit.accentColor,
                    darkTheme = darkTheme,
                    onSelect = onSetAccent,
                    modifier = Modifier.testTag("edit_host_colors"),
                )
                edit.error?.let { err ->
                    Text(
                        listOf(err.message, err.hint).filter { it.isNotBlank() }.joinToString(" · "),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onSave, enabled = !edit.busy) {
                Text(stringResource(R.string.btn_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !edit.busy) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
