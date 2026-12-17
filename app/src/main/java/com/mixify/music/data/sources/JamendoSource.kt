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

class JamendoSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.JAMENDO
    override val displayName: String get() = config.label.ifBlank { SourceKind.JAMENDO.label }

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

    private val clientId: String get() = config.baseUrl.trim()

    override suspend fun health(): SourceHealth {
        if (clientId.isEmpty()) {
            return SourceHealth.Rejected("Missing Jamendo Client ID. Enter your Jamendo developer Client ID in Settings.")
        }
        return try {
            val response = httpClient.get("https://api.jamendo.com/v3.0/albums/") {
                parameter("client_id", clientId)
                parameter("format", "json")
                parameter("limit", 1)
            }
            if (response.status == HttpStatusCode.TooManyRequests) {
                return SourceHealth.Unreachable("HTTP 429 Rate Limit")
            }
            val body = response.bodyAsText()
            val jsonObject = json.parseToJsonElement(body) as? JsonObject
            val headers = jsonObject?.get("headers") as? JsonObject
            val status = (headers?.get("status") as? JsonPrimitive)?.contentOrNull
            if (status == "success") {
                SourceHealth.Ok()
            } else {
                val errorMsg = (headers?.get("error_message") as? JsonPrimitive)?.contentOrNull ?: "Unknown API Error"
                SourceHealth.Rejected(errorMsg)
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
        if (clientId.isEmpty()) return emptyList()
        TrackLog.d(TAG, "▶ Jamendo search() query=\"$query\" limit=$limit")
        val response = try {
            httpClient.get("https://api.jamendo.com/v3.0/tracks/") {
                parameter("client_id", clientId)
                parameter("format", "json")
                parameter("limit", limit)
                parameter("search", query)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            TrackLog.w(TAG, "  ✗ Jamendo search request failed: ${e.message}")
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
        val body = response.bodyAsText()
        val jsonObject = json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val dataArray = jsonObject["results"] as? JsonArray ?: return emptyList()

        val results = mutableListOf<Song>()
        for (item in dataArray) {
            val track = item as? JsonObject ?: continue
            val id = (track["id"] as? JsonPrimitive)?.contentOrNull ?: continue
            val title = (track["name"] as? JsonPrimitive)?.contentOrNull ?: continue
            val artistName = (track["artist_name"] as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
                ?: "Unknown Artist"

            val durationSec = (track["duration"] as? JsonPrimitive)?.intOrNull ?: 0
            val durationText = String.format(java.util.Locale.US, "%d:%02d", durationSec / 60, durationSec % 60)

            val thumbnail = ((track["image"] as? JsonPrimitive)?.contentOrNull ?: "")
                .replace(Regex("^http://", RegexOption.IGNORE_CASE), "https://")

            results.add(
                Song(
                    videoId = SourceRegistry.trackKey(config.id, id),
                    title = title,
                    artist = artistName,
                    thumbnailUrl = thumbnail,
                    durationText = durationText,
                    sourceQuality = "HIGH",
                    isExplicit = false,
                )
            )
        }
        TrackLog.d(TAG, "  ✓ Jamendo returned ${results.size} tracks")
        return results
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        if (clientId.isEmpty()) return null
        TrackLog.d(TAG, "▶ Jamendo getStreamUrl() trackId=$trackId request=$request")
        val streamUrl = "https://api.jamendo.com/v3.0/tracks/file/?client_id=$clientId&id=$trackId&audioformat=mp32"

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
            TrackLog.w(TAG, "  ✗ Jamendo stream unavailable ($status) for $trackId")
            return null
        }
        if (status !in 200..399) {
            throw ProviderException(statusCode = status, message = "HTTP $status")
        }
        val contentType = response.headers[HttpHeaders.ContentType] ?: ""
        val codec = when {
            contentType.contains("flac") -> "flac"
            contentType.contains("mp4") || contentType.contains("aac") -> "aac"
            else -> "mp3"
        }
        TrackLog.d(TAG, "  ✓ Jamendo stream $streamUrl verified ($codec)")
        return SourceStream(
            url = streamUrl,
            format = StreamFormat(codec = codec, kbps = 192)
        )
    }
}
