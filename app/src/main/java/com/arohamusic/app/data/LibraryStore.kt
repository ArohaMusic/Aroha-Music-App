package com.arohamusic.app.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.arohamusic.app.domain.*
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.shareIn
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.libraryDataStore by preferencesDataStore("aroha_library")

/** Atomic DataStore edits prevent lost updates when several screens change the library. */
class LibraryStore(private val context: Context) {
    private val key = stringPreferencesKey("library_v1")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var cache: Pair<String, LibraryState>? = null
    private fun decodeCached(raw: String?): LibraryState {
        if (raw == null) return LibraryState()
        val hit = cache
        if (hit != null && (raw === hit.first || raw == hit.first)) return hit.second
        return LibraryCodec.decode(raw).also { cache = raw to it }
    }
    val state = context.libraryDataStore.data.catch { if (it is IOException) emit(androidx.datastore.preferences.core.emptyPreferences()) else throw it }
        .map { decodeCached(it[key]) }.distinctUntilChanged().flowOn(Dispatchers.Default)
    val observed = state.shareIn(scope, SharingStarted.Eagerly, replay = 1)

    suspend fun update(transform: (LibraryState) -> LibraryState) = withContext(Dispatchers.IO) {
        context.libraryDataStore.edit {
            val previous = decodeCached(it[key])
            val next = transform(previous)
            if (next != previous) {
                val encoded = LibraryCodec.encode(next)
                cache = encoded to next
                it[key] = encoded
            }
        }
    }

}

object LibraryCodec {
    fun trackToJson(t: Track): JSONObject = JSONObject().apply {
        put("id", t.id); put("title", t.title); put("artist", t.artist)
        put("artwork", t.artwork); put("uri", t.uri); put("source", t.source.name)
        put("mood", t.mood); put("durationSeconds", t.durationSeconds)
        put("album", t.album); put("genre", t.genre)
    }

    fun trackFromJson(j: JSONObject): Track = Track(
        j.getString("id"), j.getString("title"), j.getString("artist"),
        j.getString("artwork"), j.getString("uri"), Source.valueOf(j.getString("source")),
        j.optString("mood", ""), j.optLong("durationSeconds", 0),
        j.optString("album", ""), j.optString("genre", ""),
    )

    fun libraryToJson(s: LibraryState): JSONObject = JSONObject().apply {
        put("favorites", JSONArray(s.favorites.toList()))
        put("recent", JSONArray(s.recentIds))
        put("likedAt", JSONObject(s.likedAt))
        val playlists = JSONArray()
        for (p in s.playlists) {
            playlists.put(JSONObject().put("id", p.id).put("name", p.name).put("tracks", JSONArray(p.trackIds))
                .put("description", p.description).put("coverUri", p.coverUri).put("folder", p.folder))
        }
        put("playlists", playlists)
        val tracks = JSONArray()
        for (t in s.savedTracks) tracks.put(trackToJson(t))
        put("tracks", tracks)
    }

    fun libraryFromJson(j: JSONObject): LibraryState {
        fun strings(a: JSONArray) = List(a.length()) { a.getString(it) }
        val playlists = j.optJSONArray("playlists") ?: JSONArray()
        val tracks = j.optJSONArray("tracks") ?: JSONArray()
        return LibraryState(
            strings(j.optJSONArray("favorites") ?: JSONArray()).toSet(),
            List(playlists.length()) { i -> playlists.getJSONObject(i).let { Playlist(it.getString("id"), it.getString("name"), strings(it.getJSONArray("tracks")), it.optString("description"), it.optString("coverUri"), it.optString("folder")) } },
            List(tracks.length()) { i -> trackFromJson(tracks.getJSONObject(i)) },
            strings(j.optJSONArray("recent") ?: JSONArray()),
            j.optJSONObject("likedAt")?.let { o -> o.keys().asSequence().associateWith { o.optLong(it).coerceAtLeast(0) } }.orEmpty(),
        )
    }

    fun decode(raw: String?): LibraryState {
        if (raw == null) return LibraryState()
        return libraryFromJson(JSONObject(raw))
    }

    fun encode(s: LibraryState): String = libraryToJson(s).toString()
}
