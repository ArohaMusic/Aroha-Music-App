# Changelog

## Unreleased

## 1.4.1

- Eliminate playback lag and disk write storms by flushing listening time and queue position less frequently during continuous playback (while still saving immediately on pause, seek, track change, and exit) and removing redundant JSON string round-trips in storage codecs.
- Fix unbounded memory growth by capping unreferenced cached track metadata (while protecting all favorites, playlists, and recent tracks), releasing transient route saved state on navigation close, removing per-row saved-state keys from reveal animations, clearing widget bitmaps when no widget is placed, and bounding the crossfade player buffer.
- Speed up Daily Mix and Speed Dial ranking by precomputing recording and artist keys instead of repeating Unicode normalization inside nested loops.
- Reduce CPU, GPU, and network overhead during playback by using adaptive player progress polling, narrowing UI state collectors, skipping background Glimpses video extraction while audio is playing, sharing one OkHttpClient across lyrics providers, indexing cached audio keys, optimizing lyrics path updates and zero-radius blur, isolating Glimpses progress updates, deduplicating widget/Android Auto updates, and replacing the idle logo pulse with a single entrance settle.

## 1.4.0

- Unify on-device recommendations across Quick Picks, Speed Dial, Daily Mix, Glimpses and Radio using full listening history, Glimpse preview engagement, playlists, recent searches, followed artists, like freshness and time-of-day listening buckets (morning, day, evening, night).
- Add real-time adaptive radio steering: skip early to suppress a skipped artist in the queue tail or pivot after consecutive early skips, and like a playing song to immediately pivot upcoming radio suggestions while keeping the pre-buffered next track uninterrupted.
- Improve artist diversity with log-scaled multi-artist saturation, same-recording deduplication, consecutive-artist spacing, 1-hop related-track expansion, related-artist fallback and video-first Glimpses discovery.
- Add a Start song radio action to song menus and automatically load queue suggestions in Apple-style now playing.

## 1.3.2

- Keep search artwork local to each result row so different artists with the same display name cannot share a transition key and hide one another's portraits during scrolling.
- Apply the same stable rendering to album and playlist results, retaining clipping below the search chips and behind the music player.
- Verify actual artwork pixels after scrolling results offscreen and back in every search filter, including duplicate-name artists, failed images and local-library results.
- Add safe request-stage, exception-class and HTTP-status diagnostics to live provider checks without logging media URLs, headers or credentials, or relaxing failed-check behavior.

## 1.3.1

- Redesign the update modal with explicit availability, installed/available versions, readable product highlights and distinct download, progress and install actions.
- Show the same update status in Settings. Reuse recent successful checks without displaying a cooldown error; explain actual GitHub rate limits with a retry time.
- Keep installation instructions and dependency-source details on GitHub while excluding them from the in-app highlights.
- Add Settings icons and neutral controls, plus a persistent Show Glimpses switch that hides its tab and shortcuts and stops feed loading.
- Use a white played timeline on dark surfaces and a dark timeline on light surfaces, including seeking and buffering feedback.
- Contain search artwork below the search field and category chips and behind the player. Add visible artist placeholders for blank, loading or failed images, and retain distinct artists when channel metadata is absent.

## 1.3.0

- Remove the optional minimal listening screen and its player entry point.
- Replace the artwork swipe's reset and second transition with a continuous slide into the next or previous cover. Preload adjacent covers, keep the confirmed song centered, resist queue boundaries and respect reduced motion.
- Replace Home's bottom browse chips with larger two-column Explore more cards.
- Give Charts and Podcasts full-height, vertically scrolling collection cards with creator and item counts; give Music videos wide previews with artist details and duration.
- Move the Home greeting directly under the logo in a small, single line and shorten its daily messages.

## 1.2.0

- Add an optional minimal listening view with artwork, song details, seeking and essential playback controls. Enter from the player header and return with Exit minimal or Android Back, preserving the queue and play/pause state.
- Replace the player's lyrics settings dialog with a spacious bottom sheet, live appearance preview, style chips, separate appearance and source/timing tabs, precise timing controls and a reachable Done button.
- Make lyrics settings available directly from the embedded player lyrics view as well as full-screen lyrics.
- Expand Home Speed Dial to up to 24 real suggestions in a horizontally scrolling two-row shelf, combining pinned playlists, recent tracks, favorites and available discovery results.
- Improve artist variety in Speed Dial and preserve its visible song order during playback; manual Home refresh rebuilds the suggestions.

## 1.1.0

- Follow the renamed ArohaMusic GitHub account for verified app updates, release monitoring, setup links and code ownership.
- Add a personalized Home Speed Dial for playable pinned playlists, recent songs and favorites, with discovery results for new listeners.
- Add New releases, Charts, Podcasts and Music videos browse tabs at the bottom of Home.
- Show wide music-video cards on Home, linked artist pages and genre/mood pages; explicit video selections open the player without changing the default playback preference.
- Keep song, album and playlist card labels to one title line and one subtitle line with ellipses, and match their loading placeholders.
- Replace the player's multicolour blurred background with one restrained artwork tone, with a short colour dissolve on entry and song changes; respect reduced motion and retain the last tone while artwork loads.
- Unify typography around the bundled Plus Jakarta Sans family and a shared scale for headings, song titles, artist metadata, buttons, menus and Settings.
- Improve small-text readability, soften heavy headings, match plain and synced lyric fonts, and adapt player and spotlight layouts to Android font scaling.
- Redesign song and Glimpses action menus with a fixed song header, quick actions, grouped controls and clearer quality selection.
- Keep Glimpses playing while action, playlist and quality panels are open; preserve a manually paused preview when opening or closing settings.
- Center lyrics and their loading placeholders by default; format untimed lyrics into readable verses and simplify the provider footer.
- Keep Quick Picks stable during playback and library changes; retain loading placeholders when Home requests are interrupted.
- Match Home category chips to Search, anchor the search field while the keyboard opens, and extend the bottom navigation surface through the gesture area.
- Add a subtle animation of the original Vinyl Headset logo and soften song artwork behind Home and Settings while preserving readable theme surfaces.
- Add a full artist Songs sheet with continuation loading, duplicate filtering and retry support.
- Add bottom clearance to Settings pages so their final controls remain reachable.

## 1.0.0 — Initial Aroha Music release

- Red Vinyl Headset launcher, themed icon, in-app branding and notification symbol, with editable and PNG assets.
- Native Android music discovery and playback with background audio, queues, crossfade and offline downloads.
- Multi-provider lyrics, local library and listening insights, widgets and appearance controls.
- Verified GitHub APK updates, local app-health reports and optional Firebase usage/crash reporting.
- Release discovery checks the Android identity before displaying an update; only the official Aroha release assets are accepted.
- Application ID `com.arohamusic.app`, Aroha application/components/resources and independent on-device storage.

The initial release is prepared locally. Published availability depends on completing the setup and release checklist.
