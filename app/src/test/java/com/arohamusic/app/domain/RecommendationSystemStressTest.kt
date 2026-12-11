package com.arohamusic.app.domain

import com.arohamusic.app.data.FeatureCodec
import com.arohamusic.app.data.RecommendationEngine
import com.arohamusic.app.data.youtube.CollectionKind
import com.arohamusic.app.data.youtube.ExtractionEngine
import com.arohamusic.app.data.youtube.YoutubeMusicRepository
import com.arohamusic.app.data.youtube.BrowseCollection
import com.arohamusic.app.data.youtube.Track as YtTrack
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class RecommendationSystemStressTest {
    private val day = LocalDate.of(2026, 12, 8)
    private val nowMs = day.toEpochDay() * 86_400_000L + 12 * 3_600_000L
    private fun song(id: String, artist: String = "Artist $id", title: String = "Song $id", genre: String = "", mood: String = "") =
        Track(id, title, artist, "", id, Source.YOUTUBE, mood = mood, durationSeconds = 190, genre = genre)

    @Test
    fun glimpseEngagementFeedsQuickPicksSeedsAndPreferredArtistsWhileEarlySwipesCoolDown() {
        val lovedClip = song("glimpseLove0", "Nova Echo")
        val skippedClip = song("glimpseSkip0", "Skip Band")
        val candidateLoved = song("candLove0000", "Nova Echo")
        val candidateSkipped = song("candSkip0000", "Skip Band")
        val neutral = (1..8).map { song("neut%07d".format(it), "Other $it") }

        val features = FeatureState(glimpseSignals = listOf(
            GlimpseSignal(lovedClip, heardMs = 26_000, completions = 2, skips = 0, updatedAt = nowMs),
            GlimpseSignal(skippedClip, heardMs = 2_000, completions = 0, skips = 4, updatedAt = nowMs),
        ))
        val seeds = quickPickSeeds(LibraryState(), features)
        assertEquals(listOf(lovedClip.id), seeds.map { it.id })
        assertTrue(preferredArtists(LibraryState(), features, day).contains("Nova Echo"))
        assertFalse(preferredArtists(LibraryState(), features, day).contains("Skip Band"))

        val quick = rankQuickPicks(neutral + candidateSkipped + candidateLoved, LibraryState(), features, day)
        assertEquals(candidateLoved.id, quick.first().id)
        assertTrue(quick.indexOfFirst { it.id == candidateLoved.id } < quick.indexOfFirst { it.id == candidateSkipped.id })
    }

    @Test
    fun playlistCurationAndSearchIntentInfluenceDiscoveryWithoutLikes() {
        val curated = song("curated00001", "Indie Dreamers")
        val match = song("matchIndie01", "Indie Dreamers")
        val searchMatch = song("searchMatch1", "Midnight Poets", "Velvet Horizon")
        val fillers = (1..10).map { song("fill%08d".format(it), "Filler $it") }
        val library = LibraryState(
            savedTracks = listOf(curated),
            playlists = listOf(Playlist("pl1", "Late Drive", listOf(curated.id))),
        )
        val features = FeatureState(discovery = DiscoveryPreferences(recentSearches = listOf("Velvet Horizon")))
        assertTrue(preferredArtists(library, features, day).contains("Indie Dreamers"))

        val ranked = rankQuickPicks(fillers + searchMatch + match, library, features, day)
        val topThree = ranked.take(3).map { it.id }
        assertTrue(match.id in topThree)
        assertTrue(searchMatch.id in topThree)
    }

    @Test
    fun timeOfDayHabitBucketsAndVibeInferenceReshapeMorningVsNightRecommendations() {
        val nightTrack = song("night0000001", "Moonlight", "Late Night Lo-fi Study Beats")
        val morningTrack = song("morn00000001", "Sunrise", "Happy Feel Good Morning Acoustic")
        val library = LibraryState(savedTracks = listOf(nightTrack, morningTrack), favorites = setOf(nightTrack.id, morningTrack.id))
        val features = FeatureState()
            .record(morningTrack.id, day.minusDays(5), ms = 180_000, plays = 1, completions = 1, hour = 8)
            .record(nightTrack.id, day.minusDays(5), ms = 180_000, plays = 1, completions = 1, hour = 23)

        val morningCandidate = song("candMorn0001", "Morning Star", "Feel Good Sunshine")
        val nightCandidate = song("candNight001", "Sleepy Rain", "Lo-fi Rain Beats")

        val morningRanked = rankRecommendations(listOf(nightCandidate, morningCandidate), null, library, features, day, hour = 8)
        val nightRanked = rankRecommendations(listOf(morningCandidate, nightCandidate), null, library, features, day, hour = 23)
        assertEquals(morningCandidate.id, morningRanked.first().id)
        assertEquals(nightCandidate.id, nightRanked.first().id)

        val encoded = FeatureCodec.encode(features)
        val decoded = FeatureCodec.decode(encoded)
        assertEquals(features, decoded)
        assertTrue((decoded.history.first().timeMask) != 0)
    }

    @Test
    fun consecutiveSameArtistIsSpacedAndCollabsDoNotOverwhelmSoloFavorites() {
        val solo = song("soloFav00001", "Solo Star")
        val collab = song("collab000001", "Collab A, Collab B, Collab C")
        val library = LibraryState(
            savedTracks = listOf(
                solo,
                song("s2", "Solo Star"),
                song("s3", "Solo Star"),
                song("c1", "Collab A"),
                song("c2", "Collab B"),
                song("c3", "Collab C"),
            ),
            favorites = setOf(solo.id, "s2", "s3", "c1", "c2", "c3"),
        )
        val features = FeatureState(history = listOf(
            ListenRecord(solo.id, day.minusDays(4).toString(), 600_000, 3, completions = 3),
        ))
        val pool = (1..4).map { song("soloCand%04d".format(it), "Solo Star") } +
            (1..6).map { song("altCand%05d".format(it), "Alt Artist $it") } +
            listOf(collab)

        val ranked = rankRecommendations(pool, null, library, features, day, limit = 10)
        for (i in 0 until ranked.size - 1) {
            assertNotEquals("Same artist should not appear back-to-back at index $i",
                ranked[i].artistKeys(), ranked[i + 1].artistKeys())
        }
        assertEquals("Solo Star", ranked.first().artist)
    }

    @Test
    fun speedDialBlocksDislikedEarlySkipsAndEnforcesArtistVarietyAndTimeHabits() {
        val disliked = song("disliked0001", "Disliked Artist")
        val earlySkip = song("skipped00001", "Early Skip")
        val sameArtistA = song("sameA0000001", "Repeat Singer")
        val sameArtistB = song("sameB0000002", "Repeat Singer")
        val nightFav = song("nightFav0001", "Night Owl")
        val dayFav = song("dayFav000001", "Day Runner")

        val library = LibraryState(
            savedTracks = listOf(disliked, earlySkip, sameArtistA, sameArtistB, nightFav, dayFav),
            favorites = setOf(disliked.id, sameArtistA.id, sameArtistB.id, nightFav.id, dayFav.id),
            recentIds = listOf(disliked.id, earlySkip.id, sameArtistA.id, sameArtistB.id),
        )
        val features = FeatureState(lessLikeIds = setOf(disliked.id))
            .record(earlySkip.id, day, ms = 4_000, plays = 1, skips = 1, hour = 12)
            .record(nightFav.id, day.minusDays(1), ms = 240_000, plays = 1, completions = 1, hour = 23)
            .record(dayFav.id, day.minusDays(1), ms = 240_000, plays = 1, completions = 1, hour = 14)

        val nightDial = homeSpeedDial(library, emptySet(), emptyList(), limit = 6, features = features, hour = 23, day = day)
        val ids = nightDial.map { it.tracks.first().id }
        assertFalse(disliked.id in ids)
        assertFalse(earlySkip.id in ids)
        // Repeat Singer only gets 1 slot ahead of distinct artists Night Owl & Day Runner.
        val topThreeArtists = nightDial.take(3).map { it.tracks.first().artist }.distinct()
        assertEquals(3, topThreeArtists.size)
        assertTrue(ids.indexOf(nightFav.id) < ids.indexOf(dayFav.id))
    }

    @Test
    fun radioOneHopExpansionAndSessionSteeringReactWithoutOffVibeHijacks() = runBlocking {
        val seed = YtTrack("seedTrack01", "Seed", "Rock Band", "", 200)
        val hopTrack = YtTrack("hopTrack001", "Hop", "Alt Rock", "", 210)
        val unrelatedPop = song("popFav00001", "Pop Diva", "Dance Anthem", genre = "Pop")
        val yesterdaySeedTracks = (1..20).map { YtTrack("old%08d".format(it), "Old $it", "Rock Band", "", 200) }
        val hopRelated = (1..20).map { YtTrack("hop%08d".format(it), "Cohesive $it", "Cohesive ${it % 6}", "", 200) }

        val engine = object : ExtractionEngine {
            val queries = mutableListOf<String>()
            override fun relatedSongs(trackId: String): List<YtTrack> = when (trackId) {
                seed.id -> yesterdaySeedTracks + hopTrack
                hopTrack.id -> hopRelated
                else -> emptyList()
            }
            override fun searchSongs(query: String): List<YtTrack> { queries += query; return emptyList() }
            override fun searchCollections(query: String, kind: CollectionKind) = emptyList<BrowseCollection>()
            override fun collectionTracks(url: String) = emptyList<YtTrack>()
            override fun audioStreamUrl(trackId: String): String = error("unused")
        }
        val repo = YoutubeMusicRepository(engine)
        val yesterday = day.minusDays(1).toString()
        val library = LibraryState(
            savedTracks = listOf(unrelatedPop) + yesterdaySeedTracks.map { YtTrack(it.id, it.title, it.artist, "", it.durationSeconds).let { t -> song(t.id, t.artist, t.title) } },
            favorites = setOf(unrelatedPop.id),
        )
        val features = FeatureState(history = yesterdaySeedTracks.map { ListenRecord(it.id, yesterday, 180_000, 1, completions = 1) })
        val nextBatch = RecommendationEngine(repo).next(
            song(seed.id, seed.artist, seed.title),
            library,
            features,
            sessionSkippedArtists = setOf("cohesive 0"),
            sessionPositiveArtists = setOf("cohesive 1"),
        )
        assertEquals(20, nextBatch.size)
        // Unrelated pop favorite stays out of cohesive rock radio.
        assertFalse(nextBatch.any { it.id == unrelatedPop.id })
        // 1-hop automix fulfilled 16+ fresh diverse tracks without hitting generic search queries.
        assertTrue(engine.queries.isEmpty())
        assertTrue(nextBatch.take(3).any { it.artist == "Cohesive 1" })
        assertTrue(nextBatch.take(5).none { it.artist == "Cohesive 0" })
    }

    @Test
    fun glimpseCooldownSuppressesRecentlyWatchedClipsAndSpacesArtists() {
        val watched = song("watched0001", "Artist A")
        val freshA = song("freshA00001", "Artist A")
        val freshA2 = song("freshA00002", "Artist A")
        val freshB = song("freshB00001", "Artist B")
        val state = FeatureState(glimpseSignals = listOf(
            GlimpseSignal(watched, heardMs = 24_000, completions = 1, skips = 0, updatedAt = nowMs - 30 * 60_000L),
        ))
        val ranked = rankGlimpses(listOf(watched, freshA, freshA2, freshB), LibraryState(), state, now = nowMs, limit = 4)
        // Watched clip drops behind fresh clips within 2h cooldown.
        assertTrue(ranked.indexOfFirst { it.id == watched.id } > ranked.indexOfFirst { it.id == freshA.id })
        // First two items should not repeat Artist A consecutively.
        assertNotEquals(ranked[0].artistKeys(), ranked[1].artistKeys())
    }
}
