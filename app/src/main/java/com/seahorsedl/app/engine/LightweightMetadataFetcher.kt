package com.seahorsedl.app.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object LightweightMetadataFetcher {

    private val oembedCache = mutableMapOf<String, OEmbedData>()

    data class OEmbedData(
        val title: String,
        val authorName: String?,
        val thumbnailUrl: String?
    )

    suspend fun fetchYouTubeOEmbed(videoUrl: String): OEmbedData? = withContext(Dispatchers.IO) {
        synchronized(oembedCache) {
            oembedCache[videoUrl]?.let { return@withContext it }
        }

        try {
            val encodedUrl = URLEncoder.encode(videoUrl, "UTF-8")
            val endpoint = "https://www.youtube.com/oembed?url=$encodedUrl&format=json"
            val url = URL(endpoint)
            val connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3000
                readTimeout = 3000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            }

            if (connection.responseCode == 200) {
                val jsonText = connection.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(jsonText)
                val title = json.optString("title", "")
                val authorName = json.optString("author_name").takeIf { it.isNotBlank() }
                val thumbnailUrl = json.optString("thumbnail_url").takeIf { it.isNotBlank() }
                val data = OEmbedData(
                    title = title,
                    authorName = authorName,
                    thumbnailUrl = thumbnailUrl
                )
                synchronized(oembedCache) {
                    oembedCache[videoUrl] = data
                }
                data
            } else null
        } catch (_: Throwable) {
            null
        }
    }

    fun extractYouTubeThumbnail(url: String): String? {
        val id = extractYouTubeId(url) ?: return null
        return "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    }

    fun extractYouTubeId(url: String): String? {
        val patterns = listOf(
            Regex("(?:v=|/v/|embed/|youtu\\.be/|shorts/)([a-zA-Z0-9_-]{11})"),
            Regex("^([a-zA-Z0-9_-]{11})$")
        )
        for (pattern in patterns) {
            val match = pattern.find(url)
            if (match != null) {
                return match.groupValues[1]
            }
        }
        return null
    }
}
