package com.mixify.music.data.sources

import com.mixify.music.data.Http
import com.mixify.music.data.TrackLog
import com.mixify.music.data.model.Song
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

private const val TAG = "Mixify"

class AudiusSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.AUDIUS
    override val displayName: String get() = config.label.ifBlank { SourceKind.AUDIUS.label }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val httpClient = HttpClient(OkHttp) {
        engine { preconfigured = Http.client }
        install(ContentNegotiation) {
            json(json)
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 15000
            connectTimeoutMillis = 10000
        }
    }

    override suspend fun health(): SourceHealth {
        return try {
            val response = httpClient.get("https://discoveryprovider.audius.co/v1/tracks/trending") {
                parameter("app_name", "Mixify")
                parameter("limit", 1)
            }
            when (response.status) {
                HttpStatusCode.OK -> {
                    val jsonObject = json.parseToJsonElement(response.bodyAsText()) as? JsonObject
                    val data = jsonObject?.get("data") as? JsonArray
                    if (data != null) {
                        SourceHealth.Ok()
                    } else {
                        SourceHealth.Unreachable("Invalid JSON response from Audius API")
                    }
                }
                HttpStatusCode.TooManyRequests -> SourceHealth.Unreachable("HTTP 429 Rate Limit")
                else -> SourceHealth.Unreachable("HTTP ${response.status}")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            SourceHealth.Unreachable(e.message ?: "Network error")
        }
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        TrackLog.d(TAG, "▶ Audius search() query=\"$query\" limit=$limit")
        val response = try {
            httpClient.get("https://discoveryprovider.audius.co/v1/tracks/search") {
                parameter("query", query)
                parameter("app_name", "Mixify")
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w(TAG, "  ✗ Audius search request failed: ${e.message}")
            throw e
        }

        if (response.status == HttpStatusCode.TooManyRequests) {
            val retryAfterSeconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
            val retryAfterMs = retryAfterSeconds?.let { it * 1000L }
            throw ProviderException(statusCode = 429, retryAfterMs = retryAfterMs, message = "HTTP 429 Rate Limit")
        }
        if (response.status != HttpStatusCode.OK) {
            throw ProviderException(statusCode = response.status.value, message = "HTTP ${response.status}")
        }

        val results = parseSearchBody(response.bodyAsText(), config.id, limit)
        TrackLog.d(TAG, "  ✓ Audius returned ${results.size} tracks")
        return results
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        TrackLog.d(TAG, "▶ Audius getStreamUrl() trackId=$trackId request=$request")
        val streamUrl = "https://discoveryprovider.audius.co/v1/tracks/$trackId/stream?app_name=Mixify"

        var response = httpClient.head(streamUrl)
        var status = response.status.value
        if (status == 405) { // HEAD unsupported, try GET Range
            response = httpClient.get(streamUrl) {
                header(HttpHeaders.Range, "bytes=0-0")
            }
            status = response.status.value
        }
        if (status == 429) {
            val retryAfterSeconds = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()
            throw ProviderException(
                statusCode = 429,
                retryAfterMs = retryAfterSeconds?.let { it * 1000L },
                message = "HTTP 429 Rate Limit",
            )
        }
        if (status == 404 || status == 410) {
            TrackLog.w(TAG, "  ✗ Audius stream unavailable ($status) for $trackId")
            return null
        }
        if (status !in 200..399) {
            throw ProviderException(statusCode = status, message = "HTTP $status")
        }

        val contentType = response.headers[HttpHeaders.ContentType] ?: ""
        val codec = when {
            contentType.contains("mp4") || contentType.contains("aac") -> "aac"
            contentType.contains("mpeg") || contentType.contains("mp3") -> "mp3"
            contentType.contains("ogg") || contentType.contains("opus") -> "opus"
            else -> "mp3"
        }

        TrackLog.d(TAG, "  ✓ Audius stream $streamUrl verified ($codec)")
        return SourceStream(
            url = streamUrl,
            format = StreamFormat(codec = codec, kbps = null)
        )
    }

    internal companion object {
        private val sharedJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        internal fun parseSearchBody(body: String, configId: String, limit: Int): List<Song> {
            val jsonObject = sharedJson.parseToJsonElement(body) as? JsonObject ?: return emptyList()
            val dataArray = jsonObject["data"] as? JsonArray ?: return emptyList()

            val results = mutableListOf<Song>()
            for (item in dataArray.take(limit)) {
                val track = item as? JsonObject ?: continue
                val id = (track["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                val title = (track["title"] as? JsonPrimitive)?.contentOrNull ?: continue

                val user = track["user"] as? JsonObject
                val artistName = (user?.get("name") as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                    ?: "Unknown Artist"

                val durationSec = (track["duration"] as? JsonPrimitive)?.intOrNull ?: 0
                val durationText = String.format(java.util.Locale.US, "%d:%02d", durationSec / 60, durationSec % 60)

                val artwork = track["artwork"] as? JsonObject
                val thumbnail = ((artwork?.get("480x480") as? JsonPrimitive)?.contentOrNull
                    ?: (artwork?.get("150x150") as? JsonPrimitive)?.contentOrNull
                    ?: "")
                    .replace(Regex("^http://", RegexOption.IGNORE_CASE), "https://")

                results.add(
                    Song(
                        videoId = SourceRegistry.trackKey(configId, id),
                        title = title,
                        artist = artistName,
                        thumbnailUrl = thumbnail,
                        durationText = durationText,
                        sourceQuality = "HIGH",
                        isExplicit = false,
                    )
                )
            }
            return results
        }
    }
}
