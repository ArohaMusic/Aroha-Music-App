package com.arohamusic.app.data

import com.arohamusic.app.data.youtube.ArtistNames
import com.arohamusic.app.data.youtube.YoutubeMusicRepository
import com.arohamusic.app.data.youtube.toLibraryTrack
import com.arohamusic.app.domain.*
import kotlinx.coroutines.*
import java.time.LocalDateTime

/** Keep provider similarity, expand via cohesive neighbors, and react to live session signals. */
class RecommendationEngine(private val youtube: YoutubeMusicRepository) {
    suspend fun next(
        seed: Track,
        library: LibraryState,
        features: FeatureState,
        excluded: Set<String> = emptySet(),
        sessionSkippedArtists: Set<String> = emptySet(),
        sessionPositiveArtists: Set<String> = emptySet(),
        variation: Int = 0,
    ): List<Track> {
        var providerError: Exception? = null
        val related = if (seed.source == Source.YOUTUBE) try {
            withTimeoutOrNull(3_000) { youtube.getRelatedSongs(seed.id).map { it.toLibraryTrack() } }.orEmpty()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { providerError = e; emptyList() } else emptyList()

        val now = LocalDateTime.now()
        val recent = features.history.filter {
            (it.plays > 0 || it.milliseconds >= 30_000) && it.day >= now.toLocalDate().minusDays(3).toString()
        }.map { it.trackId }.toSet()

        val sourceRanks = mutableMapOf<String, Int>()
        fun recordSource(tracks: List<Track>, offset: Int = 0) {
            tracks.forEachIndexed { idx, track ->
                val rank = idx + offset
                val prev = sourceRanks[track.id]
                if (prev == null || rank < prev) sourceRanks[track.id] = rank
            }
        }
        recordSource(related)

        val relatedIds = related.map { it.id }.toMutableSet()
        val similarArtists = related.take(16).flatMap { ArtistNames.fallback(it.artist) }.toMutableSet()
        val seedArtistsLower = ArtistNames.fallback(seed.artist).map { it.lowercase() }.toSet()
        val positiveLower = sessionPositiveArtists.map { it.lowercase() }.toSet()
        val similarLower = similarArtists.map { it.lowercase() }.toSet()

        // Keep library injections cohesive to the current seed vibe unless offline or radio is empty.
        val cohesiveSaved = if (seed.source != Source.YOUTUBE || related.isEmpty()) {
            library.savedTracks
        } else {
            library.savedTracks.filter { track ->
                track.id in relatedIds ||
                    (!seed.album.isBlank() && track.album.equals(seed.album, true)) ||
                    (!seed.genre.isBlank() && track.genre.equals(seed.genre, true)) ||
                    ArtistNames.fallback(track.artist).any { name ->
                        val lower = name.lowercase()
                        lower in seedArtistsLower || lower in similarLower || lower in positiveLower
                    }
            }
        }

        val candidates = (related + cohesiveSaved).toMutableList()
        suspend fun ranked() = withContext(Dispatchers.Default) {
            rankRecommendations(
                candidates, seed, library, features, now.toLocalDate(), now.hour,
                relatedIds = relatedIds,
                similarArtists = similarArtists,
                excludedIds = excluded,
                limit = 20,
                variation = variation,
                sourceRanks = sourceRanks,
                sessionSkippedArtists = sessionSkippedArtists,
                sessionPositiveArtists = sessionPositiveArtists,
            )
        }

        val initial = ranked()
        val fresh = initial.filter { it.id !in recent }
        // Eight diverse successors are already a useful runway. Don't hold them behind more
        // searches merely to fill all twenty slots; the queue refills below its low-water mark.
        if (seed.source != Source.YOUTUBE || (fresh.size >= 8 &&
                !needsRecommendationVariety(initial, limit = minOf(20, initial.size)))) {
            return initial
        }

        val skippedLower = sessionSkippedArtists.map { it.lowercase() }.toSet()
        val relatedArtistNames = runCatching {
            withTimeoutOrNull(1_200) { youtube.getRelatedArtistNames(seed.id) }.orEmpty()
        }.getOrDefault(emptyList())
        similarArtists += relatedArtistNames

        // Try a 1-hop automix from a fresh non-seed artist in related before falling back to search.
        val hopSeed = related.firstOrNull { track ->
            track.id !in excluded && track.id !in recent &&
                ArtistNames.fallback(track.artist).none {
                    val lower = it.lowercase()
                    lower in seedArtistsLower || lower in skippedLower
                }
        }
        if (hopSeed != null) {
            val hopTracks = runCatching {
                withTimeoutOrNull(2_000) { youtube.getRelatedSongs(hopSeed.id).map { it.toLibraryTrack() } }.orEmpty()
            }.getOrDefault(emptyList())
            if (hopTracks.isNotEmpty()) {
                recordSource(hopTracks, offset = 3)
                candidates += hopTracks
                relatedIds += hopTracks.map { it.id }
                similarArtists += hopTracks.take(12).flatMap { ArtistNames.fallback(it.artist) }
                val hopRanked = ranked()
                if (hopRanked.count { it.id !in recent } >= 16 && !needsRecommendationVariety(hopRanked)) {
                    return hopRanked
                }
            }
        }

        val artists = (relatedArtistNames + ArtistNames.fallback(seed.artist) + related.flatMap { ArtistNames.fallback(it.artist) })
            .distinctBy { it.lowercase() }
            .filterNot { it.lowercase() in skippedLower }
        val nonSeedArtists = artists.filterNot { it.lowercase() in seedArtistsLower }
        val region = features.discovery.countryOverride?.let { MusicRegion(it, CountrySource.MANUAL) } ?: MusicRegion(youtube.currentCountry)
        val queries = buildList {
            if (nonSeedArtists.isNotEmpty()) {
                val rotated = nonSeedArtists[(now.dayOfYear + variation) % nonSeedArtists.size]
                add("$rotated songs")
            }
            add("${seed.genre.ifBlank { regionalAlbumQuery(region) }} songs ${region.queryName}")
            add(homeQueries(region, "For you", now.toLocalDate()).let { if ((now.dayOfYear + variation) % 2 == 0) it.newReleases else it.trending })
            if (related.isEmpty()) artists.firstOrNull()?.let { add("$it songs") }
        }.distinct().take(3)

        withTimeoutOrNull(3_000) {
            for (query in queries) {
                try {
                    val pageTracks = youtube.searchPage(query, "Songs").tracks.map { it.toLibraryTrack() }
                    recordSource(pageTracks)
                    candidates += pageTracks
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { providerError = e }
                val batch = ranked()
                if (batch.count { it.id !in recent } >= 16 && !needsRecommendationVariety(batch)) return@withTimeoutOrNull batch
            }
            ranked()
        }?.takeIf { it.isNotEmpty() }?.let { return it }

        val result = ranked()
        if (result.isEmpty() && providerError != null) throw providerError
        return result
    }
}
