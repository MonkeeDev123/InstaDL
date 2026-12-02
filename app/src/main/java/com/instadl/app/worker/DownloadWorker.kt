package com.instadl.app.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.text.HtmlCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.instadl.app.InstaApp
import com.instadl.app.R
import com.instadl.app.data.AppSettings
import com.instadl.app.data.DownloadDatabase
import com.instadl.app.data.DownloadStatus
import com.instadl.app.data.SettingsRepository
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import androidx.core.net.toUri

class DownloadWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    companion object {
        const val KEY_DOWNLOAD_ID = "download_id"
        const val KEY_URL = "url"
        const val KEY_ITEM_INDEX = "item_index"
        const val KEY_TOTAL_ITEMS = "total_items"
        const val KEY_DIRECT_MEDIA_URL = "direct_media_url"
        const val KEY_MEDIA_TYPE_KNOWN = "media_type_known"
        const val KEY_IS_VIDEO = "is_video"
        const val KEY_VIDEO_ORDINAL = "video_ordinal"
        const val KEY_YTDLP_PLAYLIST_INDEX = "ytdlp_playlist_index"
        const val KEY_HAS_AUDIO = "has_audio"
        const val KEY_POST_TITLE = "post_title"
        const val KEY_POST_DESCRIPTION = "post_description"

        private const val CHANNEL_ID = "instadl_downloads"
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val CRAWLER_USER_AGENT =
            "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)"
        private const val IG_WEB_APP_ID = "936619743392459"
        private const val IG_ASBD_ID = "359341"

        private val downloadSemaphore = Semaphore(2)
    }

    private data class SavedMedia(
        val uri: Uri,
        val fileName: String,
        val displayPath: String,
    )

    private data class MediaMetadataInfo(
        val fileSizeBytes: Long?,
        val width: Int?,
        val height: Int?,
        val durationMs: Long?,
    )

    private data class ParsedInfoJson(
        val title: String?,
        val description: String?,
        val width: Int?,
        val height: Int?,
        val durationMs: Long?,
    )

    private data class FallbackPhotoResult(
        val file: File,
        val title: String?,
        val description: String?,
    )

    private data class CrawlerPage(
        val finalUrl: String,
        val html: String?,
    )

    private data class TargetedSlide(
        val itemIndex: Int,
        val totalItems: Int,
        val isVideo: Boolean,
        val directMediaUrl: String?,
        val videoOrdinal: Int?,
        val ytDlpPlaylistIndex: Int?,
        val hasAudio: Boolean?,
        val postTitle: String?,
        val postDescription: String?,
    )

    private data class YtDlpExecutionOutcome(
        val file: File?,
        val infoJson: ParsedInfoJson?,
        val error: Throwable?,
    )

    private sealed interface PhotoFallbackOutcome {
        data class Photo(val result: FallbackPhotoResult) : PhotoFallbackOutcome
        data class VideoContent(val shortcode: String?) : PhotoFallbackOutcome
        data class Restricted(val reason: String) : PhotoFallbackOutcome
        data object NotFound : PhotoFallbackOutcome
    }

    private val dao = DownloadDatabase.get(context).dao()
    private val settingsRepo = SettingsRepository.get(context)
    private val notificationManager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val downloadId = inputData.getLong(KEY_DOWNLOAD_ID, -1L)
        val url = inputData.getString(KEY_URL)?.trim().orEmpty()
        if (downloadId == -1L || url.isEmpty()) return@withContext Result.failure()

        downloadSemaphore.withPermit {
            if (isStopped) return@withPermit Result.failure()
            executeDownload(downloadId, url)
        }
    }

    private suspend fun executeDownload(downloadId: Long, url: String): Result {
        ensureChannel()
        val notifId = (downloadId % Int.MAX_VALUE).toInt().coerceAtLeast(100)
        setForeground(
            createForegroundInfo(
                notifId,
                applicationContext.getString(R.string.notif_preparing_download),
                0,
                indeterminate = true
            )
        )
        dao.updateProgress(
            downloadId,
            0,
            DownloadStatus.DOWNLOADING,
            applicationContext.getString(R.string.status_downloading)
        )

        val tempDir = File(applicationContext.cacheDir, "dl_$downloadId").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }

        try {
            val processId = "dl_$downloadId"
            val targetedSlide = resolveTargetedSlide(url)

            if (targetedSlide != null) {
                return executeTargetedSlideDownload(
                    downloadId = downloadId,
                    url = url,
                    slide = targetedSlide,
                    tempDir = tempDir,
                    notifId = notifId,
                    processId = processId,
                )
            }

            if (InstaApp.isUpdateNeededOrRunning(applicationContext)) {
                val updatingText = applicationContext.getString(R.string.ytdlp_updating_banner_title)
                notificationManager.notify(
                    notifId,
                    buildProgressNotification(updatingText, 0, true)
                )
                dao.updateProgress(downloadId, 0, DownloadStatus.DOWNLOADING, updatingText)
            }
            InstaApp.ensureEngineReadyForDownload(applicationContext)
            dao.updateProgress(
                downloadId,
                0,
                DownloadStatus.DOWNLOADING,
                applicationContext.getString(R.string.status_downloading)
            )

            val ytdlpOutcome = executeYtDlp(
                url = url,
                tempDir = tempDir,
                processId = processId,
                downloadId = downloadId,
                notifId = notifId,
                playlistItem = null,
            )

            if (ytdlpOutcome.file != null) {
                val file = ytdlpOutcome.file
                val infoJson = ytdlpOutcome.infoJson
                val isVideo = isVideoFile(file.extension)
                val cleanTitle = infoJson?.title
                    ?: file.nameWithoutExtension.ifBlank {
                        applicationContext.getString(R.string.default_media_title)
                    }
                completeDownloadWithFile(
                    downloadId = downloadId,
                    notifId = notifId,
                    file = file,
                    isVideo = isVideo,
                    displayTitle = cleanTitle,
                    preferredFileName = infoJson?.title ?: file.nameWithoutExtension,
                    description = infoJson?.description,
                    fallbackWidth = infoJson?.width,
                    fallbackHeight = infoJson?.height,
                    fallbackDurationMs = infoJson?.durationMs,
                )
                return Result.success()
            }

            if (isStopped || ytdlpOutcome.error is YoutubeDL.CanceledException) {
                return Result.failure()
            }

            val ytdlpError = InstagramFallbackParser.extractCleanYtDlpError(
                ytdlpOutcome.error?.localizedMessage
            )

            // Never fall back to downloading a cover/thumbnail photo for video/reel URLs
            // or when Instagram explicitly restricted/gated access to the post.
            if (
                InstagramFallbackParser.isDefinitelyVideoUrl(url) ||
                InstagramFallbackParser.isRestrictionOrAuthError(ytdlpError)
            ) {
                val restrictionReason = resolveCanonicalShortcode(url)
                    ?.let(::fetchContentRestrictionReason)
                throw IllegalStateException(
                    restrictionReason
                        ?: ytdlpError
                        ?: applicationContext.getString(R.string.error_video_download_failed)
                )
            }

            // Fallback: if yt-dlp found no video (e.g., a regular Instagram photo post)
            notificationManager.notify(
                notifId,
                buildProgressNotification(
                    applicationContext.getString(R.string.notif_searching_photo),
                    50,
                    true
                )
            )
            dao.updateProgress(
                downloadId,
                50,
                DownloadStatus.DOWNLOADING
            )

            val photoResult = when (
                val outcome = downloadInstagramPhotoFallback(
                    url = url,
                    tempDir = tempDir,
                    checkRestriction = !InstagramFallbackParser.isNoVideoInPostError(ytdlpError),
                    onPhotoDownloadStarted = {
                        dao.updateProgress(
                            downloadId,
                            50,
                            DownloadStatus.DOWNLOADING,
                            applicationContext.getString(R.string.status_downloading_photo)
                        )
                    }
                )
            ) {
                is PhotoFallbackOutcome.Photo -> outcome.result
                is PhotoFallbackOutcome.VideoContent -> {
                    val restrictionReason = outcome.shortcode?.let(::fetchContentRestrictionReason)
                    throw IllegalStateException(
                        restrictionReason
                            ?: ytdlpError
                            ?: applicationContext.getString(R.string.error_video_download_failed)
                    )
                }
                is PhotoFallbackOutcome.Restricted -> {
                    throw IllegalStateException(outcome.reason)
                }
                PhotoFallbackOutcome.NotFound -> {
                    throw IllegalStateException(
                        ytdlpError ?: applicationContext.getString(R.string.error_content_not_found)
                    )
                }
            }

            val title = photoResult.title ?: applicationContext.getString(
                R.string.default_photo_title,
                System.currentTimeMillis() / 1000
            )
            completeDownloadWithFile(
                downloadId = downloadId,
                notifId = notifId,
                file = photoResult.file,
                isVideo = false,
                displayTitle = title,
                preferredFileName = photoResult.title,
                description = photoResult.description,
                saveErrorResId = R.string.error_save_photo_gallery,
            )
            return Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isStopped) {
                val message = e.localizedMessage?.take(1000)
                    ?: applicationContext.getString(R.string.error_unknown_download)
                dao.markFailed(downloadId, message)
            }
            return Result.failure()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private suspend fun resolveTargetedSlide(url: String): TargetedSlide? {
        val inputIndex = inputData.getInt(KEY_ITEM_INDEX, -1).takeIf { it > 0 }
        val totalItems = inputData.getInt(KEY_TOTAL_ITEMS, 1).coerceAtLeast(1)
        val mediaTypeKnown = inputData.getBoolean(KEY_MEDIA_TYPE_KNOWN, false)

        if (mediaTypeKnown) {
            val hasAudioInt = inputData.getInt(KEY_HAS_AUDIO, -1)
            return TargetedSlide(
                itemIndex = inputIndex ?: 1,
                totalItems = totalItems,
                isVideo = inputData.getBoolean(KEY_IS_VIDEO, false),
                directMediaUrl = inputData.getString(KEY_DIRECT_MEDIA_URL)?.takeIf { it.isNotBlank() },
                videoOrdinal = inputData.getInt(KEY_VIDEO_ORDINAL, -1).takeIf { it > 0 },
                ytDlpPlaylistIndex = inputData.getInt(KEY_YTDLP_PLAYLIST_INDEX, -1).takeIf { it > 0 },
                hasAudio = when (hasAudioInt) {
                    1 -> true
                    0 -> false
                    else -> null
                },
                postTitle = inputData.getString(KEY_POST_TITLE)?.takeIf { it.isNotBlank() },
                postDescription = inputData.getString(KEY_POST_DESCRIPTION)?.takeIf { it.isNotBlank() },
            )
        }

        val urlIndex = inputIndex ?: InstagramCarouselParser.extractImgIndex(url) ?: return null
        if (!InstagramCarouselParser.isPossibleCarouselPostUrl(url)) return null

        val postInfo = InstagramPostResolver.inspectPost(
            context = applicationContext,
            rawUrl = url,
            allowYtDlpFallback = false,
        ) ?: return null

        if (postInfo.items.isEmpty()) return null
        val item = postInfo.items.getOrNull(urlIndex - 1) ?: return null
        return TargetedSlide(
            itemIndex = item.index,
            totalItems = postInfo.items.size,
            isVideo = item.isVideo,
            directMediaUrl = item.mediaUrl,
            videoOrdinal = item.videoOrdinal,
            ytDlpPlaylistIndex = item.ytDlpPlaylistIndex,
            hasAudio = item.hasAudio,
            postTitle = postInfo.title,
            postDescription = postInfo.description,
        )
    }

    private suspend fun executeTargetedSlideDownload(
        downloadId: Long,
        url: String,
        slide: TargetedSlide,
        tempDir: File,
        notifId: Int,
        processId: String,
    ): Result {
        val baseTitle = slide.postTitle?.trim()?.ifBlank { null }
        val displayTitle = if (slide.totalItems > 1) {
            if (baseTitle != null) {
                "$baseTitle (${slide.itemIndex}/${slide.totalItems})"
            } else {
                applicationContext.getString(
                    R.string.default_carousel_item_title,
                    slide.itemIndex,
                    slide.totalItems
                )
            }
        } else {
            baseTitle ?: if (slide.isVideo) {
                applicationContext.getString(R.string.default_media_title)
            } else {
                applicationContext.getString(
                    R.string.default_photo_title,
                    System.currentTimeMillis() / 1000
                )
            }
        }
        val preferredFileName = if (slide.totalItems > 1) {
            if (baseTitle != null) "$baseTitle - ${slide.itemIndex}" else "InstaDL_${slide.itemIndex}"
        } else {
            baseTitle
        }

        val referer = resolveCanonicalShortcode(url)
            ?.let { "https://www.instagram.com/p/$it/" }
            ?: "https://www.instagram.com/"

        if (!slide.isVideo) {
            dao.updateProgress(
                downloadId,
                25,
                DownloadStatus.DOWNLOADING,
                displayTitle
            )
            notificationManager.notify(
                notifId,
                buildProgressNotification(
                    applicationContext.getString(R.string.status_downloading_photo),
                    25,
                    true
                )
            )

            var photoFile = slide.directMediaUrl?.let { mediaUrl ->
                downloadImageToFile(mediaUrl, tempDir, referer)
            }
            if (photoFile == null) {
                val refreshed = InstagramPostResolver.inspectPost(
                    context = applicationContext,
                    rawUrl = url,
                    allowYtDlpFallback = false,
                )
                val refreshedItem = refreshed?.items?.getOrNull(slide.itemIndex - 1)
                photoFile = refreshedItem?.mediaUrl?.let { mediaUrl ->
                    downloadImageToFile(mediaUrl, tempDir, referer)
                }
            }
            if (photoFile == null && slide.itemIndex == 1) {
                val fallbackOutcome = downloadInstagramPhotoFallback(
                    url = url,
                    tempDir = tempDir,
                    checkRestriction = true,
                    onPhotoDownloadStarted = {}
                )
                if (fallbackOutcome is PhotoFallbackOutcome.Photo) {
                    photoFile = fallbackOutcome.result.file
                } else if (fallbackOutcome is PhotoFallbackOutcome.Restricted) {
                    throw IllegalStateException(fallbackOutcome.reason)
                }
            }

            val resolvedFile = photoFile ?: throw IllegalStateException(
                applicationContext.getString(R.string.error_content_not_found)
            )

            completeDownloadWithFile(
                downloadId = downloadId,
                notifId = notifId,
                file = resolvedFile,
                isVideo = false,
                displayTitle = displayTitle,
                preferredFileName = preferredFileName,
                description = slide.postDescription,
                saveErrorResId = R.string.error_save_photo_gallery,
            )
            return Result.success()
        }

        // Video slide inside a carousel
        dao.updateProgress(
            downloadId,
            5,
            DownloadStatus.DOWNLOADING,
            displayTitle
        )

        var lastYtDlpError: String? = null
        var ytDlpAttemptedIndex: Int? = null

        val unambiguousPlaylistIdx = slide.ytDlpPlaylistIndex
            ?: if (slide.videoOrdinal != null && slide.videoOrdinal == slide.itemIndex && slide.totalItems > 1) {
                slide.itemIndex
            } else {
                null
            }

        if (unambiguousPlaylistIdx != null) {
            ytDlpAttemptedIndex = unambiguousPlaylistIdx
            val outcome = runYtDlpSlideAttempt(
                url = url,
                tempDir = tempDir,
                processId = processId,
                downloadId = downloadId,
                notifId = notifId,
                playlistItem = unambiguousPlaylistIdx,
            )
            if (outcome.file != null) {
                completeDownloadWithFile(
                    downloadId = downloadId,
                    notifId = notifId,
                    file = outcome.file,
                    isVideo = isVideoFile(outcome.file.extension),
                    displayTitle = displayTitle,
                    preferredFileName = preferredFileName,
                    description = slide.postDescription ?: outcome.infoJson?.description,
                    fallbackWidth = outcome.infoJson?.width,
                    fallbackHeight = outcome.infoJson?.height,
                    fallbackDurationMs = outcome.infoJson?.durationMs,
                )
                return Result.success()
            }
            if (isStopped || outcome.error is YoutubeDL.CanceledException) {
                return Result.failure()
            }
            lastYtDlpError = InstagramFallbackParser.extractCleanYtDlpError(outcome.error?.localizedMessage)
        }

        val initialVideoUrl = slide.directMediaUrl
        var directFile = initialVideoUrl?.let { videoUrl ->
            downloadVideoToFile(videoUrl, tempDir, referer, downloadId, notifId)
        }
        if (directFile == null && !isStopped) {
            val refreshed = InstagramPostResolver.inspectPost(
                context = applicationContext,
                rawUrl = url,
                allowYtDlpFallback = false,
            )
            val refreshedItem = refreshed?.items?.getOrNull(slide.itemIndex - 1)
            val refreshedUrl = refreshedItem?.mediaUrl
            if (!refreshedUrl.isNullOrBlank() && refreshedUrl != initialVideoUrl) {
                directFile = downloadVideoToFile(refreshedUrl, tempDir, referer, downloadId, notifId)
            }
        }

        if (isStopped) return Result.failure()

        // If the direct progressive video lacks audio when audio is expected, try yt-dlp to mux audio
        if (directFile != null && slide.hasAudio != false && !hasAudioTrack(directFile)) {
            val candidateIndices = listOfNotNull(slide.videoOrdinal, slide.itemIndex)
                .distinct()
                .filter { it != ytDlpAttemptedIndex }
            for (idx in candidateIndices) {
                val ytDir = File(tempDir, "yt_$idx").apply { mkdirs() }
                val outcome = runYtDlpSlideAttempt(
                    url = url,
                    tempDir = ytDir,
                    processId = processId,
                    downloadId = downloadId,
                    notifId = notifId,
                    playlistItem = idx,
                )
                if (outcome.file != null && hasAudioTrack(outcome.file)) {
                    completeDownloadWithFile(
                        downloadId = downloadId,
                        notifId = notifId,
                        file = outcome.file,
                        isVideo = true,
                        displayTitle = displayTitle,
                        preferredFileName = preferredFileName,
                        description = slide.postDescription ?: outcome.infoJson?.description,
                        fallbackWidth = outcome.infoJson?.width,
                        fallbackHeight = outcome.infoJson?.height,
                        fallbackDurationMs = outcome.infoJson?.durationMs,
                    )
                    return Result.success()
                }
                if (isStopped || outcome.error is YoutubeDL.CanceledException) {
                    return Result.failure()
                }
            }
        }

        if (directFile != null) {
            completeDownloadWithFile(
                downloadId = downloadId,
                notifId = notifId,
                file = directFile,
                isVideo = true,
                displayTitle = displayTitle,
                preferredFileName = preferredFileName,
                description = slide.postDescription,
            )
            return Result.success()
        }

        // Last resort for video slide without direct URL: try yt-dlp by videoOrdinal / itemIndex
        val fallbackIndices = listOfNotNull(slide.videoOrdinal, slide.itemIndex)
            .distinct()
            .filter { it != ytDlpAttemptedIndex }
        for (idx in fallbackIndices) {
            val ytDir = File(tempDir, "yt_fb_$idx").apply { mkdirs() }
            val outcome = runYtDlpSlideAttempt(
                url = url,
                tempDir = ytDir,
                processId = processId,
                downloadId = downloadId,
                notifId = notifId,
                playlistItem = idx,
            )
            if (outcome.file != null) {
                completeDownloadWithFile(
                    downloadId = downloadId,
                    notifId = notifId,
                    file = outcome.file,
                    isVideo = isVideoFile(outcome.file.extension),
                    displayTitle = displayTitle,
                    preferredFileName = preferredFileName,
                    description = slide.postDescription ?: outcome.infoJson?.description,
                    fallbackWidth = outcome.infoJson?.width,
                    fallbackHeight = outcome.infoJson?.height,
                    fallbackDurationMs = outcome.infoJson?.durationMs,
                )
                return Result.success()
            }
            if (isStopped || outcome.error is YoutubeDL.CanceledException) {
                return Result.failure()
            }
            lastYtDlpError = InstagramFallbackParser.extractCleanYtDlpError(outcome.error?.localizedMessage)
                ?: lastYtDlpError
        }

        val restrictionReason = resolveCanonicalShortcode(url)
            ?.let(::fetchContentRestrictionReason)
        throw IllegalStateException(
            restrictionReason
                ?: lastYtDlpError
                ?: applicationContext.getString(R.string.error_video_download_failed)
        )
    }

    private suspend fun runYtDlpSlideAttempt(
        url: String,
        tempDir: File,
        processId: String,
        downloadId: Long,
        notifId: Int,
        playlistItem: Int,
    ): YtDlpExecutionOutcome {
        return runCatching {
            if (InstaApp.isUpdateNeededOrRunning(applicationContext)) {
                notificationManager.notify(
                    notifId,
                    buildProgressNotification(
                        applicationContext.getString(R.string.ytdlp_updating_banner_title),
                        0,
                        true
                    )
                )
            }
            InstaApp.ensureEngineReadyForDownload(applicationContext)
            executeYtDlp(
                url = url,
                tempDir = tempDir,
                processId = processId,
                downloadId = downloadId,
                notifId = notifId,
                playlistItem = playlistItem,
            )
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            YtDlpExecutionOutcome(file = null, infoJson = null, error = err)
        }
    }

    private suspend fun executeYtDlp(
        url: String,
        tempDir: File,
        processId: String,
        downloadId: Long,
        notifId: Int,
        playlistItem: Int?,
    ): YtDlpExecutionOutcome = InstaApp.withYtDlpLock {
        var lastUpdate = 0L
        val ytdlpResult = runCatching {
            val request = YoutubeDLRequest(url).apply {
                addOption("-o", "${tempDir.absolutePath}/%(title).60s_%(id)s.%(ext)s")
                addOption(
                    "-f",
                    "bestvideo[ext=mp4]+bestaudio[ext=m4a]/bestvideo+bestaudio/best[ext=mp4]/best"
                )
                addOption("--merge-output-format", "mp4")
                addOption("--write-info-json")
                if (playlistItem != null && playlistItem > 0) {
                    addOption("--playlist-items", playlistItem.toString())
                } else {
                    addOption("--no-playlist")
                }
            }

            YoutubeDL.getInstance().execute(request, processId) { progress, etaInSeconds, _ ->
                val pct = progress.toInt().coerceIn(0, 99)
                val now = System.currentTimeMillis()
                if (now - lastUpdate > 450L) {
                    lastUpdate = now
                    val progressText = if (etaInSeconds > 0) {
                        applicationContext.getString(
                            R.string.notif_downloading_video_eta,
                            pct,
                            etaInSeconds
                        )
                    } else {
                        applicationContext.getString(R.string.notif_downloading_video, pct)
                    }
                    notificationManager.notify(
                        notifId,
                        buildProgressNotification(progressText, pct, false)
                    )
                    runBlocking {
                        dao.updateProgress(downloadId, pct, DownloadStatus.DOWNLOADING)
                    }
                }
            }
        }

        val allFiles = tempDir.listFiles()?.filter { it.isFile }.orEmpty()
        val infoJson = allFiles
            .firstOrNull { it.name.endsWith(".info.json") }
            ?.let { parseInfoJson(it) }
        val downloadedFiles = allFiles.filter {
            !it.name.endsWith(".part") &&
                !it.name.endsWith(".ytdl") &&
                !it.name.endsWith(".info.json")
        }

        val file = if (ytdlpResult.isSuccess && downloadedFiles.isNotEmpty()) {
            downloadedFiles.firstOrNull { isVideoFile(it.extension) } ?: downloadedFiles.first()
        } else {
            null
        }
        YtDlpExecutionOutcome(
            file = file,
            infoJson = infoJson,
            error = ytdlpResult.exceptionOrNull(),
        )
    }

    private suspend fun completeDownloadWithFile(
        downloadId: Long,
        notifId: Int,
        file: File,
        isVideo: Boolean,
        displayTitle: String,
        preferredFileName: String?,
        description: String?,
        fallbackWidth: Int? = null,
        fallbackHeight: Int? = null,
        fallbackDurationMs: Long? = null,
        saveErrorResId: Int = R.string.error_save_file_gallery,
    ) {
        val fileMeta = extractMediaMetadata(file, isVideo)
        val settings = settingsRepo.current
        val saved = saveDownloadedFile(
            sourceFile = file,
            isVideo = isVideo,
            preferredName = preferredFileName,
            settings = settings,
        ) ?: throw IllegalStateException(applicationContext.getString(saveErrorResId))

        dao.markCompleted(
            id = downloadId,
            title = displayTitle,
            description = description,
            mediaUri = saved.uri.toString(),
            savedPath = saved.displayPath,
            fileSizeBytes = fileMeta.fileSizeBytes,
            width = fileMeta.width ?: fallbackWidth,
            height = fileMeta.height ?: fallbackHeight,
            durationMs = if (isVideo) fileMeta.durationMs ?: fallbackDurationMs else null,
            isVideo = isVideo
        )
        if (settings.showCompletionNotification) {
            showCompletedNotification(notifId + 10000, displayTitle, saved.uri, isVideo)
        }
        showSuccessToast(saved.fileName)
    }

    private fun parseInfoJson(file: File): ParsedInfoJson? = runCatching {
        val json = JSONObject(file.readText())
        val title = json.optString("title").trim().ifBlank { null }
        val description = json.optString("description").trim().ifBlank { null }
        val width = json.optInt("width", 0).takeIf { it > 0 }
        val height = json.optInt("height", 0).takeIf { it > 0 }
        val durationSec = json.optDouble("duration", -1.0)
        val durationMs = if (!durationSec.isNaN() && durationSec > 0.0) {
            (durationSec * 1000.0).toLong()
        } else {
            null
        }
        ParsedInfoJson(
            title = title,
            description = description,
            width = width,
            height = height,
            durationMs = durationMs
        )
    }.getOrNull()

    private fun extractMediaMetadata(file: File, isVideo: Boolean): MediaMetadataInfo {
        val fileSize = file.length().takeIf { it > 0L }
        if (isVideo) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                val rawWidth = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
                val rawHeight = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull()
                    ?.takeIf { it > 0 }
                val rotation = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                val (width, height) = if (rotation == 90 || rotation == 270) {
                    rawHeight to rawWidth
                } else {
                    rawWidth to rawHeight
                }
                val durationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                return MediaMetadataInfo(
                    fileSizeBytes = fileSize,
                    width = width,
                    height = height,
                    durationMs = durationMs
                )
            } catch (_: Exception) {
                return MediaMetadataInfo(fileSize, null, null, null)
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }
            val width = options.outWidth.takeIf { it > 0 }
            val height = options.outHeight.takeIf { it > 0 }
            return MediaMetadataInfo(
                fileSizeBytes = fileSize,
                width = width,
                height = height,
                durationMs = null
            )
        }
    }

    private fun fetchCrawlerPage(url: String): CrawlerPage {
        var finalUrl = url
        val html = runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", CRAWLER_USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                finalUrl = resp.request.url.toString()
                if (!resp.isSuccessful) null else resp.body?.string()
            }
        }.getOrNull()
        return CrawlerPage(finalUrl = finalUrl, html = html)
    }

    private fun resolveCanonicalShortcode(url: String): String? {
        InstagramFallbackParser.extractShortcode(url)?.let { return it }
        if (!InstagramFallbackParser.isShareUrl(url)) return null
        val page = fetchCrawlerPage(url)
        val ogUrl = page.html?.let { InstagramFallbackParser.extractMetaTags(it)["og:url"] }
        return ogUrl?.let(InstagramFallbackParser::extractShortcode)
            ?: InstagramFallbackParser.extractShortcode(page.finalUrl)
    }

    private suspend fun downloadInstagramPhotoFallback(
        url: String,
        tempDir: File,
        checkRestriction: Boolean,
        onPhotoDownloadStarted: suspend () -> Unit,
    ): PhotoFallbackOutcome {
        // 1. Fetch post page as link-preview crawler so Instagram returns Open Graph tags
        //    and also resolves /share/... redirects to the canonical /p/<shortcode>/ or /reel/<shortcode>/ URL.
        val page = fetchCrawlerPage(url)
        val finalUrl = page.finalUrl
        val crawlerHtml = page.html
        val metaTags = crawlerHtml?.let(InstagramFallbackParser::extractMetaTags).orEmpty()

        val ogUrl = metaTags["og:url"]
        val isVideoPost = InstagramFallbackParser.isDefinitelyVideoUrl(finalUrl) ||
            (ogUrl != null && InstagramFallbackParser.isDefinitelyVideoUrl(ogUrl)) ||
            (metaTags.isNotEmpty() && InstagramFallbackParser.isVideoMetadata(metaTags))
        if (isVideoPost) {
            val videoShortcode = ogUrl?.let(InstagramFallbackParser::extractShortcode)
                ?: InstagramFallbackParser.extractShortcode(finalUrl)
                ?: InstagramFallbackParser.extractShortcode(url)
            return PhotoFallbackOutcome.VideoContent(videoShortcode)
        }

        val shortcode = ogUrl?.let(InstagramFallbackParser::extractPhotoShortcode)
            ?: InstagramFallbackParser.extractPhotoShortcode(finalUrl)
            ?: InstagramFallbackParser.extractPhotoShortcode(url)

        if (checkRestriction && shortcode != null) {
            val restrictionReason = fetchContentRestrictionReason(shortcode)
            if (restrictionReason != null) {
                return PhotoFallbackOutcome.Restricted(restrictionReason)
            }
        }

        val pageTitle = decodeMetaText(metaTags["og:title"])
        val pageDescription = decodeMetaText(
            metaTags["og:description"] ?: metaTags["description"]
        )
        val ogImageUrl = crawlerHtml?.let {
            InstagramFallbackParser.extractImageUrlFromHtml(it, metaTags)
        }

        if (shortcode != null || ogImageUrl != null) {
            onPhotoDownloadStarted()
        }

        // 2. Primary: full-resolution uncropped image via Instagram's /p/<shortcode>/media/?size=l
        val fullResFile = shortcode?.let { code ->
            downloadImageToFile(
                imageUrl = "https://www.instagram.com/p/$code/media/?size=l",
                tempDir = tempDir,
                referer = "https://www.instagram.com/p/$code/"
            )
        }
        if (fullResFile != null) {
            return PhotoFallbackOutcome.Photo(
                FallbackPhotoResult(
                    file = fullResFile,
                    title = pageTitle,
                    description = pageDescription
                )
            )
        }

        // 3. Secondary fallback: og:image / twitter:image / display_url from HTML
        val fallbackFile = ogImageUrl?.let { downloadImageToFile(it, tempDir) }
            ?: return PhotoFallbackOutcome.NotFound
        return PhotoFallbackOutcome.Photo(
            FallbackPhotoResult(
                file = fallbackFile,
                title = pageTitle,
                description = pageDescription
            )
        )
    }

    private fun fetchContentRestrictionReason(shortcode: String): String? {
        val mediaId = InstagramFallbackParser.shortcodeToMediaId(shortcode) ?: return null
        return runCatching {
            val req = Request.Builder()
                .url("https://www.instagram.com/api/v1/web/get_ruling_for_content/?content_type=MEDIA&target_id=$mediaId")
                .header("User-Agent", MOBILE_USER_AGENT)
                .header("X-IG-App-ID", IG_WEB_APP_ID)
                .header("X-ASBD-ID", IG_ASBD_ID)
                .header("X-IG-WWW-Claim", "0")
                .header("Origin", "https://www.instagram.com")
                .header("Accept", "*/*")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body?.string() ?: return@use null
                InstagramFallbackParser.parseRestrictionReason(body)
            }
        }.getOrNull()
    }

    private fun downloadImageToFile(
        imageUrl: String,
        tempDir: File,
        referer: String? = null,
    ): File? {
        val reqBuilder = Request.Builder()
            .url(imageUrl)
            .header("User-Agent", MOBILE_USER_AGENT)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        if (!referer.isNullOrBlank()) {
            reqBuilder.header("Referer", referer)
        }

        return runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (!contentType.startsWith("image/")) return@use null
                val bytes = resp.body?.bytes() ?: return@use null
                if (bytes.size <= 1024) return@use null

                val ext = when {
                    contentType.contains("png") -> "png"
                    contentType.contains("webp") -> "webp"
                    else -> "jpg"
                }
                File(tempDir, "insta_photo_${System.currentTimeMillis()}.$ext").apply {
                    writeBytes(bytes)
                }
            }
        }.getOrNull()
    }

    private suspend fun downloadVideoToFile(
        videoUrl: String,
        tempDir: File,
        referer: String?,
        downloadId: Long,
        notifId: Int,
    ): File? {
        val reqBuilder = Request.Builder()
            .url(videoUrl)
            .header("User-Agent", MOBILE_USER_AGENT)
            .header("Accept", "*/*")
        if (!referer.isNullOrBlank()) {
            reqBuilder.header("Referer", referer)
        }

        return try {
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val contentType = resp.header("Content-Type").orEmpty().lowercase()
                if (contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("json")) {
                    return@use null
                }
                val body = resp.body ?: return@use null
                val contentLength = body.contentLength()
                val ext = when {
                    contentType.contains("webm") -> "webm"
                    contentType.contains("quicktime") -> "mov"
                    else -> "mp4"
                }
                val outFile = File(tempDir, "insta_video_${System.currentTimeMillis()}.$ext")
                var totalRead = 0L
                var lastUpdate = 0L

                body.byteStream().use { input ->
                    outFile.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            if (isStopped) {
                                outFile.delete()
                                return@use null
                            }
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            totalRead += read

                            val now = System.currentTimeMillis()
                            if (now - lastUpdate > 450L) {
                                lastUpdate = now
                                val pct = if (contentLength > 0L) {
                                    ((totalRead * 100L) / contentLength).toInt().coerceIn(1, 99)
                                } else {
                                    50
                                }
                                notificationManager.notify(
                                    notifId,
                                    buildProgressNotification(
                                        applicationContext.getString(R.string.notif_downloading_video, pct),
                                        pct,
                                        contentLength <= 0L
                                    )
                                )
                                dao.updateProgress(downloadId, pct, DownloadStatus.DOWNLOADING)
                            }
                        }
                    }
                }
                if (totalRead <= 1024L) {
                    outFile.delete()
                    return@use null
                }
                outFile
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun hasAudioTrack(file: File): Boolean {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)
                .equals("yes", ignoreCase = true)
        } catch (_: Exception) {
            true
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun decodeMetaText(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return HtmlCompat.fromHtml(raw, HtmlCompat.FROM_HTML_MODE_LEGACY)
            .toString()
            .trim()
            .ifBlank { null }
    }

    private fun saveDownloadedFile(
        sourceFile: File,
        isVideo: Boolean,
        preferredName: String?,
        settings: AppSettings,
    ): SavedMedia? {
        val ext = sourceFile.extension.lowercase().ifBlank { if (isVideo) "mp4" else "jpg" }
        val mimeType = when (ext) {
            "mp4", "mkv", "webm" -> "video/$ext"
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> if (isVideo) "video/mp4" else "image/jpeg"
        }
        val displayName = buildDisplayFileName(
            preferredName = preferredName,
            extension = ext,
            randomize = settings.randomizeFileNames,
        )

        val customTreeUri = settings.saveFolderUri
        if (!customTreeUri.isNullOrBlank()) {
            val savedToCustom = saveFileToCustomFolder(
                sourceFile = sourceFile,
                treeUriString = customTreeUri,
                folderLabel = settings.saveFolderLabel,
                displayName = displayName,
                mimeType = mimeType,
            )
            if (savedToCustom != null) return savedToCustom
        }

        return saveFileToGallery(
            sourceFile = sourceFile,
            isVideo = isVideo,
            displayName = displayName,
            mimeType = mimeType,
        )
    }

    private fun buildDisplayFileName(
        preferredName: String?,
        extension: String,
        randomize: Boolean,
    ): String {
        val baseName = if (randomize) {
            UUID.randomUUID().toString().replace("-", "").take(16)
        } else {
            sanitizeFileName(preferredName) ?: "InstaDL_${System.currentTimeMillis()}"
        }
        return "$baseName.$extension"
    }

    private fun sanitizeFileName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw
            .replace(Regex("""[\\/:*?"<>|\r\n\t]+"""), "_")
            .replace(Regex("""\s+"""), " ")
            .trim(' ', '.', '_')
            .take(80)
            .trim(' ', '.', '_')
        return cleaned.ifBlank { null }
    }

    private fun saveFileToCustomFolder(
        sourceFile: File,
        treeUriString: String,
        folderLabel: String?,
        displayName: String,
        mimeType: String,
    ): SavedMedia? = runCatching {
        val resolver = applicationContext.contentResolver
        val treeUri = treeUriString.toUri()
        val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
        val createdUri = DocumentsContract.createDocument(
            resolver,
            parentDocUri,
            mimeType,
            displayName
        ) ?: return@runCatching null

        resolver.openOutputStream(createdUri)?.use { out ->
            sourceFile.inputStream().use { input -> input.copyTo(out) }
        } ?: return@runCatching null

        val actualName = resolver.query(
            createdUri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        } ?: displayName

        val label = folderLabel?.trimEnd('/').orEmpty()
        val displayPath = if (label.isNotEmpty()) "$label/$actualName" else actualName
        SavedMedia(uri = createdUri, fileName = actualName, displayPath = displayPath)
    }.getOrNull()

    private fun saveFileToGallery(
        sourceFile: File,
        isVideo: Boolean,
        displayName: String,
        mimeType: String,
    ): SavedMedia? {
        val resolver = applicationContext.contentResolver

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = if (isVideo) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val relativePath = if (isVideo) {
                "${Environment.DIRECTORY_MOVIES}/InstaDL"
            } else {
                "${Environment.DIRECTORY_PICTURES}/InstaDL"
            }

            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val uri = resolver.insert(collection, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)

            val actualName = resolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            } ?: displayName

            SavedMedia(uri = uri, fileName = actualName, displayPath = "$relativePath/$actualName")
        } else {
            @Suppress("DEPRECATION")
            val dirType = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
            @Suppress("DEPRECATION")
            val targetDir = File(Environment.getExternalStoragePublicDirectory(dirType), "InstaDL")
            targetDir.mkdirs()
            val dest = uniqueFile(targetDir, displayName)
            sourceFile.copyTo(dest, overwrite = false)
            MediaScannerConnection.scanFile(
                applicationContext,
                arrayOf(dest.absolutePath),
                arrayOf(mimeType),
                null
            )
            SavedMedia(uri = Uri.fromFile(dest), fileName = dest.name, displayPath = dest.absolutePath)
        }
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val base = candidate.nameWithoutExtension
        val ext = candidate.extension
        var index = 1
        while (candidate.exists()) {
            val suffix = if (ext.isNotEmpty()) " ($index).$ext" else " ($index)"
            candidate = File(dir, "$base$suffix")
            index++
        }
        return candidate
    }

    private fun isVideoFile(ext: String): Boolean {
        return ext.lowercase() in setOf("mp4", "mkv", "webm", "mov", "avi")
    }

    private fun ensureChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            applicationContext.getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = applicationContext.getString(R.string.notif_channel_description)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildProgressNotification(
        text: String,
        progress: Int,
        indeterminate: Boolean
    ) = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle(applicationContext.getString(R.string.app_name))
        .setContentText(text)
        .setOnlyAlertOnce(true)
        .setOngoing(true)
        .setProgress(100, progress, indeterminate)
        .build()

    private fun createForegroundInfo(
        notifId: Int,
        text: String,
        progress: Int,
        indeterminate: Boolean
    ): ForegroundInfo {
        val notification = buildProgressNotification(text, progress, indeterminate)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private suspend fun showSuccessToast(fileName: String) {
        val toastText = applicationContext.getString(R.string.msg_download_completed, fileName)
        withContext(Dispatchers.Main) {
            Toast.makeText(applicationContext, toastText, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showCompletedNotification(
        notifId: Int,
        title: String,
        uri: Uri,
        isVideo: Boolean
    ) {
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, if (isVideo) "video/*" else "image/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notifId,
            viewIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(applicationContext.getString(R.string.notif_saved_to_gallery))
            .setContentText(title)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        notificationManager.notify(notifId, notification)
    }
}
