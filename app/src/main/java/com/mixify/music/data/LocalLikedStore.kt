package com.mixify.music.data

import android.content.Context
import android.content.SharedPreferences
import com.mixify.music.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local store for liked online songs when the user is not signed in to YouTube Music.
 * Persists liked songs across app restarts so guests have a permanent "Liked songs" playlist.
 */
object LocalLikedStore {
    const val BROWSE_ID = "local:liked"
    private const val PREF_NAME = "bitchord_local_liked_songs"
    private const val KEY_SONGS = "songs_json"

    private lateinit var prefs: SharedPreferences

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs.asStateFlow()

    private val _likedVideoIds = MutableStateFlow<Set<String>>(emptySet())
    val likedVideoIds: StateFlow<Set<String>> = _likedVideoIds.asStateFlow()

    fun init(context: Context) {
        if (this::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        load()
    }

    fun isLikedPage(browseId: String?): Boolean = browseId == BROWSE_ID

    fun isLiked(videoId: String): Boolean = videoId in _likedVideoIds.value

    fun toggleLike(song: Song): Boolean {
        val videoId = song.videoId
        if (videoId.isBlank()) return false
        val currentlyLiked = isLiked(videoId)
        return if (currentlyLiked) {
            remove(videoId)
            false
        } else {
            add(song)
            true
        }
    }

    fun add(song: Song) {
        val videoId = song.videoId
        if (videoId.isBlank()) return
        val current = _songs.value
        val filtered = current.filterNot { it.videoId == videoId }
        val updated = listOf(song.stored()) + filtered
        update(updated)
    }

    fun remove(videoId: String) {
        if (videoId.isBlank()) return
        val current = _songs.value
        val updated = current.filterNot { it.videoId == videoId }
        if (updated.size != current.size) {
            update(updated)
        }
    }

    private fun update(list: List<Song>) {
        _songs.value = list
        _likedVideoIds.value = list.mapTo(HashSet()) { it.videoId }
        persist(list)
    }

    private fun Song.stored(): Song = Song(
        videoId = videoId,
        title = title,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        durationText = durationText,
        artistId = artistId,
        albumId = albumId,
        albumName = albumName,
        isVideo = isVideo,
    )

    private fun load() {
        if (!this::prefs.isInitialized) return
        val raw = prefs.getString(KEY_SONGS, null) ?: return
        runCatching {
            val list = mutableListOf<Song>()
            val jsonArray = JSONArray(raw)
            for (i in 0 until jsonArray.length()) {
                val sObj = jsonArray.getJSONObject(i)
                val videoId = sObj.optString("videoId", "")
                if (videoId.isNotBlank()) {
                    fun optNullableString(key: String): String? {
                        return if (sObj.has(key) && !sObj.isNull(key)) sObj.optString(key).takeIf { !it.isNullOrBlank() && it != "null" } else null
                    }
                    val song = Song(
                        videoId = videoId,
                        title = sObj.optString("title", ""),
                        artist = sObj.optString("artist", ""),
                        thumbnailUrl = optNullableString("thumbnailUrl"),
                        durationText = optNullableString("durationText"),
                        artistId = optNullableString("artistId"),
                        albumId = optNullableString("albumId"),
                        albumName = optNullableString("albumName"),
                        isVideo = sObj.optBoolean("isVideo", false),
                    )
                    list.add(song)
                }
            }
            _songs.value = list
            _likedVideoIds.value = list.mapTo(HashSet()) { it.videoId }
            LikeState.seedLiked(_likedVideoIds.value)
        }
    }

    private fun persist(list: List<Song>) {
        if (!this::prefs.isInitialized) return
        runCatching {
            val jsonArray = JSONArray()
            for (song in list) {
                val sObj = JSONObject().apply {
                    put("videoId", song.videoId)
                    put("title", song.title)
                    put("artist", song.artist)
                    putOpt("thumbnailUrl", song.thumbnailUrl)
                    putOpt("durationText", song.durationText)
                    putOpt("artistId", song.artistId)
                    putOpt("albumId", song.albumId)
                    putOpt("albumName", song.albumName)
                    put("isVideo", song.isVideo)
                }
                jsonArray.put(sObj)
            }
            prefs.edit().putString(KEY_SONGS, jsonArray.toString()).apply()
        }
    }
}
