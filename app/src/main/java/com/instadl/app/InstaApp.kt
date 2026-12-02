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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
        appScope.launch {
            cleanStaleTempDownloads()
            if (initializeEngine(this@InstaApp)) {
                autoUpdateIfBundled(this@InstaApp)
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
        private val initLock = Any()
        private val ytDlpMutex = Mutex()
        private val updateInProgress = AtomicBoolean(false)

        private val _ytDlpInitState = MutableStateFlow<YtDlpInitState>(YtDlpInitState.Initializing)
        val ytDlpInitState: StateFlow<YtDlpInitState> = _ytDlpInitState.asStateFlow()

        private val _ytDlpUpdateState = MutableStateFlow<YtDlpUpdateState>(YtDlpUpdateState.Idle)
        val ytDlpUpdateState: StateFlow<YtDlpUpdateState> = _ytDlpUpdateState.asStateFlow()

        private val _ytDlpVersion = MutableStateFlow<String?>(null)
        val ytDlpVersion: StateFlow<String?> = _ytDlpVersion.asStateFlow()

        suspend fun <T> withYtDlpLock(block: suspend () -> T): T = ytDlpMutex.withLock { block() }

        fun ensureEngineInitialized(context: Context) {
            val appContext = context.applicationContext
            synchronized(initLock) {
                if (_ytDlpInitState.value is YtDlpInitState.Ready) return
                _ytDlpInitState.value = YtDlpInitState.Initializing
                try {
                    YoutubeDL.getInstance().init(appContext)
                    FFmpeg.getInstance().init(appContext)
                    val installedVersion = readInstalledYtDlpVersion(appContext)
                    _ytDlpVersion.value = installedVersion
                    if (installedVersion != null && _ytDlpUpdateState.value is YtDlpUpdateState.Idle) {
                        _ytDlpUpdateState.value = YtDlpUpdateState.UpToDate(installedVersion)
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

        suspend fun autoUpdateIfBundled(context: Context) {
            val appContext = context.applicationContext
            val installedVersion = readInstalledYtDlpVersion(appContext)
            _ytDlpVersion.value = installedVersion
            if (installedVersion == null) {
                updateYtDlp(appContext)
            } else if (_ytDlpUpdateState.value is YtDlpUpdateState.Idle) {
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
                        val channel = when (SettingsRepository.get(appContext).current.ytDlpChannel) {
                            YtDlpChannel.STABLE -> YoutubeDL.UpdateChannel.STABLE
                            YtDlpChannel.NIGHTLY -> YoutubeDL.UpdateChannel.NIGHTLY
                        }
                        val status = YoutubeDL.getInstance().updateYoutubeDL(appContext, channel)
                        val updatedVersion = readInstalledYtDlpVersion(appContext)
                        _ytDlpVersion.value = updatedVersion

                        when (status) {
                            YoutubeDL.UpdateStatus.DONE -> {
                                _ytDlpUpdateState.value = YtDlpUpdateState.UpToDate(updatedVersion)
                                YtDlpUpdateResult.Updated(updatedVersion)
                            }
                            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> {
                                _ytDlpUpdateState.value = if (updatedVersion != null) {
                                    YtDlpUpdateState.UpToDate(updatedVersion)
                                } else {
                                    YtDlpUpdateState.NeedsUpdate(null)
                                }
                                YtDlpUpdateResult.AlreadyUpToDate(updatedVersion)
                            }
                            else -> {
                                _ytDlpUpdateState.value = if (updatedVersion != null) {
                                    YtDlpUpdateState.UpToDate(updatedVersion)
                                } else {
                                    YtDlpUpdateState.NeedsUpdate(null)
                                }
                                YtDlpUpdateResult.Failed(null)
                            }
                        }
                    } catch (e: CancellationException) {
                        val currentVersion = readInstalledYtDlpVersion(appContext)
                        _ytDlpVersion.value = currentVersion
                        _ytDlpUpdateState.value = if (currentVersion != null) {
                            YtDlpUpdateState.UpToDate(currentVersion)
                        } else {
                            YtDlpUpdateState.NeedsUpdate(null)
                        }
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error updating yt-dlp", e)
                        val err = formatInitError(e)
                        val currentVersion = readInstalledYtDlpVersion(appContext)
                        _ytDlpVersion.value = currentVersion
                        _ytDlpUpdateState.value = if (currentVersion != null) {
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
