package com.seahorsedl.app.engine

import android.util.Log
import com.seahorsedl.app.data.model.MediaSlide
import com.seahorsedl.app.data.model.PostType
import com.seahorsedl.app.data.model.VideoInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.math.BigInteger
import java.net.URI
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

class InstagramGateException(message: String) : IllegalStateException(message)

sealed interface InstagramExtraction {
    data class Post(val info: VideoInfo) : InstagramExtraction
    data object VideoOnly : InstagramExtraction
}

/**
 * Native public-post photo extractor. Instagram's logged-out surface is chained
 * through several anonymous routes, in order, until one returns real media keys.
 * yt-dlp only handles videos.
 */
@Singleton
class InstagramPhotoExtractor @Inject constructor() {

    // Only one anonymous extraction runs at a time so repeated pastes/taps cannot
    // race each other against Instagram's rate limits.
    private val fetchMutex = Mutex()

    suspend fun fetch(rawUrl: String): InstagramExtraction = fetchMutex.withLock {
        withContext(Dispatchers.IO) {
        val failures = ArrayList<String>()
        try {
            val jar = AnonymousCookieJar()
            val client = OkHttpClient.Builder()
                .cookieJar(jar)
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .build()
            val session = WebSession(client, jar)
            val shortcode = resolveShortcode(session, rawUrl)
            val pageUrl = "https://www.instagram.com/p/$shortcode/"
            val pk = shortcodeToPk(shortcode)

            val routes: List<Pair<String, () -> InstagramExtraction?>> = listOf(
                InstagramPhotoParser.ROUTE_PERMALINK to {
                    routePermalink(session, shortcode, pageUrl)
                },
                InstagramPhotoParser.ROUTE_POLARIS_GRAPHQL to {
                    routeGraphql(session, shortcode, pageUrl)
                },
                InstagramPhotoParser.ROUTE_MEDIA_INFO to {
                    routeMediaInfo(session, shortcode, pageUrl, pk)
                },
                InstagramPhotoParser.ROUTE_EMBED to {
                    routeEmbed(session, shortcode, pageUrl)
                }
            )

            var networkOnly = true
            for ((routeName, block) in routes) {
                try {
                    val extraction = block()
                    if (extraction != null) {
                        Log.i(TAG, "route succeeded: $routeName shortcode=$shortcode")
                        return@withContext extraction
                    }
                    throw IllegalStateException("no usable media keys in response")
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    if (t !is java.io.IOException) networkOnly = false
                    val reason = t.message ?: t.javaClass.simpleName
                    Log.w(TAG, "route failed: $routeName shortcode=$shortcode: $reason")
                    failures += "$routeName: $reason"
                }
            }
            val summary = failures.joinToString("; ")
            if (networkOnly) {
                throw IllegalStateException("Network error: $summary")
            }
            throw InstagramGateException("Instagram gate: all anonymous routes failed ($summary)")
        } catch (c: CancellationException) {
            throw c
        } catch (e: InstagramGateException) {
            throw e
        } catch (e: java.io.IOException) {
            throw IllegalStateException("Network error: ${e.message}", e)
        } catch (t: Throwable) {
            throw InstagramGateException(
                "Instagram gate: extraction failed (${t.message ?: t.javaClass.simpleName})"
            )
        }
        }
    }

    private fun resolveShortcode(session: WebSession, rawUrl: String): String {
        val path = runCatching { URI(rawUrl).path }.getOrDefault("")
        val direct = SHORTCODE.find(rawUrl)?.groupValues?.getOrNull(1)
        if (direct != null && !path.contains("/share/", ignoreCase = true)) return direct

        val request = Request.Builder()
            .url(rawUrl)
            .desktopDocumentHeaders()
            .build()
        session.client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("share link returned HTTP ${response.code}")
            }
            SHORTCODE.find(response.request.url.toString())?.groupValues?.getOrNull(1)?.let {
                return it
            }
            val html = response.body?.string().orEmpty()
            CANONICAL_SHORTCODE.find(html)?.groupValues?.getOrNull(1)?.let { return it }
        }
        throw IllegalArgumentException(UrlValidator.UNSUPPORTED_MESSAGE)
    }

    private fun routePermalink(
        session: WebSession,
        shortcode: String,
        pageUrl: String
    ): InstagramExtraction? {
        val request = Request.Builder()
            .url(pageUrl)
            .desktopDocumentHeaders()
            .build()
        session.client.newCall(request).execute().use { response ->
            session.note(response)
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val finalUrl = response.request.url.toString()
            if (isLoginUrl(finalUrl)) throw IllegalStateException("redirected to login")
            val html = response.body?.string().orEmpty()
            if (html.isBlank()) throw IllegalStateException("empty response body")
            return InstagramPhotoParser.parsePermalinkHtml(html, shortcode, pageUrl)
                ?: throw IllegalStateException(
                    if (looksGated(html)) "login wall, no xig_polaris_media"
                    else "no xig_polaris_media/if_not_gated_logged_out in page"
                )
        }
    }

    private fun routeGraphql(
        session: WebSession,
        shortcode: String,
        pageUrl: String
    ): InstagramExtraction? {
        val csrf = warmUp(session)
        val body = FormBody.Builder()
            .add("doc_id", POLARIS_POST_ROOT_QUERY_DOC_ID)
            .add("variables", """{"shortcode":"$shortcode"}""")
            .build()
        val request = Request.Builder()
            .url("https://www.instagram.com/graphql/query")
            .desktopBaseHeaders(session.wwwClaim ?: "0")
            .header("X-CSRFToken", csrf)
            .header("X-IG-App-ID", IG_APP_ID)
            .header("X-ASBD-ID", ASBD_ID)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", pageUrl)
            .header("Origin", "https://www.instagram.com")
            .header("Accept", "*/*")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .post(body)
            .build()
        session.client.newCall(request).execute().use { response ->
            session.note(response)
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val text = response.body?.string().orEmpty()
            if (text.contains("\"require_login\":true")) {
                throw IllegalStateException("require_login")
            }
            return InstagramPhotoParser.parseGraphqlResponse(text, shortcode, pageUrl)
                ?: throw IllegalStateException("no xig_polaris_media/web_info items in JSON")
        }
    }

    private fun routeMediaInfo(
        session: WebSession,
        shortcode: String,
        pageUrl: String,
        pk: String?
    ): InstagramExtraction? {
        if (pk.isNullOrBlank()) throw IllegalStateException("shortcode did not decode to pk")
        val csrf = session.csrf() ?: warmUp(session)
        val request = Request.Builder()
            .url("https://www.instagram.com/api/v1/media/$pk/info/")
            .desktopBaseHeaders(session.wwwClaim ?: "0")
            .header("X-CSRFToken", csrf)
            .header("X-IG-App-ID", IG_APP_ID)
            .header("X-ASBD-ID", ASBD_ID)
            .header("X-IG-WWW-Claim", session.wwwClaim ?: "0")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Connection", "keep-alive")
            .header("Referer", "https://www.instagram.com/")
            .header("Accept", "*/*")
            .header("Sec-Fetch-Dest", "empty")
            .header("Sec-Fetch-Mode", "cors")
            .header("Sec-Fetch-Site", "same-origin")
            .build()
        session.client.newCall(request).execute().use { response ->
            session.note(response)
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val text = response.body?.string().orEmpty()
            if (text.contains("\"require_login\":true")) {
                throw IllegalStateException("require_login")
            }
            return InstagramPhotoParser.parseMediaInfoResponse(text, shortcode, pageUrl)
                ?: throw IllegalStateException("JSON has no items with media keys")
        }
    }

    private fun routeEmbed(
        session: WebSession,
        shortcode: String,
        pageUrl: String
    ): InstagramExtraction? {
        val url = "https://www.instagram.com/p/$shortcode/embed/captioned/" +
            "?cr=1&v=14&wp=540&rd=https%3A%2F%2Fwww.instagram.com%2F&rp=www.instagram.com"
        val request = Request.Builder()
            .url(url)
            .desktopBaseHeaders(session.wwwClaim ?: "0")
            .header("Referer", "https://www.instagram.com/")
            .header("Sec-Fetch-Dest", "iframe")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "same-origin")
            .get()
            .build()
        session.client.newCall(request).execute().use { response ->
            session.note(response)
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code}")
            }
            val html = response.body?.string().orEmpty()
            if (html.isBlank()) throw IllegalStateException("empty embed page")
            return InstagramPhotoParser.parseEmbedHtml(html, shortcode, pageUrl)
                ?: throw IllegalStateException("no contextJSON shortcode_media in embed page")
        }
    }

    private fun warmUp(session: WebSession): String {
        val request = Request.Builder()
            .url("https://www.instagram.com/")
            .desktopDocumentHeaders()
            .build()
        session.client.newCall(request).execute().use { response ->
            session.note(response)
            if (!response.isSuccessful) {
                throw IllegalStateException("homepage warm-up HTTP ${response.code}")
            }
            response.body?.string()
        }
        return session.csrf() ?: throw IllegalStateException("no csrftoken cookie after homepage warm-up")
    }

    private fun isLoginUrl(url: String): Boolean =
        url.contains("/accounts/login", true) || url.contains("/challenge", true)

    private fun looksGated(html: String): Boolean =
        html.contains("loginForm", true) ||
            html.contains("login_and_signup_page", true) ||
            html.contains("Log in to Instagram", true) ||
            html.contains("/accounts/login", true)

    private class AnonymousCookieJar : CookieJar {
        private val cookies = LinkedHashMap<String, Cookie>()

        @Synchronized
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.forEach { this.cookies["${it.domain}|${it.path}|${it.name}"] = it }
        }

        @Synchronized
        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookies.values.filter { it.matches(url) }

        @Synchronized
        fun value(name: String): String? =
            cookies.values.firstOrNull { it.name == name }?.value
    }

    private class WebSession(
        val client: OkHttpClient,
        val jar: AnonymousCookieJar
    ) {
        var wwwClaim: String? = null

        fun csrf(): String? = jar.value("csrftoken")

        fun note(response: okhttp3.Response) {
            response.header("x-ig-set-www-claim")?.takeIf { it.isNotBlank() }?.let {
                wwwClaim = it
            }
        }
    }

    companion object {
        private const val TAG = "InstagramExtractor"

        // Versioned GraphQL document id; update this one constant when Instagram rotates it.
        const val POLARIS_POST_ROOT_QUERY_DOC_ID = "27128499623469141"
        private const val IG_APP_ID = "936619743392459"
        private const val ASBD_ID = "129477"
        private const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val CLIENT_HINTS_UA =
            "\"Google Chrome\";v=\"131\", \"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\""
        private const val SHORTCODE_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        private val SHORTCODE = Regex("""/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""")
        private val CANONICAL_SHORTCODE = Regex(
            """(?:canonical|og:url)[^>]*?(?:href|content)=["']https?://(?:www\.)?instagram\.com/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)"""
        )

        /** Decodes an Instagram shortcode to its numeric media pk locally. */
        fun shortcodeToPk(shortcode: String): String? {
            if (shortcode.isEmpty()) return null
            var value = BigInteger.ZERO
            for (ch in shortcode) {
                val digit = SHORTCODE_ALPHABET.indexOf(ch)
                if (digit < 0) return null
                value = value.multiply(BigInteger.valueOf(64)).add(BigInteger.valueOf(digit.toLong()))
            }
            return value.toString()
        }

        private fun Request.Builder.desktopBaseHeaders(wwwClaim: String): Request.Builder =
            header("User-Agent", DESKTOP_USER_AGENT)
                .header("sec-ch-ua", CLIENT_HINTS_UA)
                .header("sec-ch-ua-mobile", "?0")
                .header("sec-ch-ua-platform", "\"Windows\"")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("X-IG-WWW-Claim", wwwClaim)

        private fun Request.Builder.desktopDocumentHeaders(): Request.Builder =
            desktopBaseHeaders("0")
                .header(
                    "Accept",
                    "text/html,application/xhtml+xml,application/xml;q=0.9," +
                        "image/avif,image/webp,*/*;q=0.8"
                )
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "none")
                .header("Upgrade-Insecure-Requests", "1")
    }
}

object InstagramPhotoParser {

    const val ROUTE_PERMALINK = "Permalink HTML xig_polaris_media"
    const val ROUTE_POLARIS_GRAPHQL = "PolarisPostRootQuery GraphQL"
    const val ROUTE_MEDIA_INFO = "Anonymous media info"
    const val ROUTE_EMBED = "Embed contextJSON shortcode_media"
    const val ROUTE_REST = "REST image_versions2 candidates"
    const val ROUTE_GRAPHQL = "GraphQL display_resources"
    const val ROUTE_DISPLAY_URL = "display_url fallback"
    const val ROUTE_SIZE_L = "media size l fallback"
    const val ROUTE_EMBED_DISPLAY_URL = "display_url grade"

    private const val ASPECT_TOLERANCE = 0.02

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        allowSpecialFloatingPointValues = true
    }

    private val MARKERS = listOf(
        "\"xig_polaris_media\"",
        "\"if_not_gated_logged_out\"",
        "\"shortcode_media\"",
        "\"image_versions2\"",
        "\"display_resources\"",
        "\"carousel_media\"",
        "\"edge_sidecar_to_children\"",
        "\"display_url\"",
        "\"original_width\""
    )

    private val CONTEXT_JSON = Regex(""""contextJSON"\s*:\s*"((?:\\.|[^"\\])*)"""")

    private data class Candidate(
        val url: String,
        val width: Int?,
        val height: Int?
    )

    data class ChosenPhoto(
        val url: String,
        val width: Int?,
        val height: Int?,
        val route: String,
        val aspectWidth: Int?,
        val aspectHeight: Int?,
        val previewUrl: String? = null
    )

    /** Generic embedded-page parser kept for both route 1 and unit fixtures. */
    fun parseHtml(html: String, shortcode: String, pageUrl: String): InstagramExtraction? {
        val post = findPostObject(html, shortcode) ?: return null
        return parsePost(post, shortcode, pageUrl, null)
    }

    /** Route 1: permalink HTML data-sjs JSON with xig_polaris_media. */
    fun parsePermalinkHtml(html: String, shortcode: String, pageUrl: String): InstagramExtraction? {
        val polaris = findPolarisMedia(html)
        if (polaris != null) {
            return parsePost(polaris, shortcode, pageUrl, ROUTE_PERMALINK)
        }
        val post = findPostObject(html, shortcode) ?: return null
        return parsePost(post, shortcode, pageUrl, ROUTE_PERMALINK)
    }

    /** Route 2: PolarisPostRootQuery response (xig_polaris_media or web_info items). */
    fun parseGraphqlResponse(body: String, shortcode: String, pageUrl: String): InstagramExtraction? {
        val root = parseJsonObject(body) ?: return null
        val post = findPolarisMedia(root)
            ?: findItemsPost(root, shortcode)
            ?: findPostObject(root, shortcode)
            ?: return null
        if (!hasMediaKeys(post)) return null
        return parsePost(post, shortcode, pageUrl, ROUTE_POLARIS_GRAPHQL)
    }

    /** Route 3: anonymous /api/v1/media/<pk>/info/ response. */
    fun parseMediaInfoResponse(body: String, shortcode: String, pageUrl: String): InstagramExtraction? {
        val root = parseJsonObject(body) ?: return null
        val items = root["items"] as? JsonArray ?: return null
        val post = items.firstOrNull { it is JsonObject } as? JsonObject ?: return null
        if (!hasMediaKeys(post)) return null
        return parsePost(post, shortcode, pageUrl, ROUTE_MEDIA_INFO)
    }

    /** Route 4: embed captioned page contextJSON.shortcode_media (display_url grade). */
    fun parseEmbedHtml(html: String, shortcode: String, pageUrl: String): InstagramExtraction? {
        val escaped = CONTEXT_JSON.find(html)?.groupValues?.getOrNull(1) ?: return null
        val decoded = runCatching {
            Json.parseToJsonElement("\"$escaped\"").jsonPrimitive.content
        }.getOrNull() ?: return null
        val root = parseJsonObject(decoded) ?: return null
        val post = findKeyObject(root, "shortcode_media") ?: return null
        if (!hasMediaKeys(post)) return null
        return parsePost(post, shortcode, pageUrl, ROUTE_EMBED, preferDisplayUrl = true)
    }

    fun chooseCandidate(
        candidates: List<Triple<String, Int?, Int?>>,
        originalWidth: Int?,
        originalHeight: Int?,
        route: String,
        routeName: String? = null,
        preferredPreviewUrl: String? = null
    ): ChosenPhoto? {
        val parsed = candidates.mapNotNull { (url, width, height) ->
            if (!url.startsWith("http", ignoreCase = true)) null
            else Candidate(url, width, height)
        }
        if (parsed.isEmpty()) return null
        val originalW = originalWidth
        val originalH = originalHeight
        val aspectPool = if (originalW != null && originalH != null &&
            originalW > 0 && originalH > 0
        ) {
            parsed.filter { aspectMatches(it.width, it.height, originalW, originalH) }
        } else {
            parsed
        }
        val hasAspect = originalW != null && originalH != null &&
            originalW > 0 && originalH > 0
        // If original dimensions are missing, at least reject square crops when a
        // non-square candidate exists.
        val pool = if (!hasAspect && aspectPool.any { it.width != it.height }) {
            aspectPool.filter { it.width != it.height }
        } else {
            aspectPool
        }
        if (pool.isEmpty()) return null
        val best = pool.maxWithOrNull(
            compareBy<Candidate> { area(it) }
                .thenBy { it.width ?: 0 }
                .thenBy { it.height ?: 0 }
        ) ?: return null
        val preview = preferredPreviewUrl?.takeIf { it.startsWith("http") }
            ?: pool.filter { it.width != null && it.height != null }
                .minByOrNull { area(it) }?.url
            ?: best.url
        val label = if (routeName.isNullOrBlank()) route else "$routeName · $route"
        return ChosenPhoto(
            url = best.url,
            width = best.width,
            height = best.height,
            route = label,
            aspectWidth = originalWidth,
            aspectHeight = originalHeight,
            previewUrl = preview
        )
    }

    private fun parsePost(
        obj: JsonObject,
        shortcode: String,
        pageUrl: String,
        routeName: String?,
        preferDisplayUrl: Boolean = false
    ): InstagramExtraction? {
        val caption = extractCaption(obj)
        val title = caption?.lineSequence()?.firstOrNull()?.trim()?.take(120)
            ?.takeIf { it.isNotBlank() } ?: "Instagram post"
        val channel = (obj["user"] as? JsonObject)?.string("username")
            ?: (obj["owner"] as? JsonObject)?.string("username")
            ?: obj.string("username")
            ?: obj.string("owner_username")
        val id = obj.string("pk") ?: obj.string("id") ?: shortcode

        val children = extractChildren(obj)
        if (children != null) {
            if (children.isEmpty()) return null
            val slides = children.mapIndexed { idx, child ->
                val index = idx + 1
                val childId = child.string("pk") ?: child.string("id")
                    ?: "$shortcode-$index"
                if (isVideoObject(child)) {
                    val poster = posterUrl(child)
                    MediaSlide(
                        index = index,
                        id = childId,
                        title = null,
                        thumbnailUrl = poster,
                        imageUrl = poster,
                        isVideo = true,
                        durationSeconds = child.long("video_duration") ?: child.long("duration"),
                        width = null,
                        height = null,
                        sourceLabel = routeName
                    )
                } else {
                    val chosen = choosePhoto(child, routeName, preferDisplayUrl)
                        ?: return null
                    chosen.toSlide(index, childId)
                }
            }
            if (slides.all { it.isVideo }) return InstagramExtraction.VideoOnly
            val postType = if (slides.any { it.isVideo }) PostType.CAROUSEL else PostType.PHOTO
            return InstagramExtraction.Post(
                VideoInfo(
                    url = pageUrl,
                    id = id,
                    title = title,
                    channel = channel,
                    thumbnailUrl = slides.firstOrNull { !it.isVideo }?.thumbnailUrl
                        ?: slides.firstOrNull()?.thumbnailUrl,
                    durationSeconds = slides.firstOrNull { it.isVideo }?.durationSeconds,
                    isPlaylist = false,
                    entries = emptyList(),
                    sizes = emptyMap(),
                    postType = postType,
                    slides = slides
                )
            )
        }

        if (obj.int("media_type") == 8) return null
        if (isVideoObject(obj)) return InstagramExtraction.VideoOnly

        val chosen = choosePhoto(obj, routeName, preferDisplayUrl) ?: return null
        val slide = chosen.toSlide(1, id)
        return InstagramExtraction.Post(
            VideoInfo(
                url = pageUrl,
                id = id,
                title = title,
                channel = channel,
                thumbnailUrl = slide.thumbnailUrl,
                durationSeconds = null,
                isPlaylist = false,
                entries = emptyList(),
                sizes = emptyMap(),
                postType = PostType.PHOTO,
                slides = listOf(slide)
            )
        )
    }

    private fun ChosenPhoto.toSlide(index: Int, id: String): MediaSlide = MediaSlide(
        index = index,
        id = id,
        title = null,
        thumbnailUrl = previewUrl?.takeIf { it.startsWith("http", ignoreCase = true) } ?: url,
        imageUrl = url,
        isVideo = false,
        durationSeconds = null,
        width = width,
        height = height,
        sourceLabel = route,
        aspectWidth = aspectWidth,
        aspectHeight = aspectHeight
    )

    private fun choosePhoto(
        obj: JsonObject,
        routeName: String?,
        preferDisplayUrl: Boolean
    ): ChosenPhoto? {
        val originalWidth = obj.int("original_width")
            ?: (obj["dimensions"] as? JsonObject)?.int("width")
        val originalHeight = obj.int("original_height")
            ?: (obj["dimensions"] as? JsonObject)?.int("height")
        val displayUrl = (obj.string("display_url") ?: obj.string("display_uri"))
            ?.takeIf { it.startsWith("http", ignoreCase = true) }
        val previewUrl = (obj.string("display_uri") ?: obj.string("display_url"))
            ?.takeIf { it.startsWith("http", ignoreCase = true) }

        if (preferDisplayUrl) {
            if (displayUrl != null && displayUrl.startsWith("http")) {
                val label = combine(routeName, ROUTE_EMBED_DISPLAY_URL)
                return ChosenPhoto(
                    url = displayUrl,
                    width = null,
                    height = null,
                    route = label,
                    aspectWidth = originalWidth,
                    aspectHeight = originalHeight,
                    previewUrl = previewUrl
                )
            }
        }

        val restCandidates = candidates(
            (obj["image_versions2"] as? JsonObject)?.get("candidates") as? JsonArray,
            originalWidth,
            originalHeight
        )
        chooseCandidate(
            restCandidates,
            originalWidth,
            originalHeight,
            ROUTE_REST,
            routeName,
            previewUrl
        )?.let { return it }

        val displayResources = (obj["display_resources"] as? JsonArray)
            ?.mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val url = item.string("src") ?: item.string("url") ?: return@mapNotNull null
                Triple(
                    url,
                    item.int("config_width") ?: item.int("width"),
                    item.int("config_height") ?: item.int("height")
                )
            }
            .orEmpty()
        chooseCandidate(
            displayResources,
            originalWidth,
            originalHeight,
            ROUTE_GRAPHQL,
            routeName,
            previewUrl
        )?.let { return it }

        displayUrl?.takeIf { it.startsWith("http") }?.let { url ->
            return ChosenPhoto(
                url = url,
                width = null,
                height = null,
                route = combine(routeName, ROUTE_DISPLAY_URL),
                aspectWidth = originalWidth,
                aspectHeight = originalHeight,
                previewUrl = url
            )
        }

        findSizeL(obj, originalWidth, originalHeight, routeName)?.let { return it }
        return null
    }

    private fun combine(routeName: String?, method: String): String =
        if (routeName.isNullOrBlank()) method else "$routeName · $method"

    private fun candidates(
        list: JsonArray?,
        originalWidth: Int? = null,
        originalHeight: Int? = null
    ): List<Triple<String, Int?, Int?>> {
        if (list == null) return emptyList()
        return list.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            val url = item.string("url") ?: item.string("src") ?: return@mapNotNull null
            if (isCroppedCandidateUrl(url)) return@mapNotNull null
            val explicitWidth = item.int("width")
            val explicitHeight = item.int("height")
            val dimensions = if (explicitWidth != null && explicitHeight != null &&
                explicitWidth > 0 && explicitHeight > 0
            ) {
                explicitWidth to explicitHeight
            } else {
                candidateDimensionsFromUrl(url, originalWidth, originalHeight)
            }
            Triple(url, dimensions.first, dimensions.second)
        }
    }

    /** Current Polaris candidates often omit width/height; the stp transform carries them. */
    private fun candidateDimensionsFromUrl(
        url: String,
        originalWidth: Int?,
        originalHeight: Int?
    ): Pair<Int?, Int?> {
        val stp = Regex("""[?&]stp=([^&]+)""").find(url)?.groupValues?.getOrNull(1)
            ?: return originalWidth to originalHeight
        val lower = stp.lowercase()
        val scale = Regex("""(?:^|_)s(\d+)x(\d+)""").find(lower)
        if (scale != null) {
            val width = scale.groupValues[1].toIntOrNull()
            val height = scale.groupValues[2].toIntOrNull()
            if (width != null && height != null && width > 0 && height > 0) {
                return width to height
            }
            return originalWidth to originalHeight
        }
        val bound = Regex("""(?:^|_)p(\d+)x(\d+)""").find(lower)
        if (bound != null) {
            val boxWidth = bound.groupValues[1].toIntOrNull()
            val boxHeight = bound.groupValues[2].toIntOrNull()
            if (boxWidth == null || boxHeight == null || boxWidth <= 0 || boxHeight <= 0) {
                return originalWidth to originalHeight
            }
            if (originalWidth != null && originalHeight != null &&
                originalWidth > 0 && originalHeight > 0
            ) {
                val aspect = originalWidth.toDouble() / originalHeight.toDouble()
                val fitWidth: Int
                val fitHeight: Int
                if (boxWidth.toDouble() / boxHeight.toDouble() > aspect) {
                    fitHeight = boxHeight
                    fitWidth = kotlin.math.round(boxHeight * aspect).toInt().coerceAtLeast(1)
                } else {
                    fitWidth = boxWidth
                    fitHeight = kotlin.math.round(boxWidth / aspect).toInt().coerceAtLeast(1)
                }
                return fitWidth to fitHeight
            }
            return boxWidth to boxHeight
        }
        // No resize/crop transform means the original uploaded image.
        return originalWidth to originalHeight
    }

    private fun isCroppedCandidateUrl(url: String): Boolean {
        val stp = Regex("""[?&]stp=([^&]+)""").find(url)?.groupValues?.getOrNull(1)
            ?: return false
        return Regex("""(?:^|_)c\d""").containsMatchIn(stp.lowercase())
    }

    private fun findSizeL(
        obj: JsonObject,
        originalWidth: Int?,
        originalHeight: Int?,
        routeName: String?
    ): ChosenPhoto? {
        val skipKeys = setOf(
            "thumbnail_resources", "thumbnail_src", "image_versions2",
            "carousel_media", "edge_sidecar_to_children"
        )
        val label = combine(routeName, ROUTE_SIZE_L)
        fun visit(element: JsonElement, depth: Int): ChosenPhoto? {
            if (depth > 12) return null
            return when (element) {
                is JsonObject -> {
                    for ((key, value) in element) {
                        if (key == "l" || key == "size_l") {
                            val found = when (value) {
                                is JsonPrimitive -> value.contentOrNull
                                    ?.takeIf { it.startsWith("http") }
                                    ?.let {
                                        ChosenPhoto(
                                            url = it,
                                            width = null,
                                            height = null,
                                            route = label,
                                            aspectWidth = originalWidth,
                                            aspectHeight = originalHeight,
                                            previewUrl = it
                                        )
                                    }

                                is JsonObject -> {
                                    val url = value.string("url") ?: value.string("src")
                                    if (url != null && url.startsWith("http")) {
                                        ChosenPhoto(
                                            url = url,
                                            width = value.int("width")
                                                ?: value.int("config_width"),
                                            height = value.int("height")
                                                ?: value.int("config_height"),
                                            route = label,
                                            aspectWidth = originalWidth,
                                            aspectHeight = originalHeight,
                                            previewUrl = url
                                        )
                                    } else null
                                }

                                else -> null
                            }
                            if (found != null) return found
                        }
                    }
                    for ((key, value) in element) {
                        if (key in skipKeys) continue
                        visit(value, depth + 1)?.let { return it }
                    }
                    null
                }

                is JsonArray -> {
                    for (item in element) {
                        visit(item, depth + 1)?.let { return it }
                    }
                    null
                }

                else -> null
            }
        }
        return visit(obj, 0)
    }

    private fun posterUrl(obj: JsonObject): String? {
        val candidates = candidates(
            (obj["image_versions2"] as? JsonObject)?.get("candidates") as? JsonArray,
            obj.int("original_width"),
            obj.int("original_height")
        )
        candidates.maxByOrNull { (_, w, h) -> (w ?: 0).toLong() * (h ?: 0) }?.first?.let {
            return it
        }
        val resources = (obj["display_resources"] as? JsonArray)
            ?.mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val url = item.string("src") ?: item.string("url") ?: return@mapNotNull null
                val w = item.int("config_width") ?: item.int("width") ?: 0
                val h = item.int("config_height") ?: item.int("height") ?: 0
                url to w.toLong() * h
            }
            .orEmpty()
        resources.maxByOrNull { it.second }?.first?.let { return it }
        return obj.string("display_uri") ?: obj.string("display_url")
    }

    private fun extractChildren(obj: JsonObject): List<JsonObject>? {
        val carousel = obj["carousel_media"] as? JsonArray
        if (carousel != null) {
            return carousel.mapNotNull { it as? JsonObject }
        }
        val edges = ((obj["edge_sidecar_to_children"] as? JsonObject)
            ?.get("edges") as? JsonArray)
        if (edges != null) {
            return edges.mapNotNull {
                (it as? JsonObject)?.get("node") as? JsonObject
            }
        }
        return null
    }

    private fun isVideoObject(obj: JsonObject): Boolean {
        if (obj.string("__typename") == "GraphVideo") return true
        if (obj.int("media_type") == 2) return true
        if (obj.string("is_video")?.equals("true", true) == true) return true
        val versions = obj["video_versions"] as? JsonArray
        if (versions != null && versions.any { it is JsonObject }) return true
        if (obj.string("product_type") == "clips") return true
        return false
    }

    private fun extractCaption(obj: JsonObject): String? {
        obj.string("caption")?.let { return it }
        (obj["caption"] as? JsonObject)?.string("text")?.let { return it }
        val edges = (obj["edge_media_to_caption"] as? JsonObject)
            ?.get("edges") as? JsonArray
        val edge = edges?.firstOrNull() as? JsonObject
        return (edge?.get("node") as? JsonObject)?.string("text")
    }

    private fun aspectMatches(
        width: Int?,
        height: Int?,
        originalWidth: Int,
        originalHeight: Int
    ): Boolean {
        if (width == null || height == null || width <= 0 || height <= 0) return false
        if (originalWidth <= 0 || originalHeight <= 0) return false
        val target = originalWidth.toDouble() / originalHeight.toDouble()
        val actual = width.toDouble() / height.toDouble()
        return abs(actual - target) / target <= ASPECT_TOLERANCE
    }

    private fun area(candidate: Candidate): Long =
        (candidate.width ?: 0).toLong() * (candidate.height ?: 0).toLong()

    private fun hasMediaKeys(obj: JsonObject): Boolean =
        obj["carousel_media"] is JsonArray ||
            obj["edge_sidecar_to_children"] is JsonObject ||
            obj["image_versions2"] is JsonObject ||
            obj["display_resources"] is JsonArray ||
            obj["video_versions"] is JsonArray ||
            obj.string("display_url") != null ||
            obj.string("display_uri") != null ||
            obj.string("is_video") != null ||
            obj["dimensions"] is JsonObject

    private fun parseJsonObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private fun findKeyObject(root: JsonElement, key: String): JsonObject? {
        var found: JsonObject? = null
        fun visit(element: JsonElement, depth: Int) {
            if (found != null || depth > 40) return
            when (element) {
                is JsonObject -> {
                    val direct = element[key] as? JsonObject
                    if (direct != null) {
                        found = direct
                        return
                    }
                    element.values.forEach { visit(it, depth + 1) }
                }

                is JsonArray -> element.forEach { visit(it, depth + 1) }
                else -> Unit
            }
        }
        visit(root, 0)
        return found
    }

    private fun findPolarisMedia(root: JsonElement): JsonObject? {
        var found: JsonObject? = null
        fun visit(element: JsonElement, depth: Int) {
            if (found != null || depth > 40) return
            when (element) {
                is JsonObject -> {
                    val polaris = element["xig_polaris_media"] as? JsonObject
                    if (polaris != null) {
                        val unlocked = polaris["if_not_gated_logged_out"]
                        if (unlocked is JsonObject && hasMediaKeys(unlocked)) {
                            found = unlocked
                            return
                        }
                        if (hasMediaKeys(polaris)) {
                            found = polaris
                            return
                        }
                    }
                    element.values.forEach { visit(it, depth + 1) }
                }

                is JsonArray -> element.forEach { visit(it, depth + 1) }
                else -> Unit
            }
        }
        visit(root, 0)
        return found
    }

    private fun findPolarisMedia(html: String): JsonObject? {
        for (blob in extractJsonBlobs(html)) {
            val parsed = runCatching { json.parseToJsonElement(blob) }.getOrNull() ?: continue
            findPolarisMedia(parsed)?.let { return it }
        }
        return null
    }

    private fun findItemsPost(root: JsonObject, shortcode: String): JsonObject? {
        val webInfo = findKeyObject(root, "xdt_api__v1__media__shortcode__web_info")
            ?: findKeyObject(root, "web_info")
        val items = webInfo?.get("items") as? JsonArray ?: root["items"] as? JsonArray
        val first = items?.firstOrNull { it is JsonObject } as? JsonObject
        if (first != null && hasMediaKeys(first)) return first
        return findPostObject(root, shortcode)
    }

    // --------------------------------------------------------- JSON discovery

    private fun findPostObject(html: String, shortcode: String): JsonObject? {
        var best: JsonObject? = null
        var bestScore = 0
        fun visit(element: JsonElement) {
            when (element) {
                is JsonObject -> {
                    val code = element.string("code") ?: element.string("shortcode")
                    if (code == shortcode) {
                        val score = scorePostObject(element)
                        if (score > bestScore) {
                            bestScore = score
                            best = element
                        }
                    }
                    element.values.forEach { visit(it) }
                }

                is JsonArray -> element.forEach { visit(it) }
                else -> Unit
            }
        }
        for (blob in extractJsonBlobs(html)) {
            val parsed = runCatching { json.parseToJsonElement(blob) }.getOrNull() ?: continue
            visit(parsed)
        }
        return best
    }

    private fun findPostObject(root: JsonElement, shortcode: String): JsonObject? {
        var best: JsonObject? = null
        var bestScore = 0
        fun visit(element: JsonElement) {
            when (element) {
                is JsonObject -> {
                    val code = element.string("code") ?: element.string("shortcode")
                    if (code == shortcode) {
                        val score = scorePostObject(element)
                        if (score > bestScore) {
                            bestScore = score
                            best = element
                        }
                    }
                    element.values.forEach { visit(it) }
                }

                is JsonArray -> element.forEach { visit(it) }
                else -> Unit
            }
        }
        visit(root)
        return best
    }

    private fun scorePostObject(obj: JsonObject): Int {
        var score = 0
        if (obj["carousel_media"] is JsonArray) score += 6
        if (obj["edge_sidecar_to_children"] is JsonObject) score += 6
        if (obj["image_versions2"] is JsonObject) score += 4
        if (obj["display_resources"] is JsonArray) score += 3
        if (obj.string("display_url") != null) score += 1
        if (obj.string("display_uri") != null) score += 1
        if (obj.string("original_width") != null) score += 1
        if (obj["dimensions"] is JsonObject) score += 1
        return score
    }

    private fun extractJsonBlobs(html: String): List<String> {
        val blobs = ArrayList<String>()
        val scriptRegex = Regex(
            """<script\b[^>]*>(.*?)</script>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )
        for (match in scriptRegex.findAll(html)) {
            val content = match.groupValues[1].trim()
            if (content.isEmpty() || !MARKERS.any { content.contains(it) }) continue
            if ((content.startsWith("{") && content.endsWith("}")) ||
                (content.startsWith("[") && content.endsWith("]"))
            ) {
                if (runCatching { json.parseToJsonElement(content) }.isSuccess) {
                    blobs += content
                    continue
                }
            }
            var i = 0
            while (i < content.length) {
                val c = content[i]
                if (c == '{' || c == '[') {
                    val end = findBalancedEnd(content, i)
                    if (end > i) {
                        val sub = content.substring(i, end + 1)
                        if (MARKERS.any { sub.contains(it) } &&
                            runCatching { json.parseToJsonElement(sub) }.isSuccess
                        ) {
                            blobs += sub
                            i = end + 1
                            continue
                        }
                    }
                }
                i++
            }
        }
        return blobs
    }

    private fun findBalancedEnd(text: String, start: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        var i = start
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    c == '\\' -> escaped = true
                    c == '"' -> inString = false
                }
            } else {
                when (c) {
                    '"' -> inString = true
                    '{', '[' -> depth++
                    '}', ']' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return -1
    }

    private fun JsonObject.string(key: String): String? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        if (primitive is JsonNull) return null
        return primitive.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun JsonObject.long(key: String): Long? {
        val primitive = this[key] as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.toLongOrNull()
            ?: primitive.contentOrNull?.toDoubleOrNull()?.toLong()
    }

    private fun JsonObject.int(key: String): Int? = long(key)?.toInt()
}
