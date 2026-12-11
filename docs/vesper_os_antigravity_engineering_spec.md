# Vesper OS — Engineering Specification & Agent Build Plan

**Target Repo:** Fork of `vesper-home` (`com.vesper.home`, MIT License — preserve `LICENSE` and upstream attribution)  
**Goal:** Transform Vesper Home into a unified, 3-pillar Living Room OS integrating **Nuvio** (movies & series, backed by **Xperience** curated collections + full native **Trakt**), **Spotify** (Hi-Fi Now Playing + synced lyrics + music shelf), and **TizenTube Cobalt** (ad-free trailers & YouTube launch). Keep existing **Live TV** intact without adding new Live TV features.

> **Directive for Antigravity:** Execute phases strictly in order (**Phase 0 → Phase 4**; Phase 5 is deferred backlog). Maintain Vesper's zero-Gradle, plain-Java architecture. Run `launcher/build.sh` (via Git Bash/WSL on Windows) and `RefreshRegression` after every code change; perform ADB install (`cmd package set-home-activity com.vesper.home/.HomeActivity` after every install), TV screenshot verification, and `tools/membench.sh` closeout benchmarks at phase milestones.

---

## 1. Architectural Constraints

* **Build System:** No Gradle. Compile strictly with `launcher/build.sh` via **Git Bash** (or WSL) on Windows against pinned `build-tools;34.0.0` and `platforms;android-30` (JDK 17/21). No external JARs, Kotlin, or Jetpack Compose. *(No `compileSdk` 34+ bump is needed now that Beam to TV's Foreground Service has been cancelled.)*
* **Standard Libraries Only:** Use built-in Java/Android APIs (`HttpURLConnection`, `org.json`, `XmlPullParser`, `MediaSessionManager`, `MediaPlayer`/`TextureView`, and Vesper's existing thread pools and disk cache).
* **Preservation First:** Do **not** remove Live TV (`livetv-addon`, `My playlist`), Liquid Glass themes, Weather, Profiles, or Backup & Restore. Keep upstream Stremio/Jellyfin paths untouched until the scoped cleanup step in Phase 4 so regressions stay easy to bisect.
* **Secrets & Config:** Never commit credentials. Keep new global config keys (`XPERIENCE_URL`, `TRAKT_CLIENT_ID`, `SPOTIFY_CLIENT_ID`) in Phone Setup (QR) and `ConfigReceiver` without ever reading the user's real `windows/config.bat`, `~/.config/vesper-kit/config.env`, `launcher/local.keystore`, or `windows/backup/`. Both Trakt and Spotify are public clients (**no `client_secret`** anywhere). Exclude all OAuth tokens from backups (`Backup.SECRET_KEYS`) and never log tokens, codes, verifiers, client IDs, or credentialed URLs.

---

## 2. Phase 0: Repo Verification & Hardware Probe (Complete)

Read-only baseline mapping of Vesper's codebase and connected Xiaomi TV Box hardware:

1. **Repo Map:** Located QR setup (`PhoneSetup.java`), `ConfigReceiver.java`, `HomeButtonService.java`, `Img.java`, Ambient screensaver (`HomeActivity.java`), `Watchlist.java`, `RefreshRegression.java`, and `launcher/build.sh`.
2. **Xperience Catalog Check:** Verified `manifest.json` exposes merged/AI catalog IDs directly, while folder structure/covers/focus videos are uploaded via Phone Setup (QR) from exported Xperience `profile.json` + `collections.json`, with `defaultCoverSlug` fallback (`https://cdn.xperience-app.com/covers/default/{slug}.webp`).
3. **Hardware Intent Verification:** Confirmed installed packages and intent filters for Nuvio (`com.nuvio.tv`, `nuvio://tmdb/...`), TizenTube Cobalt (`io.gh.reisxd.tizentube.cobalt`, `youtube.com` / `youtu.be` `ACTION_VIEW`), and Spotify (`com.spotify.tv.android`). Verified local `WatchNextPrograms` was empty on this TV.

---

## 3. Phase 1a: Xperience Collections & Curated Rows (Complete — `phase1a-done`)

* **Toolchain & Housekeeping:** Windows Git Bash support in `launcher/build.sh` (guarded under `MINGW*/MSYS*`), `.agent-tmp/` ignored, upstream `KC900/vesper-home` auto-updater disabled, `<queries>` entries added for TizenTube Cobalt and Spotify.
* **Config & HTTP Client (`XperienceClient.java`):** Accepts `XPERIENCE_URL` via Phone Setup (showing host-only `Saved` badge) or `ConfigReceiver`; host-redacted error logging; async `manifest.json` (6 h cache) and `catalog/{type}/{catalogId}.json` (30 m cache) fetches with dynamic `{type}` resolution from `manifest.json`.
* **Dynamic Collections:** Follows `profile.json`'s `home_order` (`Streaming → Genres → Film Collections → Runtime`), resolving `coverImageUrl` or `defaultCoverSlug`, plus `heroBackdropUrl` and `titleLogoUrl` via `Img`. Folder browsing in `ServiceActivity` caps rows at 20 items with bounded 3× concurrent fetches.
* **Animated Focus Previews (`FocusVideoPlayer.java`):** Reuses a single `MediaPlayer` instance on any folder with a non-null `focusVideoUrl` (or `.focus.mp4` derived from `focusGifUrl` when `focusGifEnabled == true`, caching 404s so missing clips are never re-requested). Triggers after 350 ms, disk-caches `.mp4` files in `cacheDir/video/` with size cap, and releases `MediaPlayer`, `Surface`, and `SurfaceTexture` immediately on focus loss or `onPause()`.
* **Mood Picker Pills:** Renders curated/AI rows as horizontal quick-filter pills; selecting a pill swaps the poster row directly below it.

---

## 4. Phase 1b: Full Native Trakt Integration & Hybrid "Up Next" (Complete — `phase1b-done`)

* **Secret-Less Device-Code OAuth (`TraktClient.java`):**
  * Trakt's public client uses a global **`TRAKT_CLIENT_ID` with NO `client_secret` and NO relay**.
  * Device-code flow: `POST /oauth/device/code` (`client_id`) → display QR + `user_code` in **Settings → Apps & sources → Trakt** → poll `POST /oauth/device/token` (`code` + `client_id` only).
  * Auto-refresh via `POST /oauth/token` (`grant_type=refresh_token` + `client_id`, no secret) before expiry and on 401; failed refreshes land in a clear `"Trakt: reconnect needed"` state without clearing other profile data.
  * **Per-Profile Tokens:** `access_token`, `refresh_token`, `expires_at`, and username are stored per Vesper profile (`Profiles.PERSONAL_STRINGS`) and excluded from backups (`Backup.SECRET_KEYS`).
* **Read Side (Per Active Profile):**
  * **Continue & Up Next:** Merges `GET /sync/playback` (paused items with percentage-only labels `S03E07 · 16%`) + `GET /sync/watched/shows?extended=noseasons` capped to the 25 most recently watched shows → bounded 3× concurrent `GET /shows/{id}/progress/watched` (skipping hidden shows) + daily `GET /calendars/my/shows/{today-7}/14` for `NEW EPISODE` badges. Local `WatchNextPrograms` merges only if rows exist.
  * **Watchlist:** `GET /sync/watchlist?extended=full` replaces the local Watchlist shelf when signed in (one-time copy prompt for existing local items; local items are never deleted).
  * **Direct Nuvio Launch:** Maps `ids.tmdb` / `ids.imdb` into Vesper's TMDB `DetailsSheet`; **Open** launches `com.nuvio.tv` via verified `nuvio://` deep links.
* **Write Actions & Freshness:**
  * Per-profile writes (only shown when signed in): watchlist add/remove (`POST /sync/watchlist`, `/remove`), mark movie/episode/season watched (`POST /sync/history`), remove playback (`DELETE /sync/playback/{id}`), hide show (`POST /users/hidden/progress_watched`), with one-step confirm dialogs for destructive/bulk writes.
  * Optimistic UI updates with rollback + toast on failure, serialized write queue (~1 req/sec, honoring `429 Retry-After`), targeted cache invalidation. **Vesper never scrobbles** (Nuvio handles playback scrobbling).
  * Freshness: `GET /sync/last_activities` on Home `onResume()` (throttled to ≥60 s) and a 15-min idle timer, refetching only categories whose timestamps changed.

---

## 5. Phase 2: Spotify Hi-Fi Console, Synced Lyrics & Music Shelf (Complete — `phase2-done`)

### 5.1 Phase 2a: Zero-Auth Now Playing Pill & LRCLIB Synced Lyrics (`phase2a-done`)
* **Media Bridge (`MediaBridgeService.java`):** `NotificationListenerService` + `MediaSessionManager` strictly allowlisted to `com.spotify.tv.android` (extensible allowlist). Never reads, stores, or logs notification contents; auto-rebinds via `requestRebind()` if unbound after `force-stop`/upgrade. Settings displays grant status and exact `adb shell cmd notification allow_listener com.vesper.home/.MediaBridgeService` command (also added to `windows/install-vesper.bat`).
* **Top-Bar Glass Pill:** Powered 100% by `MediaBridgeService` (**0 Web API calls**). Shows album art (capped at 320 px), track, artist, and play/pause state. D-pad: **OK** = Play/Pause, **Left/Right** = Skip, **Up / Long-Press OK** = Launch Lyrics Ambient.
* **Hi-Fi Vinyl & Synced Lyrics (`LyricsClient.java`, `LyricsAmbientView.java`):**
  * Lazy-inflated overlay with independent on/off Settings toggle and dedicated 20 s playback idle trigger.
  * Blurred album art backdrop (160×160 stack blur), vector vinyl disc, 250 ms synced LRC scrolling with smooth distance-based fade (`GET https://lrclib.net/api/get` with `/api/search` fallback and 30d/7d disk cache in `cacheDir/lyrics/`), falling back cleanly to plain lyrics or centered vinyl cover.
  * Releases and recycles blurred backdrop, art, snapshot, and detaches overlay views immediately on exit / `onStop()` / `onTrimMemory()`.

### 5.2 Phase 2b: Spotify PKCE + Relay, Personal-Tier Rules & Music Shelf (`phase2b-done`)
* **PKCE + Static HTTPS Relay (`SpotifyClient.java`, `relay/callback.html`):**
  * Global `SPOTIFY_CLIENT_ID` (no `client_secret`); per-profile tokens (`Profiles.PERSONAL_STRINGS`, excluded from backups via `Backup.SECRET_KEYS`).
  * TV generates an in-memory S256 PKCE verifier and displays a short LAN QR (`http://<tv-ip>:<port>/<token>/spotify/start`) that 302s to `accounts.spotify.com/authorize` with `redirect_uri=https://veselintodorovv.github.io/vesper-auth/callback.html` and `state=spotify.<lan-ip>:<port>.<nonce>`.
  * The static GitHub Pages relay (Spotify-only) validates RFC 1918 LAN targets and performs a top-level redirect (`window.location.replace`) to `http://<tv-ip>:<port>/spotify/callback`; TV validates the single-use nonce and 5-min TTL, exchanges the code with `code_verifier`, and persists rotated `refresh_token` values immediately via synchronous `commit()`.
* **Personal-Tier Compliance:**
  * Endpoints strictly limited to `open-api-schema-personal.yaml` (all 8 endpoints live-verified on the TV with zero 403s: `/me`, `/me/player/recently-played`, `/me/playlists` [reading `items.total` with deprecated `tracks.total` fallback], `/me/tracks`, `/me/player/devices`, `GET /me/player`, `PUT /me/player/play`, `POST /me/player/next`).
  * Owner requires Spotify Premium; max 5 users on the app's User Management allowlist; shared developer-account quota.
  * **`429` handling:** Parses `error.reason`; if `QUOTA_EXCEEDED`, halts API calls for the `Retry-After` window with **no auto-retry** and shows `"Spotify limit reached, try later"`. Burst `429` honors `Retry-After` up to 2 retries.
  * **`403` handling:** Surfaces specific likely causes (User Management allowlist, owner Premium, missing scope, or Premium playback requirement).
  * **Attribution:** Displays Spotify's official unmodified white logo (`launcher/res/drawable-nodpi/spotify_logo_white.png`, decoded on demand at `inSampleSize=12` / ~89 KB) right-aligned on the active Music shelf header with ≥ half-height exclusion padding.
* **Music Shelf & Hybrid Smart Connect Playback:**
  * Temporary Home placement (shown only for Spotify-signed-in profiles; Phase 4 moves it into Music mode). Lazy-populated only when shelves open; refreshes only when visible using per-profile disk caches (`cacheDir/spotify/`, 1 MB cap) with TTLs: Recently Played **5 min**, Playlists **30 min**, Liked Songs **30 min**.
  * **Hybrid Smart Connect (`SpotifyClient.playOnTv`):** Warm path (TV already listed in `/me/player/devices`) sends `PUT /me/player/play?device_id=<tv>` silently (~350 ms, stays inside Vesper; verified for tracks, playlists, and `spotify:user:<id>:collection` Liked Songs). Cold path (Spotify TV closed) launches `com.spotify.tv.android`, polls `/me/player/devices` until the TV registers (~3.7 s), starts playback, and returns Vesper to front (~4.8 s). Last-resort fallback opens `ACTION_VIEW` on the URI.
  * **Deferred:** Using the Top-Bar pill as a remote for other Connect devices (e.g. PC playback via `/me/player` polling) is **deferred** due to Personal-tier shared quota risk (see [`docs/membench.md`](membench.md)).

---

## 6. Phase 3 (Reduced): TizenTube Trailer Routing

> **Scope Change (2026-12-11):** **Beam to TV is cancelled.** Vesper OS will **not** include a persistent LAN companion HTTP server, an Android Foreground Service, a `/beam` PWA, or a `compileSdk` 34+ bump.

* **Hardwired Ad-Free Trailers:** `Streaming.openTrailer()` targets `io.gh.reisxd.tizentube.cobalt` explicitly (`ACTION_VIEW` on `https://www.youtube.com/watch?v=<key>`, declared under `<queries>` in `AndroidManifest.xml`) with clean fallback behavior when TizenTube isn't installed and graceful hiding/handling when a title has no TMDB trailer.
* **Milestone Verification:** Confirm trailers from Continue & Up Next, Watchlist, and Xperience folders all open directly in TizenTube Cobalt with no Android app chooser and no stock YouTube, and confirm titles without trailers hide the Trailer button or show a clean message without crashing.

---

## 7. Phase 4: OS Glue — 3-Mode Top Bar, Key-Logger Remapping & Cleanup

* **3-Mode Top Bar:** Minimal 3-pill switcher integrated cleanly with the existing top bar beside Search, Profile, and the Now Playing pill:
  * **Cinema (Default):** Spotlight, Cinema Dock (Nuvio, TizenTube, Spotify, Live TV, All Apps), Continue & Up Next, Mood Picker Pills, Dynamic Xperience Collections, Trakt Watchlist.
  * **YouTube:** TizenTube Cobalt hero card / quick launch (future Phase 5: zero-auth RSS *Fresh Uploads*). *(No Beamed Watch Later queue.)*
  * **Music:** Now Playing / Lyrics Ambient trigger card, Recently Played, Your Playlists, Liked Songs (moved out of the temporary Cinema shelf placement).
* **Key-Logger First Remote Remapping:**
  * Branded buttons (Netflix, Prime, Disney+) are often intercepted by TV firmware before `AccessibilityService` sees them.
  * **Step 1:** Ship a small **Remote Key Debug** screen in Settings that displays raw Android `KeyEvent` keycodes actually received by `HomeButtonService.onKeyEvent`.
  * **Step 2:** Build remapping UI around the keycodes confirmed to work on the user's remote (Cinema/Nuvio, TizenTube/YouTube, Spotify Play/Pause + Lyrics Ambient, Last Live TV channel).
* **Final Cleanup (Isolated Commit):** Scope and hide/remove unused upstream Stremio/Jellyfin fallback paths in a single clean commit once Phases 1–4 are verified stable.

---

## 8. Phase 5 (Low Priority / Backlog): YouTube RSS & Unified Search

*Do not implement until Phases 1–4 are complete and verified on hardware.*

* **Zero-Auth "Fresh Uploads" Shelf:** Upload `subscriptions.csv` (Google Takeout) via QR phone page, poll `https://www.youtube.com/feeds/videos.xml?channel_id={id}` with `XmlPullParser`, render 16:9 upload cards launching into TizenTube Cobalt.
* **Unified Cross-App Search:** Parallel query across TMDB/Trakt, Spotify (`/v1/search` if permitted in Personal tier), and a configurable Invidious/Piped instance.

---

## 9. Verification, Benchmarks & Debug Hooks

1. **Every Code Change:** `launcher/build.sh` (Git Bash/WSL on Windows) exits 0, `zipalign -c 4` and `apksigner verify` pass on `launcher/build/VesperHome.apk`, and `com.vesper.home.RefreshRegression` compiles and passes against `android-30/android.jar`.
2. **Every Phase Milestone:** Install via `adb install -r launcher/build/VesperHome.apk`, immediately re-pin default home with `adb shell cmd package set-home-activity com.vesper.home/.HomeActivity`, capture TV screenshots (`adb shell screencap -p /sdcard/vc.png` + `adb pull`), and verify layout, D-pad focus, and zero secret leaks in `logcat`.
3. **Standard Closeout Memory Benchmark:** Run `tools/membench.sh <adb-serial>` as documented in **[`docs/membench.md`](membench.md)** — no ad-hoc memory sequences. Target `< 200 MB` steady-state PSS on the 2 GB Xiaomi TV Box, clearly below warm idle while Nuvio is foregrounded.
4. **Debug Hooks:** All `DUMP`-protected `ConfigReceiver` test hooks (Trakt/Spotify refresh force-expire, corrupt-refresh, memory-only offline toggles, undo/probe hooks) are documented in **[`docs/debug-hooks.md`](debug-hooks.md)**.
5. **Graceful Degradation:** Missing or unreachable Trakt, Xperience, Spotify, or LRCLIB services degrade cleanly without crashing or blocking the UI thread.

---

## 10. Decisions Log

| Date | Decision | Rationale |
|---|---|---|
| **2026-12-10** | Keep pinned `platforms;android-30` & `build-tools;34.0.0`, keep `com.vesper.home` package ID, disable upstream `KC900/vesper-home` auto-updater. | Byte-for-byte parity with upstream build toolchain; prevents upstream release APK from clobbering the custom fork. |
| **2026-12-10** | Route trailers directly to TizenTube Cobalt (`io.gh.reisxd.tizentube.cobalt`). | Verified in Phase 0 intent probe; eliminates Android chooser and stock YouTube ads. |
| **2026-12-10** | Trakt Phase 1b uses secret-less device-code flow (`client_id` only, no `client_secret`, no relay), per-profile tokens, global `TRAKT_CLIENT_ID`, zero scrobbling. | Trakt's developer dashboard issued a public PKCE/device client without a secret; live probe confirmed `/oauth/device/token` succeeds without a secret; Nuvio already scrobbles. |
| **2026-12-11** | Execute Phase 2 zero-auth first (`MediaBridgeService` + LRCLIB Lyrics Ambient in 2a), then Spotify PKCE + Spotify-only GitHub Pages relay (`vesper-auth`) in 2b. | Delivers immediate zero-quota Now Playing & synced lyrics value first; isolates Spotify Personal-tier OAuth/endpoint probing before building Music shelf UI. |
| **2026-12-11** | Enforce Spotify Personal-tier rules (`open-api-schema-personal.yaml`, stop on `429 QUOTA_EXCEEDED`, visible-only shelf refresh, official bundled logo asset) and **defer** remote-device pill mode. | Shared developer-account quota makes `/me/player` background polling risky (~120–360 req/hr); keeping the pill on `MediaBridgeService` costs 0 API calls. |
| **2026-12-11** | Standardize closeout memory benchmarking on `tools/membench.sh` ([`docs/membench.md`](membench.md)) and shed off-screen shelf/Music/Lyrics bitmaps in `onStop()`. | Eliminated ad-hoc measurements and reduced steady-state under-Nuvio PSS from ~195 MB to ~170 MB (beating `phase1b-done`'s ~182 MB) without needing a `:homebtn` process split yet. |
| **2026-12-11** | **Cancel Beam to TV** (no persistent LAN server, no Foreground Service, no `/beam` PWA, no `compileSdk` 34+ bump); reduce Phase 3 to TizenTube trailer routing. | Simplifies architecture, avoids permanent background service overhead on a 2 GB TV box, and removes the only reason to bump `compileSdk`. |

---

## 11. Known Limitations

* **No Nuvio episode deep link:** `com.nuvio.tv` v1.1.1 supports movie and series deep links (`nuvio://tmdb/movie/<id>`, `nuvio://tmdb/series/<id>`) but does not expose a season/episode deep-link path. Selecting an Up Next / Continue Watching episode opens the series page in Nuvio.
* **No Nuvio profile alignment:** Vesper cannot read or switch Nuvio's active internal profile externally. On multi-profile TVs, users must ensure Nuvio's selected profile matches Vesper's active profile so playback scrobbles go to the intended Trakt account.
* **Two-account Trakt switch untested:** Per-profile isolation between a signed-in Trakt profile and a signed-out profile was verified on hardware, but signing two separate profiles into two different live Trakt accounts has not yet been tested (no second Trakt account available).
* **HWUI `GL mtrack` floor (~83 MB under Nuvio):** Because `HomeButtonService` (`AccessibilityService`) runs in the same `com.vesper.home` process, Android keeps the process foreground-bound and rarely delivers `TRIM_MEMORY_UI_HIDDEN`. Explicit `onStop()` shedding keeps steady-state under-Nuvio PSS around ~170 MB (~51 MB Native Heap); splitting `HomeButtonService` into `:homebtn` remains an optional future optimization if RAM pressure ever grows.
