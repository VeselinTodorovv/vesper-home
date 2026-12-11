# Vesper OS — Standard Memory Benchmark (`tools/membench.sh`)

Every phase closeout from Phase 2 onward measures memory using the same reproducible script ([membench.sh](../tools/membench.sh)) rather than ad-hoc ADB sequences, so numbers stay directly comparable across releases on the 2 GB Xiaomi TV Box.

---

## Usage

Run from Git Bash (Windows) or any POSIX shell with ADB connected:

```bash
./tools/membench.sh <adb-serial> [label]
```

Examples:

```bash
./tools/membench.sh 192.168.0.5:43209
./tools/membench.sh 192.168.0.5:43209 phase1b-done
```

- `<adb-serial>` — ADB device serial or wireless debugging `ip:port` (auto-connects if `ip:port`).
- `[label]` — optional output filename suffix (defaults to `git rev-parse --short HEAD`).
- Output is printed live and saved to `.agent-tmp/membench-<label>.txt` (ignored by git).

---

## Fixed Sequence

1. **Cold idle (`cold_idle`):** `am force-stop com.vesper.home` → launch `HomeActivity`, wait **10 s**, measure.
2. **Full shelf traversal:** Open shelves from the Cinema Dock and step down through every shelf row (including Watchlist and the Spotify Music shelf when signed in).
3. **Folder browse:** Open the **Netflix** folder (`Streaming` row, tile 0), wait **6 s** for rows and posters to decode, then press Back.
4. **Focus video:** Navigate to **Film Collections → The Matrix** (tile 10) and rest **5 s** so `FocusVideoPlayer` plays the `.focus.mp4` clip.
5. **Lyrics Ambient (conditional):** Checks `dumpsys media_session` for active Spotify playback (`com.spotify.tv.android`, `STATE_PLAYING`). If playing, opens `LyricsAmbientView` for **10 s** and exits cleanly; otherwise skips gracefully and records `Lyrics Ambient: skipped (Spotify not playing)` in the report.
6. **Warm idle (`warm_idle`):** Return to Home (`KEYCODE_HOME`), wait **5 s**, measure.
7. **5× Nuvio cycles (`c1_nuvio` / `c1_home` … `c5_nuvio` / `c5_home`):**
   - Launch `com.nuvio.tv`, wait **10 s**, measure **`cN_nuvio`**.
   - Press `KEYCODE_HOME`, wait **5 s**, measure **`cN_home`**.

---

## Metrics Reported

Parsed from `adb shell dumpsys meminfo com.vesper.home`:

| Column | Source in `dumpsys meminfo` | Notes |
|---|---|---|
| **TOTAL PSS** | `TOTAL PSS:` (KB → MB) | Primary memory budget metric (target `< 200 MB` idle, clearly lower under Nuvio). |
| **Native Heap** | `App Summary → Native Heap:` | Decoded bitmaps (`Img`, `HeroWall`, shelf covers, Lyrics Ambient blur, `MediaBridge` art). |
| **Graphics** | `App Summary → Graphics:` | HWUI / Skia `GL mtrack` textures and surfaces. |
| **Views** | `Objects → Views:` | Attached view count (catches leaked overlays or unpruned row views). |

---

## Deferred Items

### Phase 2b Step 5 — Top-Bar Pill as Remote for Other Spotify Connect Devices
- **Status:** Deferred (not implemented).
- **Reason:** Quota risk on Spotify's Personal / Development Mode tier. Keeping the Top-Bar Now Playing pill backed exclusively by `MediaBridgeService` (local `MediaSessionManager`) uses **0 Web API calls**. Polling `GET /v1/me/player` for remote devices (e.g. desktop PC playback) consumes ~120–360 requests/hour of the shared developer-account quota while Home is visible and risks triggering `429 QUOTA_EXCEEDED`, which would also lock out the Music shelf. Revisit only with an opt-in Settings toggle and event-driven / ≥60 s polling ceiling.
