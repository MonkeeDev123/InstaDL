package com.instadl.app

import android.app.Application
import android.content.Context
import android.util.Log
import com.instadl.app.data.SettingsRepository
import com.instadl.app.data.YtDlpChannel
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

sealed interface YtDlpInitState {
    data object Initializing : YtDlpInitState
    data object Ready : YtDlpInitState
    data class Failed(val errorMessage: String?) : YtDlpInitState
}

sealed interface YtDlpUpdateState {
    data object Idle : YtDlpUpdateState
    data object Updating : YtDlpUpdateState
    data class NeedsUpdate(val errorMessage: String? = null) : YtDlpUpdateState
    data class UpToDate(val version: String?) : YtDlpUpdateState
}

sealed interface YtDlpUpdateResult {
    data class Updated(val version: String?) : YtDlpUpdateResult
    data class AlreadyUpToDate(val version: String?) : YtDlpUpdateResult
    data object AlreadyInProgress : YtDlpUpdateResult
    data class Failed(val errorMessage: String?) : YtDlpUpdateResult
}

class InstaApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        if (!getYtDlpBinaryFile(this).exists() || readInstalledYtDlpVersion(this) == null) {
            _ytDlpUpdateState.value = YtDlpUpdateState.Updating
        }
        startupJob = appScope.launch {
            cleanStaleTempDownloads()
            if (initializeEngine(this@InstaApp)) {
                autoUpdateIfBundled(this@InstaApp, maxAttempts = 2)
            } else {
                _ytDlpUpdateState.value = YtDlpUpdateState.Idle
            }
        }
    }

    private fun cleanStaleTempDownloads() {
        val cutoff = System.currentTimeMillis() - STALE_TEMP_AGE_MS
        runCatching {
            cacheDir.listFiles()?.forEach { file ->
                if (file.isDirectory && file.name.startsWith("dl_") && file.lastModified() < cutoff) {
                    file.deleteRecursively()
                }
            }
        }
    }

    companion object {
        private const val TAG = "InstaApp"
        private const val STALE_TEMP_AGE_MS = 60L * 60L * 1000L
        private const val AUTO_UPDATE_RETRY_DELAY_MS = 1500L
        private const val YTDLP_PREFS_NAME = "youtubedl-android"
        private const val YTDLP_PREF_VERSION = "dlpVersion"
        private const val YTDLP_PREF_VERSION_NAME = "dlpVersionName"

        private val initLock = Any()
        private val ytDlpMutex = Mutex()
        private val updateInProgress = AtomicBoolean(false)

        @Volatile
        private var startupJob: Job? = null

        private val _ytDlpInitState = MutableStateFlow<YtDlpInitState>(YtDlpInitState.Initializing)
        val ytDlpInitState: StateFlow<YtDlpInitState> = _ytDlpInitState.asStateFlow()

        private val _ytDlpUpdateState = MutableStateFlow<YtDlpUpdateState>(YtDlpUpdateState.Idle)
        val ytDlpUpdateState: StateFlow<YtDlpUpdateState> = _ytDlpUpdateState.asStateFlow()

        private val _ytDlpVersion = MutableStateFlow<String?>(null)
        val ytDlpVersion: StateFlow<String?> = _ytDlpVersion.asStateFlow()

        suspend fun <T> withYtDlpLock(block: suspend () -> T): T = ytDlpMutex.withLock { block() }

        fun isUpdateNeededOrRunning(context: Context): Boolean {
            val state = _ytDlpUpdateState.value
            if (state is YtDlpUpdateState.Updating || state is YtDlpUpdateState.NeedsUpdate) {
                return true
            }
            val appContext = context.applicationContext
            return !getYtDlpBinaryFile(appContext).exists() ||
                readInstalledYtDlpVersion(appContext) == null
        }

        fun ensureEngineInitialized(context: Context) {
            val appContext = context.applicationContext
            synchronized(initLock) {
                if (_ytDlpInitState.value is YtDlpInitState.Ready) return
                _ytDlpInitState.value = YtDlpInitState.Initializing
                try {
                    // If the binary in noBackupFilesDir does not exist (e.g. fresh install or
                    // reinstall after Android Auto Backup restored SharedPreferences), clear
                    // any stale version metadata before YoutubeDL.init extracts the bundled binary.
                    if (!getYtDlpBinaryFile(appContext).exists()) {
                        clearStoredYtDlpVersion(appContext)
                    }
                    YoutubeDL.getInstance().init(appContext)
                    FFmpeg.getInstance().init(appContext)

                    if (isBundledYtDlpBinary(appContext)) {
                        clearStoredYtDlpVersion(appContext)
                        _ytDlpVersion.value = null
                    } else {
                        val installedVersion = readInstalledYtDlpVersion(appContext)
                        _ytDlpVersion.value = installedVersion
                        if (
                            installedVersion != null &&
                            (_ytDlpUpdateState.value is YtDlpUpdateState.Idle ||
                                _ytDlpUpdateState.value is YtDlpUpdateState.Updating)
                        ) {
                            _ytDlpUpdateState.value = YtDlpUpdateState.UpToDate(installedVersion)
                        }
                    }
                    _ytDlpInitState.value = YtDlpInitState.Ready
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Error initializing yt-dlp/FFmpeg", e)
                    _ytDlpInitState.value = YtDlpInitState.Failed(formatInitError(e))
                    throw e
                }
            }
        }

        fun initializeEngine(context: Context): Boolean {
            return try {
                ensureEngineInitialized(context)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        }

        suspend fun ensureEngineReadyForDownload(context: Context) {
            val appContext = context.applicationContext
            val pendingStartup = startupJob
            if (pendingStartup != null && pendingStartup.isActive) {
                pendingStartup.join()
            }
            ensureEngineInitialized(appContext)
            if (isBundledYtDlpBinary(appContext) || readInstalledYtDlpVersion(appContext) == null) {
                autoUpdateIfBundled(appContext, maxAttempts = 1)
            }
        }

        suspend fun autoUpdateIfBundled(context: Context, maxAttempts: Int = 2) {
            val appContext = context.applicationContext
            val bundled = isBundledYtDlpBinary(appContext)
            if (bundled) {
                clearStoredYtDlpVersion(appContext)
            }
            val installedVersion = if (bundled) null else readInstalledYtDlpVersion(appContext)
            _ytDlpVersion.value = installedVersion
            if (bundled || installedVersion == null) {
                val attempts = maxAttempts.coerceAtLeast(1)
                for (attempt in 1..attempts) {
                    val result = updateYtDlp(appContext)
                    if (result !is YtDlpUpdateResult.Failed) break
                    if (attempt < attempts) {
                        delay(AUTO_UPDATE_RETRY_DELAY_MS)
                    }
                }
            } else if (_ytDlpUpdateState.value !is YtDlpUpdateState.UpToDate) {
                _ytDlpUpdateState.value = YtDlpUpdateState.UpToDate(installedVersion)
            }
        }

        suspend fun updateYtDlp(context: Context): YtDlpUpdateResult {
            val appContext = context.applicationContext
            if (!updateInProgress.compareAndSet(false, true)) {
                return YtDlpUpdateResult.AlreadyInProgress
            }
            return try {
                ytDlpMutex.withLock {
                    _ytDlpUpdateState.value = YtDlpUpdateState.Updating
                    try {
                        ensureEngineInitialized(appContext)
                        if (isBundledYtDlpBinary(appContext)) {
                            clearStoredYtDlpVersion(appContext)
                        }
                        val channel = when (SettingsRepository.get(appContext).current.ytDlpChannel) {
                            YtDlpChannel.STABLE -> YoutubeDL.UpdateChannel.STABLE
                            YtDlpChannel.NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
                        }
                        val status = YoutubeDL.getInstance().updateYoutubeDL(appContext, channel)
                        val stillBundled = isBundledYtDlpBinary(appContext)
                        if (stillBundled) {
                            clearStoredYtDlpVersion(appContext)
                        }
                        val updatedVersion = if (stillBundled) {
                            null
                        } else {
                            readInstalledYtDlpVersion(appContext)
                        }
                        _ytDlpVersion.value = updatedVersion

                        when (status) {
                            YoutubeDL.UpdateStatus.DONE -> {
                                if (!stillBundled && updatedVersion != null) {
                                    _ytDlpUpdateState.value = YtDlpUpdateState.UpToDate(updatedVersion)
                                    YtDlpUpdateResult.Updated(updatedVersion)
                                } else {
                                    _ytDlpUpdateState.value = YtDlpUpdateState.NeedsUpdate(null)
                                    YtDlpUpdateResult.Failed(null)
                                }
                            }
                            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> {
                                if (!stillBundled && updatedVersion != null) {
                                    _ytDlpUpdateState.value = YtDlpUpdateState.UpToDate(updatedVersion)
                                    YtDlpUpdateResult.AlreadyUpToDate(updatedVersion)
                                } else {
                                    _ytDlpUpdateState.value = YtDlpUpdateState.NeedsUpdate(null)
                                    YtDlpUpdateResult.Failed(null)
                                }
                            }
                            else -> {
                                _ytDlpUpdateState.value = if (!stillBundled && updatedVersion != null) {
                                    YtDlpUpdateState.UpToDate(updatedVersion)
                                } else {
                                    YtDlpUpdateState.NeedsUpdate(null)
                                }
                                YtDlpUpdateResult.Failed(null)
                            }
                        }
                    } catch (e: CancellationException) {
                        val stillBundled = isBundledYtDlpBinary(appContext)
                        val currentVersion = if (stillBundled) {
                            null
                        } else {
                            readInstalledYtDlpVersion(appContext)
                        }
                        _ytDlpVersion.value = currentVersion
                        _ytDlpUpdateState.value = if (!stillBundled && currentVersion != null) {
                            YtDlpUpdateState.UpToDate(currentVersion)
                        } else {
                            YtDlpUpdateState.NeedsUpdate(null)
                        }
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error updating yt-dlp", e)
                        val err = formatInitError(e)
                        val stillBundled = isBundledYtDlpBinary(appContext)
                        val currentVersion = if (stillBundled) {
                            null
                        } else {
                            readInstalledYtDlpVersion(appContext)
                        }
                        _ytDlpVersion.value = currentVersion
                        _ytDlpUpdateState.value = if (!stillBundled && currentVersion != null) {
                            YtDlpUpdateState.UpToDate(currentVersion)
                        } else {
                            YtDlpUpdateState.NeedsUpdate(err)
                        }
                        YtDlpUpdateResult.Failed(err)
                    }
                }
            } finally {
                updateInProgress.set(false)
            }
        }

        private fun getYtDlpBinaryFile(context: Context): File {
            val baseDir = File(context.noBackupFilesDir, YoutubeDL.baseName)
            val ytdlpDir = File(baseDir, YoutubeDL.ytdlpDirName)
            return File(ytdlpDir, YoutubeDL.ytdlpBin)
        }

        private fun clearStoredYtDlpVersion(context: Context) {
            runCatching {
                context.getSharedPreferences(YTDLP_PREFS_NAME, MODE_PRIVATE)
                    .edit()
                    .remove(YTDLP_PREF_VERSION)
                    .remove(YTDLP_PREF_VERSION_NAME)
                    .commit()
            }
        }

        @android.annotation.SuppressLint("DiscouragedApi")
        private fun isBundledYtDlpBinary(context: Context): Boolean {
            val binaryFile = getYtDlpBinaryFile(context)
            if (!binaryFile.exists() || binaryFile.length() <= 0L) return true
            val bundledRawId = context.resources.getIdentifier("ytdlp", "raw", context.packageName)
            if (bundledRawId == 0) return false
            return runCatching {
                binaryFile.inputStream().use { installed ->
                    context.resources.openRawResource(bundledRawId).use { bundled ->
                        streamsEqual(installed, bundled)
                    }
                }
            }.getOrDefault(false)
        }

        private fun streamsEqual(first: InputStream, second: InputStream): Boolean {
            val buf1 = ByteArray(16 * 1024)
            val buf2 = ByteArray(16 * 1024)
            while (true) {
                val read1 = readUpTo(first, buf1)
                val read2 = readUpTo(second, buf2)
                if (read1 != read2) return false
                if (read1 == 0) return true
                for (i in 0 until read1) {
                    if (buf1[i] != buf2[i]) return false
                }
            }
        }

        private fun readUpTo(stream: InputStream, buffer: ByteArray): Int {
            var total = 0
            while (total < buffer.size) {
                val n = stream.read(buffer, total, buffer.size - total)
                if (n < 0) break
                total += n
            }
            return total
        }

        private fun readInstalledYtDlpVersion(context: Context): String? = runCatching {
            YoutubeDL.getInstance().version(context)?.trim()?.takeIf { it.isNotBlank() }
        }.getOrNull()

        private fun formatInitError(e: Throwable): String? {
            val primary = e.localizedMessage?.takeIf { it.isNotBlank() }
                ?: e.message?.takeIf { it.isNotBlank() }
            val causeMsg = e.cause?.localizedMessage?.takeIf { it.isNotBlank() }
                ?: e.cause?.message?.takeIf { it.isNotBlank() }
            return when {
                primary != null && causeMsg != null && !primary.contains(causeMsg) ->
                    "$primary: $causeMsg"
                primary != null -> primary
                else -> causeMsg
            }?.take(1000)
        }
    }
}
