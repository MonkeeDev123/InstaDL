package com.instadl.app.ui

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import com.instadl.app.R
import com.instadl.app.YtDlpUpdateState
import com.instadl.app.data.AppThemeMode
import com.instadl.app.data.YtDlpChannel

private data class LanguageOption(
    val tag: String,
    val nativeLabel: String?,
)

private val SUPPORTED_LANGUAGES = listOf(
    LanguageOption("", null),
    LanguageOption("en", "English"),
    LanguageOption("ru", "Русский"),
    LanguageOption("es", "Español"),
    LanguageOption("de", "Deutsch"),
    LanguageOption("fr", "Français"),
    LanguageOption("pt", "Português"),
    LanguageOption("zh-CN", "简体中文"),
)

@Composable
fun SettingsTab(viewModel: MainViewModel) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val cacheSizeBytes by viewModel.cacheSizeBytes.collectAsState()
    val ytDlpUpdateState by viewModel.ytDlpUpdateState.collectAsState()
    val ytDlpVersion by viewModel.ytDlpVersion.collectAsState()

    var showThemeDialog by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    var showChannelDialog by remember { mutableStateOf(false) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            viewModel.setSaveFolder(uri)
        }
    }

    LaunchedEffect(Unit) {
        viewModel.refreshCacheSize()
    }

    val currentLocaleTag = rememberCurrentLocaleTag()
    val currentLanguageLabel = SUPPORTED_LANGUAGES
        .firstOrNull { it.tag == currentLocaleTag }
        ?.nativeLabel
        ?: stringResource(R.string.settings_language_system)

    val currentThemeLabel = when (settings.themeMode) {
        AppThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
        AppThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
        AppThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
    }

    val currentChannelLabel = when (settings.ytDlpChannel) {
        YtDlpChannel.STABLE -> stringResource(R.string.settings_ytdlp_channel_stable)
        YtDlpChannel.NIGHTLY -> stringResource(R.string.settings_ytdlp_channel_nightly)
    }

    val formattedCacheSize = remember(cacheSizeBytes, context) {
        Formatter.formatFileSize(context, cacheSizeBytes)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Files & Saving
        item {
            SettingsSection(title = stringResource(R.string.settings_section_files)) {
                SettingsRow(
                    icon = Icons.Rounded.Folder,
                    title = stringResource(R.string.settings_save_folder),
                    subtitle = settings.saveFolderLabel
                        ?: stringResource(R.string.settings_save_folder_default),
                    onClick = { folderPickerLauncher.launch(null) },
                    trailingContent = if (settings.saveFolderUri != null) {
                        {
                            IconButton(onClick = { viewModel.resetSaveFolder() }) {
                                Icon(
                                    imageVector = Icons.Rounded.RestartAlt,
                                    contentDescription = stringResource(R.string.settings_reset_folder)
                                )
                            }
                        }
                    } else {
                        null
                    }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                SettingsSwitchRow(
                    icon = Icons.Rounded.Shuffle,
                    title = stringResource(R.string.settings_randomize_names),
                    subtitle = stringResource(R.string.settings_randomize_names_subtitle),
                    checked = settings.randomizeFileNames,
                    onCheckedChange = { viewModel.setRandomizeFileNames(it) }
                )
            }
        }

        // Appearance & Language
        item {
            SettingsSection(title = stringResource(R.string.settings_section_appearance)) {
                SettingsRow(
                    icon = Icons.Rounded.Palette,
                    title = stringResource(R.string.settings_theme),
                    subtitle = currentThemeLabel,
                    onClick = { showThemeDialog = true }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                SettingsRow(
                    icon = Icons.Rounded.Language,
                    title = stringResource(R.string.settings_language),
                    subtitle = currentLanguageLabel,
                    onClick = { showLanguageDialog = true }
                )
            }
        }

        // Notifications
        item {
            SettingsSection(title = stringResource(R.string.settings_section_notifications)) {
                SettingsSwitchRow(
                    icon = Icons.Rounded.Notifications,
                    title = stringResource(R.string.settings_completion_notification),
                    subtitle = stringResource(R.string.settings_completion_notification_subtitle),
                    checked = settings.showCompletionNotification,
                    onCheckedChange = { viewModel.setShowCompletionNotification(it) }
                )
            }
        }

        // yt-dlp Engine
        item {
            SettingsSection(title = stringResource(R.string.settings_section_engine)) {
                SettingsRow(
                    icon = Icons.Rounded.Tune,
                    title = stringResource(R.string.settings_ytdlp_channel),
                    subtitle = currentChannelLabel,
                    onClick = { showChannelDialog = true }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                val installedVersion = ytDlpVersion?.takeIf { it.isNotBlank() }
                val updateSubtitle = when {
                    ytDlpUpdateState is YtDlpUpdateState.Updating ->
                        stringResource(R.string.msg_updating_ytdlp)
                    installedVersion != null ->
                        stringResource(R.string.settings_ytdlp_version_installed, installedVersion)
                    else ->
                        stringResource(R.string.settings_ytdlp_version_bundled)
                }
                SettingsRow(
                    icon = Icons.Rounded.SystemUpdate,
                    title = stringResource(R.string.settings_ytdlp_update),
                    subtitle = updateSubtitle,
                    onClick = { viewModel.updateYtDlp() }
                )
            }
        }

        // Storage & History
        item {
            SettingsSection(title = stringResource(R.string.settings_section_storage)) {
                SettingsRow(
                    icon = Icons.Rounded.CleaningServices,
                    title = stringResource(R.string.settings_clear_cache),
                    subtitle = stringResource(R.string.settings_clear_cache_subtitle, formattedCacheSize),
                    onClick = { viewModel.clearCache() }
                )
                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp))
                SettingsRow(
                    icon = Icons.Rounded.DeleteSweep,
                    title = stringResource(R.string.settings_clear_history),
                    subtitle = stringResource(R.string.settings_clear_history_subtitle),
                    onClick = { showClearHistoryDialog = true }
                )
            }
        }
    }

    if (showThemeDialog) {
        SingleChoiceDialog(
            title = stringResource(R.string.settings_theme),
            options = listOf(
                AppThemeMode.SYSTEM to stringResource(R.string.settings_theme_system),
                AppThemeMode.LIGHT to stringResource(R.string.settings_theme_light),
                AppThemeMode.DARK to stringResource(R.string.settings_theme_dark),
            ),
            selected = settings.themeMode,
            onSelect = { mode ->
                viewModel.setThemeMode(mode)
                showThemeDialog = false
            },
            onDismiss = { showThemeDialog = false }
        )
    }

    if (showLanguageDialog) {
        val systemLabel = stringResource(R.string.settings_language_system)
        SingleChoiceDialog(
            title = stringResource(R.string.settings_language),
            options = SUPPORTED_LANGUAGES.map { option ->
                option.tag to (option.nativeLabel ?: systemLabel)
            },
            selected = currentLocaleTag,
            onSelect = { tag ->
                showLanguageDialog = false
                val locales = if (tag.isEmpty()) {
                    LocaleListCompat.getEmptyLocaleList()
                } else {
                    LocaleListCompat.forLanguageTags(tag)
                }
                AppCompatDelegate.setApplicationLocales(locales)
            },
            onDismiss = { showLanguageDialog = false }
        )
    }

    if (showChannelDialog) {
        SingleChoiceDialog(
            title = stringResource(R.string.settings_ytdlp_channel),
            options = listOf(
                YtDlpChannel.STABLE to stringResource(R.string.settings_ytdlp_channel_stable),
                YtDlpChannel.NIGHTLY to stringResource(R.string.settings_ytdlp_channel_nightly),
            ),
            selected = settings.ytDlpChannel,
            onSelect = { channel ->
                viewModel.setYtDlpChannel(channel)
                showChannelDialog = false
            },
            onDismiss = { showChannelDialog = false }
        )
    }

    if (showClearHistoryDialog) {
        AlertDialog(
            onDismissRequest = { showClearHistoryDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.settings_clear_history_confirm_title),
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(stringResource(R.string.settings_clear_history_confirm_message))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAllHistory()
                        showClearHistoryDialog = false
                    }
                ) {
                    Text(
                        text = stringResource(R.string.action_clear),
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun rememberCurrentLocaleTag(): String {
    val locales = AppCompatDelegate.getApplicationLocales()
    val rawTag = locales.get(0)?.toLanguageTag().orEmpty()
    if (rawTag.isBlank()) return ""
    val normalized = rawTag.lowercase()
    return when {
        normalized.startsWith("zh") -> "zh-CN"
        else -> SUPPORTED_LANGUAGES
            .firstOrNull { it.tag.isNotEmpty() && normalized.startsWith(it.tag.lowercase()) }
            ?.tag
            .orEmpty()
    }
}

@Composable
private fun SettingsSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 4.dp, bottom = 8.dp)
        )
        ElevatedCard(
            shape = RoundedCornerShape(18.dp),
            colors = CardDefaults.elevatedCardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (trailingContent != null) {
            Spacer(Modifier.width(8.dp))
            trailingContent()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp)
        )
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun <T> SingleChoiceDialog(
    title: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = title,
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                options.forEach { (value, label) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(value) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = value == selected,
                            onClick = { onSelect(value) }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close))
            }
        }
    )
}
