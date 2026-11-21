package com.instadl.app.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.core.content.edit

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

enum class YtDlpChannel {
    STABLE,
    NIGHTLY,
}

data class AppSettings(
    val saveFolderUri: String? = null,
    val saveFolderLabel: String? = null,
    val randomizeFileNames: Boolean = false,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val ytDlpChannel: YtDlpChannel = YtDlpChannel.NIGHTLY,
    val showCompletionNotification: Boolean = true,
)

class SettingsRepository private constructor(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    val current: AppSettings
        get() = _settings.value

    fun setSaveFolder(uri: Uri) {
        val uriString = uri.toString()
        val label = extractReadableTreeLabel(uri)
        prefs.edit {
            putString(KEY_SAVE_FOLDER_URI, uriString)
                .putString(KEY_SAVE_FOLDER_LABEL, label)
        }
        _settings.value = _settings.value.copy(
            saveFolderUri = uriString,
            saveFolderLabel = label,
        )
    }

    fun resetSaveFolder() {
        prefs.edit {
            remove(KEY_SAVE_FOLDER_URI)
                .remove(KEY_SAVE_FOLDER_LABEL)
        }
        _settings.value = _settings.value.copy(
            saveFolderUri = null,
            saveFolderLabel = null,
        )
    }

    fun setRandomizeFileNames(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_RANDOMIZE_NAMES, enabled) }
        _settings.value = _settings.value.copy(randomizeFileNames = enabled)
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit { putString(KEY_THEME_MODE, mode.name) }
        _settings.value = _settings.value.copy(themeMode = mode)
    }

    fun setYtDlpChannel(channel: YtDlpChannel) {
        prefs.edit { putString(KEY_YTDLP_CHANNEL, channel.name) }
        _settings.value = _settings.value.copy(ytDlpChannel = channel)
    }

    fun setShowCompletionNotification(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_SHOW_COMPLETION_NOTIF, enabled) }
        _settings.value = _settings.value.copy(showCompletionNotification = enabled)
    }

    private fun loadSettings(): AppSettings {
        val themeName = prefs.getString(KEY_THEME_MODE, AppThemeMode.SYSTEM.name)
        val themeMode = runCatching { AppThemeMode.valueOf(themeName.orEmpty()) }
            .getOrDefault(AppThemeMode.SYSTEM)

        val channelName = prefs.getString(KEY_YTDLP_CHANNEL, YtDlpChannel.NIGHTLY.name)
        val ytDlpChannel = runCatching { YtDlpChannel.valueOf(channelName.orEmpty()) }
            .getOrDefault(YtDlpChannel.NIGHTLY)

        return AppSettings(
            saveFolderUri = prefs.getString(KEY_SAVE_FOLDER_URI, null),
            saveFolderLabel = prefs.getString(KEY_SAVE_FOLDER_LABEL, null),
            randomizeFileNames = prefs.getBoolean(KEY_RANDOMIZE_NAMES, false),
            themeMode = themeMode,
            ytDlpChannel = ytDlpChannel,
            showCompletionNotification = prefs.getBoolean(KEY_SHOW_COMPLETION_NOTIF, true),
        )
    }

    companion object {
        private const val PREFS_NAME = "instadl_settings"
        private const val KEY_SAVE_FOLDER_URI = "save_folder_uri"
        private const val KEY_SAVE_FOLDER_LABEL = "save_folder_label"
        private const val KEY_RANDOMIZE_NAMES = "randomize_file_names"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_YTDLP_CHANNEL = "ytdlp_channel"
        private const val KEY_SHOW_COMPLETION_NOTIF = "show_completion_notification"

        @Volatile
        private var INSTANCE: SettingsRepository? = null

        fun get(context: Context): SettingsRepository =
            INSTANCE ?: synchronized(this) {
                SettingsRepository(context).also { INSTANCE = it }
            }

        fun extractReadableTreeLabel(uri: Uri): String {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            if (!docId.isNullOrBlank()) {
                val colonIndex = docId.indexOf(':')
                if (colonIndex >= 0) {
                    val volume = docId.substring(0, colonIndex)
                    val path = docId.substring(colonIndex + 1).trim('/')
                    return when {
                        volume.equals("primary", ignoreCase = true) && path.isNotEmpty() -> path
                        volume.equals("primary", ignoreCase = true) -> "/"
                        path.isNotEmpty() -> "$volume/$path"
                        else -> volume
                    }
                }
                return docId
            }
            return uri.lastPathSegment?.substringAfter(':')?.ifBlank { null } ?: uri.toString()
        }
    }
}
