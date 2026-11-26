package com.instadl.app.worker

import org.json.JSONObject
import java.math.BigInteger

internal object InstagramFallbackParser {
    private const val SHORTCODE_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val VIDEO_URL_REGEX = Regex(
        """instagram\.com/(?:share/|[^/?#]+/)?(?:reel|reels|tv)(?:/|$)""",
        RegexOption.IGNORE_CASE
    )
    private val SHARE_URL_REGEX = Regex(
        """instagram\.com/share(?:/|$)""",
        RegexOption.IGNORE_CASE
    )
    private val SHORTCODE_REGEX = Regex(
        """instagram\.com/(?:(?!share/)[^/?#]+/)?(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""",
        RegexOption.IGNORE_CASE
    )
    private val PHOTO_SHORTCODE_REGEX = Regex(
        """instagram\.com/(?:(?!share/)[^/?#]+/)?p/([A-Za-z0-9_-]+)""",
        RegexOption.IGNORE_CASE
    )
    private val META_TAG_REGEX = Regex("""<meta\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val META_ATTR_REGEX = Regex("""([a-zA-Z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
    private val DISPLAY_URL_REGEX = Regex(""""display_url"\s*:\s*"([^"]+)"""")
    private val YTDLP_ERROR_PREFIX_REGEX = Regex(
        """^ERROR:\s*(?:\[[^]]+]\s*[^:\s]+:\s*)?""",
        RegexOption.IGNORE_CASE
    )
    private val PRIVATE_WORD_REGEX = Regex("""\bprivate\b""")
    private val AGE_RESTRICTION_REGEX = Regex(
        """\bage[- ]?(?:restricted|limit|gate|gated|verification)\b"""
    )

    fun isDefinitelyVideoUrl(url: String): Boolean = VIDEO_URL_REGEX.containsMatchIn(url)

    fun isShareUrl(url: String): Boolean = SHARE_URL_REGEX.containsMatchIn(url)

    fun extractShortcode(url: String): String? =
        SHORTCODE_REGEX.find(url)?.groupValues?.getOrNull(1)

    fun extractPhotoShortcode(url: String): String? =
        PHOTO_SHORTCODE_REGEX.find(url)?.groupValues?.getOrNull(1)

    fun shortcodeToMediaId(shortcode: String): String? {
        val effective = if (shortcode.length > 28) shortcode.dropLast(28) else shortcode
        if (effective.isEmpty()) return null
        var id = BigInteger.ZERO
        val base = BigInteger.valueOf(64L)
        for (ch in effective) {
            val idx = SHORTCODE_ALPHABET.indexOf(ch)
            if (idx < 0) return null
            id = id.multiply(base).add(BigInteger.valueOf(idx.toLong()))
        }
        return id.toString()
    }

    fun extractMetaTags(html: String): Map<String, String> {
        val tags = mutableMapOf<String, String>()
        for (match in META_TAG_REGEX.findAll(html)) {
            val attrs = mutableMapOf<String, String>()
            for (attr in META_ATTR_REGEX.findAll(match.value)) {
                val name = attr.groupValues[1].lowercase()
                val value = attr.groupValues[2].ifEmpty { attr.groupValues[3] }
                attrs[name] = value
            }
            val content = attrs["content"]
            if (!content.isNullOrBlank()) {
                attrs["property"]?.lowercase()?.takeIf { it.isNotBlank() }?.let { prop ->
                    tags.putIfAbsent(prop, content)
                }
                attrs["name"]?.lowercase()?.takeIf { it.isNotBlank() }?.let { name ->
                    tags.putIfAbsent(name, content)
                }
            }
        }
        return tags
    }

    fun isVideoMetadata(metaTags: Map<String, String>): Boolean {
        val ogType = metaTags["og:type"].orEmpty()
        if (ogType.startsWith("video", ignoreCase = true)) return true

        val medium = metaTags["medium"].orEmpty()
        if (medium.equals("video", ignoreCase = true)) return true

        return metaTags["og:video"] != null ||
            metaTags["og:video:url"] != null ||
            metaTags["og:video:secure_url"] != null
    }

    fun extractImageUrlFromHtml(
        html: String,
        metaTags: Map<String, String> = extractMetaTags(html),
    ): String? {
        val rawCandidates = listOfNotNull(
            metaTags["og:image"],
            metaTags["twitter:image"],
            DISPLAY_URL_REGEX.find(html)?.groupValues?.getOrNull(1)
        )
        for (raw in rawCandidates) {
            val cleaned = raw
                .replace("&amp;", "&")
                .replace("\\u0026", "&")
                .replace("\\/", "/")
                .trim()
            if (cleaned.startsWith("http")) return cleaned
        }
        return null
    }

    fun isNoVideoInPostError(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        val lower = error.lowercase()
        return lower.contains("no video in this post") ||
            lower.contains("no video formats found")
    }

    fun isRestrictionOrAuthError(error: String?): Boolean {
        if (error.isNullOrBlank()) return false
        val lower = error.lowercase()
        return lower.contains("not available to everyone") ||
            lower.contains("restricted video") ||
            lower.contains("login required") ||
            lower.contains("login page") ||
            lower.contains("rate-limit") ||
            lower.contains("registered users") ||
            PRIVATE_WORD_REGEX.containsMatchIn(lower) ||
            lower.contains("inappropriate") ||
            AGE_RESTRICTION_REGEX.containsMatchIn(lower) ||
            lower.contains("18+")
    }

    fun extractCleanYtDlpError(rawMessage: String?): String? {
        val raw = rawMessage?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val errorLines = raw.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("ERROR:", ignoreCase = true) }
            .map { line ->
                line.replaceFirst(YTDLP_ERROR_PREFIX_REGEX, "").trim()
            }
            .filter { it.isNotBlank() }
            .toList()
        return (errorLines.joinToString("\n").ifBlank { raw }).take(1000)
    }

    fun parseRestrictionReason(body: String): String? = runCatching {
        val json = JSONObject(body)
        val title = if (json.isNull("title")) "" else json.optString("title").trim()
        val description = if (json.isNull("description")) "" else json.optString("description").trim()
        listOf(title, description)
            .filter { it.isNotEmpty() }
            .joinToString(": ")
            .ifBlank { null }
    }.getOrNull()
}
