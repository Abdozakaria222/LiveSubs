#!/usr/bin/env bash
# The APK for receivers (ARM) on an Android 11 emulator that translates ARM code.
set -uo pipefail
P=com.abdo.livesubs.tv
C=com.abdo.livesubs
OUT=arm; mkdir -p $OUT
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }

adb root; sleep 3; adb wait-for-device
adb shell getprop ro.product.cpu.abilist | tee $OUT/device.txt
adb shell dumpsys webviewupdate | head -4 | tee -a $OUT/device.txt
adb shell settings put global window_animation_scale 0
adb install -r -g -t test.apk
adb logcat -G 16M; adb logcat -b crash -c
for abi in arm64-v8a armeabi-v7a; do
  echo "=== $abi"
  adb shell am force-stop $P.test; adb uninstall $P > /dev/null 2>&1
  adb install -r -g --abi $abi LiveSubs.apk
  adb shell dumpsys package $P | grep -i "cpuabi"
  adb shell appops set $P SYSTEM_ALERT_WINDOW allow; adb shell appops set $P PROJECT_MEDIA allow
  adb shell "mkdir -p /data/data/$P/shared_prefs && echo '<?xml version=\"1.0\" encoding=\"utf-8\"?><map><string name=\"channels_app\">$P.test</string></map>' > /data/data/$P/shared_prefs/livesubs.xml && chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/shared_prefs && restorecon -R /data/data/$P/shared_prefs"
  adb logcat -c
  adb shell am start -W -n $P/$C.CheckActivity; sleep 100; shot $abi-check
  adb shell input keyevent BACK; sleep 1; adb shell am force-stop $P
  adb shell am start -W -n $P/$C.MainActivity; sleep 5; shot $abi-home
  adb shell am start -W -n $P/$C.MainActivity --ez start_now true
  for i in $(seq -w 1 30); do sleep 5; shot $abi-film-$i; done
  adb logcat -d -s LiveSubs:V AndroidRuntime:E DEBUG:E > "$OUT/$abi-film.log"; cut -c1-230 "$OUT/$abi-film.log"
  echo "--- French"
  adb logcat -c; adb shell am force-stop $P; adb shell am force-stop $P.test
  adb shell am start -W -n $P/$C.MainActivity --ez start_now true; sleep 3
  adb shell am start -S -n $P.test/$C.ChannelActivity --es clip languages.mp4
  for i in $(seq -w 1 30); do sleep 6; shot $abi-french-$i; done
  adb logcat -d -s LiveSubs:V AndroidRuntime:E DEBUG:E > "$OUT/$abi-french.log"; cut -c1-230 "$OUT/$abi-french.log"
  adb shell dumpsys meminfo | grep -iE "livesubs|webview" | head -6
done
echo "=== crashes"
adb logcat -d -b crash > "$OUT/crash.log"; head -c 20000 "$OUT/crash.log"
true
