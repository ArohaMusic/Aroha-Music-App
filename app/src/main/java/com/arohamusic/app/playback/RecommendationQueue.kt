package com.arohamusic.app.playback

import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import com.arohamusic.app.domain.Track
import com.arohamusic.app.domain.artistKeys
import com.arohamusic.app.domain.sameRecording
import kotlinx.coroutines.*

const val RECOMMENDATION_CHAIN = "recommendationChain"
const val RETRY_RECOMMENDATIONS = "com.arohamusic.app.RETRY_RECOMMENDATIONS"
const val NEXT_RECOMMENDATION = "com.arohamusic.app.NEXT_RECOMMENDATION"

internal data class SessionSteering(
    val skippedArtists: Set<String> = emptySet(),
    val positiveArtists: Set<String> = emptySet(),
    val variation: Int = 0,
    val pivotTrack: Track? = null,
)

/** Keep a bounded runway ready before the user reaches the tail, adapting live on skips and likes. */
@UnstableApi
class RecommendationQueue(
    private val player: ExoPlayer,
    private val scope: CoroutineScope,
    private val related: suspend (MediaItem) -> List<Track>,
    private val remember: suspend (List<Track>) -> Unit,
    private val status: (enabled: Boolean, loading: Boolean, error: String?) -> Unit,
    private val targetAhead: Int = 20,
    private val lowWater: Int = 8,
) {
    private var job: Job? = null
    private var anchor: MediaItem? = null
    private var failed: MediaItem? = null
    private var pendingNext = false
    private var committing = false
    private var sessionRoot: MediaItem? = null

    private val sessionSkippedArtists = linkedSetOf<String>()
    private val sessionPositiveArtists = linkedSetOf<String>()
    private val sessionPositiveTracks = ArrayDeque<Track>()
    private var pendingPivotTrack: Track? = null
    private var consecutiveSkips = 0
    private var refillVariation = 0

    internal fun steering(): SessionSteering = SessionSteering(
        skippedArtists = sessionSkippedArtists.toSet(),
        positiveArtists = sessionPositiveArtists.toSet(),
        variation = refillVariation,
        pivotTrack = pendingPivotTrack ?: if (consecutiveSkips >= 2) sessionPositiveTracks.lastOrNull() else null,
    )

    val enabled: Boolean get() = (0 until player.mediaItemCount).any {
        player.getMediaItemAt(it).mediaMetadata.extras?.getBoolean(RECOMMENDATION_CHAIN) == true
    }
    private fun ahead() = player.upcomingQueueIndices()
    private fun tail(): MediaItem? = ahead().lastOrNull()?.let(player::getMediaItemAt) ?: player.currentMediaItem

    fun onTrackPositive(track: Track) {
        consecutiveSkips = 0
        val keys = track.artistKeys()
        sessionSkippedArtists.removeAll(keys)
        sessionPositiveArtists.addAll(keys)
        while (sessionPositiveArtists.size > 24) sessionPositiveArtists.remove(sessionPositiveArtists.first())
        sessionPositiveTracks.removeAll { it.id == track.id }
        sessionPositiveTracks.addLast(track)
        while (sessionPositiveTracks.size > 6) sessionPositiveTracks.removeFirst()
    }

    fun onFavoriteCurrent(track: Track) {
        onTrackPositive(track)
        if (!enabled || player.repeatMode == Player.REPEAT_MODE_ALL || player.shuffleModeEnabled) return
        val upcoming = ahead()
        pendingPivotTrack = track
        if (upcoming.size > 2) {
            // Trim far-ahead stale items after +1 so upcoming radio immediately shifts toward the liked track.
            committing = true
            try {
                upcoming.drop(2).sortedDescending().forEach(player::removeMediaItem)
                job?.cancel(); job = null; anchor = null; failed = null
            } finally { committing = false }
        } else {
            job?.cancel(); job = null; anchor = null; failed = null
        }
        sync()
    }

    fun onEarlySkip(track: Track) {
        if (!enabled || player.repeatMode == Player.REPEAT_MODE_ALL) return
        consecutiveSkips++
        val keys = track.artistKeys().filterNot { it in sessionPositiveArtists }
        sessionSkippedArtists.addAll(keys)
        while (sessionSkippedArtists.size > 24) sessionSkippedArtists.remove(sessionSkippedArtists.first())

        if (player.shuffleModeEnabled) {
            if (consecutiveSkips >= 2) {
                failed = null
                sync()
            }
            return
        }

        // Preserve index +1 so QueuePreloader's pre-buffered next song never glitches,
        // while immediately suppressing skipped artists or pivoting the remaining tail.
        val upcoming = ahead()
        if (upcoming.size > 1) {
            committing = true
            try {
                if (consecutiveSkips >= 2) {
                    upcoming.drop(1).sortedDescending().forEach(player::removeMediaItem)
                    job?.cancel(); job = null; anchor = null; failed = null
                } else if (keys.isNotEmpty()) {
                    val skippedSet = keys.toSet()
                    val toRemove = upcoming.drop(1).filter { idx ->
                        player.getMediaItemAt(idx).asTrack()?.artistKeys()?.any { it in skippedSet } == true
                    }
                    toRemove.sortedDescending().forEach(player::removeMediaItem)
                }
            } finally { committing = false }
        }
        sync()
    }

    fun sync() {
        if (committing) return
        val root = if (player.mediaItemCount > 0) player.getMediaItemAt(0) else null
        if (!enabled || root == null || player.repeatMode == Player.REPEAT_MODE_ALL) {
            suspendWork(); sessionRoot = root
            return
        }
        if (root != sessionRoot) {
            job?.cancel(); job = null; anchor = null; failed = null; pendingNext = false
            sessionSkippedArtists.clear(); sessionPositiveArtists.clear(); sessionPositiveTracks.clear()
            pendingPivotTrack = null; consecutiveSkips = 0; refillVariation = 0
            sessionRoot = root
        }
        val tail = tail() ?: return
        if (job?.isActive == true) {
            if (anchor == tail) return
            job?.cancel(); job = null; anchor = null
        }
        val forcePivot = pendingPivotTrack != null
        if ((!forcePivot && ahead().size > lowWater) || failed == tail) return
        anchor = tail; failed = null
        status(true, true, null)
        job = scope.launch {
            try {
                val loaded = related(tail)
                pendingPivotTrack = null
                refillVariation++
                ensureActive()
                if (tail() != tail || !enabled || player.repeatMode == Player.REPEAT_MODE_ALL) return@launch
                val queueSnapshot = List(player.mediaItemCount) { player.getMediaItemAt(it) }
                val used = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
                val queued = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).asTrack() }
                val candidates = withContext(Dispatchers.Default) {
                    loaded.distinctBy { it.id }.filter { candidate ->
                        candidate.id != tail.mediaId && queued.none { it.id != candidate.id && sameRecording(it, candidate) }
                    }.fold(mutableListOf<Track>()) { batch, candidate ->
                        if (batch.none { sameRecording(it, candidate) }) batch.add(candidate)
                        batch
                    }
                }
                val fresh = candidates.filter { it.id !in used }
                // A small catalog may need to revisit an older song; don't immediately repeat.
                val recent = ((player.currentMediaItemIndex - 19).coerceAtLeast(0)..player.currentMediaItemIndex)
                    .map { player.getMediaItemAt(it).mediaId }.toSet()
                val upcomingIds = ahead().map { player.getMediaItemAt(it).mediaId }.toSet() + player.currentMediaItem?.mediaId
                val batch = fresh.ifEmpty { candidates.filter { it.id !in recent && it.id !in upcomingIds } }
                    .ifEmpty { candidates.filter { it.id !in upcomingIds } }
                    .take((targetAhead - ahead().size).coerceAtLeast(1))
                if (batch.isEmpty()) throw IllegalStateException("Couldn't find more music. Retry radio or add a song to keep listening.")
                remember(batch)
                ensureActive()
                if (player.mediaItemCount != queueSnapshot.size || queueSnapshot.indices.any { player.getMediaItemAt(it) != queueSnapshot[it] } ||
                    tail() != tail || !enabled || player.repeatMode == Player.REPEAT_MODE_ALL) return@launch
                val advance = pendingNext || (player.playbackState == Player.STATE_ENDED && player.playWhenReady && player.repeatMode == Player.REPEAT_MODE_OFF)
                val index = player.mediaItemCount
                val order = if (player.shuffleModeEnabled) buildList {
                    var window = player.currentTimeline.getFirstWindowIndex(true)
                    while (window != C.INDEX_UNSET) {
                        add(window)
                        window = player.currentTimeline.getNextWindowIndex(window, Player.REPEAT_MODE_OFF, true)
                    }
                } else emptyList()
                pendingNext = false
                committing = true
                player.addMediaItems(batch.map { it.asMediaItem(recommendationChain = true) })
                if (order.isNotEmpty()) player.setShuffleOrder(DefaultShuffleOrder((order + (index until index + batch.size)).toIntArray(), System.nanoTime()))
                if (advance) { player.seekTo(index, 0); player.prepare() }
                // Bound session history without touching the current item, position or future order.
                val previous = if (order.isNotEmpty()) order.takeWhile { it != player.currentMediaItemIndex }
                else (0 until player.currentMediaItemIndex).toList()
                val expired = previous.dropLast(50)
                if (expired.isNotEmpty()) {
                    // Descending physical indices preserve both shuffle order and the active item.
                    if (!player.shuffleModeEnabled) player.removeMediaItems(0, expired.size)
                    else expired.sortedDescending().forEach(player::removeMediaItem)
                    sessionRoot = player.getMediaItemAt(0)
                }
                committing = false
                status(true, false, null)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (enabled && tail() == tail) {
                    failed = tail; pendingNext = false
                    status(true, false, e.message ?: "Couldn't load radio. Try again.")
                }
            } finally {
                committing = false
                if (anchor == tail) {
                    anchor = null; job = null
                    if (failed != tail && enabled && ahead().size <= lowWater) scope.launch { yield(); sync() }
                }
            }
        }
    }

    fun next() {
        if (!enabled || player.hasNextMediaItem() || player.repeatMode == Player.REPEAT_MODE_ALL) {
            player.seekToNextMediaItem()
            sync()
        } else {
            failed = null; pendingNext = true
            sync()
        }
    }
    fun retry() { failed = null; sync() }
    fun cancelPendingAdvance() { pendingNext = false }
    fun suspendWork() {
        job?.cancel(); job = null; anchor = null; failed = null; pendingNext = false
        status(enabled, false, null)
    }
    fun close() { job?.cancel() }
}

/** One canonical playback-order projection, including shuffle and excluding repeat cycles. */
@UnstableApi
internal fun Player.upcomingQueueIndices(): List<Int> {
    if (mediaItemCount == 0 || currentMediaItemIndex == C.INDEX_UNSET) return emptyList()
    return buildList {
        val repeat = if (repeatMode == Player.REPEAT_MODE_ALL) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        var index = currentTimeline.getNextWindowIndex(currentMediaItemIndex, repeat, shuffleModeEnabled)
        while (index != C.INDEX_UNSET && index != currentMediaItemIndex && size < mediaItemCount) {
            add(index)
            index = currentTimeline.getNextWindowIndex(index, repeat, shuffleModeEnabled)
        }
    }
}
