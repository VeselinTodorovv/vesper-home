#!/usr/bin/env bash
# Vesper OS — Standard Memory Benchmark
# Runs an identical, reproducible warm-up + 5-cycle Nuvio benchmark via ADB
# and writes the report table to .agent-tmp/membench-<label>.txt.
#
# Usage:
#   ./tools/membench.sh <adb-serial> [label]
# Example:
#   ./tools/membench.sh 192.168.0.5:43209
#   ./tools/membench.sh 192.168.0.5:43209 phase1b-done

set -euo pipefail

if [[ $# -lt 1 || -z "${1:-}" ]]; then
    echo "Usage: $0 <adb-serial> [label]" >&2
    exit 1
fi

SERIAL="$1"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
COMMIT="$(git -C "$ROOT" rev-parse --short HEAD 2>/dev/null || echo "unknown")"
LABEL="${2:-$COMMIT}"
OUT_DIR="$ROOT/.agent-tmp"
OUT_FILE="$OUT_DIR/membench-${LABEL}.txt"
PKG="com.vesper.home"
NUVIO_PKG="com.nuvio.tv"

mkdir -p "$OUT_DIR"

# Locate adb (supports Git Bash on Windows as well as macOS/Linux)
ADB="${ADB:-}"
if [[ -z "$ADB" ]]; then
    if command -v adb >/dev/null 2>&1; then
        ADB="adb"
    elif [[ -n "${ANDROID_HOME:-}" && -x "$ANDROID_HOME/platform-tools/adb.exe" ]]; then
        ADB="$ANDROID_HOME/platform-tools/adb.exe"
    elif [[ -n "${ANDROID_HOME:-}" && -x "$ANDROID_HOME/platform-tools/adb" ]]; then
        ADB="$ANDROID_HOME/platform-tools/adb"
    elif [[ -x "/e/dev/Android/Sdk/platform-tools/adb.exe" ]]; then
        ADB="/e/dev/Android/Sdk/platform-tools/adb.exe"
    else
        echo "ERROR: adb not found. Set ADB or ANDROID_HOME." >&2
        exit 1
    fi
fi

# Auto-connect wireless debugging targets if not already attached
if [[ "$SERIAL" == *:* ]]; then
    "$ADB" connect "$SERIAL" >/dev/null 2>&1 || true
fi

if [[ "$("$ADB" -s "$SERIAL" get-state 2>/dev/null | tr -d '\r')" != "device" ]]; then
    echo "ERROR: ADB device '$SERIAL' is not online." >&2
    exit 1
fi

adb_s() {
    "$ADB" -s "$SERIAL" "$@"
}

key() {
    adb_s shell input keyevent "$1" >/dev/null
}

# Parse TOTAL PSS, Native Heap, Graphics (App Summary, KB -> MB), and Views
TABLE_ROWS=()
NUVIO_PSS_SUM=0
HOME_PSS_SUM=0
NUVIO_COUNT=0
HOME_COUNT=0

measure() {
    local stage="$1"
    local dump
    dump="$(adb_s shell dumpsys meminfo "$PKG" | tr -d '\r')"
    local parsed
    parsed="$(awk '
        /App Summary/ { in_summary = 1; next }
        in_summary && /Native Heap:/ { native_kb = $3 }
        in_summary && /Graphics:/    { gfx_kb = $2 }
        /TOTAL PSS:/ {
            for (i = 1; i <= NF; i++) {
                if ($i == "PSS:" && (i + 1) <= NF) { pss_kb = $(i + 1); break }
            }
        }
        /^[[:space:]]*Views:/ { views = $2 }
        END {
            printf "%.1f %.1f %.1f %d\n", pss_kb/1024.0, native_kb/1024.0, gfx_kb/1024.0, views+0
        }
    ' <<< "$dump")"

    local pss native gfx views
    read -r pss native gfx views <<< "$parsed"
    local line
    line="$(printf "| %-14s | %14s | %16s | %13s | %6s |" "$stage" "${pss} MB" "${native} MB" "${gfx} MB" "$views")"
    TABLE_ROWS+=("$line")
    echo "  $line"

    if [[ "$stage" == *_nuvio ]]; then
        NUVIO_PSS_SUM="$(awk -v a="$NUVIO_PSS_SUM" -v b="$pss" 'BEGIN { printf "%.3f", a + b }')"
        NUVIO_COUNT=$((NUVIO_COUNT + 1))
    elif [[ "$stage" == *_home ]]; then
        HOME_PSS_SUM="$(awk -v a="$HOME_PSS_SUM" -v b="$pss" 'BEGIN { printf "%.3f", a + b }')"
        HOME_COUNT=$((HOME_COUNT + 1))
    fi
}

spotify_is_playing() {
    local ms
    ms="$(adb_s shell dumpsys media_session | tr -d '\r')"
    awk '
        /package=com\.spotify\.tv\.android/ { in_sp = 1; next }
        /package=/ && !/package=com\.spotify\.tv\.android/ { in_sp = 0 }
        in_sp && /state=PlaybackState \{state=PLAYING\(3\)/ { found = 1 }
        END { exit(found ? 0 : 1) }
    ' <<< "$ms"
}

echo "=== Vesper OS Memory Benchmark (label=$LABEL, commit=$COMMIT, device=$SERIAL) ==="
echo "  | Stage          |      TOTAL PSS |      Native Heap |      Graphics |  Views |"
echo "  |----------------|----------------|------------------|---------------|--------|"

# 1. Cold start -> wait 10s -> measure cold idle
adb_s shell am force-stop "$PKG" >/dev/null
sleep 1
adb_s shell am start -W -n "$PKG/.HomeActivity" >/dev/null
sleep 10
measure "cold_idle"

# 2. Open shelves & scroll through every shelf row including Music
key KEYCODE_DPAD_DOWN
sleep 0.5
key KEYCODE_DPAD_DOWN
sleep 1.5
for _ in 1 2 3 4 5 6 7 8 9 10; do
    key KEYCODE_DPAD_DOWN
    sleep 0.8
done
sleep 1.5

# 3. Open Netflix folder (Streaming row = row 3, tile 0), wait for rows, back out
key KEYCODE_HOME
sleep 1
key KEYCODE_DPAD_DOWN
sleep 0.4
key KEYCODE_DPAD_DOWN
sleep 0.6
for _ in 1 2 3; do
    key KEYCODE_DPAD_DOWN
    sleep 0.35
done
key KEYCODE_DPAD_CENTER
sleep 6
key KEYCODE_BACK
sleep 1.5

# 4. Focus The Matrix tile (Film Collections = row 5, tile 10) for 5s
key KEYCODE_DPAD_DOWN
sleep 0.35
key KEYCODE_DPAD_DOWN
sleep 0.5
for _ in 1 2 3 4 5 6 7 8 9 10; do
    key KEYCODE_DPAD_RIGHT
    sleep 0.15
done
sleep 5

# 5. Open Lyrics Ambient 10s if Spotify is currently playing; skip gracefully otherwise
LYRICS_NOTE="skipped (Spotify not playing)"
if spotify_is_playing; then
    LYRICS_NOTE="opened 10s (Spotify playing)"
    key KEYCODE_HOME
    sleep 0.8
    key KEYCODE_DPAD_UP
    sleep 0.4
    key KEYCODE_DPAD_LEFT
    sleep 0.4
    key KEYCODE_DPAD_UP
    sleep 10
    key KEYCODE_BACK
    sleep 1
fi

# 6. Back to Home, wait 5s -> measure warm idle
key KEYCODE_HOME
sleep 5
measure "warm_idle"

# 7. Five cycles: launch Nuvio 10s -> measure under Nuvio -> Home 5s -> measure Home return
for c in 1 2 3 4 5; do
    adb_s shell monkey -p "$NUVIO_PKG" -c android.intent.category.LEANBACK_LAUNCHER 1 >/dev/null 2>&1
    sleep 10
    measure "c${c}_nuvio"
    key KEYCODE_HOME
    sleep 5
    measure "c${c}_home"
done

AVG_NUVIO="$(awk -v s="$NUVIO_PSS_SUM" -v n="$NUVIO_COUNT" 'BEGIN { printf "%.1f", (n>0 ? s/n : 0) }')"
AVG_HOME="$(awk -v s="$HOME_PSS_SUM" -v n="$HOME_COUNT" 'BEGIN { printf "%.1f", (n>0 ? s/n : 0) }')"

{
    echo "# Vesper OS Memory Benchmark"
    echo "Date:           $(date -u '+%Y-%m-%d %H:%M:%S UTC')"
    echo "Label:          $LABEL"
    echo "Commit:         $COMMIT"
    echo "Device:         $SERIAL"
    echo "Lyrics Ambient: $LYRICS_NOTE"
    echo ""
    echo "| Stage          |      TOTAL PSS |      Native Heap |      Graphics |  Views |"
    echo "|----------------|----------------|------------------|---------------|--------|"
    for row in "${TABLE_ROWS[@]}"; do
        echo "$row"
    done
    echo ""
    echo "5-cycle averages: under_nuvio=${AVG_NUVIO} MB, home_return=${AVG_HOME} MB"
} > "$OUT_FILE"

echo ""
echo "Lyrics Ambient: $LYRICS_NOTE"
echo "5-cycle averages: under_nuvio=${AVG_NUVIO} MB, home_return=${AVG_HOME} MB"
echo "Saved report to: $OUT_FILE"
