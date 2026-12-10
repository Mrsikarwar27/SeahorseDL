package com.seahorsedl.app.engine

/**
 * Translates raw yt-dlp / network failures into plain-language copy that is safe
 * to show to non-technical users. Raw errors are never surfaced in the UI.
 */
object ErrorMapper {

    const val NETWORK = "Couldn't reach the video. Check your connection."
    const val NOT_PUBLIC = "This video isn't public, so it can't be downloaded."
    const val UNSUPPORTED = "This link isn't supported. Use a YouTube or Instagram link."
    const val GENERIC = "Something went wrong. Please try again."
    const val NO_STORAGE = "There isn't enough free space for this download."

    fun toUserMessage(rawError: String?): String {
        val message = rawError?.lowercase().orEmpty()
        if (message.isBlank()) return GENERIC
        return when {
            message.contains("no space left") ||
                message.contains("enospc") ||
                message.contains("disk full") -> NO_STORAGE

            message.contains("private video") ||
                message.contains("login required") ||
                message.contains("login") ||
                message.contains("log in") ||
                message.contains("sign in") ||
                message.contains("sign-in") ||
                message.contains("cookies") ||
                message.contains("rate-limit") ||
                message.contains("checkpoint") ||
                message.contains("members-only") ||
                message.contains("this video is private") ||
                message.contains("private") ||
                message.contains("requested content is not available") ||
                message.contains("not available") ||
                message.contains("unavailable") ||
                message.contains("does not exist") ||
                message.contains("not found") ||
                message.contains("not available in your country") -> NOT_PUBLIC

            message.contains("unsupported url") ||
                message.contains("is not a valid url") ||
                message.contains("no video formats found") -> UNSUPPORTED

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
                message.contains("http error 5") -> NETWORK

            else -> GENERIC
        }
    }
}
