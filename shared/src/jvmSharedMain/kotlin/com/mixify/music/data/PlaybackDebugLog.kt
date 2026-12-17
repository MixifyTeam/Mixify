package com.mixify.music.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Structured, credential-safe playback diagnostics logged under [TAG] in debug builds.
 *
 * Never logs cookies, auth headers, SAPISIDHASH, API keys, signatures, or raw PoTokens.
 */
object PlaybackDebugLog {
    const val TAG = "MixifyPlaybackDebug"

    @Volatile
    var enabled: Boolean = false

    fun d(message: String, about: String? = null) {
        if (!enabled) return
        TrackLog.d(TAG, message, about = about)
    }

    fun w(message: String, error: Throwable? = null, about: String? = null) {
        if (!enabled) return
        if (error != null) {
            TrackLog.w(TAG, "$message (${error.javaClass.name}: ${error.message})", error, about = about)
        } else {
            TrackLog.w(TAG, message, about = about)
        }
    }

    fun e(message: String, error: Throwable? = null, about: String? = null) {
        if (!enabled) return
        if (error != null) {
            TrackLog.e(TAG, "$message (${error.javaClass.name}: ${error.message})", error, about = about)
        } else {
            TrackLog.e(TAG, message, about = about)
        }
    }

    /**
     * Summarizes a stream or playback URL without leaking signatures, tokens, or credentials.
     */
    fun describeUrl(url: String?, nowEpochSec: Long = System.currentTimeMillis() / 1000L): String {
        if (url.isNullOrBlank()) return "<null>"
        if (url.startsWith("bitchord://") || url.startsWith("file://") || url.startsWith("content://")) {
            // bitchord:// isn't http(s), parse lightweight query parameters safely
            val scheme = url.substringBefore("://")
            val rest = url.substringAfter("://", "")
            val authority = rest.substringBefore('/').substringBefore('?')
            val query = url.substringAfter('?', "")
            val summaryParams = query.split('&')
                .filter { it.isNotBlank() }
                .mapNotNull { part ->
                    val k = part.substringBefore('=')
                    val v = part.substringAfter('=', "")
                    when (k) {
                        "v", "s", "t", "q", "yt", "mix", "manifest_reopen", "n", "d" -> "$k=$v"
                        else -> null
                    }
                }
            return "$scheme://$authority${if (summaryParams.isNotEmpty()) "?" + summaryParams.joinToString("&") else ""}"
        }
        val parsed = url.toHttpUrlOrNull() ?: return "unparseable(len=${url.length})"
        val expireSec = parsed.queryParameter("expire")?.toLongOrNull()
        val expiryStatus = when {
            expireSec == null -> "expire=?"
            expireSec <= nowEpochSec -> "EXPIRED(${nowEpochSec - expireSec}s ago)"
            else -> "expiresIn=${expireSec - nowEpochSec}s"
        }
        val parts = buildList {
            add("host=${parsed.host}")
            add("path=${parsed.encodedPath.take(48)}")
            parsed.queryParameter("c")?.let { add("c=$it") }
            parsed.queryParameter("cver")?.let { add("cver=$it") }
            parsed.queryParameter("itag")?.let { add("itag=$it") }
            parsed.queryParameter("mime")?.let { add("mime=$it") }
            parsed.queryParameter("clen")?.let { add("clen=$it") }
            add(expiryStatus)
            add("pot=${parsed.queryParameter("pot") != null}")
            if (parsed.queryParameter("live") == "1" || parsed.queryParameter("source") == "yt_live_broadcast") {
                add("live=true")
            }
        }
        return parts.joinToString(" ")
    }
}
