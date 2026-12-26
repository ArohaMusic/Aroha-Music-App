package com.arohamusic.app.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.arohamusic.app.domain.*
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.shareIn
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

private val Context.featuresDataStore by preferencesDataStore("aroha_features")
class FeatureStore(private val context: Context) {
    private val key = stringPreferencesKey("features_v1")
    // Observers share decoding. Keep state cold so state.first() reads the latest committed edit.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var cache: Pair<String, FeatureState>? = null
    private fun decodeCached(raw: String?): FeatureState {
        if (raw == null) return FeatureState()
        val hit = cache
        if (hit != null && (raw === hit.first || raw == hit.first)) return hit.second
        return FeatureCodec.decode(raw).also { cache = raw to it }
    }
    val state = context.featuresDataStore.data.catch {
        if (it is IOException) emit(emptyPreferences()) else throw it
    }.map { decodeCached(it[key]) }.distinctUntilChanged().flowOn(Dispatchers.Default)
    val observed = state.shareIn(scope, SharingStarted.Eagerly, replay = 1)
    suspend fun update(transform: (FeatureState) -> FeatureState) = withContext(Dispatchers.IO) {
        context.featuresDataStore.edit {
            val previous = decodeCached(it[key])
            val next = transform(previous)
            if (next != previous) {
                val encoded = FeatureCodec.encode(next)
                cache = encoded to next
                it[key] = encoded
            }
        }
    }
}
object FeatureCodec {
    fun encode(s: FeatureState): String = JSONObject().apply {
        put("preferences", JSONObject().apply {
            put("showGlimpses", s.preferences.showGlimpses)
            put("stopOnExit", s.preferences.stopOnExit); put("rememberQueue", s.preferences.rememberQueue); put("wifiQuality", s.preferences.wifiQuality.name)
            put("analyticsEnabled", s.preferences.analyticsEnabled); put("videoMode", s.preferences.videoMode.name); put("videoQuality", s.preferences.videoQuality.name); put("glimpseQuality", s.preferences.glimpseQuality.name)
            put("mobileQuality", s.preferences.mobileQuality.name); put("qualityDefaultsVersion", 1); put("collectHistory", s.preferences.collectHistory)
            put("transitionMode", s.preferences.transitionMode.name); put("crossfadeSeconds", s.preferences.crossfadeSeconds)
            put("playbackDefaultsVersion", 1)
            put("librarySort", s.preferences.librarySort.name); put("libraryFilter", s.preferences.libraryFilter.name)
            put("equalizer", JSONObject().apply {
                put("enabled", s.preferences.equalizer.enabled); put("preset", s.preferences.equalizer.preset.name)
                put("gains", JSONArray(s.preferences.equalizer.customGains))
            })
        })
        put("theme", JSONObject().apply {
            put("mode", s.theme.mode.name); put("colors", s.theme.colors.name); put("accent", s.theme.accent)
            put("surfaces", s.theme.surfaces.name); put("corners", s.theme.corners.name); put("reduceMotion", s.theme.reduceMotion)
            put("motion", s.theme.motion.name); put("haptics", s.theme.haptics); put("effects", s.theme.effects)
            put("lyricStyle", s.theme.lyricStyle.name)
            put("styleDefaultsVersion", 2)
            put("density", s.theme.density.name); put("playerStyle", s.theme.playerStyle.name); put("miniFavorite", s.theme.miniFavorite)
        })
        put("experience", JSONObject().apply {
            put("homeMoods", JSONArray(s.experience.homeMoods))
            put("lyricProvider", s.experience.lyricProvider.name); put("lyricFallback", s.experience.lyricFallback)
            put("lyricBehavior", s.experience.lyricBehavior.name)
            put("lyricDefaultsVersion", 2)
            put("pinnedPlaylists", JSONArray(s.experience.pinnedPlaylists.toList())); put("followedArtists", JSONArray(s.experience.followedArtists.toList()))
            put("libraryGrid", s.experience.libraryGrid); put("lyricTextSize", s.experience.lyricTextSize)
            put("lyricBlur", s.experience.lyricBlur); put("lyricCentered", s.experience.lyricCentered); put("lyricOffsetMs", s.experience.lyricOffsetMs)
        })
        put("discovery", JSONObject().apply {
            put("country", s.discovery.countryOverride)
            put("recentSearches", JSONArray(s.discovery.recentSearches))
        })
        put("sleepTimer", JSONObject().apply {
            put("deadline", s.sleepTimer.deadlineEpochMs); put("finishTrackId", s.sleepTimer.finishTrackId)
        })
        put("profile", JSONObject().apply {
            put("name", s.profile.name); put("namePromptSeen", s.profile.namePromptSeen)
        })
        put("queue", JSONObject().apply {
            put("library", LibraryCodec.libraryToJson(LibraryState(savedTracks = s.queue.tracks.distinctBy { it.id })))
            put("ids", JSONArray(s.queue.tracks.map { it.id }))
            put("index", s.queue.index); put("positionMs", s.queue.positionMs)
            put("shuffle", s.queue.shuffle); put("repeat", s.queue.repeat); put("recommendationChain", s.queue.recommendationChain)
        })
        val glimpses = JSONArray()
        val glimpseStart = (s.glimpseSignals.size - 300).coerceAtLeast(0)
        for (i in glimpseStart until s.glimpseSignals.size) {
            val signal = s.glimpseSignals[i]
            glimpses.put(JSONObject().apply {
                put("track", LibraryCodec.libraryToJson(LibraryState(savedTracks = listOf(signal.track))))
                put("heardMs", signal.heardMs); put("completions", signal.completions); put("skips", signal.skips); put("updatedAt", signal.updatedAt)
            })
        }
        put("glimpses", glimpses)
        put("historyEpoch", s.historyEpoch)
        put("lessLikeIds", JSONArray(s.lessLikeIds.toList()))
    }.toString().let { prefix ->
        val sb = StringBuilder(prefix.length + s.history.size * 72)
        sb.append(prefix, 0, prefix.length - 1)
        sb.append(",\"history\":[")
        for (i in 0 until s.history.size) {
            val h = s.history[i]
            if (i > 0) sb.append(',')
            sb.append("{\"id\":").append(JSONObject.quote(h.trackId))
                .append(",\"day\":").append(JSONObject.quote(h.day))
                .append(",\"ms\":").append(h.milliseconds)
                .append(",\"plays\":").append(h.plays)
                .append(",\"skips\":").append(h.skips)
                .append(",\"completions\":").append(h.completions)
            if (h.timeMask != 0) sb.append(",\"tm\":").append(h.timeMask)
            sb.append('}')
        }
        sb.append("]}").toString()
    }
    fun decode(raw: String?): FeatureState {
        if (raw == null) return FeatureState()
        val j = JSONObject(raw)
        val p = j.optJSONObject("preferences") ?: JSONObject()
        fun quality(key: String, fallback: AudioQuality) = runCatching { AudioQuality.valueOf(p.getString(key)) }.getOrDefault(fallback)
        val eq = p.optJSONObject("equalizer") ?: JSONObject()
        val gains = eq.optJSONArray("gains") ?: JSONArray()
        val t = j.optJSONObject("theme") ?: JSONObject()
        val theme = ThemePreferences(
            runCatching { ThemeMode.valueOf(t.getString("mode")) }.getOrDefault(ThemeMode.SYSTEM)
                .let { if (it == ThemeMode.DARK || it == ThemeMode.DYNAMIC) ThemeMode.AMOLED else it },
            runCatching { ThemeColors.valueOf(t.getString("colors")) }.getOrDefault(ThemeColors.AROHA),
            (t.optLong("accent", 0xFF8B5CF6) and 0xFFFFFF) or 0xFF000000,
            runCatching { SurfaceStyle.valueOf(t.getString("surfaces")) }.getOrDefault(SurfaceStyle.TONAL),
            runCatching { CornerStyle.valueOf(t.getString("corners")) }.getOrDefault(CornerStyle.SOFT), t.optBoolean("reduceMotion"),
            runCatching { MotionLevel.valueOf(t.getString("motion")) }.getOrDefault(MotionLevel.FULL),
            t.optBoolean("haptics", true), t.optBoolean("effects", true),
            runCatching { ContentDensity.valueOf(t.getString("density")) }.getOrDefault(ContentDensity.COMFORTABLE),
            runCatching { PlayerStyle.valueOf(t.getString("playerStyle")) }.getOrDefault(PlayerStyle.APPLE)
                .let { if (t.optInt("styleDefaultsVersion") >= 2 && it == PlayerStyle.YOUTUBE) it else PlayerStyle.APPLE }, t.optBoolean("miniFavorite", true),
            runCatching { LyricStyle.valueOf(t.getString("lyricStyle")) }.getOrDefault(LyricStyle.APPLE)
                .let { if (t.optInt("styleDefaultsVersion") < 2) LyricStyle.APPLE else it })
        val x = j.optJSONObject("experience") ?: JSONObject()
        fun list(key: String): List<String> = x.optJSONArray(key)?.let { a -> List(a.length()) { a.optString(it) } }.orEmpty()
        val experience = ExperiencePreferences(list("pinnedPlaylists").toSet(), list("followedArtists").toSet(), x.optBoolean("libraryGrid"),
            x.optInt("lyricTextSize", 23), x.optBoolean("lyricBlur", true),
            if (x.optInt("lyricDefaultsVersion") < 2) true else x.optBoolean("lyricCentered", true), x.optLong("lyricOffsetMs"),
            homeMoods = if (x.has("homeMoods")) list("homeMoods") else defaultHomeMoods,
            lyricProvider = runCatching { LyricProvider.valueOf(x.getString("lyricProvider")) }.getOrDefault(LyricProvider.AUTO)
                .let { if (x.optInt("lyricDefaultsVersion") < 1) LyricProvider.AUTO else it },
            lyricFallback = x.optInt("lyricDefaultsVersion") < 1 || x.optBoolean("lyricFallback", true),
            lyricBehavior = runCatching { LyricBehavior.valueOf(x.getString("lyricBehavior")) }.getOrDefault(LyricBehavior.WORD)
                .let { if (x.optInt("lyricDefaultsVersion") < 1) LyricBehavior.WORD else it }).sanitized()
        val q = j.optJSONObject("queue") ?: JSONObject()
        val library = q.optJSONObject("library")?.let(LibraryCodec::libraryFromJson) ?: LibraryState()
        val ids = q.optJSONArray("ids") ?: JSONArray()
        val metadata = library.savedTracks.associateBy { it.id }
        val queueTracks = List(ids.length()) { ids.getString(it) }.mapNotNull(metadata::get)
        val h = j.optJSONArray("history") ?: JSONArray()
        val less = j.optJSONArray("lessLikeIds") ?: JSONArray()
        val discovery = j.optJSONObject("discovery") ?: JSONObject()
        val searches = discovery.optJSONArray("recentSearches") ?: JSONArray()
        val searchPreferences = (searches.length() - 1 downTo 0).fold(DiscoveryPreferences(
            countryOverride = validCountryCode(discovery.optString("country")))) { state, index ->
            state.withSearch(searches.optString(index))
        }
        return FeatureState(ListeningPreferences(p.optBoolean("rememberQueue", true), quality("wifiQuality", AudioQuality.HIGH),
            if (p.optInt("qualityDefaultsVersion", 0) < 1) AudioQuality.HIGH else quality("mobileQuality", AudioQuality.HIGH), p.optBoolean("collectHistory", true),
            runCatching { TransitionMode.valueOf(p.getString("transitionMode")) }.getOrDefault(TransitionMode.CROSSFADE)
                .let { if (p.optInt("playbackDefaultsVersion") < 1) TransitionMode.CROSSFADE else it },
            if (p.optInt("playbackDefaultsVersion") < 1) 5 else p.optInt("crossfadeSeconds", 5).coerceIn(1, 12),
            EqualizerSettings(eq.optBoolean("enabled"), runCatching { EqualizerPreset.valueOf(eq.getString("preset")) }.getOrDefault(EqualizerPreset.FLAT),
                List(5) { gains.optInt(it, 0).coerceIn(-12, 12) }),
            runCatching { LibrarySort.valueOf(p.getString("librarySort")) }.getOrDefault(LibrarySort.RECENT),
            runCatching { LibraryFilter.valueOf(p.getString("libraryFilter")) }.getOrDefault(LibraryFilter.ALL), p.optBoolean("stopOnExit", false), p.optBoolean("analyticsEnabled", true),
            runCatching { VideoPlaybackMode.valueOf(p.getString("videoMode")) }.getOrDefault(VideoPlaybackMode.FALLBACK),
            runCatching { VideoQuality.valueOf(p.getString("videoQuality")) }.getOrDefault(VideoQuality.HIGHEST),
            runCatching { GlimpseQuality.valueOf(p.getString("glimpseQuality")) }.getOrDefault(GlimpseQuality.AUTO),
            p.optBoolean("showGlimpses", true)),
            QueueSnapshot(queueTracks, q.optInt("index"), q.optLong("positionMs"), q.optBoolean("shuffle"), q.optInt("repeat"), q.optBoolean("recommendationChain")).sanitized(),
            List(h.length()) { i -> h.getJSONObject(i).let { ListenRecord(it.getString("id"), it.getString("day"),
                it.optLong("ms").coerceAtLeast(0), it.optInt("plays").coerceAtLeast(0), it.optInt("skips").coerceAtLeast(0),
                it.optInt("completions").coerceAtLeast(0), it.optInt("tm", 0) and 0xF) } },
            List(less.length()) { less.getString(it) }.toSet(), j.optLong("historyEpoch").coerceAtLeast(0), theme, searchPreferences,
            ListenerProfile(j.optJSONObject("profile")?.optString("name").orEmpty(),
                j.optJSONObject("profile")?.optBoolean("namePromptSeen") ?: false).sanitized(),
            SleepTimerSpec(j.optJSONObject("sleepTimer")?.optLong("deadline") ?: 0,
                j.optJSONObject("sleepTimer")?.optString("finishTrackId")?.takeIf { it.isNotBlank() && it != "null" }), experience, j.optJSONArray("glimpses")?.let { list ->
                (0 until minOf(list.length(), 300)).mapNotNull { index -> runCatching {
                    val item = list.getJSONObject(index)
                    val track = LibraryCodec.libraryFromJson(item.getJSONObject("track")).savedTracks.firstOrNull() ?: return@runCatching null
                    GlimpseSignal(track, item.optLong("heardMs").coerceIn(0, 86_400_000), item.optInt("completions").coerceIn(0, 10_000),
                        item.optInt("skips").coerceIn(0, 10_000), item.optLong("updatedAt").coerceAtLeast(0))
                }.getOrNull() }
            }.orEmpty())
    }
}
