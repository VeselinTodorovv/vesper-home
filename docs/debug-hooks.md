# Vesper OS — ADB Debug Hooks (`ConfigReceiver`)

All debug hooks are delivered via `com.vesper.home/.ConfigReceiver`, which is guarded in `AndroidManifest.xml` by `android:permission="android.permission.DUMP"`. Ordinary installed apps cannot send these broadcasts; only `adb shell` (UID `shell`) or system processes can invoke them.

> **Security note:** None of these hooks print or log tokens, client IDs, or URLs with credentials.

---

## Summary Table

| Extra Key | Type | Persistence | Added In | Purpose |
|---|---|---|---|---|
| `trakt_force_expire` | `boolean` | Persisted (`trakt_expires_at = "1"`) until refresh succeeds | Phase 1b M1 | Forces an immediate Trakt OAuth2 token refresh |
| `trakt_corrupt_refresh` | `boolean` | Persisted (`trakt_refresh_token = "corrupt_refresh_test"`) | Phase 1b M1 | Simulates a revoked/expired Trakt refresh token to test `trakt_reconnect_needed` degradation |
| `trakt_debug_offline` | `boolean` | **Memory-only** (`static volatile boolean`, reset to `false` on process start) | Phase 1b M3 | Simulates Trakt unreachable (`HTTP 0`) to test optimistic write rollback and toasts |
| `trakt_undo_ep` | `string` (`"<tmdbId>:<season>:<episode>"`) | None (one-shot API write) | Phase 1b M3 | Calls `POST /sync/history/remove` to undo a test episode mark-watched |
| `spotify_force_expire` | `boolean` | Persisted (`spotify_expires_at = "1"`) until refresh succeeds | Phase 2b | Forces an immediate Spotify PKCE token refresh and logs whether `refresh_token` rotated |
| `spotify_corrupt_refresh` | `boolean` | Persisted (`spotify_refresh_token = "corrupt_spotify_refresh_test"`) | Phase 2b | Simulates a revoked Spotify refresh token to test `spotify_reconnect_needed` degradation |
| `spotify_debug_offline` | `boolean` | **Memory-only** (`static volatile boolean`, reset to `false` on process start) | Phase 2b | Simulates Spotify unreachable (`HTTP 0`) to test offline Music shelf cache fallback & playback error toast |
| `spotify_probe` | `boolean` | None (one-shot diagnostic) | Phase 2b | Probes the Personal-tier Spotify Web API endpoints and logs HTTP status codes only (no secrets) |
| `spotify_connect_spike` | `string` (`"closed"`, `"launch_poll"`, `"liked_context"`, `"deeplink"`) | None (one-shot diagnostic; optional `spotify_uri`) | Phase 2b | Tests Spotify Connect wake/playback behavior on the TV |

*(Phase 1a added no debug-only hooks; it added the standard `xperience_url` config extra alongside upstream `tmdb`, `livetv`, `nextdns_id`, `nextdns_key`, `name`, `nuvio_pkg`, `dock`, and Phases 1b/2b added the standard `trakt_client_id` and `spotify_client_id` config extras.)*

---

## Hook Details & How to Undo

### 1. `trakt_force_expire`
- **Command:**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez trakt_force_expire true
  ```
- **Effect:** Sets the active profile's `trakt_expires_at` to `"1"` (epoch + 1s) and runs `TraktClient.ensureValidToken()` off the main thread, exchanging the stored `refresh_token` for a fresh `access_token` + `refresh_token` pair (`POST /oauth/token`).
- **Logs:** `VesperConfig: trakt_force_expire refresh ok reconnectNeeded=false`
- **How to undo:** Self-healing — a valid session immediately overwrites `trakt_expires_at` with the new expiry timestamp. If offline when triggered, the next online refresh restores it automatically.

---

### 2. `trakt_corrupt_refresh`
- **Command:**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez trakt_corrupt_refresh true
  ```
- **Effect:** Overwrites the active profile's `trakt_refresh_token` with `"corrupt_refresh_test"`, sets `trakt_expires_at` to `"1"`, and runs `TraktClient.ensureValidToken()`. Trakt rejects the refresh (`HTTP 400`/`401`), clearing the invalid tokens and setting `trakt_reconnect_needed = true` so Settings displays **"Trakt: reconnect needed"** and Home shelves degrade cleanly to non-Trakt content without clearing any other profile data.
- **Logs:** `VesperConfig: trakt_corrupt_refresh refresh failed reconnectNeeded=true`
- **How to undo:** Re-sign into Trakt on the TV via **Settings → Apps & sources → Trakt → Reconnect**.

---

### 3. `trakt_debug_offline`
- **Command (enable / disable):**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez trakt_debug_offline true
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez trakt_debug_offline false
  ```
- **Effect:** Toggles `TraktClient.debugOffline` (an in-memory `static volatile boolean`, never written to `SharedPreferences`). While `true`, every Trakt read returns empty/null and every Trakt write fails immediately with `HTTP 0`, triggering optimistic UI rollback and error toasts without disconnecting Wi-Fi.
- **Logs:** `VesperConfig: trakt_debug_offline=true` / `false`
- **How to undo:** Send `--ez trakt_debug_offline false`, or restart the `com.vesper.home` process (memory-only, always resets to `false` on process start).

---

### 4. `trakt_undo_ep`
- **Command:**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --es trakt_undo_ep "<tmdbId>:<season>:<episode>"
  ```
  Example (undo *The Witcher* S03E01, TMDB `71912`):
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --es trakt_undo_ep "71912:3:1"
  ```
- **Effect:** Enqueues `TraktClient.removeEpisodeFromHistory()` (`POST /sync/history/remove`) for the specified show/season/episode on the active profile, invalidates cached show progress and Continue & Up Next, and bumps `U.P_TRAKT_REV` so the Up Next tile reverts immediately.
- **Logs:** `VesperTrakt: history/remove S3E1 HTTP 200` / `VesperConfig: trakt_undo_ep S3E1 ok=true HTTP 200`
- **How to undo:** Mark the episode watched again via the tile long-press menu, Details sheet, or trakt.tv.

---

### 5. `spotify_force_expire`
- **Command:**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez spotify_force_expire true
  ```
- **Effect:** Sets the active profile's `spotify_expires_at` to `"1"` and runs `SpotifyClient.ensureValidToken()` off the main thread (`POST https://accounts.spotify.com/api/token` with `grant_type=refresh_token` and `client_id`, no secret). Immediately persists any rotated `refresh_token` via `commit()`.
- **Logs:** `VesperSpotify: Spotify token refreshed (rotatedRefresh=true|false)` / `VesperConfig: spotify_force_expire refresh ok reconnectNeeded=false`
- **How to undo:** Self-healing once online.

---

### 6. `spotify_corrupt_refresh`
- **Command:**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez spotify_corrupt_refresh true
  ```
- **Effect:** Overwrites the active profile's `spotify_refresh_token` with `"corrupt_spotify_refresh_test"`, forces expiry, and runs `SpotifyClient.ensureValidToken()`. Spotify returns `invalid_grant` (`HTTP 400`), clearing the invalid tokens, setting `spotify_reconnect_needed = true` (Settings displays **"Reconnect needed"**), and hiding the Music shelf without touching any other profile data.
- **Logs:** `VesperConfig: spotify_corrupt_refresh refresh failed reconnectNeeded=true`
- **How to undo:** Re-sign into Spotify on the TV via **Settings → Apps & sources → Spotify → Reconnect**.

---

### 7. `spotify_debug_offline`
- **Command (enable / disable):**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez spotify_debug_offline true
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez spotify_debug_offline false
  ```
- **Effect:** Toggles `SpotifyClient.debugOffline` (memory-only `static volatile boolean`, never persisted). While `true`, Spotify API calls return `HTTP 0`, the Music shelf degrades cleanly to cached data + `"Offline — showing cached music"`, and tile playback displays `"Spotify is offline"` without hanging.
- **Logs:** `VesperConfig: spotify_debug_offline=true` / `false`
- **How to undo:** Send `--ez spotify_debug_offline false`, or restart the `com.vesper.home` process.

---

### 8. `spotify_probe` & `spotify_connect_spike`
- **Commands:**
  ```bash
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --ez spotify_probe true
  adb shell am broadcast -n com.vesper.home/.ConfigReceiver --es spotify_connect_spike closed|launch_poll|liked_context|deeplink [--es spotify_uri <uri>]
  ```
- **Effect:** One-shot diagnostic commands that log HTTP status codes and device discovery timings under `VesperSpotify` without logging any credentials or tokens.
- **How to undo:** No persistent state; pause Spotify playback if started.
