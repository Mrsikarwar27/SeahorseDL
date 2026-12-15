package com.seahorsedl.app.engine

/**
 * Translates raw yt-dlp / network failures into a small set of failure kinds and
 * plain-language copy. Raw logs are never surfaced in the UI.
 */
enum class FailureKind {
    PRIVATE,
    RATE_LIMIT,
    FORBIDDEN,
    EXTRACTION,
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
    const val UNSUPPORTED = "This link isn't supported. Use a YouTube or Instagram link."
    const val GENERIC = "Something went wrong. Please try again."
    const val NO_STORAGE = "There isn't enough free space for this download."
    const val RATE_LIMITED = "The site is temporarily limiting requests. Please try again shortly."
    const val FORBIDDEN = "The download link was rejected. Please try again."
    const val EXTRACTION = "The app couldn't read this link. Try again, or update the engine in Settings."
    const val THROTTLED = "The connection was throttled. Please try again."

    fun classify(rawError: String?, isInstagram: Boolean = false): ClassifiedFailure {
        val message = rawError?.lowercase().orEmpty()
        if (message.isBlank()) return ClassifiedFailure(FailureKind.UNKNOWN, GENERIC, false)

        fun failure(kind: FailureKind, text: String, retryable: Boolean) =
            ClassifiedFailure(kind, text, retryable)

        return when {
            message.contains("no space left") ||
                message.contains("enospc") ||
                message.contains("disk full") ->
                failure(FailureKind.STORAGE, NO_STORAGE, false)

            // Rate limit / anonymous access limits have to be checked before the
            // generic "login required" branch: Instagram reports both for 429s.
            message.contains("429") ||
                message.contains("too many requests") ||
                message.contains("rate-limit") ||
                message.contains("rate limit") ||
                message.contains("checkpoint") ||
                message.contains("exceeded the rate-limit") ||
                message.contains("request was redirected to the login page") ->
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
                message.contains("unable to download webpage") ->
                failure(FailureKind.EXTRACTION, EXTRACTION, true)

            message.contains("throttl") ->
                failure(FailureKind.THROTTLED, THROTTLED, true)

            message.contains("403") ||
                message.contains("forbidden") ->
                failure(FailureKind.FORBIDDEN, FORBIDDEN, true)

            message.contains("private video") ||
                message.contains("login required") ||
                message.contains("log in") ||
                message.contains("sign in") ||
                message.contains("sign-in") ||
                message.contains("cookies") ||
                message.contains("members-only") ||
                message.contains("this video is private") ||
                message.contains("private") ||
                message.contains("requested content is not available") ||
                message.contains("not available") ||
                message.contains("unavailable") ||
                message.contains("does not exist") ||
                message.contains("not found") ||
                message.contains("not available in your country") ->
                failure(FailureKind.PRIVATE, NOT_PUBLIC, false)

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
