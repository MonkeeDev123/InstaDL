package com.instadl.app.worker

import org.json.JSONArray
import org.json.JSONObject

data class InstagramMediaItem(
    val index: Int,
    val isVideo: Boolean,
    val mediaUrl: String?,
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val shortcode: String? = null,
    val hasAudio: Boolean? = null,
    val videoOrdinal: Int? = null,
    val ytDlpPlaylistIndex: Int? = null,
)

data class InstagramPostInfo(
    val canonicalUrl: String,
    val shortcode: String,
    val title: String?,
    val description: String?,
    val requestedIndex: Int,
    val items: List<InstagramMediaItem>,
) {
    val currentItem: InstagramMediaItem
        get() = items.getOrElse((requestedIndex - 1).coerceIn(0, items.lastIndex)) { items.first() }
}

internal object InstagramCarouselParser {
    private val INSTAGRAM_HOST_REGEX = Regex(
        """https?://(?:[^/?#]+\.)?instagram\.com/""",
        RegexOption.IGNORE_CASE
    )
    private val IMG_INDEX_REGEX = Regex("""[?&]img_index=(\d+)""", RegexOption.IGNORE_CASE)
    private val SJS_SCRIPT_REGEX = Regex(
        """<script\b[^>]*\bdata-sjs\b[^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private const val ADDITIONAL_DATA_MARKER = "window.__additionalDataLoaded("

    fun extractImgIndex(url: String): Int? {
        val raw = IMG_INDEX_REGEX.find(url)?.groupValues?.getOrNull(1) ?: return null
        return raw.toIntOrNull()?.takeIf { it > 0 }
    }

    fun isPossibleCarouselPostUrl(url: String): Boolean {
        if (!INSTAGRAM_HOST_REGEX.containsMatchIn(url)) return false
        if (InstagramFallbackParser.isDefinitelyVideoUrl(url)) return false
        return InstagramFallbackParser.extractPhotoShortcode(url) != null ||
            InstagramFallbackParser.isShareUrl(url)
    }

    fun buildCanonicalPostUrl(shortcode: String, itemIndex: Int? = null): String {
        return if (itemIndex != null && itemIndex > 0) {
            "https://www.instagram.com/p/$shortcode/?img_index=$itemIndex"
        } else {
            "https://www.instagram.com/p/$shortcode/"
        }
    }

    fun parseEmbedHtml(
        html: String,
        fallbackShortcode: String,
        requestedIndex: Int? = null,
    ): InstagramPostInfo? {
        val contextObj = extractContextJsonObject(html)
        val mediaFromContext = contextObj?.let { root ->
            root.optJSONObject("gql_data")?.optJSONObject("shortcode_media")
                ?: findObjectByKeyRecursive(root, "shortcode_media")
        }
        val shortcodeMedia = mediaFromContext ?: extractAdditionalDataShortcodeMedia(html)
            ?: return null

        return parseShortcodeMediaObject(
            media = shortcodeMedia,
            fallbackShortcode = fallbackShortcode,
            requestedIndex = requestedIndex,
        )
    }

    fun parseDataSjsHtml(
        html: String,
        fallbackShortcode: String,
        requestedIndex: Int? = null,
    ): InstagramPostInfo? {
        for (match in SJS_SCRIPT_REGEX.findAll(html)) {
            val scriptBody = match.groupValues[1]
            val hasRelevantKey = scriptBody.contains("xig_polaris_media") ||
                scriptBody.contains("xdt_api__v1__media__shortcode__web_info") ||
                scriptBody.contains("xdt_shortcode_media")
            if (!hasRelevantKey) continue

            val json = runCatching { JSONObject(scriptBody) }.getOrNull() ?: continue

            findObjectByKeyRecursive(json, "xig_polaris_media")?.let { polaris ->
                val postObj = polaris.optJSONObject("if_not_gated_logged_out") ?: polaris
                parseProductInfoObject(postObj, fallbackShortcode, requestedIndex)?.let { return it }
            }

            findObjectByKeyRecursive(json, "xdt_api__v1__media__shortcode__web_info")?.let { webInfo ->
                val items = webInfo.optJSONArray("items")
                val postObj = items?.optJSONObject(0)
                if (postObj != null) {
                    parseProductInfoObject(postObj, fallbackShortcode, requestedIndex)?.let { return it }
                }
            }

            findObjectByKeyRecursive(json, "xdt_shortcode_media")?.let { shortcodeMedia ->
                parseShortcodeMediaObject(shortcodeMedia, fallbackShortcode, requestedIndex)?.let { return it }
            }
        }
        return null
    }

    fun parseYtDlpPlaylistJson(
        jsonText: String,
        fallbackShortcode: String,
        requestedIndex: Int? = null,
    ): InstagramPostInfo? {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return null
        val entries = root.optJSONArray("entries") ?: return null
        if (entries.length() == 0) return null

        val items = mutableListOf<InstagramMediaItem>()
        var videoOrdinal = 0
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: continue
            videoOrdinal++
            val entryUrl = cleanHttpUrl(entry.optString("url"))
            val directMediaUrl = entryUrl?.takeIf { !INSTAGRAM_HOST_REGEX.containsMatchIn(it) }
            val thumb = cleanHttpUrl(entry.optString("thumbnail"))
            val width = entry.optInt("width", 0).takeIf { it > 0 }
            val height = entry.optInt("height", 0).takeIf { it > 0 }
            val playlistIdx = entry.optInt("playlist_index", i + 1).takeIf { it > 0 } ?: (i + 1)
            val entryId = entry.optString("id").trim().ifBlank { null }
            items += InstagramMediaItem(
                index = i + 1,
                isVideo = true,
                mediaUrl = directMediaUrl,
                thumbnailUrl = thumb,
                width = width,
                height = height,
                shortcode = entryId,
                hasAudio = null,
                videoOrdinal = videoOrdinal,
                ytDlpPlaylistIndex = playlistIdx,
            )
        }
        if (items.isEmpty()) return null

        val shortcode = root.optString("id").trim().ifBlank { fallbackShortcode }
        val title = root.optString("title").trim().ifBlank { null }
        val description = root.optString("description").trim().ifBlank { null }
        val clampedIndex = (requestedIndex ?: 1).coerceIn(1, items.size)
        return InstagramPostInfo(
            canonicalUrl = buildCanonicalPostUrl(shortcode),
            shortcode = shortcode,
            title = title,
            description = description,
            requestedIndex = clampedIndex,
            items = items,
        )
    }

    fun mergePostInfos(
        primary: InstagramPostInfo,
        secondary: InstagramPostInfo,
    ): InstagramPostInfo {
        if (primary.items.size != secondary.items.size) {
            return if (secondary.items.size > primary.items.size) secondary else primary
        }
        val mergedItems = primary.items.zip(secondary.items) { a, b ->
            val isVideo = a.isVideo || b.isVideo
            val mediaUrl = when {
                isVideo -> a.mediaUrl?.takeIf { it.isNotBlank() } ?: b.mediaUrl
                else -> chooseHigherResUrl(a.mediaUrl, a.width, a.height, b.mediaUrl, b.width, b.height)
            }
            val width = maxPositive(a.width, b.width)
            val height = maxPositive(a.height, b.height)
            a.copy(
                isVideo = isVideo,
                mediaUrl = mediaUrl,
                thumbnailUrl = a.thumbnailUrl ?: b.thumbnailUrl,
                width = width,
                height = height,
                shortcode = a.shortcode ?: b.shortcode,
                hasAudio = a.hasAudio ?: b.hasAudio,
                videoOrdinal = a.videoOrdinal ?: b.videoOrdinal,
                ytDlpPlaylistIndex = a.ytDlpPlaylistIndex ?: b.ytDlpPlaylistIndex,
            )
        }.withRecomputedVideoOrdinals()

        return primary.copy(
            title = primary.title ?: secondary.title,
            description = primary.description ?: secondary.description,
            items = mergedItems,
        )
    }

    private fun parseShortcodeMediaObject(
        media: JSONObject,
        fallbackShortcode: String,
        requestedIndex: Int?,
    ): InstagramPostInfo? {
        val shortcode = media.optString("shortcode").trim().ifBlank { fallbackShortcode }
        val ownerUsername = media.optJSONObject("owner")?.optString("username")?.trim()?.ifBlank { null }
        val caption = media.optJSONObject("edge_media_to_caption")
            ?.optJSONArray("edges")
            ?.optJSONObject(0)
            ?.optJSONObject("node")
            ?.optString("text")
            ?.trim()
            ?.ifBlank { null }
        val title = ownerUsername?.let { "Post by $it" }
            ?: caption?.lineSequence()?.firstOrNull()?.trim()?.take(80)?.ifBlank { null }

        val sidecarEdges = media.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        val nodes = if (sidecarEdges != null && sidecarEdges.length() > 0) {
            buildList {
                for (i in 0 until sidecarEdges.length()) {
                    sidecarEdges.optJSONObject(i)?.optJSONObject("node")?.let(::add)
                }
            }
        } else {
            listOf(media)
        }

        val items = mutableListOf<InstagramMediaItem>()
        var videoOrdinal = 0
        for (node in nodes) {
            val typename = node.optString("__typename")
            val videoUrl = cleanHttpUrl(node.optString("video_url"))
            val isVideo = node.optBoolean("is_video", false) ||
                typename.contains("Video", ignoreCase = true) ||
                videoUrl != null

            val bestDisplay = extractBestDisplayResource(node)
            val fallbackDisplayUrl = cleanHttpUrl(node.optString("display_url"))
            val imageUrl = bestDisplay?.url ?: fallbackDisplayUrl

            val dims = node.optJSONObject("dimensions")
            val width = bestDisplay?.width ?: dims?.optInt("width", 0)?.takeIf { it > 0 }
            val height = bestDisplay?.height ?: dims?.optInt("height", 0)?.takeIf { it > 0 }

            val mediaUrl = if (isVideo) videoUrl else imageUrl
            if (!isVideo && mediaUrl == null) continue
            if (isVideo) videoOrdinal++

            val hasAudio = if (node.has("has_audio") && !node.isNull("has_audio")) {
                node.optBoolean("has_audio")
            } else {
                null
            }

            items += InstagramMediaItem(
                index = items.size + 1,
                isVideo = isVideo,
                mediaUrl = mediaUrl,
                thumbnailUrl = imageUrl,
                width = width,
                height = height,
                shortcode = node.optString("shortcode").trim().ifBlank { null },
                hasAudio = hasAudio,
                videoOrdinal = if (isVideo) videoOrdinal else null,
            )
        }

        if (items.isEmpty()) return null
        val clampedIndex = (requestedIndex ?: 1).coerceIn(1, items.size)
        return InstagramPostInfo(
            canonicalUrl = buildCanonicalPostUrl(shortcode),
            shortcode = shortcode,
            title = title,
            description = caption,
            requestedIndex = clampedIndex,
            items = items,
        )
    }

    private fun parseProductInfoObject(
        post: JSONObject,
        fallbackShortcode: String,
        requestedIndex: Int?,
    ): InstagramPostInfo? {
        val shortcode = post.optString("code").trim().ifBlank { fallbackShortcode }
        val username = post.optJSONObject("user")?.optString("username")?.trim()?.ifBlank { null }
        val caption = post.optJSONObject("caption")?.optString("text")?.trim()?.ifBlank { null }
        val title = username?.let { "Post by $it" }
            ?: caption?.lineSequence()?.firstOrNull()?.trim()?.take(80)?.ifBlank { null }

        val carouselArray = post.optJSONArray("carousel_media")
        val rawNodes = if (carouselArray != null && carouselArray.length() > 0) {
            buildList {
                for (i in 0 until carouselArray.length()) {
                    carouselArray.optJSONObject(i)?.let(::add)
                }
            }
        } else {
            listOf(post)
        }

        val items = mutableListOf<InstagramMediaItem>()
        var videoOrdinal = 0
        for (node in rawNodes) {
            val bestVideo = extractBestCandidate(node.optJSONArray("video_versions"))
            val bestImage = extractBestCandidate(
                node.optJSONObject("image_versions2")?.optJSONArray("candidates")
            )
            val mediaType = node.optInt("media_type", 0)
            val hasDash = node.has("video_dash_manifest") &&
                !node.isNull("video_dash_manifest") &&
                node.optString("video_dash_manifest").isNotBlank()
            val isVideo = mediaType == 2 || bestVideo != null || hasDash

            val mediaUrl = if (isVideo) bestVideo?.url else bestImage?.url
            if (!isVideo && mediaUrl == null) continue
            if (isVideo) videoOrdinal++

            val origWidth = node.optInt("original_width", 0).takeIf { it > 0 }
            val origHeight = node.optInt("original_height", 0).takeIf { it > 0 }
            val width = origWidth ?: (if (isVideo) bestVideo?.width else bestImage?.width)
            val height = origHeight ?: (if (isVideo) bestVideo?.height else bestImage?.height)

            val hasAudio = if (node.has("has_audio") && !node.isNull("has_audio")) {
                node.optBoolean("has_audio")
            } else {
                null
            }
            val nodeCode = node.optString("code").trim().ifBlank {
                node.optString("pk").trim().ifBlank { null }
            }

            items += InstagramMediaItem(
                index = items.size + 1,
                isVideo = isVideo,
                mediaUrl = mediaUrl,
                thumbnailUrl = bestImage?.url,
                width = width,
                height = height,
                shortcode = nodeCode,
                hasAudio = hasAudio,
                videoOrdinal = if (isVideo) videoOrdinal else null,
            )
        }

        if (items.isEmpty()) return null
        val clampedIndex = (requestedIndex ?: 1).coerceIn(1, items.size)
        return InstagramPostInfo(
            canonicalUrl = buildCanonicalPostUrl(shortcode),
            shortcode = shortcode,
            title = title,
            description = caption,
            requestedIndex = clampedIndex,
            items = items,
        )
    }

    private data class CandidateMedia(
        val url: String,
        val width: Int?,
        val height: Int?,
    )

    private fun extractBestDisplayResource(node: JSONObject): CandidateMedia? {
        val resources = node.optJSONArray("display_resources") ?: return null
        var best: CandidateMedia? = null
        var bestArea = -1L
        for (i in 0 until resources.length()) {
            val obj = resources.optJSONObject(i) ?: continue
            val url = cleanHttpUrl(obj.optString("src")) ?: continue
            val w = obj.optInt("config_width", 0).takeIf { it > 0 }
            val h = obj.optInt("config_height", 0).takeIf { it > 0 }
            val area = if (w != null && h != null) w.toLong() * h.toLong() else 0L
            if (best == null || area > bestArea) {
                best = CandidateMedia(url, w, h)
                bestArea = area
            }
        }
        return best
    }

    private fun extractBestCandidate(array: JSONArray?): CandidateMedia? {
        if (array == null) return null
        var best: CandidateMedia? = null
        var bestArea = -1L
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val url = cleanHttpUrl(obj.optString("url")) ?: continue
            val w = obj.optInt("width", 0).takeIf { it > 0 }
            val h = obj.optInt("height", 0).takeIf { it > 0 }
            val area = if (w != null && h != null) w.toLong() * h.toLong() else 0L
            if (best == null || area > bestArea) {
                best = CandidateMedia(url, w, h)
                bestArea = area
            }
        }
        return best
    }

    private fun extractContextJsonObject(html: String): JSONObject? {
        val key = "\"contextJSON\""
        var searchFrom = 0
        while (true) {
            val keyIdx = html.indexOf(key, searchFrom)
            if (keyIdx < 0) return null
            var i = keyIdx + key.length
            while (i < html.length && html[i].isWhitespace()) i++
            if (i >= html.length || html[i] != ':') {
                searchFrom = keyIdx + key.length
                continue
            }
            i++
            while (i < html.length && html[i].isWhitespace()) i++
            if (i >= html.length) return null

            if (html[i] == '"') {
                val quoted = scanJsonStringLiteral(html, i)
                if (quoted != null) {
                    val decoded = runCatching { JSONArray("[$quoted]").getString(0) }.getOrNull()
                    val parsed = decoded?.let { runCatching { JSONObject(it) }.getOrNull() }
                    if (parsed != null) return parsed
                }
            } else if (html[i] == '{') {
                val rawObj = scanBalancedJsonObject(html, i)
                val parsed = rawObj?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (parsed != null) return parsed
            }
            searchFrom = keyIdx + key.length
        }
    }

    private fun extractAdditionalDataShortcodeMedia(html: String): JSONObject? {
        var searchFrom = 0
        while (true) {
            val idx = html.indexOf(ADDITIONAL_DATA_MARKER, searchFrom)
            if (idx < 0) return null
            val braceIdx = html.indexOf('{', idx + ADDITIONAL_DATA_MARKER.length)
            if (braceIdx < 0) return null
            val rawObj = scanBalancedJsonObject(html, braceIdx)
            if (rawObj != null) {
                val parsed = runCatching { JSONObject(rawObj) }.getOrNull()
                val media = parsed?.optJSONObject("shortcode_media")
                    ?: parsed?.let { findObjectByKeyRecursive(it, "shortcode_media") }
                if (media != null) return media
            }
            searchFrom = idx + ADDITIONAL_DATA_MARKER.length
        }
    }

    private fun scanJsonStringLiteral(text: String, openQuoteIdx: Int): String? {
        if (openQuoteIdx >= text.length || text[openQuoteIdx] != '"') return null
        var i = openQuoteIdx + 1
        var escaped = false
        while (i < text.length) {
            val ch = text[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '"') {
                return text.substring(openQuoteIdx, i + 1)
            }
            i++
        }
        return null
    }

    private fun scanBalancedJsonObject(text: String, openBraceIdx: Int): String? {
        if (openBraceIdx >= text.length || text[openBraceIdx] != '{') return null
        var depth = 0
        var inString = false
        var escaped = false
        var i = openBraceIdx
        while (i < text.length) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return text.substring(openBraceIdx, i + 1)
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    private fun findObjectByKeyRecursive(
        node: Any?,
        targetKey: String,
        maxDepth: Int = 40,
    ): JSONObject? {
        if (node == null || maxDepth <= 0) return null
        return when (node) {
            is JSONObject -> {
                if (node.has(targetKey)) {
                    node.optJSONObject(targetKey)?.let { return it }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val found = findObjectByKeyRecursive(node.opt(key), targetKey, maxDepth - 1)
                    if (found != null) return found
                }
                null
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val found = findObjectByKeyRecursive(node.opt(i), targetKey, maxDepth - 1)
                    if (found != null) return found
                }
                null
            }
            else -> null
        }
    }

    private fun cleanHttpUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: return null
        val cleaned = trimmed
            .replace("&amp;", "&")
            .replace("\\u0026", "&")
            .replace("\\/", "/")
        return cleaned.takeIf { it.startsWith("http://") || it.startsWith("https://") }
    }

    private fun chooseHigherResUrl(
        urlA: String?,
        widthA: Int?,
        heightA: Int?,
        urlB: String?,
        widthB: Int?,
        heightB: Int?,
    ): String? {
        if (urlA.isNullOrBlank()) return urlB
        if (urlB.isNullOrBlank()) return urlA
        val areaA = if (widthA != null && heightA != null) widthA.toLong() * heightA else 0L
        val areaB = if (widthB != null && heightB != null) widthB.toLong() * heightB else 0L
        return if (areaB > areaA) urlB else urlA
    }

    private fun maxPositive(a: Int?, b: Int?): Int? {
        val validA = a?.takeIf { it > 0 }
        val validB = b?.takeIf { it > 0 }
        return when {
            validA == null -> validB
            validB == null -> validA
            else -> maxOf(validA, validB)
        }
    }

    private fun List<InstagramMediaItem>.withRecomputedVideoOrdinals(): List<InstagramMediaItem> {
        var ordinal = 0
        return mapIndexed { idx, item ->
            if (item.isVideo) {
                ordinal++
                item.copy(index = idx + 1, videoOrdinal = ordinal)
            } else {
                item.copy(index = idx + 1, videoOrdinal = null)
            }
        }
    }
}
