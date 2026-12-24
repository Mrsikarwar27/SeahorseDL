package com.seahorsedl.app.engine

import com.seahorsedl.app.data.model.PostType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramPhotoExtractorTest {

    @Test
    fun portraitPhotoPicksFullSizeOverLargerSquareCrop() {
        val html = """
            <html><script type="application/json" data-sjs>
            {"data":{"xdt_api__v1__media__shortcode__web_info":{"items":[{
              "code":"ABC123","pk":"42","media_type":1,
              "original_width":1080,"original_height":1350,
              "user":{"username":"wallpaper_user"},
              "caption":{"text":"Portrait wallpaper"},
              "image_versions2":{"candidates":[
                {"width":1350,"height":1350,"url":"https://cdn.example/square.jpg?stp=crop"},
                {"width":720,"height":900,"url":"https://cdn.example/small.jpg?sign=1"},
                {"width":1080,"height":1350,"url":"https://cdn.example/full.jpg?sign=2"}
              ]}
            }]}}}
            </script></html>
        """.trimIndent()

        val result = InstagramPhotoParser.parseHtml(
            html,
            "ABC123",
            "https://www.instagram.com/p/ABC123/"
        ) as InstagramExtraction.Post
        val slide = result.info.slides.single()
        assertEquals(PostType.PHOTO, result.info.postType)
        assertEquals("https://cdn.example/full.jpg?sign=2", slide.imageUrl)
        assertEquals(1080, slide.width)
        assertEquals(1350, slide.height)
        assertEquals(InstagramPhotoParser.ROUTE_REST, slide.sourceLabel)
    }

    @Test
    fun carouselPicksLargestAspectMatchingPhotoForEverySlide() {
        val html = """
            <html><script type="application/json" data-sjs>
            {"require":[["ScheduledServerJS","handle",null,[{"__bbox":{"require":[["RelayPrefetchedStreamCache","next",[],["adp_PolarisPostRootQuery",{"data":{"xdt_api__v1__media__shortcode__web_info":{"items":[{
              "code":"CAR123","pk":"99","media_type":8,
              "user":{"username":"carousel_user"},
              "caption":{"text":"Two wallpaper photos"},
              "carousel_media":[
                {"pk":"101","original_width":1080,"original_height":1350,
                 "image_versions2":{"candidates":[
                   {"width":2160,"height":2160,"url":"https://cdn.example/sq1.jpg"},
                   {"width":1080,"height":1350,"url":"https://cdn.example/p1.jpg"}
                 ]}},
                {"pk":"102","original_width":1440,"original_height":1800,
                 "image_versions2":{"candidates":[
                   {"width":720,"height":900,"url":"https://cdn.example/small2.jpg"},
                   {"width":1440,"height":1800,"url":"https://cdn.example/p2.jpg"},
                   {"width":1800,"height":1800,"url":"https://cdn.example/sq2.jpg"}
                 ]}}
              ]
            }]}}}}]]}]]}
            </script></html>
        """.trimIndent()

        val result = InstagramPhotoParser.parseHtml(
            html,
            "CAR123",
            "https://www.instagram.com/p/CAR123/"
        ) as InstagramExtraction.Post
        assertEquals(PostType.PHOTO, result.info.postType)
        assertEquals(2, result.info.slides.size)
        assertEquals("https://cdn.example/p1.jpg", result.info.slides[0].imageUrl)
        assertEquals(1080, result.info.slides[0].width)
        assertEquals(1350, result.info.slides[0].height)
        assertEquals("https://cdn.example/p2.jpg", result.info.slides[1].imageUrl)
        assertEquals(1440, result.info.slides[1].width)
        assertEquals(1800, result.info.slides[1].height)
        assertTrue(result.info.slides.all { it.sourceLabel == InstagramPhotoParser.ROUTE_REST })
    }

    @Test
    fun graphqlDisplayResourcesPicksLargest() {
        val html = """
            <html><script>
            window._sharedData = {"entry_data":{"PostPage":[{"graphql":{"shortcode_media":{
              "__typename":"GraphImage","shortcode":"GQL123","id":"555",
              "owner":{"username":"graphql_user"},
              "dimensions":{"width":1080,"height":1350},
              "display_resources":[
                {"config_width":640,"config_height":800,"src":"https://cdn.example/g640.jpg"},
                {"config_width":1080,"config_height":1350,"src":"https://cdn.example/g1080.jpg"}
              ],
              "display_url":"https://cdn.example/display.jpg",
              "thumbnail_src":"https://cdn.example/thumb.jpg"
            }}}]}};
            </script></html>
        """.trimIndent()

        val result = InstagramPhotoParser.parseHtml(
            html,
            "GQL123",
            "https://www.instagram.com/p/GQL123/"
        ) as InstagramExtraction.Post
        val slide = result.info.slides.single()
        assertEquals("https://cdn.example/g1080.jpg", slide.imageUrl)
        assertEquals(InstagramPhotoParser.ROUTE_GRAPHQL, slide.sourceLabel)
        assertEquals(1080, slide.width)
        assertEquals(1350, slide.height)
    }

    @Test
    fun displayUrlAndMediaSizeLAreLabelledFallbacks() {
        val displayUrlHtml = """
            <html><script type="application/json">{"items":[{
              "code":"DURL1","pk":"1","media_type":1,
              "original_width":1080,"original_height":1350,
              "display_url":"https://cdn.example/display-only.jpg",
              "thumbnail_src":"https://cdn.example/thumbnail.jpg"
            }]}</script></html>
        """.trimIndent()
        val display = InstagramPhotoParser.parseHtml(
            displayUrlHtml,
            "DURL1",
            "https://www.instagram.com/p/DURL1/"
        ) as InstagramExtraction.Post
        assertEquals(InstagramPhotoParser.ROUTE_DISPLAY_URL, display.info.slides.single().sourceLabel)
        assertEquals("https://cdn.example/display-only.jpg", display.info.slides.single().imageUrl)

        val sizeLHtml = """
            <html><script type="application/json">{"items":[{
              "code":"SIZEL","pk":"2","media_type":1,
              "original_width":1080,"original_height":1350,
              "image":{"sizes":{"l":{"url":"https://cdn.example/size-l.jpg","width":1080,"height":1350}}},
              "thumbnail_resources":[{"src":"https://cdn.example/thumb.jpg","config_width":150,"config_height":150}]
            }]}</script></html>
        """.trimIndent()
        val sizeL = InstagramPhotoParser.parseHtml(
            sizeLHtml,
            "SIZEL",
            "https://www.instagram.com/p/SIZEL/"
        ) as InstagramExtraction.Post
        assertEquals(InstagramPhotoParser.ROUTE_SIZE_L, sizeL.info.slides.single().sourceLabel)
        assertEquals("https://cdn.example/size-l.jpg", sizeL.info.slides.single().imageUrl)
    }

    @Test
    fun carouselWithVideoSlideIsDetectedPerChild() {
        val html = """
            <html><script type="application/json">{"items":[{
              "code":"MIX123","pk":"7","media_type":8,
              "carousel_media":[
                {"pk":"8","media_type":1,"original_width":1080,"original_height":1350,
                 "image_versions2":{"candidates":[{"width":1080,"height":1350,"url":"https://cdn.example/photo.jpg"}]}},
                {"pk":"9","media_type":2,"original_width":1080,"original_height":1920,
                 "image_versions2":{"candidates":[{"width":1080,"height":1920,"url":"https://cdn.example/poster.jpg"}]},
                 "video_versions":[{"url":"https://cdn.example/video.mp4"}]}
              ]
            }]}</script></html>
        """.trimIndent()
        val result = InstagramPhotoParser.parseHtml(
            html,
            "MIX123",
            "https://www.instagram.com/p/MIX123/"
        ) as InstagramExtraction.Post
        assertEquals(PostType.CAROUSEL, result.info.postType)
        assertEquals(2, result.info.slides.size)
        assertTrue(!result.info.slides[0].isVideo)
        assertTrue(result.info.slides[1].isVideo)
    }

    @Test
    fun shortcodeDecodesToPkLocally() {
        assertEquals("1922949326347663701", InstagramPhotoExtractor.shortcodeToPk("BqvsDleB3lV"))
        assertEquals("1875629777499953996", InstagramPhotoExtractor.shortcodeToPk("BoHk1haB5tM"))
        assertEquals(null, InstagramPhotoExtractor.shortcodeToPk("bad!code"))
    }

    @Test
    fun permalinkPolarisRouteReadsUnlockedMediaAndLabelsRoute() {
        val html = """
            <html><script type="application/json" data-sjs>
            {"require":[["ScheduledServerJS","handle",null,[{"__bbox":{"require":[["RelayPrefetchedStreamCache","next",[],["adp_PolarisPostRootQuery",{"__bbox":{"result":{"data":{"xig_polaris_media":{
              "__typename":"XIGPolarisImageMedia","pk":"1922949326347663701","code":"PERM1",
              "if_not_gated_logged_out":{
                "pk":"1922949326347663701","code":"PERM1","media_type":1,
                "original_width":1080,"original_height":1350,
                "display_uri":"https://cdn.example/preview.jpg",
                "user":{"username":"perm_user"},
                "caption":{"text":"Permalink portrait"},
                "image_versions2":{"candidates":[
                  {"width":1350,"height":1350,"url":"https://cdn.example/square.jpg"},
                  {"width":1080,"height":1350,"url":"https://cdn.example/full.jpg"}
                ]}
              }
            }}}}}]]}]]}
            </script></html>
        """.trimIndent()
        val result = InstagramPhotoParser.parsePermalinkHtml(
            html,
            "PERM1",
            "https://www.instagram.com/p/PERM1/"
        ) as InstagramExtraction.Post
        val slide = result.info.slides.single()
        assertEquals("https://cdn.example/full.jpg", slide.imageUrl)
        assertEquals("https://cdn.example/preview.jpg", slide.thumbnailUrl)
        assertEquals(1080, slide.width)
        assertEquals(1350, slide.height)
        assertTrue(slide.sourceLabel!!.startsWith(InstagramPhotoParser.ROUTE_PERMALINK))
    }

    @Test
    fun graphqlAndMediaInfoRoutesParseItemsAndLabelRoutes() {
        val polaris = """
            {"data":{"xig_polaris_media":{"code":"GQL2","if_not_gated_logged_out":{
              "pk":"22","code":"GQL2","media_type":1,"original_width":1080,"original_height":1350,
              "image_versions2":{"candidates":[
                {"width":1080,"height":1350,"url":"https://cdn.example/gql-full.jpg"}
              ]}
            }}}}
        """.trimIndent()
        val gql = InstagramPhotoParser.parseGraphqlResponse(
            polaris, "GQL2", "https://www.instagram.com/p/GQL2/"
        ) as InstagramExtraction.Post
        assertTrue(gql.info.slides.single().sourceLabel!!.startsWith(InstagramPhotoParser.ROUTE_POLARIS_GRAPHQL))

        val mediaInfo = """
            {"items":[{"pk":"33","code":"INFO3","media_type":8,"original_width":1080,"original_height":1080,
              "carousel_media":[
                {"pk":"34","media_type":1,"original_width":1080,"original_height":1350,
                 "display_uri":"https://cdn.example/p3-preview.jpg",
                 "image_versions2":{"candidates":[
                   {"width":1080,"height":1350,"url":"https://cdn.example/p3.jpg"}
                 ]}},
                {"pk":"35","media_type":1,"original_width":1080,"original_height":1080,
                 "image_versions2":{"candidates":[
                   {"width":1080,"height":1080,"url":"https://cdn.example/p4.jpg"}
                 ]}}
              ]}],"status":"ok"}
        """.trimIndent()
        val info = InstagramPhotoParser.parseMediaInfoResponse(
            mediaInfo, "INFO3", "https://www.instagram.com/p/INFO3/"
        ) as InstagramExtraction.Post
        assertEquals(2, info.info.slides.size)
        assertEquals("https://cdn.example/p3.jpg", info.info.slides[0].imageUrl)
        assertEquals("https://cdn.example/p3-preview.jpg", info.info.slides[0].thumbnailUrl)
        assertTrue(info.info.slides[0].sourceLabel!!.startsWith(InstagramPhotoParser.ROUTE_MEDIA_INFO))
    }

    @Test
    fun embedContextJsonUsesDisplayUrlGradeAndIsLabelled() {
        val context = """{"gql_data":{"shortcode_media":{
          "__typename":"GraphImage","id":"44","shortcode":"EMB4",
          "display_url":"https://cdn.example/embed-display.jpg",
          "dimensions":{"width":1080,"height":1350}
        }}}"""
        val escaped = context.replace("\\", "\\\\").replace("\"", "\\\"")
        val html = """<script>require("PolarisEmbedSimple","init",[],[{"contextJSON":"$escaped"}]);</script>"""
        val result = InstagramPhotoParser.parseEmbedHtml(
            html, "EMB4", "https://www.instagram.com/p/EMB4/"
        ) as InstagramExtraction.Post
        val slide = result.info.slides.single()
        assertEquals("https://cdn.example/embed-display.jpg", slide.imageUrl)
        assertTrue(slide.sourceLabel!!.contains("display_url grade"))
        assertTrue(slide.sourceLabel!!.startsWith(InstagramPhotoParser.ROUTE_EMBED))
        assertEquals(null, slide.width)
        assertEquals(1080, slide.aspectWidth)
        assertEquals(1350, slide.aspectHeight)
    }

    @Test
    fun liveStyleCandidatesWithoutDimensionsUseStpAndRejectCrop() {
        val html = """
            <html><script type="application/json" data-sjs>
            {"data":{"xig_polaris_media":{"code":"STP1","if_not_gated_logged_out":{
              "pk":"55","code":"STP1","media_type":1,
              "original_width":1080,"original_height":1350,
              "display_uri":"https://cdn.example/preview.jpg?stp=dst-jpg_e35_s640x640_tt6",
              "image_versions2":{"candidates":[
                {"url":"https://cdn.example/crop.jpg?stp=c0.135.1080.1080a_dst-jpg_e35_s1080x1080_tt6"},
                {"url":"https://cdn.example/full.jpg?stp=dst-jpg_e35_tt6"},
                {"url":"https://cdn.example/p720.jpg?stp=dst-jpg_e35_p720x720_tt6"}
              ]}
            }}}}
            </script></html>
        """.trimIndent()
        val result = InstagramPhotoParser.parsePermalinkHtml(
            html, "STP1", "https://www.instagram.com/p/STP1/"
        ) as InstagramExtraction.Post
        val slide = result.info.slides.single()
        assertEquals("https://cdn.example/full.jpg?stp=dst-jpg_e35_tt6", slide.imageUrl)
        assertEquals(1080, slide.width)
        assertEquals(1350, slide.height)
        assertEquals("https://cdn.example/preview.jpg?stp=dst-jpg_e35_s640x640_tt6", slide.thumbnailUrl)
        assertTrue(slide.sourceLabel!!.contains(InstagramPhotoParser.ROUTE_REST))
    }

    @Test
    fun gatedPermalinkPolarisMediaIsFailureNotSuccess() {
        val html = """
            <script type="application/json" data-sjs>
            {"data":{"xig_polaris_media":{"code":"GATE9","if_not_gated_logged_out":null}}}
            </script>
        """.trimIndent()
        assertEquals(
            null,
            InstagramPhotoParser.parsePermalinkHtml(html, "GATE9", "https://www.instagram.com/p/GATE9/")
        )
    }

    @Test
    fun gatedPageWithoutPostJsonReturnsNull() {
        val html = "<html><body>Log in to Instagram</body></html>"
        assertNotNull(html)
        assertEquals(
            null,
            InstagramPhotoParser.parseHtml(html, "GATE1", "https://www.instagram.com/p/GATE1/")
        )
    }

    @Test
    fun missingDimensionsAndEmptyCandidatesNeverCrash() {
        val noDims = """
            <html><script type="application/json">{"items":[{
              "code":"NODIM","pk":"77","media_type":1,
              "image_versions2":{"candidates":[
                {"url":"https://cdn.example/portrait.jpg"},
                {"url":"https://cdn.example/square.jpg?stp=c0.0.1080.1080a_dst-jpg_s1080x1080"}
              ]}
            }]}</script></html>
        """.trimIndent()
        val parsed = InstagramPhotoParser.parseHtml(
            noDims, "NODIM", "https://www.instagram.com/p/NODIM/"
        ) as? InstagramExtraction.Post
        assertNotNull(parsed)
        assertEquals("https://cdn.example/portrait.jpg", parsed!!.info.slides.single().imageUrl)

        val empty = """
            <html><script type="application/json">{"items":[{
              "code":"EMPTY1","pk":"78","media_type":1,
              "image_versions2":{"candidates":[]},
              "display_resources":[]
            }]}</script></html>
        """.trimIndent()
        assertEquals(
            null,
            InstagramPhotoParser.parseHtml(empty, "EMPTY1", "https://www.instagram.com/p/EMPTY1/")
        )
    }

    @Test
    fun malformedCandidateDimensionsFallBackToOriginal() {
        val html = """
            <html><script type="application/json">{"items":[{
              "code":"HUGE1","pk":"79","media_type":1,
              "original_width":1080,"original_height":1350,
              "image_versions2":{"candidates":[
                {"url":"https://cdn.example/full.jpg?stp=dst-jpg_s99999999999999999999x99999999999999999999"}
              ]}
            }]}</script></html>
        """.trimIndent()
        val result = InstagramPhotoParser.parseHtml(
            html, "HUGE1", "https://www.instagram.com/p/HUGE1/"
        ) as InstagramExtraction.Post
        val slide = result.info.slides.single()
        assertEquals(1080, slide.width)
        assertEquals(1350, slide.height)
    }
}
