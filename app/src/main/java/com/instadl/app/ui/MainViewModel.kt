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
import com.instadl.app.YtDlpUpdateResult
import com.instadl.app.YtDlpUpdateState
import com.instadl.app.data.AppSettings
import com.instadl.app.data.AppThemeMode
import com.instadl.app.data.DownloadDatabase
import com.instadl.app.data.DownloadEntity
import com.instadl.app.data.DownloadStatus
import com.instadl.app.data.SettingsRepository
import com.instadl.app.data.YtDlpChannel
import com.instadl.app.worker.DownloadWorker
import com.instadl.app.worker.InstagramCarouselParser
import com.instadl.app.worker.InstagramMediaItem
import com.instadl.app.worker.InstagramPostInfo
import com.instadl.app.worker.InstagramPostResolver
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class PendingCarouselSelection(
    val originalUrl: String,
    val postInfo: InstagramPostInfo,
)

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
    val ytDlpUpdateState: StateFlow<YtDlpUpdateState> = InstaApp.ytDlpUpdateState
    val ytDlpVersion: StateFlow<String?> = InstaApp.ytDlpVersion

    private val _ytDlpInitErrorDismissed = MutableStateFlow(false)
    val ytDlpInitErrorDismissed: StateFlow<Boolean> = _ytDlpInitErrorDismissed.asStateFlow()

    private val _isCheckingPost = MutableStateFlow(false)
    val isCheckingPost: StateFlow<Boolean> = _isCheckingPost.asStateFlow()

    private val _pendingCarouselSelection = MutableStateFlow<PendingCarouselSelection?>(null)
    val pendingCarouselSelection: StateFlow<PendingCarouselSelection?> =
        _pendingCarouselSelection.asStateFlow()

    private var postInspectJob: Job? = null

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
                InstaApp.autoUpdateIfBundled(getApplication())
            }
        }
    }

    fun startDownload(rawInput: String) {
        val url = extractUrl(rawInput)
        if (url == null) {
            _messages.tryEmit(UiText.StringResource(R.string.msg_invalid_url))
            return
        }

        if (!InstagramCarouselParser.isPossibleCarouselPostUrl(url)) {
            viewModelScope.launch(Dispatchers.IO) {
                enqueueSingleUrl(url)
            }
            return
        }

        postInspectJob?.cancel()
        _pendingCarouselSelection.value = null
        postInspectJob = viewModelScope.launch(Dispatchers.IO) {
            _isCheckingPost.value = true
            try {
                val postInfo = InstagramPostResolver.inspectPost(getApplication(), url)
                if (postInfo != null && postInfo.items.size > 1) {
                    _pendingCarouselSelection.value = PendingCarouselSelection(
                        originalUrl = url,
                        postInfo = postInfo,
                    )
                } else {
                    enqueueSingleUrl(url)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                enqueueSingleUrl(url)
            } finally {
                _isCheckingPost.value = false
            }
        }
    }

    fun cancelPostCheck() {
        postInspectJob?.cancel()
        postInspectJob = null
        _isCheckingPost.value = false
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                YoutubeDL.getInstance().destroyProcessById(InstagramPostResolver.INSPECT_PROCESS_ID)
            }
        }
    }

    fun dismissCarouselSelection() {
        _pendingCarouselSelection.value = null
    }

    fun downloadCarouselCurrent() {
        val selection = _pendingCarouselSelection.value ?: return
        _pendingCarouselSelection.value = null
        viewModelScope.launch(Dispatchers.IO) {
            enqueueCarouselItems(selection.postInfo, listOf(selection.postInfo.currentItem))
            _messages.tryEmit(UiText.StringResource(R.string.msg_download_queued))
        }
    }

    fun downloadCarouselAll() {
        val selection = _pendingCarouselSelection.value ?: return
        _pendingCarouselSelection.value = null
        val items = selection.postInfo.items
        viewModelScope.launch(Dispatchers.IO) {
            enqueueCarouselItems(selection.postInfo, items)
            _messages.tryEmit(
                UiText.StringResource(R.string.msg_downloads_queued_count, listOf(items.size))
            )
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
        if (InstaApp.ytDlpUpdateState.value is YtDlpUpdateState.Updating) {
            _messages.tryEmit(UiText.StringResource(R.string.msg_updating_ytdlp))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _messages.tryEmit(UiText.StringResource(R.string.msg_updating_ytdlp))
            when (val result = InstaApp.updateYtDlp(getApplication())) {
                is YtDlpUpdateResult.Updated -> {
                    _messages.tryEmit(UiText.StringResource(R.string.msg_ytdlp_updated))
                }
                is YtDlpUpdateResult.AlreadyUpToDate -> {
                    _messages.tryEmit(UiText.StringResource(R.string.msg_ytdlp_up_to_date))
                }
                YtDlpUpdateResult.AlreadyInProgress -> Unit
                is YtDlpUpdateResult.Failed -> {
                    val detail = result.errorMessage
                    if (detail != null) {
                        _messages.tryEmit(
                            UiText.StringResource(R.string.msg_ytdlp_update_error, listOf(detail))
                        )
                    } else {
                        _messages.tryEmit(UiText.StringResource(R.string.msg_ytdlp_check_failed))
                    }
                }
            }
        }
    }

    private suspend fun enqueueSingleUrl(url: String) {
        val id = dao.insert(DownloadEntity(url = url))
        enqueueWorker(id, url)
        _messages.tryEmit(UiText.StringResource(R.string.msg_download_queued))
    }

    private suspend fun enqueueCarouselItems(
        postInfo: InstagramPostInfo,
        items: List<InstagramMediaItem>,
    ) {
        val app = getApplication<Application>()
        val totalItems = postInfo.items.size
        val baseTime = System.currentTimeMillis()
        val safeTitle = postInfo.title?.trim()?.take(200)?.ifBlank { null }
        val safeDescription = postInfo.description?.trim()?.take(2000)?.ifBlank { null }

        for ((offset, item) in items.withIndex()) {
            val itemUrl = InstagramCarouselParser.buildCanonicalPostUrl(postInfo.shortcode, item.index)
            val initialTitle = if (safeTitle != null) {
                "$safeTitle (${item.index}/$totalItems)"
            } else {
                app.getString(R.string.default_carousel_item_title, item.index, totalItems)
            }
            val timestamp = baseTime + (items.size - 1 - offset)
            val id = dao.insert(
                DownloadEntity(
                    url = itemUrl,
                    title = initialTitle,
                    isVideo = item.isVideo,
                    timestamp = timestamp,
                )
            )
            enqueueCarouselWorker(
                id = id,
                itemUrl = itemUrl,
                item = item,
                totalItems = totalItems,
                postTitle = safeTitle,
                postDescription = safeDescription,
            )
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

    private fun enqueueCarouselWorker(
        id: Long,
        itemUrl: String,
        item: InstagramMediaItem,
        totalItems: Int,
        postTitle: String?,
        postDescription: String?,
    ) {
        val hasAudioFlag = when (item.hasAudio) {
            true -> 1
            false -> 0
            null -> -1
        }
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(
                workDataOf(
                    DownloadWorker.KEY_DOWNLOAD_ID to id,
                    DownloadWorker.KEY_URL to itemUrl,
                    DownloadWorker.KEY_ITEM_INDEX to item.index,
                    DownloadWorker.KEY_TOTAL_ITEMS to totalItems,
                    DownloadWorker.KEY_DIRECT_MEDIA_URL to item.mediaUrl,
                    DownloadWorker.KEY_MEDIA_TYPE_KNOWN to true,
                    DownloadWorker.KEY_IS_VIDEO to item.isVideo,
                    DownloadWorker.KEY_VIDEO_ORDINAL to (item.videoOrdinal ?: -1),
                    DownloadWorker.KEY_YTDLP_PLAYLIST_INDEX to (item.ytDlpPlaylistIndex ?: -1),
                    DownloadWorker.KEY_HAS_AUDIO to hasAudioFlag,
                    DownloadWorker.KEY_POST_TITLE to postTitle,
                    DownloadWorker.KEY_POST_DESCRIPTION to postDescription,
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
