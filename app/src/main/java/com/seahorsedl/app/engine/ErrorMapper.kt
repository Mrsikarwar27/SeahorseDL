package com.seahorsedl.app.engine

/**
 * Translates raw yt-dlp / network failures into a small set of failure kinds and
 * plain-language copy. Raw logs are never surfaced in the UI.
 */
enum class FailureKind {
    PRIVATE,
    UNAVAILABLE,
    GATED,
    RATE_LIMIT,
    FORBIDDEN,
    EXTRACTION,
    INVALID_OUTPUT,
    THROTTLED,
    NETWORK,
    STORAGE,
    UNKNOWN
}

data class ClassifiedFailure(
    val kind: FailureKind,
    val message: String,
    val retryable: Boolean
)

object ErrorMapper {

    const val NETWORK = "Couldn't reach the site. Check your connection."
    const val NOT_PUBLIC = "This post is private or needs a login, so it can't be downloaded."
    const val INSTAGRAM_GATED =
        "Instagram didn't show this post without a login. It may be private or temporarily gated; try again later."
    const val UNSUPPORTED = "This link isn't supported. Use a YouTube or Instagram link."
    const val GENERIC = "Something went wrong. Please try again."
    const val NO_STORAGE = "There isn't enough free space for this download."
    const val RATE_LIMITED = "The site is temporarily limiting requests. Please try again shortly."
    const val FORBIDDEN = "The download link was rejected. Please try again."
    const val EXTRACTION = "The app couldn't read this link. Try again, or update the engine in Settings."
    const val THROTTLED = "The connection was throttled. Please try again."
    const val UNAVAILABLE = "This video isn't available. It may have been removed or blocked in your region."
    const val INVALID_OUTPUT = "The downloaded file wasn't a usable video. Please try again."

    fun classify(rawError: String?, isInstagram: Boolean = false): ClassifiedFailure {
        val message = rawError?.lowercase().orEmpty()
        if (message.isBlank()) return ClassifiedFailure(FailureKind.UNKNOWN, GENERIC, false)

        fun failure(kind: FailureKind, text: String, retryable: Boolean) =
            ClassifiedFailure(kind, text, retryable)

        return when {
            message.contains("instagram gate") ||
                message.contains("login wall") ->
                failure(FailureKind.GATED, INSTAGRAM_GATED, true)

            message.contains("no space left") ||
                message.contains("enospc") ||
                message.contains("disk full") ->
                failure(FailureKind.STORAGE, NO_STORAGE, false)

            // Rate limit / anonymous access limits and bot checks come before the
            // private branch: they are temporary and retryable, not private content.
            message.contains("429") ||
                message.contains("too many requests") ||
                message.contains("rate-limit") ||
                message.contains("rate limit") ||
                message.contains("checkpoint") ||
                message.contains("exceeded the rate-limit") ||
                message.contains("request was redirected to the login page") ||
                message.contains("not a bot") ||
                message.contains("confirm you") ||
                message.contains("confirm your age") ->
                failure(
                    FailureKind.RATE_LIMIT,
                    if (isInstagram) {
                        "Instagram is temporarily limiting requests. Retrying once automatically."
                    } else {
                        RATE_LIMITED
                    },
                    true
                )

            message.contains("unable to extract") ||
                message.contains("failed to extract") ||
                message.contains("no video formats found") ||
                message.contains("requested format not available") ||
                message.contains("there is no video in this post") ||
                message.contains("nsig") ||
                message.contains("signature extraction failed") ||
                message.contains("unable to download webpage") ||
                message.contains("js runtime") ||
                message.contains("challenge") ->
                failure(FailureKind.EXTRACTION, EXTRACTION, true)

            message.contains("throttl") ->
                failure(FailureKind.THROTTLED, THROTTLED, true)

            message.contains("403") ||
                message.contains("forbidden") ->
                failure(FailureKind.FORBIDDEN, FORBIDDEN, true)

            // Only genuinely private or login-walled content may use this message.
            // Generic "unavailable"/"not found"/"private" substrings are deliberately
            // not matched here: public videos can contain those words in an error.
            message.contains("private video") ||
                message.contains("this video is private") ||
                message.contains("this post is private") ||
                message.contains("account is private") ||
                message.contains("login required") ||
                message.contains("log in") ||
                message.contains("sign in") ||
                message.contains("sign-in") ||
                message.contains("members-only") ||
                message.contains("members only") ||
                message.contains("join this channel") ->
                failure(FailureKind.PRIVATE, NOT_PUBLIC, false)

            message.contains("this video is unavailable") ||
                message.contains("video unavailable") ||
                message.contains("requested content is not available") ||
                message.contains("not available in your country") ||
                message.contains("does not exist") ||
                message.contains("not found") ->
                failure(FailureKind.UNAVAILABLE, UNAVAILABLE, false)

            message.contains("unsupported url") ||
                message.contains("is not a valid url") ->
                failure(FailureKind.UNKNOWN, UNSUPPORTED, false)

            message.contains("unable to download") ||
                message.contains("network") ||
                message.contains("timed out") ||
                message.contains("timeout") ||
                message.contains("connection") ||
                message.contains("getaddrinfo") ||
                message.contains("nodename nor servname") ||
                message.contains("ssl") ||
                message.contains("temporary failure in name resolution") ||
                message.contains("unable to connect") ||
                message.contains("http error 5") ->
                failure(FailureKind.NETWORK, NETWORK, true)

            else -> failure(FailureKind.UNKNOWN, GENERIC, false)
        }
    }

    fun toUserMessage(rawError: String?): String = classify(rawError).message

    /** True when a failure should trigger a fresh extraction instead of a plain retry. */
    fun isExpiredLink(rawError: String?): Boolean {
        val message = rawError?.lowercase().orEmpty()
        return message.contains("403") ||
            message.contains("forbidden") ||
            message.contains("expired") ||
            message.contains("http error 410") ||
            message.contains("http error 404")
    }
}
