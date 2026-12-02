package com.instadl.app.worker

import android.content.Context
import com.instadl.app.InstaApp
import com.instadl.app.YtDlpInitState
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

internal object InstagramPostResolver {
    const val INSPECT_PROCESS_ID = "instadl_post_inspect"

    private const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val CRAWLER_USER_AGENT =
        "facebookexternalhit/1.1 (+http://www.facebook.com/externalhit_uatext.php)"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private data class ResolvedUrlTarget(
        val shortcode: String,
        val requestedIndex: Int?,
    )

    suspend fun inspectPost(
        context: Context,
        rawUrl: String,
        allowYtDlpFallback: Boolean = true,
    ): InstagramPostInfo? = withContext(Dispatchers.IO) {
        if (!InstagramCarouselParser.isPossibleCarouselPostUrl(rawUrl)) {
            return@withContext null
        }
        ensureActive()

        val target = resolveShortcodeAndIndex(rawUrl) ?: return@withContext null
        ensureActive()

        val embedHtml = fetchPageHtml(
            url = "https://www.instagram.com/p/${target.shortcode}/embed/captioned/",
            referer = "https://www.instagram.com/p/${target.shortcode}/",
        )
        val embedInfo = embedHtml?.let { html ->
            InstagramCarouselParser.parseEmbedHtml(
                html = html,
                fallbackShortcode = target.shortcode,
                requestedIndex = target.requestedIndex,
            )
        }
        ensureActive()

        val needsDataSjs = embedInfo == null ||
            embedInfo.items.size <= 1 ||
            embedInfo.items.any { it.isVideo && it.mediaUrl.isNullOrBlank() }

        val combinedInfo = if (needsDataSjs) {
            val pageHtml = fetchPageHtml(
                url = "https://www.instagram.com/p/${target.shortcode}/",
                referer = null,
            )
            val sjsInfo = pageHtml?.let { html ->
                InstagramCarouselParser.parseDataSjsHtml(
                    html = html,
                    fallbackShortcode = target.shortcode,
                    requestedIndex = target.requestedIndex,
                )
            }
            when {
                embedInfo != null && sjsInfo != null ->
                    InstagramCarouselParser.mergePostInfos(embedInfo, sjsInfo)
                sjsInfo != null -> sjsInfo
                else -> embedInfo
            }
        } else {
            embedInfo
        }

        if (combinedInfo != null) {
            return@withContext combinedInfo
        }

        if (allowYtDlpFallback && InstaApp.ytDlpInitState.value is YtDlpInitState.Ready) {
            ensureActive()
            return@withContext inspectViaYtDlp(
                context = context,
                shortcode = target.shortcode,
                requestedIndex = target.requestedIndex,
            )
        }

        null
    }

    private fun resolveShortcodeAndIndex(rawUrl: String): ResolvedUrlTarget? {
        var requestedIndex = InstagramCarouselParser.extractImgIndex(rawUrl)
        val directShortcode = InstagramFallbackParser.extractPhotoShortcode(rawUrl)
        if (directShortcode != null) {
            return ResolvedUrlTarget(shortcode = directShortcode, requestedIndex = requestedIndex)
        }

        if (!InstagramFallbackParser.isShareUrl(rawUrl)) return null

        var finalUrl = rawUrl
        val html = runCatching {
            val req = Request.Builder()
                .url(rawUrl)
                .header("User-Agent", CRAWLER_USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9")
                .build()
            httpClient.newCall(req).execute().use { resp ->
                finalUrl = resp.request.url.toString()
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()

        val metaTags = html?.let(InstagramFallbackParser::extractMetaTags).orEmpty()
        val ogUrl = metaTags["og:url"]

        if (
            InstagramFallbackParser.isDefinitelyVideoUrl(finalUrl) ||
            (ogUrl != null && InstagramFallbackParser.isDefinitelyVideoUrl(ogUrl))
        ) {
            return null
        }

        requestedIndex = requestedIndex
            ?: InstagramCarouselParser.extractImgIndex(finalUrl)
            ?: ogUrl?.let(InstagramCarouselParser::extractImgIndex)

        val shortcode = ogUrl?.let(InstagramFallbackParser::extractPhotoShortcode)
            ?: InstagramFallbackParser.extractPhotoShortcode(finalUrl)
            ?: return null

        return ResolvedUrlTarget(shortcode = shortcode, requestedIndex = requestedIndex)
    }

    private fun fetchPageHtml(url: String, referer: String?): String? = runCatching {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_USER_AGENT)
            .header(
                "Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
            )
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Site", if (referer != null) "same-origin" else "none")
        if (!referer.isNullOrBlank()) {
            reqBuilder.header("Referer", referer)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            resp.body?.string()
        }
    }.getOrNull()

    private suspend fun inspectViaYtDlp(
        context: Context,
        shortcode: String,
        requestedIndex: Int?,
    ): InstagramPostInfo? {
        return try {
            InstaApp.ensureEngineReadyForDownload(context)
            InstaApp.withYtDlpLock {
                InstaApp.ensureEngineInitialized(context)
                val canonicalUrl = InstagramCarouselParser.buildCanonicalPostUrl(shortcode)
                val request = YoutubeDLRequest(canonicalUrl).apply {
                    addOption("--flat-playlist")
                    addOption("--dump-single-json")
                    addOption("--no-warnings")
                }
                val response = YoutubeDL.getInstance().execute(request, INSPECT_PROCESS_ID)
                val out = response.out.trim()
                if (out.isBlank()) return@withYtDlpLock null
                InstagramCarouselParser.parseYtDlpPlaylistJson(
                    jsonText = out,
                    fallbackShortcode = shortcode,
                    requestedIndex = requestedIndex,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
