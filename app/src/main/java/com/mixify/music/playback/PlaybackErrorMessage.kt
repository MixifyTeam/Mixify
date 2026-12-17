package com.mixify.music.playback

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import com.mixify.music.data.innertube.StreamResolver
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Classifies ExoPlayer / stream-resolution failures into user-readable messages
 * and retry decisions without exposing raw stack traces, secrets, or internal codes.
 */
@OptIn(UnstableApi::class)
object PlaybackErrorMessage {
    const val OFFLINE_MESSAGE = "No internet connection. Connect to the internet to play this song."
    private const val MAX_CAUSE_DEPTH = 10

    fun format(error: PlaybackException, isOffline: Boolean): String {
        findCause<StreamResolver.PermanentlyUnplayableException>(error)?.let { permanent ->
            return permanent.message?.takeIf { it.isNotBlank() } ?: "This track cannot be played."
        }
        findCause<StreamResolver.OfflineResolutionException>(error)?.let { offline ->
            return offline.message?.takeIf { it.isNotBlank() } ?: OFFLINE_MESSAGE
        }
        if (isOffline || isOfflineCause(error)) {
            return OFFLINE_MESSAGE
        }
        findCause<HttpDataSource.InvalidResponseCodeException>(error)?.let { http ->
            return when (http.responseCode) {
                403, 404, 410 -> "Stream unavailable right now. Please try again."
                429 -> "Too many requests. Please wait a moment and try again."
                else -> "Server error (HTTP ${http.responseCode}). Please try again."
            }
        }
        if (findCause<SocketTimeoutException>(error) != null ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        ) {
            return "Connection timed out. Check your internet and try again."
        }
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ->
                "Connection failed. Check your internet and try again."
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
                "Stream unavailable right now. Please try again."
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
                "Local audio file could not be found."
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ->
                "This audio format isn't supported on your device."
            else ->
                "Playback failed (${error.errorCodeName}). Please try again."
        }
    }

    /**
     * Returns true when Media3's loader should NOT retry automatically: either the
     * track is permanently unplayable, or the device is offline / DNS cannot resolve.
     */
    fun isUnretryableLoadError(error: Throwable?, isOffline: Boolean): Boolean {
        if (isOffline) return true
        return findCause<StreamResolver.PermanentlyUnplayableException>(error) != null ||
            isOfflineCause(error)
    }

    /** Returns true when [error] represents a network, DNS, timeout, or HTTP refusal fault. */
    fun isNetworkOrHttpFault(error: PlaybackException, isOffline: Boolean): Boolean =
        isOffline ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            isOfflineCause(error) ||
            findCause<SocketTimeoutException>(error) != null ||
            findCause<HttpDataSource.HttpDataSourceException>(error) != null

    private fun isOfflineCause(error: Throwable?): Boolean {
        var cause = error
        var depth = 0
        while (cause != null && depth++ < MAX_CAUSE_DEPTH) {
            if (cause is StreamResolver.OfflineResolutionException ||
                cause is UnknownHostException ||
                cause is ConnectException ||
                cause is NoRouteToHostException
            ) {
                return true
            }
            cause = cause.cause?.takeIf { it !== cause }
        }
        return false
    }

    private inline fun <reified T : Throwable> findCause(error: Throwable?): T? {
        var cause = error
        var depth = 0
        while (cause != null && depth++ < MAX_CAUSE_DEPTH) {
            if (cause is T) return cause
            cause = cause.cause?.takeIf { it !== cause }
        }
        return null
    }
}
