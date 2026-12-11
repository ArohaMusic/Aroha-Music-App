package com.arohamusic.app.domain

import java.util.Locale

internal data class TrackVibe(val genres: Set<String>, val moods: Set<String>)

/** Four day-part buckets for on-device listening habit matching. */
internal fun hourBucketBit(hour: Int): Int = when (Math.floorMod(hour, 24)) {
    in 5..10 -> 1 shl 0 // Morning
    in 11..16 -> 1 shl 1 // Midday
    in 17..21 -> 1 shl 2 // Evening
    else -> 1 shl 3 // Late night
}

internal fun timeOfDayFallbackMood(hour: Int): String = when (Math.floorMod(hour, 24)) {
    in 5..10 -> "feel good"
    in 11..16 -> "workout"
    in 17..21 -> "romance"
    else -> "sleep"
}

private val genreRules: List<Pair<Regex, String>> = listOf(
    Regex("\\b(lo[- ]?fi|chillhop|study beats)\\b") to "lofi",
    Regex("\\b(bollywood|filmi|hindi)\\b") to "bollywood",
    Regex("\\b(punjabi|bhangra)\\b") to "punjabi",
    Regex("\\b(k[- ]?pop|korean pop)\\b") to "k-pop",
    Regex("\\b(j[- ]?pop|city pop)\\b") to "j-pop",
    Regex("\\b(hip[- ]?hop|rap|trap|drill)\\b") to "hip-hop",
    Regex("\\b(phonk)\\b") to "phonk",
    Regex("\\b(synthwave|retrowave|vaporwave)\\b") to "electronic",
    Regex("\\b(edm|electronic|house|techno|trance|dubstep|dnb)\\b") to "electronic",
    Regex("\\b(indie|shoegaze|dream pop)\\b") to "indie",
    Regex("\\b(rock|metal|punk|grunge|alternative)\\b") to "rock",
    Regex("\\b(r&b|rnb|soul|neo[- ]?soul)\\b") to "r&b",
    Regex("\\b(jazz|blues|bossa)\\b") to "jazz",
    Regex("\\b(classical|orchestra|symphony|sonata|nocturne|piano solo)\\b") to "classical",
    Regex("\\b(ghazal|sufi|qawwali)\\b") to "sufi",
    Regex("\\b(devotional|bhajan|kirtan|mantra|worship|gospel)\\b") to "devotional",
    Regex("\\b(latin|reggaeton|salsa|bachata)\\b") to "latin",
)

private val moodRules: List<Pair<Regex, String>> = listOf(
    Regex("\\b(sleep|ambient|rain|calm|meditation|lullaby|asmr|brown noise)\\b") to "sleep",
    Regex("\\b(focus|study|instrumental|coding|concentration|deep work)\\b") to "focus",
    Regex("\\b(acoustic|unplugged|stripped|chill|relax|mellow|soft|breeze)\\b") to "relax",
    Regex("\\b(slowed|reverb|sad|heartbreak|lonely|broken|tears)\\b") to "melancholy",
    Regex("\\b(workout|gym|beast|phonk|running|cardio|pump|hype|motivation)\\b") to "workout",
    Regex("\\b(party|club|dance|dj|remix|mashup|banger)\\b") to "party",
    Regex("\\b(romantic|romance|love|ishq|pyaar|dil|mohabbat|valentine)\\b") to "romance",
    Regex("\\b(feel good|happy|sunshine|good vibes|morning|uplifting)\\b") to "feel good",
)

/**
 * Derive soft genre/mood tags from explicit metadata and high-confidence title/album cues.
 * Explicit tags always take precedence; inferred tags rescue blank provider metadata.
 */
internal fun Track.inferredVibe(): TrackVibe {
    val explicitGenre = genre.trim().lowercase(Locale.ROOT).takeIf { it.isNotBlank() }
    val explicitMood = mood.trim().lowercase(Locale.ROOT).takeIf { it.isNotBlank() }
    val text = "${title} ${album}".lowercase(Locale.ROOT)
    val genres = buildSet {
        if (explicitGenre != null) add(explicitGenre)
        else genreRules.forEach { (pattern, tag) -> if (pattern.containsMatchIn(text)) add(tag) }
    }
    val moods = buildSet {
        if (explicitMood != null) add(explicitMood)
        else moodRules.forEach { (pattern, tag) -> if (pattern.containsMatchIn(text)) add(tag) }
    }
    return TrackVibe(genres, moods)
}

/** Combine multiple credited artists without letting 3-artist collabs dominate solo tracks 3x. */
internal fun combineArtistScores(scores: List<Double>): Double {
    if (scores.isEmpty()) return 0.0
    if (scores.size == 1) return scores.first()
    val sorted = scores.sortedDescending()
    val primary = sorted.first()
    val secondary = sorted.drop(1).average()
    return primary + secondary * 0.35
}
