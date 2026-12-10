#!/bin/bash
# Builds VesperHome.apk without Gradle.
# Needs: JDK 17+, Python 3, and the Android SDK (build-tools 30+ and platform android-30).
#   ANDROID_HOME   path to the Android SDK            (default: ~/Android/Sdk)
#   BUILD_TOOLS    build-tools version to use         (default: newest installed)
#   VERSION_NAME   e.g. 1.2.3 (default: versionName in AndroidManifest.xml); the build number follows (102030)
#   Signing: see sign.sh (your release key, or your own local key)
set -e
cd "$(dirname "$0")"
if [ -z "$JAVA_HOME" ] && [ -d /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home ]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if [ -z "$ANDROID_HOME" ] && [ -z "$ANDROID_SDK_ROOT" ]; then
  if [ -d "$HOME/Library/Android/sdk" ]; then SDK="$HOME/Library/Android/sdk"
  else SDK="$HOME/Android/Sdk"; fi
else
  SDK="${ANDROID_HOME:-$ANDROID_SDK_ROOT}"
fi
BTV="${BUILD_TOOLS:-$(ls "$SDK/build-tools" | sort -V | tail -1)}"
BT="$SDK/build-tools/$BTV"
JAR="$SDK/platforms/android-30/android.jar"
[ -f "$JAR" ] || JAR="$(ls -d "$SDK"/platforms/android-3*/android.jar | sort -V | tail -1)"
VN="${VERSION_NAME:-$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' AndroidManifest.xml)}"
# Build number from the version, so every machine and CI build of a version gets the same number:
#   1.2.3 -> 102030, and a test build 1.4.0-beta.N -> 103990 + N (N = 1-9), just below its release (104000).
# Test builds past beta.9 keep 103999: adb install -r takes the same number, and the release stays above them.
# Until 1.3.3 it was 1.2.3 -> 10203, and the first 1.4.0 test build went out as 10400: x10 keeps every new
# number above those, so Android (and the 1-click updater) takes the next build as an update.
IFS=. read -r V_MA V_MI V_PA <<<"$VN"; V_PA="${V_PA%%[!0-9]*}"
V_CORE=$(( (10#${V_MA:-0} * 10000 + 10#${V_MI:-0} * 100 + 10#${V_PA:-0}) * 10 ))
case "$VN" in
  *-*) V_PRE="${VN##*[!0-9]}"; V_PRE=$(( 10#${V_PRE:-1} )); [ "$V_PRE" -ge 1 ] || V_PRE=1; [ "$V_PRE" -le 9 ] || V_PRE=9
       V_CORE=$(( V_CORE - 10 + V_PRE )) ;;
esac
VC="${VERSION_CODE:-$V_CORE}"
echo "SDK: $SDK  build-tools: $BTV  platform: $JAR"
[ -f "$JAR" ] || { echo "ERROR: Android platform jar not found: $JAR" >&2; exit 1; }
[ -x "$BT/aapt2" ] || [ -x "$BT/aapt2.exe" ] || { echo "ERROR: aapt2 not found in $BT" >&2; exit 1; }
[ -f "$BT/lib/d8.jar" ] || { echo "ERROR: d8.jar not found in $BT/lib" >&2; exit 1; }
[ -x "$BT/zipalign" ] || [ -x "$BT/zipalign.exe" ] || { echo "ERROR: zipalign not found in $BT" >&2; exit 1; }
PYTHON=""
for cand in python3 python; do
  if command -v "$cand" >/dev/null 2>&1 && "$cand" -c "import sys" >/dev/null 2>&1; then
    PYTHON="$cand"
    break
  fi
done
[ -n "$PYTHON" ] || { echo "ERROR: Python 3 (python3 or python) is required for strip_mp.py" >&2; exit 1; }
IS_MINGW=0
CP_SEP=":"
case "$(uname -s)" in
  MINGW*|MSYS*) IS_MINGW=1; CP_SEP=";" ;;
esac
rm -rf build && mkdir -p build/res build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res/res.zip
"$BT/aapt2" link -I "$JAR" -A assets --manifest AndroidManifest.xml -o build/base.apk build/res/res.zip \
    --java build/gen --min-sdk-version 26 --target-sdk-version 35 --version-code "$VC" --version-name "$VN" --replace-version --auto-add-overlay
LAMBDA="$BT/core-lambda-stubs.jar"
JAVAC_BOOT="$JAR"
JAVAC_CP="$JAR:$LAMBDA"
if [ "$IS_MINGW" -eq 1 ]; then
  JAVAC_BOOT="$(cygpath -w "$JAR")"
  JAVAC_CP="$(cygpath -w "$JAR");$(cygpath -w "$LAMBDA")"
fi
javac -nowarn -Xlint:-options -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAVAC_BOOT" -classpath "$JAVAC_CP" \
    -d build/classes $(find src build/gen -name '*.java')
"$PYTHON" strip_mp.py build/classes
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk
if command -v zip >/dev/null 2>&1; then
  (cd build/dex && zip -q -j ../unsigned.apk classes.dex)
elif [ "$IS_MINGW" -eq 1 ]; then
  (cd build/dex && "${JAVA_HOME:+$JAVA_HOME/bin/}jar" uf0 ../unsigned.apk classes.dex)
else
  echo "ERROR: zip is required to package classes.dex" >&2
  exit 1
fi
"$BT/zipalign" -f -p 4 build/unsigned.apk build/aligned.apk
"$(pwd)/sign.sh" build/aligned.apk build/VesperHome.apk
"$BT/zipalign" -c -v 4 build/VesperHome.apk >/dev/null
ls -la build/VesperHome.apk
