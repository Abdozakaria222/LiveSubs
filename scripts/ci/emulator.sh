#!/usr/bin/env bash
# Walks through the app on an Android 13 emulator with a television screen and keeps pictures and logs.
set -uo pipefail
P=com.abdo.livesubs.tv
C=com.abdo.livesubs
OUT=${OUT:-shots}
mkdir -p "$OUT"
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
key() { for k in "$@"; do adb shell input keyevent "$k"; sleep 0.4; done; }

adb root; sleep 3; adb wait-for-device
adb shell settings put global window_animation_scale 0
adb install -r -g app.apk
adb install -r -g -t test.apk
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell appops set $P PROJECT_MEDIA allow
adb shell settings put system user_rotation 0
adb logcat -c

if [[ "${ONLY:-}" == *"[web]"* ]]; then
  adb shell dumpsys webviewupdate | head -20
  adb shell am instrument -w -e class $C.WebTranslateTest $P.test/androidx.test.runner.AndroidJUnitRunner
  adb logcat -d -s LiveSubs:V chromium:V AndroidRuntime:E > "$OUT/web.log"; cat "$OUT/web.log"
  exit 0
fi

echo "=== screens"
adb shell am start -W -n $P/$C.MainActivity; sleep 4; shot 01-home
key DPAD_DOWN DPAD_DOWN; shot 02-home-focus
adb shell am start -W -n $P/$C.SettingsActivity; sleep 3; shot 03-settings
key DPAD_DOWN DPAD_DOWN DPAD_CENTER DPAD_CENTER; sleep 1; shot 04-settings-margin
adb shell am start -W -n $P/$C.CheckActivity; sleep 25; shot 05-check
adb forward tcp:8765 tcp:8765; curl -s -m 60 http://127.0.0.1:8765/report.txt > "$OUT/report.txt"; head -40 "$OUT/report.txt"
adb shell am start -W -n $P/$C.ListenActivity; sleep 2; shot 06-listen
adb shell am start -W -n $P/$C.OpenActivity; sleep 2; shot 07-open
key BACK BACK BACK BACK BACK

echo "=== translation of film lines"
adb shell am instrument -w -e class $C.TranslateTest $P.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/$P/files/translations.txt "$OUT/translations.txt" || adb shell cat /data/media/0/Android/data/$P/files/translations.txt > "$OUT/translations.txt"
cat "$OUT/translations.txt"

echo "=== live subtitles over another app"
adb logcat -c
# return to the stand-in channel app after pressing start
adb shell am force-stop $P
adb shell "run-as $P true" 2>/dev/null
adb shell "mkdir -p /data/data/$P/shared_prefs && echo '<?xml version=\"1.0\" encoding=\"utf-8\"?><map><string name=\"channels_app\">$P.test</string></map>' > /data/data/$P/shared_prefs/livesubs.xml && chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/shared_prefs && restorecon -R /data/data/$P/shared_prefs"
adb shell am start -W -n $P.test/$C.ChannelActivity; sleep 1
adb shell am start -W -n $P/$C.MainActivity --ez start_now true
sleep 3
adb shell am start -n $P.test/$C.ChannelActivity
for i in $(seq -w 1 45); do sleep 2; shot live-$i; done
adb logcat -d -s LiveSubs:V AndroidRuntime:E > "$OUT/live.log"
cat "$OUT/live.log"

echo "=== player with exact timing"
adb logcat -c
adb shell am force-stop $P.test
adb push clip.mp4 /sdcard/Movies/clip.mp4
adb shell am start -W -a android.intent.action.VIEW -t video/mp4 -d file:///sdcard/Movies/clip.mp4 -n $P/$C.PlayerActivity
for i in $(seq -w 1 40); do sleep 2; shot player-$i; done
adb logcat -d -s LiveSubs:V AndroidRuntime:E ExoPlayerImplInternal:W > "$OUT/player.log"
cat "$OUT/player.log"

echo "=== crashes"
adb logcat -d -b crash > "$OUT/crash.log"; cat "$OUT/crash.log"
adb shell dumpsys meminfo $P | head -30
[ ! -s "$OUT/crash.log" ] || ! grep -q "$P" "$OUT/crash.log"
