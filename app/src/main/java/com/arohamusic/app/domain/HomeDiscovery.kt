package com.arohamusic.app.domain

import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.ln

enum class HomeDestination(val label: String) {
    RELEASES("New releases"), CHARTS("Charts"), PODCASTS("Podcasts"), VIDEOS("Music videos")
}

/** Shortcuts use only playable library entries and real discovery results, never placeholder media. */
data class SpeedDialEntry(val key: String, val title: String, val subtitle: String, val artwork: String,
    val tracks: List<Track>, val playlist: Boolean = false)

fun homeSpeedDial(
    library: LibraryState,
    pinned: Set<String>,
    candidates: List<Track>,
    limit: Int = 24,
    previousOrder: List<String> = emptyList(),
    features: FeatureState = FeatureState(),
    hour: Int = LocalDateTime.now().hour,
    day: LocalDate = LocalDate.now(),
): List<SpeedDialEntry> {
    val capacity = limit.coerceIn(0, 30)
    if (capacity == 0) return emptyList()

    val metadata = (features.glimpseSignals.map { it.track } + candidates + library.savedTracks).associateBy { it.id }
    val artistCache = mutableMapOf<String, Set<String>>()
    fun keysOf(track: Track) = artistCache.getOrPut(track.artist) { track.artistKeys() }
    val recordingCache = mutableMapOf<String, String?>()
    fun recOf(track: Track) = recordingCache.getOrPut(track.id) { track.recordingKey() }
    fun samePrecomputed(first: Track, second: Track): Boolean {
        val key = recOf(first) ?: return false
        return key == recOf(second) && (first.durationSeconds <= 0 || second.durationSeconds <= 0 ||
            kotlin.math.abs(first.durationSeconds - second.durationSeconds) <= 5)
    }
    val blocked = features.lessLikeIds
    val blockedByRec = metadata.values.filter { it.id in blocked }.groupBy { recOf(it) }

    fun isBlocked(track: Track): Boolean = track.id in blocked ||
        blockedByRec[recOf(track)].orEmpty().any { it.id != track.id && samePrecomputed(it, track) }

    val playlists = library.playlists.filter { it.id in pinned }.mapNotNull { playlist ->
        val allTracks = playlist.trackIds.distinct().mapNotNull(metadata::get)
        val playable = allTracks.filterNot(::isBlocked).ifEmpty { allTracks }
        playable.firstOrNull()?.let { first ->
            SpeedDialEntry("playlist:${playlist.id}", playlist.name, "Playlist",
                playlist.coverUri.ifBlank { first.artwork }, playable, playlist = true)
        }
    }.take(4)

    val historyByTrack = features.history.groupBy { it.trackId }
    val recentOrder = library.recentIds.withIndex().associate { it.value to it.index }
    val bucketBit = hourBucketBit(hour)
    val taste = buildTasteProfile(library, features, day)
    val playlistTrackIds = library.playlists.flatMap { it.trackIds }.toSet()

    // Exclude songs whose only recorded plays were early skips; keep untried recents when analytics are off.
    val validRecentIds = library.recentIds.filter { id ->
        val track = metadata[id] ?: return@filter false
        if (isBlocked(track)) return@filter false
        val records = historyByTrack[id].orEmpty()
        id in library.favorites || records.isEmpty() || records.any(ListenRecord::hasPositiveListen)
    }

    val personalIds = (validRecentIds + library.favorites + playlistTrackIds +
        features.glimpseSignals.filter { it.completions > 0 || it.heardMs >= 15_000 }.map { it.track.id })
        .distinct()
        .filter { id -> metadata[id]?.let { !isBlocked(it) } == true }

    // Preserve deterministic personal priority when library is tiny, while elevating
    // genuine favorites, frequent listens, and current time-of-day habits when rich history exists.
    val rankedPersonal = personalIds.mapNotNull(metadata::get).sortedByDescending { track ->
        val records = historyByTrack[track.id].orEmpty()
        val recentIdx = recentOrder[track.id]
        val recencyScore = recentIdx?.let { (20 - it).coerceAtLeast(1) * 0.6 } ?: 0.0
        val favScore = if (track.id in library.favorites) 5.0 else 0.0
        val listenScore = ln(1.0 + records.filter { it.hasPositiveListen() }.sumOf { it.milliseconds } / 120_000.0) * 1.4 +
            records.sumOf { it.completions }.coerceAtMost(8) * 1.2 -
            records.sumOf { it.skips } * 2.5
        val timeHabitScore = if (((taste.trackTimeHabits[track.id] ?: 0) and bucketBit) != 0) 3.5 else 0.0
        val playlistScore = if (track.id in playlistTrackIds) 1.5 else 0.0
        recencyScore + favScore + listenScore + timeHabitScore + playlistScore
    }

    val candidateTracks = candidates.filterNot(::isBlocked)
    val orderedPool = (rankedPersonal + candidateTracks).distinctBy { it.id }

    // Deduplicate same recordings and prefer 1 song per artist first so all Speed Dial tiles stay varied.
    val chosenSongs = mutableListOf<Track>()
    val remaining = orderedPool.toMutableList()
    val artistCounts = mutableMapOf<String, Int>()
    while (remaining.isNotEmpty() && chosenSongs.size < capacity * 2) {
        val nextIndex = remaining.indexOfFirst { track ->
            keysOf(track).none { (artistCounts[it] ?: 0) > 0 }
        }.takeIf { it >= 0 } ?: 0
        val next = remaining.removeAt(nextIndex)
        val nextRec = recOf(next)
        if (nextRec != null) remaining.removeAll { recOf(it) == nextRec && samePrecomputed(it, next) }
        chosenSongs += next
        keysOf(next).forEach { artistCounts[it] = (artistCounts[it] ?: 0) + 1 }
    }

    val songEntries = chosenSongs.map { SpeedDialEntry("song:${it.id}", it.title, it.artist, it.artwork, listOf(it)) }
    val positions = previousOrder.withIndex().associate { it.value to it.index }
    val stableSongs = if (positions.isEmpty()) songEntries else songEntries.sortedBy { positions[it.key] ?: Int.MAX_VALUE }
    return (playlists + stableSongs).take(capacity)
}
