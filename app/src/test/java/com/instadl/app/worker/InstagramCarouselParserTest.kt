package com.instadl.app.worker

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramCarouselParserTest {

    @Test
    fun extractImgIndex_parsesValidPositiveIndices() {
        assertEquals(3, InstagramCarouselParser.extractImgIndex("https://www.instagram.com/p/C8abc123/?img_index=3"))
        assertEquals(2, InstagramCarouselParser.extractImgIndex("https://www.instagram.com/p/C8abc123/?igsh=xyz&img_index=2"))
        assertEquals(10, InstagramCarouselParser.extractImgIndex("https://www.instagram.com/p/C8abc123/?IMG_INDEX=10&foo=bar"))
        assertNull(InstagramCarouselParser.extractImgIndex("https://www.instagram.com/p/C8abc123/?img_index=0"))
        assertNull(InstagramCarouselParser.extractImgIndex("https://www.instagram.com/p/C8abc123/"))
    }

    @Test
    fun isPossibleCarouselPostUrl_matchesPostsAndNonVideoSharesOnly() {
        assertTrue(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/p/C8abc123/"))
        assertTrue(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/creator/p/C8abc123/?img_index=2"))
        assertTrue(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/share/p/BAxyz999"))
        assertTrue(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/share/BAxyz999"))

        assertFalse(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/reel/C8abc123/"))
        assertFalse(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/reels/C8abc123/"))
        assertFalse(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/tv/C8abc123/"))
        assertFalse(InstagramCarouselParser.isPossibleCarouselPostUrl("https://www.instagram.com/share/reel/BAxyz999"))
        assertFalse(InstagramCarouselParser.isPossibleCarouselPostUrl("https://example.com/p/C8abc123/"))
    }

    @Test
    fun parseEmbedHtml_parsesMixedSidecarFromContextJson() {
        val innerJson = """
            {
              "gql_data": {
                "shortcode_media": {
                  "__typename": "GraphSidecar",
                  "shortcode": "CgKjwd-JR3p",
                  "owner": { "username": "travel_creator" },
                  "edge_media_to_caption": {
                    "edges": [
                      { "node": { "text": "Trip highlights" } }
                    ]
                  },
                  "edge_sidecar_to_children": {
                    "edges": [
                      {
                        "node": {
                          "__typename": "GraphImage",
                          "shortcode": "slide1",
                          "is_video": false,
                          "display_url": "https://cdn.example.com/1_low.jpg",
                          "display_resources": [
                            { "src": "https://cdn.example.com/1_640.jpg", "config_width": 640, "config_height": 640 },
                            { "src": "https://cdn.example.com/1_1080.jpg", "config_width": 1080, "config_height": 1350 }
                          ]
                        }
                      },
                      {
                        "node": {
                          "__typename": "GraphVideo",
                          "shortcode": "slide2",
                          "is_video": true,
                          "has_audio": true,
                          "display_url": "https://cdn.example.com/2_poster.jpg",
                          "video_url": "https://cdn.example.com/2_video.mp4?a=1&b=2",
                          "dimensions": { "width": 720, "height": 1280 }
                        }
                      },
                      {
                        "node": {
                          "__typename": "GraphImage",
                          "shortcode": "slide3",
                          "is_video": false,
                          "display_url": "https://cdn.example.com/3.jpg",
                          "dimensions": { "width": 1080, "height": 1080 }
                        }
                      }
                    ]
                  }
                }
              }
            }
        """.trimIndent()
        val escapedContextJson = JSONObject.quote(innerJson)
        val html = """
            <html><body><script>
            {"contextJSON":$escapedContextJson}
            </script></body></html>
        """.trimIndent()

        val info = InstagramCarouselParser.parseEmbedHtml(
            html = html,
            fallbackShortcode = "CgKjwd-JR3p",
            requestedIndex = 2,
        )

        assertNotNull(info)
        requireNotNull(info)
        assertEquals("CgKjwd-JR3p", info.shortcode)
        assertEquals("Post by travel_creator", info.title)
        assertEquals("Trip highlights", info.description)
        assertEquals(2, info.requestedIndex)
        assertEquals(3, info.items.size)

        assertFalse(info.items[0].isVideo)
        assertEquals("https://cdn.example.com/1_1080.jpg", info.items[0].mediaUrl)
        assertEquals(1080, info.items[0].width)
        assertEquals(1350, info.items[0].height)
        assertNull(info.items[0].videoOrdinal)

        assertTrue(info.items[1].isVideo)
        assertEquals("https://cdn.example.com/2_video.mp4?a=1&b=2", info.items[1].mediaUrl)
        assertEquals("https://cdn.example.com/2_poster.jpg", info.items[1].thumbnailUrl)
        assertEquals(1, info.items[1].videoOrdinal)
        assertEquals(true, info.items[1].hasAudio)
        assertEquals(info.items[1], info.currentItem)

        assertFalse(info.items[2].isVideo)
        assertEquals("https://cdn.example.com/3.jpg", info.items[2].mediaUrl)
    }

    @Test
    fun parseEmbedHtml_supportsLegacyAdditionalDataLoaded() {
        val html = """
            <html><body><script type="text/javascript">
            window.__additionalDataLoaded('extra', {
              "shortcode_media": {
                "__typename": "GraphSidecar",
                "shortcode": "Legacy123",
                "edge_sidecar_to_children": {
                  "edges": [
                    { "node": { "__typename": "GraphImage", "is_video": false, "display_url": "https://cdn.example.com/a.jpg" } },
                    { "node": { "__typename": "GraphImage", "is_video": false, "display_url": "https://cdn.example.com/b.jpg" } }
                  ]
                }
              }
            });
            </script></body></html>
        """.trimIndent()

        val info = InstagramCarouselParser.parseEmbedHtml(html, "Legacy123", requestedIndex = 99)
        assertNotNull(info)
        requireNotNull(info)
        assertEquals(2, info.items.size)
        assertEquals(2, info.requestedIndex)
        assertEquals("https://cdn.example.com/b.jpg", info.currentItem.mediaUrl)
    }

    @Test
    fun parseDataSjsHtml_parsesXigPolarisMediaCarousel() {
        val html = """
            <html><body>
            <script type="application/json" data-sjs>
            {
              "require": [[
                "ScheduledServerJS", "handle", null, [{
                  "__bbox": {
                    "result": {
                      "data": {
                        "xig_polaris_media": {
                          "if_not_gated_logged_out": {
                            "code": "SjsCode1",
                            "user": { "username": "photo_artist" },
                            "caption": { "text": "Gallery set" },
                            "carousel_media": [
                              {
                                "media_type": 1,
                                "original_width": 1440,
                                "original_height": 1800,
                                "image_versions2": {
                                  "candidates": [
                                    { "url": "https://cdn.example.com/s1_small.jpg", "width": 640, "height": 800 },
                                    { "url": "https://cdn.example.com/s1_full.jpg", "width": 1440, "height": 1800 }
                                  ]
                                }
                              },
                              {
                                "media_type": 2,
                                "has_audio": true,
                                "image_versions2": {
                                  "candidates": [
                                    { "url": "https://cdn.example.com/s2_thumb.jpg", "width": 720, "height": 1280 }
                                  ]
                                },
                                "video_versions": [
                                  { "url": "https://cdn.example.com/s2_480.mp4", "width": 480, "height": 854 },
                                  { "url": "https://cdn.example.com/s2_720.mp4", "width": 720, "height": 1280 }
                                ]
                              }
                            ]
                          }
                        }
                      }
                    }
                  }
                }]
              ]]
            }
            </script>
            </body></html>
        """.trimIndent()

        val info = InstagramCarouselParser.parseDataSjsHtml(html, "SjsCode1", requestedIndex = 1)
        assertNotNull(info)
        requireNotNull(info)
        assertEquals("Post by photo_artist", info.title)
        assertEquals("Gallery set", info.description)
        assertEquals(2, info.items.size)
        assertFalse(info.items[0].isVideo)
        assertEquals("https://cdn.example.com/s1_full.jpg", info.items[0].mediaUrl)
        assertTrue(info.items[1].isVideo)
        assertEquals("https://cdn.example.com/s2_720.mp4", info.items[1].mediaUrl)
        assertEquals("https://cdn.example.com/s2_thumb.jpg", info.items[1].thumbnailUrl)
        assertEquals(1, info.items[1].videoOrdinal)
    }

    @Test
    fun parseYtDlpPlaylistJson_parsesVideoCarouselEntries() {
        val json = """
            {
              "_type": "playlist",
              "id": "VidPost1",
              "title": "Post by dancer",
              "entries": [
                { "id": "VidPost1_1", "playlist_index": 1, "thumbnail": "https://cdn.example.com/t1.jpg", "width": 1080, "height": 1920 },
                { "id": "VidPost1_2", "playlist_index": 2, "thumbnail": "https://cdn.example.com/t2.jpg", "width": 1080, "height": 1920 }
              ]
            }
        """.trimIndent()

        val info = InstagramCarouselParser.parseYtDlpPlaylistJson(json, "VidPost1", requestedIndex = 2)
        assertNotNull(info)
        requireNotNull(info)
        assertEquals(2, info.items.size)
        assertEquals(2, info.requestedIndex)
        assertEquals(2, info.currentItem.ytDlpPlaylistIndex)
        assertTrue(info.currentItem.isVideo)
    }

    @Test
    fun mergePostInfos_fillsMissingVideoUrlAndHigherResolutionPhoto() {
        val primary = InstagramPostInfo(
            canonicalUrl = "https://www.instagram.com/p/Mix1/",
            shortcode = "Mix1",
            title = null,
            description = null,
            requestedIndex = 2,
            items = listOf(
                InstagramMediaItem(index = 1, isVideo = false, mediaUrl = "https://cdn.example.com/p1_640.jpg", width = 640, height = 640),
                InstagramMediaItem(index = 2, isVideo = true, mediaUrl = null, thumbnailUrl = "https://cdn.example.com/v2_thumb.jpg", videoOrdinal = 1),
            ),
        )
        val secondary = InstagramPostInfo(
            canonicalUrl = "https://www.instagram.com/p/Mix1/",
            shortcode = "Mix1",
            title = "Post by user",
            description = "Caption",
            requestedIndex = 2,
            items = listOf(
                InstagramMediaItem(index = 1, isVideo = false, mediaUrl = "https://cdn.example.com/p1_1080.jpg", width = 1080, height = 1080),
                InstagramMediaItem(index = 2, isVideo = true, mediaUrl = "https://cdn.example.com/v2.mp4", hasAudio = true, videoOrdinal = 1),
            ),
        )

        val merged = InstagramCarouselParser.mergePostInfos(primary, secondary)
        assertEquals("Post by user", merged.title)
        assertEquals("Caption", merged.description)
        assertEquals("https://cdn.example.com/p1_1080.jpg", merged.items[0].mediaUrl)
        assertEquals("https://cdn.example.com/v2.mp4", merged.items[1].mediaUrl)
        assertEquals("https://cdn.example.com/v2_thumb.jpg", merged.items[1].thumbnailUrl)
        assertEquals(true, merged.items[1].hasAudio)
    }
}
