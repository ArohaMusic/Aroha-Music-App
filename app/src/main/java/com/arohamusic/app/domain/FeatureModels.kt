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
        val existing = history.find { it.trackId == id && it.day == key } ?: ListenRecord(id, key)
        val totalMs = existing.milliseconds + ms.coerceAtLeast(0)
        val bucketBit = if (hour != null && (completions > 0 || (ms > 0 && skips == 0 && totalMs >= 30_000))) hourBucketBit(hour) else 0
        val updated = existing.copy(milliseconds = totalMs,
            plays = existing.plays + plays.coerceAtLeast(0), skips = existing.skips + skips.coerceAtLeast(0),
            completions = existing.completions + completions.coerceAtLeast(0),
            timeMask = existing.timeMask or bucketBit)
        return copy(history = (history.filterNot { it.trackId == id && it.day == key } + updated)
            .takeLast(20_000))
    }
}
/** Deterministic per-day personal mix weighted by likes, playlists, previews, time habits, and skips. */
fun dailyMix(candidates: List<Track>, library: LibraryState, features: FeatureState, day: LocalDate, hour: Int = 12): List<Track> {
    val taste = buildTasteProfile(library, features, day)
    val bucketBit = hourBucketBit(hour)
    val blocked = (library.savedTracks + candidates).filter { it.id in features.lessLikeIds }
    val pool = candidates.distinctBy { it.id }.filter { candidate ->
        candidate.id !in features.lessLikeIds && blocked.none { it.id != candidate.id && sameRecording(it, candidate) }
    }.map { track ->
        val records = taste.historyByTrack[track.id].orEmpty()
        val artists = track.artistKeys()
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
            java.util.Random((day.toEpochDay().toString() + track.id).hashCode().toLong()).nextDouble() * 4.0
        track to score
    }.toMutableList()

    val result = mutableListOf<Track>()
    val artistCounts = mutableMapOf<String, Int>()
    while (pool.isNotEmpty() && result.size < 30) {
        val last1 = result.lastOrNull()?.artistKeys().orEmpty()
        val last2 = result.getOrNull(result.size - 2)?.artistKeys().orEmpty()
        val best = pool.maxBy { (track, score) ->
            score - track.artistKeys().sumOf { artist ->
                (if (artist in last1) 12.0 else 0.0) + (if (artist in last2) 5.0 else 0.0) + (artistCounts[artist] ?: 0) * 2.5
            }
        }
        pool.removeAll { it == best || sameRecording(it.first, best.first) }
        result += best.first
        best.first.artistKeys().forEach { artistCounts[it] = (artistCounts[it] ?: 0) + 1 }
    }
    return result
}
