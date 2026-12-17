package com.mixify.music

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import com.mixify.music.data.innertube.StreamResolver
import com.mixify.music.playback.PlaybackErrorMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class PlaybackErrorMessageTest {

    private fun wrappedPlaybackException(
        errorCode: Int,
        cause: Throwable?,
    ): PlaybackException = PlaybackException("Playback error", cause, errorCode)

    @Test
    fun `permanently unplayable message is preserved`() {
        val cause = IOException("loader", StreamResolver.PermanentlyUnplayableException("This track isn't available in your country"))
        val ex = wrappedPlaybackException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, cause)

        assertEquals(
            "This track isn't available in your country",
            PlaybackErrorMessage.format(ex, isOffline = false),
        )
        assertTrue(PlaybackErrorMessage.isUnretryableLoadError(ex, isOffline = false))
    }

    @Test
    fun `offline and UnknownHostException map cleanly and do not retry`() {
        val dnsEx = wrappedPlaybackException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            UnknownHostException("youtubei.googleapis.com"),
        )
        assertEquals(PlaybackErrorMessage.OFFLINE_MESSAGE, PlaybackErrorMessage.format(dnsEx, isOffline = false))
        assertTrue(PlaybackErrorMessage.isUnretryableLoadError(dnsEx, isOffline = false))
        assertTrue(PlaybackErrorMessage.isNetworkOrHttpFault(dnsEx, isOffline = false))

        val offlineFlagEx = wrappedPlaybackException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException("failed"))
        assertEquals(PlaybackErrorMessage.OFFLINE_MESSAGE, PlaybackErrorMessage.format(offlineFlagEx, isOffline = true))
        assertTrue(PlaybackErrorMessage.isUnretryableLoadError(offlineFlagEx, isOffline = true))
    }

    private fun dummyDataSpec(): DataSpec {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocate = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocate.invoke(unsafe, DataSpec::class.java) as DataSpec
    }

    @Test
    fun `http refusals and rate limits map to actionable user messages`() {
        val dataSpec = dummyDataSpec()
        val http403 = wrappedPlaybackException(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            HttpDataSource.InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), dataSpec, ByteArray(0)),
        )
        val http429 = wrappedPlaybackException(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            HttpDataSource.InvalidResponseCodeException(429, "Too Many Requests", null, emptyMap(), dataSpec, ByteArray(0)),
        )
        val http502 = wrappedPlaybackException(
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            HttpDataSource.InvalidResponseCodeException(502, "Bad Gateway", null, emptyMap(), dataSpec, ByteArray(0)),
        )
        assertEquals("Stream unavailable right now. Please try again.", PlaybackErrorMessage.format(http403, isOffline = false))
        assertEquals("Too many requests. Please wait a moment and try again.", PlaybackErrorMessage.format(http429, isOffline = false))
        assertEquals("Server error (HTTP 502). Please try again.", PlaybackErrorMessage.format(http502, isOffline = false))
        assertFalse(PlaybackErrorMessage.isUnretryableLoadError(http403, isOffline = false))
        assertTrue(PlaybackErrorMessage.isNetworkOrHttpFault(http403, isOffline = false))
    }

    @Test
    fun `timeouts and decoder failures map to clear messages`() {
        val timeout = wrappedPlaybackException(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            SocketTimeoutException("timeout"),
        )
        assertEquals("Connection timed out. Check your internet and try again.", PlaybackErrorMessage.format(timeout, isOffline = false))
        assertTrue(PlaybackErrorMessage.isNetworkOrHttpFault(timeout, isOffline = false))

        val decoder = wrappedPlaybackException(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, null)
        assertEquals("This audio format isn't supported on your device.", PlaybackErrorMessage.format(decoder, isOffline = false))
        assertFalse(PlaybackErrorMessage.isNetworkOrHttpFault(decoder, isOffline = false))
    }

    @Test
    fun `missing local file maps cleanly and preserves retryability for stream fallback`() {
        val missingFile = wrappedPlaybackException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, null)
        assertEquals("Local audio file could not be found.", PlaybackErrorMessage.format(missingFile, isOffline = false))
        assertFalse(PlaybackErrorMessage.isUnretryableLoadError(missingFile, isOffline = false))
        assertFalse(PlaybackErrorMessage.isNetworkOrHttpFault(missingFile, isOffline = false))
    }
}
