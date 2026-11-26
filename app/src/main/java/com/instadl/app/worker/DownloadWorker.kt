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
import kotlinx.coroutines.runBlocking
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
        private const val CHANNEL_ID = "instadl_downloads"
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        private const val CRAWLER_USER_AGENT =
            "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)"
        private const val IG_WEB_APP_ID = "936619743392459"
        private const val IG_ASBD_ID = "359341"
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
            InstaApp.ensureEngineInitialized(applicationContext)

            val processId = "dl_$downloadId"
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
                    addOption("--no-playlist")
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

            if (ytdlpResult.isSuccess && downloadedFiles.isNotEmpty()) {
                val file = downloadedFiles.firstOrNull { isVideoFile(it.extension) }
                    ?: downloadedFiles.first()
                val isVideo = isVideoFile(file.extension)
                val fileMeta = extractMediaMetadata(file, isVideo)
                val cleanTitle = infoJson?.title
                    ?: file.nameWithoutExtension.ifBlank {
                        applicationContext.getString(R.string.default_media_title)
                    }
                val settings = settingsRepo.current
                val saved = saveDownloadedFile(
                    sourceFile = file,
                    isVideo = isVideo,
                    preferredName = infoJson?.title ?: file.nameWithoutExtension,
                    settings = settings,
                ) ?: throw IllegalStateException(
                    applicationContext.getString(R.string.error_save_file_gallery)
                )

                dao.markCompleted(
                    id = downloadId,
                    title = cleanTitle,
                    description = infoJson?.description,
                    mediaUri = saved.uri.toString(),
                    savedPath = saved.displayPath,
                    fileSizeBytes = fileMeta.fileSizeBytes,
                    width = fileMeta.width ?: infoJson?.width,
                    height = fileMeta.height ?: infoJson?.height,
                    durationMs = if (isVideo) fileMeta.durationMs ?: infoJson?.durationMs else null,
                    isVideo = isVideo
                )
                if (settings.showCompletionNotification) {
                    showCompletedNotification(notifId + 10000, cleanTitle, saved.uri, isVideo)
                }

                showSuccessToast(saved.fileName)
                return@withContext Result.success()
            }

            if (isStopped || ytdlpResult.exceptionOrNull() is YoutubeDL.CanceledException) {
                return@withContext Result.failure()
            }

            val ytdlpError = InstagramFallbackParser.extractCleanYtDlpError(
                ytdlpResult.exceptionOrNull()?.localizedMessage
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

            val fileMeta = extractMediaMetadata(photoResult.file, isVideo = false)
            val title = photoResult.title ?: applicationContext.getString(
                R.string.default_photo_title,
                System.currentTimeMillis() / 1000
            )
            val settings = settingsRepo.current
            val saved = saveDownloadedFile(
                sourceFile = photoResult.file,
                isVideo = false,
                preferredName = photoResult.title,
                settings = settings,
            ) ?: throw IllegalStateException(
                applicationContext.getString(R.string.error_save_photo_gallery)
            )

            dao.markCompleted(
                id = downloadId,
                title = title,
                description = photoResult.description,
                mediaUri = saved.uri.toString(),
                savedPath = saved.displayPath,
                fileSizeBytes = fileMeta.fileSizeBytes,
                width = fileMeta.width,
                height = fileMeta.height,
                durationMs = null,
                isVideo = false
            )
            if (settings.showCompletionNotification) {
                showCompletedNotification(notifId + 10000, title, saved.uri, isVideo = false)
            }
            showSuccessToast(saved.fileName)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isStopped) {
                val message = e.localizedMessage?.take(1000)
                    ?: applicationContext.getString(R.string.error_unknown_download)
                dao.markFailed(downloadId, message)
            }
            Result.failure()
        } finally {
            tempDir.deleteRecursively()
        }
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
