package com.mixify.music.data.innertube

import com.metrolist.innertubex.extraction.StreamResolveException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StreamResolverResilienceTest {

    @AfterTest
    fun resetHooks() {
        StreamResolver.isOffline = { false }
    }

    @Test
    fun offlineResolveFailsFastWithoutNetworkWait() = runBlocking {
        StreamResolver.isOffline = { true }
        val start = System.nanoTime()
        val error = assertFailsWith<StreamResolver.OfflineResolutionException> {
            StreamResolver.resolve("dQw4w9WgXcQ")
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue(elapsedMs < 1_000L, "Expected fast offline fail, took ${elapsedMs}ms")
        assertTrue(error.message!!.contains("No internet connection"))
    }

    @Test
    fun dnsAndConnectivityFailuresAreDetectedThroughWrappers() {
        assertTrue(StreamResolver.isDnsOrOfflineFailure(UnknownHostException("youtubei.googleapis.com")))
        assertTrue(StreamResolver.isDnsOrOfflineFailure(IOException("wrapped", ConnectException("refused"))))
        assertTrue(StreamResolver.isDnsOrOfflineFailure(RuntimeException(NoRouteToHostException("unreachable"))))
        assertTrue(StreamResolver.isDnsOrOfflineFailure(StreamResolver.OfflineResolutionException("offline")))
        assertFalse(StreamResolver.isDnsOrOfflineFailure(SocketTimeoutException("read timed out")))
    }

    @Test
    fun permanentClassificationRecognizesContentNotAvailableAndAgeGate() {
        val unavailable = ContentNotAvailableException("Video unavailable")
        assertEquals("Video unavailable", StreamResolver.classifyPermanentFailure(unavailable))

        val ageGate = AgeRestrictedContentException("Age restricted")
        val signedOutMsg = StreamResolver.classifyPermanentFailure(ageGate, signedIn = false)
        val signedInMsg = StreamResolver.classifyPermanentFailure(ageGate, signedIn = true)
        assertTrue(signedOutMsg!!.contains("Sign in"))
        assertTrue(signedInMsg!!.contains("age-restricted"))
    }

    @Test
    fun noAudioStreamsCombinesWithInnerTubeXReasonWithoutFalsePositivesOnTransientErrors() {
        val noAudio = StreamResolver.NoAudioStreamsException()
        assertNotNull(
            StreamResolver.classifyPermanentFailure(
                noAudio,
                innerTubeXReason = StreamResolveException.Reason.AGE_RESTRICTED,
                signedIn = false,
            ),
        )
        assertEquals(
            "This track is unavailable on YouTube",
            StreamResolver.classifyPermanentFailure(
                noAudio,
                innerTubeXReason = StreamResolveException.Reason.UNAVAILABLE,
            ),
        )
        assertEquals(
            "No playable audio stream is available for this track",
            StreamResolver.classifyPermanentFailure(
                noAudio,
                innerTubeXReason = StreamResolveException.Reason.NO_PLAYABLE_STREAM,
            ),
        )
        // Transient network / parsing exception with NO_PLAYABLE_STREAM must NOT be marked permanently unplayable.
        assertNull(
            StreamResolver.classifyPermanentFailure(
                IOException("truncated"),
                innerTubeXReason = StreamResolveException.Reason.NO_PLAYABLE_STREAM,
            ),
        )
    }

    @Test
    fun unreachableRetryAllowsOneFastRetryAndSkipsSlowOrRepeatedFailures() {
        val retried = mutableSetOf<String>()
        assertTrue(StreamResolver.shouldRetryUnreachableClient(elapsedMs = 350L, profileId = "VISIONOS_0_1__nopo", retried))
        assertFalse(StreamResolver.shouldRetryUnreachableClient(elapsedMs = 400L, profileId = "VISIONOS_0_1__nopo", retried))
        assertFalse(StreamResolver.shouldRetryUnreachableClient(elapsedMs = 12_000L, profileId = "WEB_REMIX__po", retried))
    }

    @Test
    fun botChallengeContentNotAvailableIsTreatedAsTransient() {
        val botChallenge = ContentNotAvailableException("Sign in to confirm you're not a bot")
        assertNull(StreamResolver.classifyPermanentFailure(botChallenge))

        val tryAgain = ContentNotAvailableException("Something went wrong, please try again later")
        assertNull(StreamResolver.classifyPermanentFailure(tryAgain))
    }

    @Test
    fun expiredAndInvalidatedStreamUrlsAreEvicted() {
        runBlocking {
            val expiredUrl = "https://rr1---sn.googlevideo.com/videoplayback?expire=1000"
            assertTrue(StreamResolver.isUrlExpired(expiredUrl, nowEpochSec = 2000L))
            assertFalse(
                StreamResolver.isUrlExpired(
                    "https://rr1---sn.googlevideo.com/videoplayback?expire=5000",
                    nowEpochSec = 2000L,
                ),
            )

            val videoId = "testVideo123"
            val validUrl = "https://rr1---sn.googlevideo.com/videoplayback?expire=${(System.currentTimeMillis() / 1000L) + 3600L}"
            StreamResolver.remember(videoId, validUrl)
            assertEquals(validUrl, StreamResolver.resolve(videoId))

            StreamResolver.invalidate(videoId)
            StreamResolver.isOffline = { true }
            assertFailsWith<StreamResolver.OfflineResolutionException> {
                StreamResolver.resolve(videoId)
            }
        }
    }

    @Test
    fun videoRefusalDoesNotExcludeAudioClients() {
        // Video stream rejections refresh cipher state without excluding audio clients for the track.
        InnerTubeXResolver.onVideoRefused()
        val videoId = "isolatedAudioTrack"
        StreamResolver.remember(
            videoId,
            "https://rr1---sn.googlevideo.com/videoplayback?expire=${(System.currentTimeMillis() / 1000L) + 3600L}",
        )
        runBlocking {
            assertTrue(StreamResolver.resolve(videoId).contains("googlevideo.com"))
        }
        StreamResolver.invalidate(videoId)
    }

    @Test
    fun nonBlockingTimeoutReturnsPromptlyWhenInnerWorkIgnoresCancellation() = runBlocking {
        val start = System.nanoTime()
        assertFailsWith<TimeoutCancellationException> {
            InnerTubeXResolver.withNonBlockingTimeout(timeoutMs = 100L) {
                // Simulate un-cancellable QuickJS/JNI execution that blocks the worker thread.
                Thread.sleep(1_500L)
                "late-result"
            }
        }
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue(elapsedMs < 700L, "Expected prompt timeout without waiting for 1500ms block, took ${elapsedMs}ms")
    }
}
