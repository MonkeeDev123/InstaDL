package com.instadl.app.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.instadl.app.InstaApp
import com.instadl.app.R
import com.instadl.app.YtDlpInitState
import com.instadl.app.data.AppSettings
import com.instadl.app.data.AppThemeMode
import com.instadl.app.data.DownloadDatabase
import com.instadl.app.data.DownloadEntity
import com.instadl.app.data.DownloadStatus
import com.instadl.app.data.SettingsRepository
import com.instadl.app.data.YtDlpChannel
import com.instadl.app.worker.DownloadWorker
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

sealed interface UiText {
    data class StringResource(
        @param:StringRes val resId: Int,
        val args: List<Any> = emptyList(),
    ) : UiText

    fun asString(context: Context): String = when (this) {
        is StringResource -> {
            val resolvedArgs = args.map { arg ->
                (arg as? UiText)?.asString(context) ?: arg
            }.toTypedArray()
            if (resolvedArgs.isEmpty()) {
                context.getString(resId)
            } else {
                context.getString(resId, *resolvedArgs)
            }
        }
    }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val dao = DownloadDatabase.get(application).dao()
    private val settingsRepo = SettingsRepository.get(application)
    private val workManager = WorkManager.getInstance(application)

    val downloads: StateFlow<List<DownloadEntity>> = dao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AppSettings> = settingsRepo.settings

    private val _cacheSizeBytes = MutableStateFlow(0L)
    val cacheSizeBytes: StateFlow<Long> = _cacheSizeBytes.asStateFlow()

    val ytDlpInitState: StateFlow<YtDlpInitState> = InstaApp.ytDlpInitState

    private val _ytDlpInitErrorDismissed = MutableStateFlow(false)
    val ytDlpInitErrorDismissed: StateFlow<Boolean> = _ytDlpInitErrorDismissed.asStateFlow()

    private val _messages = MutableSharedFlow<UiText>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    init {
        refreshCacheSize()
    }

    fun dismissYtDlpInitError() {
        _ytDlpInitErrorDismissed.value = true
    }

    fun retryYtDlpInit() {
        _ytDlpInitErrorDismissed.value = false
        viewModelScope.launch(Dispatchers.IO) {
            val ok = InstaApp.initializeEngine(getApplication())
            if (ok) {
                _messages.tryEmit(UiText.StringResource(R.string.msg_ytdlp_init_success))
            }
        }
    }

    fun startDownload(rawInput: String) {
        val url = extractUrl(rawInput)
        if (url == null) {
            _messages.tryEmit(UiText.StringResource(R.string.msg_invalid_url))
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val id = dao.insert(DownloadEntity(url = url))
            enqueueWorker(id, url)
            _messages.tryEmit(UiText.StringResource(R.string.msg_download_queued))
        }
    }

    fun retryDownload(item: DownloadEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.resetForRetry(item.id)
            enqueueWorker(item.id, item.url)
        }
    }

    fun cancelDownload(item: DownloadEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val tag = "dl_${item.id}"
            workManager.cancelAllWorkByTag(tag)
            runCatching { YoutubeDL.getInstance().destroyProcessById(tag) }
            val cancelledMsg = getApplication<Application>().getString(R.string.error_cancelled_by_user)
            dao.markFailed(item.id, cancelledMsg, DownloadStatus.FAILED)
        }
    }

    fun deleteItem(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteById(id)
        }
    }

    fun clearFinished() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearFinished()
        }
    }

    fun clearAllHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            dao.clearAll()
            _messages.tryEmit(UiText.StringResource(R.string.msg_history_cleared))
        }
    }

    fun setSaveFolder(uri: Uri) {
        val app = getApplication<Application>()
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { app.contentResolver.takePersistableUriPermission(uri, flags) }
        settingsRepo.setSaveFolder(uri)
        _messages.tryEmit(UiText.StringResource(R.string.msg_folder_updated))
    }

    fun resetSaveFolder() {
        settingsRepo.resetSaveFolder()
        _messages.tryEmit(UiText.StringResource(R.string.msg_folder_reset))
    }

    fun setRandomizeFileNames(enabled: Boolean) {
        settingsRepo.setRandomizeFileNames(enabled)
    }

    fun setThemeMode(mode: AppThemeMode) {
        settingsRepo.setThemeMode(mode)
    }

    fun setYtDlpChannel(channel: YtDlpChannel) {
        settingsRepo.setYtDlpChannel(channel)
    }

    fun setShowCompletionNotification(enabled: Boolean) {
        settingsRepo.setShowCompletionNotification(enabled)
    }

    fun refreshCacheSize() {
        viewModelScope.launch(Dispatchers.IO) {
            _cacheSizeBytes.value = calculateDirectorySize(getApplication<Application>().cacheDir)
        }
    }

    fun clearCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val app = getApplication<Application>()
            val activeDirNames = downloads.value
                .filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING }
                .map { "dl_${it.id}" }
                .toSet()
            val beforeBytes = calculateDirectorySize(app.cacheDir)
            runCatching {
                app.cacheDir.listFiles()?.forEach { child ->
                    if (child.name !in activeDirNames) {
                        child.deleteRecursively()
                    }
                }
            }
            val afterBytes = calculateDirectorySize(app.cacheDir)
            _cacheSizeBytes.value = afterBytes
            val freed = (beforeBytes - afterBytes).coerceAtLeast(0L)
            val formatted = Formatter.formatFileSize(app, freed)
            _messages.tryEmit(UiText.StringResource(R.string.msg_cache_cleared, listOf(formatted)))
        }
    }

    fun updateYtDlp() {
        viewModelScope.launch(Dispatchers.IO) {
            _messages.tryEmit(UiText.StringResource(R.string.msg_updating_ytdlp))
            try {
                InstaApp.ensureEngineInitialized(getApplication())
                val channel = when (settingsRepo.current.ytDlpChannel) {
                    YtDlpChannel.STABLE -> YoutubeDL.UpdateChannel.STABLE
                    YtDlpChannel.NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
                }
                val status = YoutubeDL.getInstance().updateYoutubeDL(getApplication(), channel)
                val msgRes = when (status) {
                    YoutubeDL.UpdateStatus.DONE -> R.string.msg_ytdlp_updated
                    YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> R.string.msg_ytdlp_up_to_date
                    else -> R.string.msg_ytdlp_check_failed
                }
                _messages.tryEmit(UiText.StringResource(msgRes))
            } catch (e: Exception) {
                val detail: Any = e.localizedMessage
                    ?: UiText.StringResource(R.string.error_no_network)
                _messages.tryEmit(
                    UiText.StringResource(R.string.msg_ytdlp_update_error, listOf(detail))
                )
            }
        }
    }

    private fun enqueueWorker(id: Long, url: String) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(
                workDataOf(
                    DownloadWorker.KEY_DOWNLOAD_ID to id,
                    DownloadWorker.KEY_URL to url
                )
            )
            .addTag("dl_$id")
            .build()
        workManager.enqueue(request)
    }

    private fun extractUrl(text: String): String? {
        val regex = Regex("""https?://\S+""")
        return regex.find(text)?.value?.trimEnd('.', ',', ')', ']')
    }

    private fun calculateDirectorySize(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.listFiles()?.sumOf { calculateDirectorySize(it) } ?: 0L
    }
}
