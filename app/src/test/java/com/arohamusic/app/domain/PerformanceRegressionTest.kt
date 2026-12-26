package com.arohamusic.app.domain

import com.arohamusic.app.data.FeatureCodec
import com.arohamusic.app.data.LyricsHttp
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class PerformanceRegressionTest {
    private fun track(id: String, title: String = "Song $id", artist: String = "Artist $id", duration: Long = 180, album: String = "") =
        Track(id, title, artist, "https://lh3.googleusercontent.com/$id=w544-h544", id, Source.YOUTUBE, durationSeconds = duration, album = album)

    @Test fun rememberTrackMetadataCapsUnreferencedTracksAndKeepsProtectedIds() {
        val protected = (0 until 20).map { track("fav$it") }
        val older = (0 until 60).map { track("old$it") }
        val incoming = (0 until 40).map { track("new$it") }
        val result = rememberTrackMetadata(
            existing = protected + older,
            incoming = incoming,
            protectedIds = protected.map { it.id }.toSet(),
            maxEntries = 70,
        )
        assertEquals(70, result.size)
        val ids = result.map { it.id }.toSet()
        assertTrue(protected.all { it.id in ids })
        assertTrue(incoming.all { it.id in ids })
        assertTrue("Expected oldest unreferenced entries to be evicted", "old0" !in ids)
    }

    @Test fun rememberTrackMetadataReturnsSameInstanceWhenUnchanged() {
        val existing = listOf(track("a"), track("b"))
        val sparseIncoming = listOf(Track("a", "Song a", "", "", "a", Source.YOUTUBE, durationSeconds = 0))
        val result = rememberTrackMetadata(existing, sparseIncoming)
        assertSame(existing, result)
    }

    @Test fun featureRecordPreservesExactCapAndUpdatesExistingInPlace() {
        val day = LocalDate.of(2026, 12, 26)
        val initial = (0 until 20_000).map { ListenRecord("t$it", day.toString(), milliseconds = 1_000L, plays = 1) }
        val state = FeatureState(history = initial)
        val updatedExisting = state.record("t50", day, ms = 5_000L, plays = 1)
        assertEquals(20_000, updatedExisting.history.size)
        assertEquals("t50", updatedExisting.history.last().trackId)
        assertEquals(6_000L, updatedExisting.history.last().milliseconds)
        assertEquals(2, updatedExisting.history.last().plays)

        val appended = state.record("brandNew", day, ms = 2_000L, plays = 1)
        assertEquals(20_000, appended.history.size)
        assertEquals("brandNew", appended.history.last().trackId)
        assertEquals("t1", appended.history.first().trackId)
    }

    @Test fun featureCodecDirectJsonHelpersRoundTripQueueAndGlimpses() {
        val t1 = track("abcdefghijk", album = "Album A", duration = 200)
        val t2 = track("lmnopqrstuv", album = "Album B", duration = 215)
        val state = FeatureState(
            queue = QueueSnapshot(listOf(t1, t2), index = 1, positionMs = 34_567L, recommendationChain = true),
            glimpseSignals = listOf(GlimpseSignal(t1, heardMs = 22_000L, completions = 1, skips = 0, updatedAt = 999_999L)),
            history = listOf(ListenRecord(t1.id, "2026-12-26", 120_000L, plays = 1, completions = 1, timeMask = 4)),
        )
        val encoded = FeatureCodec.encode(state)
        assertEquals(state, FeatureCodec.decode(encoded))
    }

    @Test fun lyricsHttpSharesOneOkHttpClientAcrossProviders() {
        val field = LyricsHttp::class.java.getDeclaredField("client").apply { isAccessible = true }
        val clients = List(5) { field.get(LyricsHttp()) }
        assertEquals(1, clients.map { System.identityHashCode(it) }.distinct().size)
    }

    @Test fun dailyMixAndSpeedDialDeduplicateSameRecordingsAndRespectBlocked() {
        val original = track("id1", title = "Night Drive", artist = "Luna", duration = 200)
        val dupUpload = track("id2", title = "Night Drive (Official Audio)", artist = "Luna - Topic", duration = 202)
        val blocked = track("id3", title = "Skip Me", artist = "Other", duration = 190)
        val blockedAlias = track("id4", title = "Skip Me (Lyrics)", artist = "Other - Topic", duration = 191)
        val other = track("id5", title = "Sunrise", artist = "Sol", duration = 210)
        val lib = LibraryState(savedTracks = listOf(original, dupUpload, blocked, blockedAlias, other), favorites = setOf(original.id))
        val features = FeatureState(lessLikeIds = setOf(blocked.id))
        val mix = dailyMix(lib.savedTracks, lib, features, LocalDate.of(2026, 12, 26), 14)
        assertTrue(mix.none { it.id == blocked.id || it.id == blockedAlias.id })
        assertEquals(1, mix.count { it.id == original.id || it.id == dupUpload.id })
        val dial = homeSpeedDial(lib, emptySet(), lib.savedTracks, features = features, hour = 14, day = LocalDate.of(2026, 12, 26))
        assertTrue(dial.none { it.key == "song:${blocked.id}" || it.key == "song:${blockedAlias.id}" })
        assertEquals(1, dial.count { it.key == "song:${original.id}" || it.key == "song:${dupUpload.id}" })
    }
}
