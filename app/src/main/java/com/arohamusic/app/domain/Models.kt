package com.arohamusic.app.domain

enum class Source { DIRECT, YOUTUBE, LOCAL }

@androidx.compose.runtime.Immutable
data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val artwork: String,
    val uri: String,
    val source: Source = Source.DIRECT,
    val mood: String = "",
    val durationSeconds: Long = 0,
    val album: String = "",
    val genre: String = "",
) {
    val canDownload: Boolean get() = source != Source.LOCAL
}

data class Playlist(val id: String, val name: String, val trackIds: List<String> = emptyList(),
    val description: String = "", val coverUri: String = "", val folder: String = "") {
    fun add(trackId: String) = if (trackId in trackIds) this else copy(trackIds = trackIds + trackId)
    fun remove(trackId: String) = copy(trackIds = trackIds - trackId)
}

data class LibraryState(
    val favorites: Set<String> = emptySet(),
    val playlists: List<Playlist> = emptyList(),
    val savedTracks: List<Track> = emptyList(),
    val recentIds: List<String> = emptyList(),
    val likedAt: Map<String, Long> = emptyMap(),
)

const val MAX_SAVED_TRACKS = 1_500

/** Hydrate existing records without losing richer credits or browse context on a later sparse result.
 * Bounds unreferenced cache entries while keeping every protected library/playlist/favorite track. */
fun rememberTrackMetadata(
    existing: List<Track>,
    incoming: List<Track>,
    protectedIds: Set<String> = emptySet(),
    maxEntries: Int = MAX_SAVED_TRACKS,
): List<Track> {
    if (incoming.isEmpty() && existing.size <= maxEntries) return existing
    val tracks = existing.associateByTo(linkedMapOf()) { it.id }
    var changed = false
    for (next in incoming) {
        val previous = tracks[next.id]
        val merged = if (previous == null) next else previous.copy(
            artist = next.artist.ifBlank { previous.artist }, artwork = next.artwork.ifBlank { previous.artwork },
            album = next.album.ifBlank { previous.album }, genre = next.genre.ifBlank { previous.genre },
            mood = next.mood.ifBlank { previous.mood },
            durationSeconds = next.durationSeconds.takeIf { it > 0 } ?: previous.durationSeconds,
        )
        if (merged != previous) {
            tracks[next.id] = merged
            changed = true
        }
    }
    if (!changed && tracks.size <= maxEntries) return existing
    if (tracks.size > maxEntries) {
        val incomingIds = incoming.mapTo(HashSet(incoming.size * 2)) { it.id }
        val iterator = tracks.entries.iterator()
        while (tracks.size > maxEntries && iterator.hasNext()) {
            val id = iterator.next().key
            if (id !in protectedIds && id !in incomingIds) iterator.remove()
        }
    }
    return tracks.values.toList()
}

fun LibraryState.protectedTrackIds(): Set<String> = buildSet {
    addAll(favorites)
    addAll(recentIds)
    for (playlist in playlists) addAll(playlist.trackIds)
}
