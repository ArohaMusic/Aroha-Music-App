package com.arohamusic.app.domain

import java.time.LocalDate
import java.util.Locale
import kotlin.math.ln
import kotlin.math.pow

private fun String.key() = trim().removeSuffix(" - Topic").lowercase(Locale.ROOT)
private val artistSeparator = Regex(",\\s*|\\s+(?:feat\\.?|ft\\.?|featuring)\\s+", RegexOption.IGNORE_CASE)
private val recordingPunctuation = Regex("[^\\p{L}\\p{N}]")
private val genericArtistKeys = setOf("unknown artist", "youtube music", "various artists")

internal fun Track.artistKeys() = artist.split(artistSeparator)
    .map { it.key() }.filter { it.isNotEmpty() && it !in genericArtistKeys }.toSet()

/** Upload labels are aliases; live/remix/acoustic version markers remain part of identity. */
internal fun Track.recordingKey(): String? {
    if (title.isBlank() || artist.isBlank() || artist.equals("Unknown artist", true)) return null
    fun clean(value: String) = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(recordingPunctuation, "")
    val names = artistKeys().sorted().joinToString("|") { clean(it) }
    return "${clean(lyricsTrackName(title, artist.removeSuffix(" - Topic")))}|$names"
}
internal fun sameRecording(first: Track, second: Track): Boolean = first.recordingKey()?.let { key ->
    key == second.recordingKey() && (first.durationSeconds <= 0 || second.durationSeconds <= 0 ||
        kotlin.math.abs(first.durationSeconds - second.durationSeconds) <= 5)
} == true

internal data class TasteProfile(
    val historyByTrack: Map<String, List<ListenRecord>>,
    val glimpseByTrack: Map<String, GlimpseSignal>,
    val dates: Map<String, LocalDate?>,
    val dateWeights: Map<String, Double>,
    val playlistTrackCounts: Map<String, Int>,
    val followedKeys: Set<String>,
    val artistAffinity: Map<String, Double>,
    val rawArtistEvidence: Map<String, Double>,
    val genreAffinity: Map<String, Double>,
    val moodAffinity: Map<String, Double>,
    val artistTimeHabits: Map<String, Int>,
    val trackTimeHabits: Map<String, Int>,
    val searchTerms: List<Pair<String, Double>>,
) {
    fun weight(record: ListenRecord): Double = dateWeights[record.day] ?: 0.0
}

internal fun buildTasteProfile(
    library: LibraryState,
    features: FeatureState,
    day: LocalDate = LocalDate.now(),
    nowEpochMs: Long = System.currentTimeMillis(),
): TasteProfile {
    val historyByTrack = features.history.groupBy { it.trackId }
    val glimpseByTrack = features.glimpseSignals.associateBy { it.track.id }
    val dates = features.history.map { it.day }.distinct().associateWith { runCatching { LocalDate.parse(it) }.getOrNull() }
    val dateWeights = dates.mapValues { (_, date) ->
        date?.let { .5.pow(java.time.temporal.ChronoUnit.DAYS.between(it, day).coerceAtLeast(0) / 30.0) } ?: 0.0
    }
    val playlistCounts = mutableMapOf<String, Int>()
    library.playlists.forEach { playlist ->
        playlist.trackIds.distinct().forEach { id ->
            if (id !in features.lessLikeIds) playlistCounts[id] = (playlistCounts[id] ?: 0) + 1
        }
    }
    val followedKeys = features.experience.followedArtists.map { it.key() }.filter { it.isNotEmpty() }.toSet()
    val rawArtist = mutableMapOf<String, Double>()
    val genreAffinity = mutableMapOf<String, Double>()
    val moodAffinity = mutableMapOf<String, Double>()
    val artistTimeHabits = mutableMapOf<String, Int>()
    val trackTimeHabits = mutableMapOf<String, Int>()

    val knownTracks = (library.savedTracks + features.glimpseSignals.map { it.track }).distinctBy { it.id }
    knownTracks.forEach { track ->
        val records = historyByTrack[track.id].orEmpty()
        val positiveMs = records.filter { it.hasPositiveListen() }.sumOf { it.milliseconds * (dateWeights[it.day] ?: 0.0) }
        val completions = records.sumOf { it.completions * (dateWeights[it.day] ?: 0.0) }
        val skips = records.sumOf { it.skips * (dateWeights[it.day] ?: 0.0) }
        val likedAtMs = library.likedAt[track.id]
        val likedFreshness = if (track.id in library.favorites && likedAtMs != null && likedAtMs > 0L) {
            val ageDays = ((nowEpochMs - likedAtMs).coerceAtLeast(0L) / 86_400_000.0)
            ((7.0 - ageDays) / 7.0).coerceIn(0.0, 1.0) * 1.5
        } else 0.0
        val playlistBoost = if ((playlistCounts[track.id] ?: 0) > 0) 2.0 else 0.0
        val bingeBoost = if (completions >= 2.0 && skips < 1.0) ln(1.0 + completions) * 0.8 else 0.0
        val fullAffinity = if (track.id in features.lessLikeIds) -3.5 else (if (track.id in library.favorites) 3.0 else 0.0) +
            likedFreshness + playlistBoost + ln(1.0 + positiveMs / 120_000.0) +
            completions.coerceAtMost(8.0) * 1.5 + bingeBoost - skips * 0.9

        val glimpse = glimpseByTrack[track.id]?.let { signal ->
            val ageDays = ((nowEpochMs - signal.updatedAt).coerceAtLeast(0L) / 86_400_000.0)
            val decay = .5.pow(ageDays / 14.0)
            decay * (ln(1.0 + signal.heardMs / 15_000.0) + signal.completions * 1.4 - signal.skips * 1.4) * 0.85
        } ?: 0.0

        val totalAffinity = fullAffinity + glimpse
        val keys = track.artistKeys()
        keys.forEach { rawArtist[it] = (rawArtist[it] ?: 0.0) + totalAffinity }

        val timeMask = records.filter { it.hasPositiveListen() }.fold(0) { mask, record -> mask or record.timeMask }
        if (timeMask != 0) {
            trackTimeHabits[track.id] = timeMask
            keys.forEach { artistTimeHabits[it] = (artistTimeHabits[it] ?: 0) or timeMask }
        }

        val vibe = track.inferredVibe()
        vibe.genres.forEach { genreAffinity.merge(it, totalAffinity, Double::plus) }
        vibe.moods.forEach { moodAffinity.merge(it, totalAffinity, Double::plus) }
    }

    // Smooth positive evidence logarithmically so obsessed artists beat 1-song flukes without
    // saturating immediately at two saved tracks.
    val artistAffinity = rawArtist.mapValues { (_, raw) ->
        if (raw > 0.0) ln(1.0 + raw) * 2.35 else raw
    }

    val searchTerms = features.discovery.recentSearches.take(6).mapIndexedNotNull { idx, q ->
        val cleaned = normalizedSearch(q)
        if (cleaned.length < 3) null else cleaned to (1.0 - idx * 0.1).coerceAtLeast(0.4)
    }

    return TasteProfile(
        historyByTrack = historyByTrack,
        glimpseByTrack = glimpseByTrack,
        dates = dates,
        dateWeights = dateWeights,
        playlistTrackCounts = playlistCounts,
        followedKeys = followedKeys,
        artistAffinity = artistAffinity,
        rawArtistEvidence = rawArtist,
        genreAffinity = genreAffinity,
        moodAffinity = moodAffinity,
        artistTimeHabits = artistTimeHabits,
        trackTimeHabits = trackTimeHabits,
        searchTerms = searchTerms,
    )
}

/** Provider similarity plus unified on-device taste, habits, and spacing diversity. */
fun rankRecommendations(
    candidates: List<Track>, seed: Track?, library: LibraryState, features: FeatureState,
    day: LocalDate = LocalDate.now(), hour: Int = 12, relatedIds: Set<String> = emptySet(),
    similarArtists: Set<String> = emptySet(), excludedIds: Set<String> = emptySet(), limit: Int = 20,
    previousIds: Set<String> = emptySet(), variation: Int = 0, forQuickPicks: Boolean = false,
    sourceRanks: Map<String, Int> = emptyMap(),
    sessionSkippedArtists: Set<String> = emptySet(),
    sessionPositiveArtists: Set<String> = emptySet(),
): List<Track> {
    val allTracks = library.savedTracks + features.glimpseSignals.map { it.track } + candidates + listOfNotNull(seed)
    val artistCache = mutableMapOf<String, Set<String>>()
    val artistKeys = allTracks.associate { it.id to artistCache.getOrPut(it.artist) { it.artistKeys() } }
    val recordingKeys = allTracks.associate { it.id to it.recordingKey() }
    fun same(first: Track, second: Track): Boolean = recordingKeys[first.id]?.let { key -> key == recordingKeys[second.id] &&
        (first.durationSeconds <= 0 || second.durationSeconds <= 0 || kotlin.math.abs(first.durationSeconds - second.durationSeconds) <= 5) } == true

    val nowMs = day.toEpochDay() * 86_400_000L + hour.coerceIn(0, 23) * 3_600_000L
    val taste = buildTasteProfile(library, features, day, nowMs)
    val seedArtists = seed?.let { artistKeys[it.id] }.orEmpty()
    val seedVibe = seed?.inferredVibe()
    val similar = similarArtists.map { it.key() }.toSet()
    val sessionSkipped = sessionSkippedArtists.map { it.key() }.toSet()
    val sessionPositive = sessionPositiveArtists.map { it.key() }.toSet()
    val recent = library.recentIds.take(12).toSet()
    val timeMood = timeOfDayFallbackMood(hour)
    val bucketBit = hourBucketBit(hour)
    val hasPersonalTaste = taste.artistAffinity.values.any { it > 0 } || taste.followedKeys.isNotEmpty()
    val excludedRecordings = allTracks.filter {
        it.id == seed?.id || it.id in excludedIds || it.id in features.lessLikeIds
    }.groupBy { recordingKeys[it.id] }

    val scored = candidates.distinctBy { it.id }.filter {
        it.id != seed?.id && it.id !in features.lessLikeIds && it.id !in excludedIds &&
            (it.durationSeconds == 0L || it.durationSeconds in 30..900) &&
            excludedRecordings[recordingKeys[it.id]].orEmpty().none { excluded -> same(it, excluded) }
    }.mapIndexed { index, track ->
        val artists = artistKeys.getValue(track.id)
        val records = taste.historyByTrack[track.id].orEmpty()
        val rankIndex = sourceRanks[track.id] ?: index
        val provider = if (track.id in relatedIds) (if (forQuickPicks) 4.5 else 12.0) / (1 + rankIndex * .07) else 2.0 / (1 + rankIndex * .05)
        val lastHeard = records.filter { it.plays > 0 || it.milliseconds >= 30_000 }.mapNotNull { taste.dates[it.day] }.maxOrNull()
        val daysSince = lastHeard?.let { java.time.temporal.ChronoUnit.DAYS.between(it, day) }
        val repetitionPenalty = (if (forQuickPicks) .35 else 1.0) * when (daysSince) { 0L -> 18.0; 1L -> 14.0; 2L -> 10.0; 3L -> 6.0; else -> 0.0 }
        // Seed a PRNG rather than comparing String.hashCode: adjacent dates need different ordering.
        val dailyVariety = java.util.Random(("${day.toEpochDay()}:${hour / 6}:$variation:${track.id}").hashCode().toLong())
            .let { it.nextLong(); it.nextDouble() } * 2.0

        val candidateVibe = track.inferredVibe()
        val seedGenreBonus = when {
            !seed?.genre.isNullOrBlank() && track.genre.key() == seed?.genre?.key() -> 3.0
            seedVibe != null && candidateVibe.genres.any { it in seedVibe.genres } -> 1.8
            else -> 0.0
        }
        val seedMoodBonus = when {
            !seed?.mood.isNullOrBlank() && track.mood.key() == seed?.mood?.key() -> 2.0
            seedVibe != null && candidateVibe.moods.any { it in seedVibe.moods } -> 1.2
            else -> 0.0
        }

        val combinedArtistAffinity = combineArtistScores(artists.map { taste.artistAffinity[it] ?: 0.0 })
            .coerceIn(-6.0, if (forQuickPicks) 11.0 else 8.5)
        val genreAff = candidateVibe.genres.maxOfOrNull { taste.genreAffinity[it] ?: 0.0 }?.coerceIn(-3.0, 3.0) ?: 0.0
        val moodAff = candidateVibe.moods.maxOfOrNull { taste.moodAffinity[it] ?: 0.0 }?.coerceIn(-2.0, 2.0) ?: 0.0

        val timeHabitBonus = when {
            ((taste.trackTimeHabits[track.id] ?: 0) and bucketBit) != 0 -> 2.0
            artists.any { ((taste.artistTimeHabits[it] ?: 0) and bucketBit) != 0 } -> 1.5
            else -> 0.0
        }
        val timeMoodBonus = when {
            track.mood.key() == timeMood -> if (forQuickPicks) .5 else 3.0
            timeMood in candidateVibe.moods -> if (forQuickPicks) .5 else 1.5
            else -> 0.0
        }

        val glimpseSignal = taste.glimpseByTrack[track.id]
        val hasFullListen = records.any(ListenRecord::hasPositiveListen)
        val glimpseBridge = when {
            glimpseSignal == null -> 0.0
            forQuickPicks && !hasFullListen && (glimpseSignal.heardMs >= 12_000 || glimpseSignal.completions > 0) -> 3.5
            glimpseSignal.skips > glimpseSignal.completions -> -3.0 * glimpseSignal.skips.coerceAtMost(3)
            else -> 0.0
        }

        val searchIntentBonus = if (forQuickPicks && track.id !in recent) {
            taste.searchTerms.maxOfOrNull { (term, w) ->
                if (searchMatchScore(term, track.title, track.artist) >= 60) 2.5 * w else 0.0
            } ?: 0.0
        } else 0.0

        val playlistInterest = if (forQuickPicks && (taste.playlistTrackCounts[track.id] ?: 0) > 0 && track.id !in recent) 1.5 else 0.0

        // Prevent unrelated saved library favorites from invading a focused song radio.
        val radioOffVibePenalty = if (seed != null && track.id !in relatedIds &&
            artists.none { it in seedArtists || it in similar || it in sessionPositive } &&
            (seed.album.isBlank() || track.album.key() != seed.album.key()) &&
            (seedVibe == null || candidateVibe.genres.none { it in seedVibe.genres })
        ) 4.5 else 0.0

        val quickPickUnfamiliarPenalty = if (forQuickPicks && hasPersonalTaste && track.id !in relatedIds &&
            artists.none { (taste.artistAffinity[it] ?: 0.0) > 0 || it in taste.followedKeys || it in similar } &&
            searchIntentBonus == 0.0 && playlistInterest == 0.0 && glimpseBridge <= 0.0
        ) 3.0 else 0.0

        val sessionBonus = (if (artists.any { it in sessionPositive }) 4.0 else 0.0) -
            (if (artists.any { it in sessionSkipped }) 12.0 else 0.0)

        val score = provider +
            (if (artists.any { it in seedArtists }) 5.0 else 0.0) +
            (if (artists.any { it in similar }) 3.0 else 0.0) +
            (if (artists.any { it in taste.followedKeys }) 4.0 else 0.0) +
            (if (!seed?.album.isNullOrBlank() && track.album.key() == seed?.album?.key()) 4.0 else 0.0) +
            seedGenreBonus + seedMoodBonus +
            combinedArtistAffinity + genreAff + moodAff +
            (if (track.id in library.favorites) 2.0 else 0.0) +
            playlistInterest + glimpseBridge + timeHabitBonus + timeMoodBonus + searchIntentBonus + sessionBonus -
            records.sumOf { it.skips * taste.weight(it) } * 2.0 -
            (if (track.id in recent) 3.0 else 0.0) +
            dailyVariety - repetitionPenalty - radioOffVibePenalty - quickPickUnfamiliarPenalty +
            (if (forQuickPicks) (ln(1 + records.filter { it.hasPositiveListen() }.sumOf { it.milliseconds * taste.weight(it) } / 120_000.0).coerceAtMost(3.0) +
                records.sumOf { it.completions * taste.weight(it) }.coerceAtMost(3.0) * 1.5) else 0.0) -
            (if (track.id in previousIds) 20.0 else 0.0)
        track to score
    }.toMutableList()

    val result = mutableListOf<Track>()
    val artistCounts = mutableMapOf<String, Int>()
    while (scored.isNotEmpty() && result.size < limit) {
        // Prefer at most four songs per credited artist and avoid back-to-back repeats of the same artist.
        val familiarCount = result.count { it.id in library.favorites || taste.historyByTrack[it.id].orEmpty().any(ListenRecord::hasPositiveListen) }
        val freshSupported = if (forQuickPicks && familiarCount >= (limit * .4).toInt().coerceAtLeast(1)) scored.filter { (track, _) ->
            track.id !in library.favorites && taste.historyByTrack[track.id].orEmpty().none(ListenRecord::hasPositiveListen) &&
                (track.id in relatedIds || artistKeys.getValue(track.id).any { (taste.artistAffinity[it] ?: 0.0) > 0 || it in taste.followedKeys || it in similar })
        } else emptyList()
        val pool = freshSupported.ifEmpty { scored }
        val diverse = pool.filter { (track, _) -> artistKeys.getValue(track.id).all { (artistCounts[it] ?: 0) < 4 } }
        val last1 = result.lastOrNull()?.let { artistKeys.getValue(it.id) }.orEmpty()
        val last2 = result.getOrNull(result.size - 2)?.let { artistKeys.getValue(it.id) }.orEmpty()
        val last3 = result.getOrNull(result.size - 3)?.let { artistKeys.getValue(it.id) }.orEmpty()
        val best = diverse.ifEmpty { pool }.maxBy { (track, score) ->
            val spacingPenalty = artistKeys.getValue(track.id).sumOf { artist ->
                (if (artist in last1) 14.0 else 0.0) +
                    (if (artist in last2) 7.0 else 0.0) +
                    (if (artist in last3) 3.0 else 0.0) +
                    (artistCounts[artist] ?: 0) * 3.0
            }
            score - spacingPenalty
        }
        scored.removeAll { it == best || same(it.first, best.first) }
        result += best.first
        artistKeys.getValue(best.first.id).forEach { artistCounts[it] = (artistCounts[it] ?: 0) + 1 }
    }
    return result
}

private fun historyWeight(record: ListenRecord, day: LocalDate): Double {
    val date = runCatching { LocalDate.parse(record.day) }.getOrNull() ?: return 0.0
    val age = java.time.temporal.ChronoUnit.DAYS.between(date, day).coerceAtLeast(0)
    return .5.pow(age / 30.0)
}

/** Choose retrieval seeds from evidence, independently of daily song rotation/repeat penalties. */
fun preferredArtists(library: LibraryState, features: FeatureState, day: LocalDate = LocalDate.now(), limit: Int = 3): List<String> {
    val history = features.history.groupBy { it.trackId }
    val glimpseByTrack = features.glimpseSignals.associateBy { it.track.id }
    val playlistIds = library.playlists.flatMap { it.trackIds }.toSet()
    val scores = mutableMapOf<String, Pair<String, Double>>()
    features.experience.followedArtists.sorted().forEach {
        val cleaned = it.trim().removeSuffix(" - Topic")
        if (cleaned.isNotBlank()) scores[cleaned.key()] = cleaned to 5.0
    }
    val allTracks = (library.savedTracks + features.glimpseSignals.map { it.track })
        .distinctBy { it.id }
        .filterNot { it.id in features.lessLikeIds }
    allTracks.forEach { track ->
        val records = history[track.id].orEmpty()
        val glimpse = glimpseByTrack[track.id]
        val glimpseEvidence = if (glimpse != null) {
            (ln(1 + glimpse.heardMs / 15_000.0) + glimpse.completions * 1.2 - glimpse.skips * 1.0) * 0.75
        } else 0.0
        val evidence = (if (track.id in library.favorites) 4.0 else 0.0) +
            (if (track.id in playlistIds) 1.5 else 0.0) +
            ln(1 + records.filter { it.hasPositiveListen() }.sumOf { it.milliseconds * historyWeight(it, day) } / 120_000.0) +
            records.sumOf { it.completions * historyWeight(it, day) }.coerceAtMost(8.0) * 1.5 -
            records.sumOf { it.skips * historyWeight(it, day) } +
            glimpseEvidence
        track.artist.split(artistSeparator).forEach { name ->
            val cleaned = name.trim().removeSuffix(" - Topic")
            if (cleaned.isNotBlank() && cleaned.key() !in genericArtistKeys) {
                val key = cleaned.key()
                scores[key] = cleaned to ((scores[key]?.second ?: 0.0) + evidence)
            }
        }
    }
    return scores.values.filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first }
}

/** Radios start from songs the listener actually kept, falling back to engaged Glimpses when library is new. */
fun quickPickSeeds(library: LibraryState, features: FeatureState): List<Track> {
    val history = features.history.groupBy { it.trackId }
    val recent = library.recentIds.withIndex().associate { it.value to it.index }
    val librarySeeds = library.savedTracks.filter { track ->
        track.source == Source.YOUTUBE && track.id !in features.lessLikeIds &&
            (track.id in library.favorites || history[track.id].orEmpty().any(ListenRecord::hasPositiveListen))
    }.sortedWith(compareBy<Track> { recent[it.id] ?: Int.MAX_VALUE }
        .thenByDescending { it.id in library.favorites }
        .thenByDescending { history[it.id].orEmpty().sumOf { record -> record.milliseconds } })
        .distinctBy { it.artistKeys() }.take(3)
    if (librarySeeds.size >= 3) return librarySeeds
    val seenArtists = librarySeeds.flatMap { it.artistKeys() }.toSet()
    val glimpseExtras = features.glimpseSignals
        .filter { it.track.source == Source.YOUTUBE && it.track.id !in features.lessLikeIds &&
            (it.heardMs >= 10_000 || it.completions > 0) && it.skips <= it.completions &&
            it.track.artistKeys().none { k -> k in seenArtists } }
        .sortedByDescending { it.completions * 3.0 + it.heardMs / 15_000.0 }
        .map { it.track }
        .distinctBy { it.artistKeys() }
    return (librarySeeds + glimpseExtras).distinctBy { it.id }.take(3)
}

/** A completed refresh shows another window of the most relevant candidates. */
fun rotateQuickPicks(candidates: List<Track>, revision: Int, limit: Int = 20): List<Track> {
    val pool = candidates.distinctBy { it.id }.take(40)
    if (pool.isEmpty()) return emptyList()
    val offset = ((revision.toLong() * 4) % pool.size).toInt()
    return (pool.drop(offset) + pool.take(offset)).take(limit)
}

/** Share the same diversity boundary between candidate acquisition and ranking. */
fun needsRecommendationVariety(candidates: List<Track>, limit: Int = 20): Boolean {
    val songs = candidates.distinctBy { it.id }
    if (songs.size < limit) return true
    val counts = songs.take(limit).flatMap { it.artistKeys() }.groupingBy { it }.eachCount()
    return counts.values.maxOrNull()?.let { it > limit / 2 } ?: true
}

fun positiveRecommendationTracks(library: LibraryState, features: FeatureState): List<Track> {
    val history = features.history.groupBy { it.trackId }
    val playlistIds = library.playlists.flatMap { it.trackIds }.toSet()
    return library.savedTracks.filter { it.id !in features.lessLikeIds &&
        (it.id in library.favorites || it.id in playlistIds || history[it.id].orEmpty().any(ListenRecord::hasPositiveListen)) }
}

fun rankQuickPicks(candidates: List<Track>, library: LibraryState, features: FeatureState,
    day: LocalDate = LocalDate.now(), hour: Int = 12, relatedIds: Set<String> = emptySet(),
    limit: Int = 20, previousIds: Set<String> = emptySet(), variation: Int = 0,
    similarArtists: Set<String> = emptySet(), sourceRanks: Map<String, Int> = emptyMap()): List<Track> =
    rankRecommendations(candidates, null, library, features, day, hour, relatedIds = relatedIds,
        similarArtists = similarArtists, limit = limit, previousIds = previousIds, variation = variation,
        forQuickPicks = true, sourceRanks = sourceRanks)

/** Key only meaningful taste changes; metadata/loading ticks cannot invalidate the home cache. */
fun recommendationTasteKey(library: LibraryState, features: FeatureState): String = buildString {
    append("taste-v4|")
    append(library.favorites.sorted().joinToString(",")); append('|')
    append(library.playlists.sortedBy { it.id }.joinToString(",") { "${it.id}:${it.trackIds.size}" }); append('|')
    append(features.lessLikeIds.sorted().joinToString(",")); append('|')
    append(features.experience.followedArtists.sorted().joinToString(",")); append('|')
    features.history.sortedWith(compareBy({ it.trackId }, { it.day })).forEach {
        append(it.trackId); append(':'); append(it.day); append(':'); append(it.milliseconds / 120_000)
        append(':'); append(it.hasPositiveListen()); append(':'); append(it.skips); append(':'); append(it.completions); append(';')
    }
    append('|')
    features.glimpseSignals.sortedBy { it.track.id }.forEach {
        append(it.track.id); append(':'); append(it.heardMs / 10_000); append(':'); append(it.completions); append(':'); append(it.skips); append(';')
    }
}.hashCode().toString()
