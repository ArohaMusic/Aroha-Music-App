package com.arohamusic.app.domain

import java.time.LocalDate

/** Limits apply to the provider's available audio, not a promised encoding bitrate. */
enum class AudioQuality(val label: String, val maxBitrate: Int) {
    HIGH("Highest available", 0), BALANCED("Balanced · up to 128 kbps", 128_000),
    DATA_SAVER("Data saver · up to 64 kbps", 64_000)
}
enum class VideoPlaybackMode(val label: String) {
    ALWAYS("Always play video"), FALLBACK("Video when audio is unavailable")
}
enum class VideoQuality(val label: String, val maxHeight: Int) {
    HIGHEST("Highest available", Int.MAX_VALUE), HD("720p", 720), SD("480p", 480), LOW("360p", 360)
}
data class ListeningPreferences(
    val rememberQueue: Boolean = true,
    val wifiQuality: AudioQuality = AudioQuality.HIGH,
    val mobileQuality: AudioQuality = AudioQuality.HIGH,
    val collectHistory: Boolean = true,
    val transitionMode: TransitionMode = TransitionMode.CROSSFADE,
    val crossfadeSeconds: Int = 5,
    val equalizer: EqualizerSettings = EqualizerSettings(),
    val librarySort: LibrarySort = LibrarySort.RECENT,
    val libraryFilter: LibraryFilter = LibraryFilter.ALL,
    val stopOnExit: Boolean = false,
    val analyticsEnabled: Boolean = true,
    val videoMode: VideoPlaybackMode = VideoPlaybackMode.FALLBACK,
    val videoQuality: VideoQuality = VideoQuality.HIGHEST,
    val glimpseQuality: GlimpseQuality = GlimpseQuality.AUTO,
    val showGlimpses: Boolean = true,
)
data class QueueSnapshot(
    val tracks: List<Track> = emptyList(), val index: Int = 0, val positionMs: Long = 0,
    val shuffle: Boolean = false, val repeat: Int = 0, val recommendationChain: Boolean = false,
) {
    fun sanitized(): QueueSnapshot = copy(index = index.coerceIn(0, (tracks.size - 1).coerceAtLeast(0)),
        positionMs = positionMs.coerceAtLeast(0), repeat = repeat.takeIf { it in 0..2 } ?: 0)
}
data class ListenRecord(val trackId: String, val day: String, val milliseconds: Long = 0,
    val plays: Int = 0, val skips: Int = 0, val completions: Int = 0, val timeMask: Int = 0) {
    /** Daily aggregates of repeated early skips are not evidence of a song the listener enjoyed. */
    fun hasPositiveListen(): Boolean = completions > 0 ||
        (milliseconds >= 30_000L * plays.coerceAtLeast(1) && (skips == 0 || plays > skips))
}
data class FeatureState(
    val preferences: ListeningPreferences = ListeningPreferences(),
    val queue: QueueSnapshot = QueueSnapshot(),
    val history: List<ListenRecord> = emptyList(), val lessLikeIds: Set<String> = emptySet(),
    val historyEpoch: Long = 0,
    val theme: ThemePreferences = ThemePreferences(),
    val discovery: DiscoveryPreferences = DiscoveryPreferences(),
    val profile: ListenerProfile = ListenerProfile(),
    val sleepTimer: SleepTimerSpec = SleepTimerSpec(),
    val experience: ExperiencePreferences = ExperiencePreferences(),
    val glimpseSignals: List<GlimpseSignal> = emptyList(),
) {
    fun record(id: String, day: LocalDate, ms: Long = 0, plays: Int = 0, skips: Int = 0, completions: Int = 0,
        hour: Int? = null): FeatureState {
        if (!preferences.analyticsEnabled || !preferences.collectHistory) return this
        val key = day.toString()
        val existingIndex = history.indexOfFirst { it.trackId == id && it.day == key }
        val existing = if (existingIndex >= 0) history[existingIndex] else ListenRecord(id, key)
        val totalMs = existing.milliseconds + ms.coerceAtLeast(0)
        val bucketBit = if (hour != null && (completions > 0 || (ms > 0 && skips == 0 && totalMs >= 30_000))) hourBucketBit(hour) else 0
        val updated = existing.copy(milliseconds = totalMs,
            plays = existing.plays + plays.coerceAtLeast(0), skips = existing.skips + skips.coerceAtLeast(0),
            completions = existing.completions + completions.coerceAtLeast(0),
            timeMask = existing.timeMask or bucketBit)
        val cap = 20_000
        val next = ArrayList<ListenRecord>(minOf(history.size + if (existingIndex >= 0) 0 else 1, cap))
        val drop = (history.size + (if (existingIndex >= 0) 0 else 1) - cap).coerceAtLeast(0)
        for (i in 0 until history.size) {
            if (i == existingIndex) continue
            if (i >= drop || (existingIndex in 0 until drop && i == drop)) {
                // Keep exact relative order matching filterNot + append + takeLast(20_000)
                if (next.size < cap - 1) next.add(history[i])
            }
        }
        next.add(updated)
        return copy(history = next)
    }
}
/** Deterministic per-day personal mix weighted by likes, playlists, previews, time habits, and skips. */
fun dailyMix(candidates: List<Track>, library: LibraryState, features: FeatureState, day: LocalDate, hour: Int = 12): List<Track> {
    val taste = buildTasteProfile(library, features, day)
    val bucketBit = hourBucketBit(hour)
    val artistCache = mutableMapOf<String, Set<String>>()
    fun keysOf(track: Track) = artistCache.getOrPut(track.artist) { track.artistKeys() }
    val recordingCache = mutableMapOf<String, String?>()
    fun recOf(track: Track) = recordingCache.getOrPut(track.id) { track.recordingKey() }
    fun samePrecomputed(first: Track, second: Track): Boolean {
        val key = recOf(first) ?: return false
        return key == recOf(second) && (first.durationSeconds <= 0 || second.durationSeconds <= 0 ||
            kotlin.math.abs(first.durationSeconds - second.durationSeconds) <= 5)
    }
    val blockedByRec = (library.savedTracks + candidates).filter { it.id in features.lessLikeIds }
        .groupBy { recOf(it) }
    val dayEpochStr = day.toEpochDay().toString()
    val pool = candidates.distinctBy { it.id }.filter { candidate ->
        candidate.id !in features.lessLikeIds &&
            blockedByRec[recOf(candidate)].orEmpty().none { it.id != candidate.id && samePrecomputed(it, candidate) }
    }.map { track ->
        val records = taste.historyByTrack[track.id].orEmpty()
        val artists = keysOf(track)
        val artistScore = combineArtistScores(artists.map { taste.artistAffinity[it] ?: 0.0 }).coerceIn(-6.0, 12.0)
        val vibe = track.inferredVibe()
        val genreScore = vibe.genres.maxOfOrNull { taste.genreAffinity[it] ?: 0.0 }?.coerceIn(-2.0, 3.0) ?: 0.0
        val habitScore = if (((taste.trackTimeHabits[track.id] ?: 0) and bucketBit) != 0) 2.0
            else if (artists.any { ((taste.artistTimeHabits[it] ?: 0) and bucketBit) != 0 }) 1.2 else 0.0
        val glimpseBonus = taste.glimpseByTrack[track.id]?.let {
            if (it.completions > 0 || it.heardMs >= 15_000) 2.5 else if (it.skips > it.completions) -3.0 else 0.0
        } ?: 0.0
        val score = (if (track.id in library.favorites) 5.0 else 0.0) +
            (if ((taste.playlistTrackCounts[track.id] ?: 0) > 0) 2.0 else 0.0) +
            (if (artists.any { it in taste.followedKeys }) 3.5 else 0.0) +
            artistScore + genreScore + habitScore + glimpseBonus +
            records.sumOf { it.milliseconds } / 600_000.0 +
            records.sumOf { it.completions }.coerceAtMost(8) * 1.2 -
            records.sumOf { it.skips } * 2.0 +
            java.util.Random((dayEpochStr + track.id).hashCode().toLong()).nextDouble() * 4.0
        Triple(track, score, artists)
    }.toMutableList()

    val result = mutableListOf<Track>()
    val artistCounts = mutableMapOf<String, Int>()
    var last1: Set<String> = emptySet()
    var last2: Set<String> = emptySet()
    while (pool.isNotEmpty() && result.size < 30) {
        var bestIdx = 0
        var bestAdjusted = Double.NEGATIVE_INFINITY
        for (i in 0 until pool.size) {
            val (_, score, artists) = pool[i]
            var penalty = 0.0
            for (artist in artists) {
                if (artist in last1) penalty += 12.0
                if (artist in last2) penalty += 5.0
                penalty += (artistCounts[artist] ?: 0) * 2.5
            }
            val adjusted = score - penalty
            if (adjusted > bestAdjusted) {
                bestAdjusted = adjusted
                bestIdx = i
            }
        }
        val (bestTrack, _, bestArtists) = pool.removeAt(bestIdx)
        val bestRec = recOf(bestTrack)
        if (bestRec != null) {
            pool.removeAll { (candidate, _, _) -> recOf(candidate) == bestRec && samePrecomputed(candidate, bestTrack) }
        }
        result += bestTrack
        last2 = last1
        last1 = bestArtists
        for (artist in bestArtists) artistCounts[artist] = (artistCounts[artist] ?: 0) + 1
    }
    return result
}
