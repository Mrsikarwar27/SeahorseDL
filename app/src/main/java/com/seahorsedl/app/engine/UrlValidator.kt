package com.seahorsedl.app.engine

import java.net.URI

/**
 * Accepts public YouTube and Instagram links only. No cookies, accounts or
 * authenticated URLs are ever used.
 */
object UrlValidator {

    enum class Platform { YOUTUBE, INSTAGRAM }

    sealed interface Result {
        data class Valid(val normalizedUrl: String, val platform: Platform) : Result
        data class Invalid(val message: String) : Result
    }

    const val UNSUPPORTED_MESSAGE = "This link isn't supported. Use a YouTube or Instagram link."
    const val EMPTY_MESSAGE = "Paste a YouTube or Instagram link first."

    private val URL_PATTERN = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE)

    private val YOUTUBE_HOSTS = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be"
    )
    private val INSTAGRAM_HOSTS = setOf(
        "instagram.com", "www.instagram.com", "m.instagram.com", "instagr.am", "www.instagr.am"
    )

    /** Pulls the first http(s) URL out of shared text ("Check this out: https://…"). */
    fun firstUrl(text: String?): String? =
        text?.let { URL_PATTERN.find(it)?.value }?.trimEnd('.', ',', ')', ']', '"', '\'')

    fun validate(raw: String?): Result {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return Result.Invalid(EMPTY_MESSAGE)

        val candidate = firstUrl(trimmed) ?: trimmed
        val withScheme = if (candidate.startsWith("http://", true) || candidate.startsWith("https://", true)) {
            candidate
        } else {
            "https://$candidate"
        }

        val uri = try {
            URI(withScheme)
        } catch (e: Exception) {
            return Result.Invalid(UNSUPPORTED_MESSAGE)
        }

        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return Result.Invalid(UNSUPPORTED_MESSAGE)

        val host = uri.host?.lowercase() ?: return Result.Invalid(UNSUPPORTED_MESSAGE)
        return when {
            host in YOUTUBE_HOSTS -> validateYoutube(uri, host)
            host in INSTAGRAM_HOSTS -> validateInstagram(uri)
            else -> Result.Invalid(UNSUPPORTED_MESSAGE)
        }
    }

    /** Returns the normalised URL or null when the link is not supported. */
    fun normalizeOrNull(raw: String?): String? =
        (validate(raw) as? Result.Valid)?.normalizedUrl

    private fun validateYoutube(uri: URI, host: String): Result {
        val path = uri.path.orEmpty().trim('/')
        val segments = path.split('/').filter { it.isNotBlank() }

        if (host == "youtu.be") {
            val id = segments.firstOrNull()
            if (!isYoutubeId(id)) return Result.Invalid(UNSUPPORTED_MESSAGE)
            return Result.Valid("https://www.youtube.com/watch?v=$id", Platform.YOUTUBE)
        }

        // Every video form is canonicalised to a single watch URL so share and paste
        // always extract and download the same thing. Tracking params are dropped.
        fun video(id: String?): Result =
            if (isYoutubeId(id)) {
                Result.Valid("https://www.youtube.com/watch?v=$id", Platform.YOUTUBE)
            } else {
                Result.Invalid(UNSUPPORTED_MESSAGE)
            }

        val first = segments.firstOrNull()?.lowercase()
        return when {
            first == "watch" -> video(queryParam(uri.rawQuery, "v"))
            first == "shorts" && segments.size >= 2 -> video(segments[1])
            first == "live" && segments.size >= 2 -> video(segments[1])
            first == "embed" && segments.size >= 2 -> video(segments[1])
            first == "v" && segments.size >= 2 -> video(segments[1])
            first == "playlist" -> {
                val list = queryParam(uri.rawQuery, "list")
                if (isYoutubeId(list)) {
                    Result.Valid("https://www.youtube.com/playlist?list=$list", Platform.YOUTUBE)
                } else {
                    Result.Invalid(UNSUPPORTED_MESSAGE)
                }
            }

            else -> Result.Invalid(UNSUPPORTED_MESSAGE)
        }
    }

    private fun isYoutubeId(id: String?): Boolean =
        id != null && id.matches(Regex("^[A-Za-z0-9_-]{11}$"))

    private fun validateInstagram(uri: URI): Result {
        val segments = uri.path.orEmpty().trim('/').split('/').filter { it.isNotBlank() }
        val kind = segments.firstOrNull()?.lowercase()
        if (kind !in setOf("reel", "reels", "p", "tv", "share") || segments.size < 2) {
            return Result.Invalid(UNSUPPORTED_MESSAGE)
        }
        if (kind == "share") {
            // Keep the whole share path; /share/reel/<code> still resolves via redirect.
            return Result.Valid(
                "https://www.instagram.com/${segments.joinToString("/")}/",
                Platform.INSTAGRAM
            )
        }
        val normalizedKind = if (kind == "reels") "reel" else kind
        return Result.Valid("https://www.instagram.com/$normalizedKind/${segments[1]}/", Platform.INSTAGRAM)
    }

    private fun queryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        return rawQuery.split('&')
            .mapNotNull { part ->
                val pieces = part.split('=', limit = 2)
                if (pieces.size == 2 && pieces[0] == key) pieces[1] else null
            }
            .firstOrNull()
    }
}
