package com.instadl.app

import android.app.Application
import android.content.Context
import android.util.Log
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

sealed interface YtDlpInitState {
    data object Initializing : YtDlpInitState
    data object Ready : YtDlpInitState
    data class Failed(val errorMessage: String?) : YtDlpInitState
}

class InstaApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            cleanStaleTempDownloads()
            initializeEngine(this@InstaApp)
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

        private val _ytDlpInitState = MutableStateFlow<YtDlpInitState>(YtDlpInitState.Initializing)
        val ytDlpInitState: StateFlow<YtDlpInitState> = _ytDlpInitState.asStateFlow()

        fun ensureEngineInitialized(context: Context) {
            val appContext = context.applicationContext
            synchronized(initLock) {
                if (_ytDlpInitState.value is YtDlpInitState.Ready) return
                _ytDlpInitState.value = YtDlpInitState.Initializing
                try {
                    YoutubeDL.getInstance().init(appContext)
                    FFmpeg.getInstance().init(appContext)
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
