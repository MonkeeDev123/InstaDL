package com.instadl.app.worker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramFallbackParserTest {

    @Test
    fun isDefinitelyVideoUrl_matchesReelsTvAndShareReels() {
        assertTrue(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/reel/C8abc123/"))
        assertTrue(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/reels/C8abc123"))
        assertTrue(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/tv/C8abc123/"))
        assertTrue(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/user123/reel/C8abc123/"))
        assertTrue(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/share/reel/BAxyz999"))

        assertFalse(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/p/C8abc123/"))
        assertFalse(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/share/p/BAxyz999"))
        assertFalse(InstagramFallbackParser.isDefinitelyVideoUrl("https://www.instagram.com/share/BAxyz999"))
    }

    @Test
    fun isShareUrl_identifiesShareLinks() {
        assertTrue(InstagramFallbackParser.isShareUrl("https://www.instagram.com/share/reel/BAxyz999"))
        assertTrue(InstagramFallbackParser.isShareUrl("https://www.instagram.com/share/BAxyz999"))
        assertFalse(InstagramFallbackParser.isShareUrl("https://www.instagram.com/reel/C8abc123/"))
    }

    @Test
    fun extractShortcode_extractsCanonicalAndRejectsShareTokens() {
        assertEquals("C8abc123", InstagramFallbackParser.extractShortcode("https://www.instagram.com/p/C8abc123/"))
        assertEquals("C8abc123", InstagramFallbackParser.extractShortcode("https://www.instagram.com/reel/C8abc123/?igsh=1"))
        assertEquals("C8abc123", InstagramFallbackParser.extractShortcode("https://www.instagram.com/creator/tv/C8abc123/"))
        assertNull(InstagramFallbackParser.extractShortcode("https://www.instagram.com/share/reel/BAxyz999"))
        assertNull(InstagramFallbackParser.extractShortcode("https://www.instagram.com/share/p/BAxyz999"))
    }

    @Test
    fun extractPhotoShortcode_onlyMatchesPostUrls() {
        assertEquals("C8abc123", InstagramFallbackParser.extractPhotoShortcode("https://www.instagram.com/p/C8abc123/"))
        assertEquals("C8abc123", InstagramFallbackParser.extractPhotoShortcode("https://www.instagram.com/creator/p/C8abc123/"))
        assertNull(InstagramFallbackParser.extractPhotoShortcode("https://www.instagram.com/reel/C8abc123/"))
        assertNull(InstagramFallbackParser.extractPhotoShortcode("https://www.instagram.com/share/p/BAxyz999"))
    }

    @Test
    fun shortcodeToMediaId_decodesStandardAndPrivateShortcodes() {
        // 'B' is index 1 in Base64url alphabet; "BA" -> 1*64 + 0 = 64
        assertEquals("64", InstagramFallbackParser.shortcodeToMediaId("BA"))
        // >28 chars strips the 28-char private suffix
        val privateShortcode = "BA" + "A".repeat(28)
        assertEquals("64", InstagramFallbackParser.shortcodeToMediaId(privateShortcode))
        assertNull(InstagramFallbackParser.shortcodeToMediaId(""))
        assertNull(InstagramFallbackParser.shortcodeToMediaId("invalid!char"))
    }

    @Test
    fun isRestrictionOrAuthError_doesNotFalsePositiveOnWebpageImageOrMessage() {
        assertFalse(InstagramFallbackParser.isRestrictionOrAuthError("Unable to download webpage: HTTP Error 404"))
        assertFalse(InstagramFallbackParser.isRestrictionOrAuthError("No video formats found; only image available"))
        assertFalse(InstagramFallbackParser.isRestrictionOrAuthError("Unexpected error message from extractor"))
        assertFalse(InstagramFallbackParser.isRestrictionOrAuthError("There is no video in this post"))
        assertFalse(InstagramFallbackParser.isRestrictionOrAuthError(null))

        assertTrue(InstagramFallbackParser.isRestrictionOrAuthError("Restricted Video: This video is not available to everyone."))
        assertTrue(InstagramFallbackParser.isRestrictionOrAuthError("Requested content is not available, rate-limit reached or login required."))
        assertTrue(InstagramFallbackParser.isRestrictionOrAuthError("This post is age-restricted"))
        assertTrue(InstagramFallbackParser.isRestrictionOrAuthError("Must be 18+ to view"))
        assertTrue(InstagramFallbackParser.isRestrictionOrAuthError("This account is private"))
    }

    @Test
    fun isNoVideoInPostError_matchesExpectedErrors() {
        assertTrue(InstagramFallbackParser.isNoVideoInPostError("There is no video in this post"))
        assertTrue(InstagramFallbackParser.isNoVideoInPostError("No video formats found!"))
        assertFalse(InstagramFallbackParser.isNoVideoInPostError("Login required"))
    }

    @Test
    fun extractCleanYtDlpError_stripsPrefixAndFiltersWarnings() {
        val raw = """
            WARNING: [Instagram] Some warning
            ERROR: [Instagram] C8abc123: Restricted Video: This video is not available to everyone.
        """.trimIndent()
        assertEquals(
            "Restricted Video: This video is not available to everyone.",
            InstagramFallbackParser.extractCleanYtDlpError(raw)
        )
        assertNull(InstagramFallbackParser.extractCleanYtDlpError("   "))
    }

    @Test
    fun isVideoMetadata_detectsVideoTagsWithoutFalsePositiveOnPhotoCaption() {
        val photoWithReelCaptionHtml = """
            <html><head>
              <meta property="og:type" content="article" />
              <meta name="twitter:title" content="Creator on Instagram: &quot;Tips for your next Instagram Reel&quot;" />
              <meta property="og:image" content="https://cdn.example.com/photo.jpg?a=1&amp;b=2" />
            </head></html>
        """.trimIndent()
        val photoTags = InstagramFallbackParser.extractMetaTags(photoWithReelCaptionHtml)
        assertFalse(InstagramFallbackParser.isVideoMetadata(photoTags))
        assertEquals(
            "https://cdn.example.com/photo.jpg?a=1&b=2",
            InstagramFallbackParser.extractImageUrlFromHtml(photoWithReelCaptionHtml, photoTags)
        )

        val videoHtml = """
            <html><head>
              <meta property="og:type" content="video.other" />
              <meta property="og:video:secure_url" content="https://cdn.example.com/video.mp4" />
            </head></html>
        """.trimIndent()
        val videoTags = InstagramFallbackParser.extractMetaTags(videoHtml)
        assertTrue(InstagramFallbackParser.isVideoMetadata(videoTags))
    }

    @Test
    fun parseRestrictionReason_ignoresJsonNullsAndFormatsPresentFields() {
        assertNull(InstagramFallbackParser.parseRestrictionReason("""{"title": null, "description": null, "status": "ok"}"""))
        assertNull(InstagramFallbackParser.parseRestrictionReason("""{"title": "", "description": "   "}"""))
        assertEquals(
            "Restricted video",
            InstagramFallbackParser.parseRestrictionReason("""{"title": "Restricted video", "description": null}""")
        )
        assertEquals(
            "Restricted video: You must be 18 or older",
            InstagramFallbackParser.parseRestrictionReason(
                """{"title": "Restricted video", "description": "You must be 18 or older"}"""
            )
        )
    }
}
