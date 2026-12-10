@echo off
setlocal
cd /d "%~dp0"
set "ADB=%~dp0platform-tools\adb.exe"
if not exist "%ADB%" ( echo ADB is missing. Run get-adb.bat first. & pause & exit /b 1 )
if not exist config.bat ( echo No config yet - running setup-config.bat first. & call setup-config.bat )
set "IP="
call config.bat >nul 2>&1
if "%IP%"=="" ( echo config.bat has no device address. Run setup-config.bat to fix it. & pause & exit /b 1 )
set "B=%~dp0backup"
if not exist "%B%" mkdir "%B%"
"%ADB%" connect %IP% >nul 2>&1
"%ADB%" -s %IP% get-state >nul 2>&1 || ( echo Can't reach the device at %IP%. & echo - Is it on and on the same Wi-Fi? & echo - Android 11+ / Google TV ^(Mi Box S 2nd gen, Chromecast^): run pair-device.bat first. & echo - Otherwise run find-projector.bat, then setup-config.bat. & pause & exit /b 1 )
echo Installing Vesper Home...
if not exist VesperHome.apk ( echo Put VesperHome.apk next to this file first. & pause & exit /b 1 )
"%ADB%" -s %IP% install -r -g VesperHome.apk || ( pause & exit /b 1 )
set "P=com.vesper.home"
"%ADB%" -s %IP% shell pm grant %P% android.permission.READ_EXTERNAL_STORAGE >nul 2>&1
"%ADB%" -s %IP% shell pm grant %P% com.android.providers.tv.permission.READ_EPG_DATA >nul 2>&1
"%ADB%" -s %IP% shell pm grant %P% android.permission.READ_TV_LISTINGS >nul 2>&1
"%ADB%" -s %IP% shell pm grant %P% android.permission.DUMP >nul 2>&1
"%ADB%" -s %IP% shell appops set %P% GET_USAGE_STATS allow >nul 2>&1
rem -- remember what the Home button and home screen were before (only the first time) --
if not exist "%B%\home.txt" "%ADB%" -s %IP% shell "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -n 1" > "%B%\home.txt"
if not exist "%B%\a11y-services.txt" "%ADB%" -s %IP% shell settings get secure enabled_accessibility_services > "%B%\a11y-services.txt"
if not exist "%B%\a11y-enabled.txt" "%ADB%" -s %IP% shell settings get secure accessibility_enabled > "%B%\a11y-enabled.txt"
rem -- make Vesper the home screen; a tiny helper sends the remote's Home button to it (preserves other a11y services) --
"%ADB%" -s %IP% shell cmd package set-home-activity %P%/.HomeActivity
"%ADB%" -s %IP% shell "S=%P%/%P%.HomeButtonService; SH=%P%/.HomeButtonService; C=$(settings get secure enabled_accessibility_services | tr -d '\r\n'); OUT=''; IFS=:; for x in $C; do case $x in ''|null|$S|$SH) continue;; esac; OUT=${OUT:+$OUT:}$x; done; settings put secure enabled_accessibility_services ${OUT:+$OUT:}$S; settings put secure accessibility_enabled 1"
rem -- hand over your settings via the DUMP-protected ConfigReceiver (kept only on the device) --
set "X="
if not "%NAME%"=="" set X=%X% --es name "%NAME%"
if not "%TMDB_KEY%"=="" set X=%X% --es tmdb "%TMDB_KEY%"
if not "%LIVETV%"=="" set X=%X% --es livetv "%LIVETV%"
if not "%NEXTDNS_ID%"=="" set X=%X% --es nextdns_id "%NEXTDNS_ID%"
if not "%NEXTDNS_KEY%"=="" set X=%X% --es nextdns_key "%NEXTDNS_KEY%"
if not "%XPERIENCE_URL%"=="" set X=%X% --es xperience_url "%XPERIENCE_URL%"
if not "%TRAKT_CLIENT_ID%"=="" set X=%X% --es trakt_client_id "%TRAKT_CLIENT_ID%"
if not "%TRAKT_CLIENT_SECRET%"=="" set X=%X% --es trakt_client_secret "%TRAKT_CLIENT_SECRET%"
if not "%SPOTIFY_CLIENT_ID%"=="" set X=%X% --es spotify_client_id "%SPOTIFY_CLIENT_ID%"
if not "%X%"=="" "%ADB%" -s %IP% shell am broadcast -n %P%/.ConfigReceiver %X% >nul
"%ADB%" -s %IP% shell am start -a android.intent.action.MAIN -c android.intent.category.HOME -p %P% >nul
echo Done. Press Home on the remote.
echo To go back to the original home screen any time, run use-original-home.bat.
pause
