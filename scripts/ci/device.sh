#!/usr/bin/env bash
# device.sh <name> <apk>: one APK on one Android version. The device page, subtitles over another app, the on/off
# icon, the player, and a French film. Pictures and logs go to out/<name>.
set -uo pipefail
NAME=$1 APK=$2
P=com.abdo.livesubs.tv C=com.abdo.livesubs OUT=out/$1
mkdir -p "$OUT"
adb() { timeout 150 "$(type -P adb)" "$@"; }        # one answer that never comes must not stop the whole test
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
logs() {
  adb logcat -d -s LiveSubs:V AndroidRuntime:E DEBUG:E chromium:E > "$OUT/$1.log"
  grep -v "chromium\|page:" "$OUT/$1.log" | cut -c1-260
  adb logcat -c
}

[ "$(adb shell id -u | tr -d '\r')" = 0 ] || { adb root; sleep 4; adb wait-for-device; }
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
{ echo "Android $(adb shell getprop ro.build.version.release), API $API"; adb shell getprop ro.product.cpu.abilist
  adb shell dumpsys webviewupdate | grep "Current WebView"; adb shell cat /proc/meminfo | head -1; } | tee "$OUT/device.txt"
adb shell settings put global window_animation_scale 0
adb install -r -g -t test.apk
adb install -r -g "$APK"
adb shell dumpsys package $P | grep primaryCpuAbi
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell appops set $P PROJECT_MEDIA allow
adb shell "mkdir -p /data/data/$P/shared_prefs && echo '<?xml version=\"1.0\" encoding=\"utf-8\"?><map><string name=\"channels_app\">$P.test</string></map>' > /data/data/$P/shared_prefs/livesubs.xml && chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/shared_prefs && restorecon -R /data/data/$P/shared_prefs"
adb logcat -G 8M; adb logcat -b all -c

echo "=== $NAME: home and device page"
adb shell am start -W -n $P/$C.MainActivity; sleep 3; shot home
adb shell am start -W -n $P/$C.CheckActivity; sleep "${CHECK:-60}"; shot check
adb forward tcp:8765 tcp:8765; curl -s -m 60 http://127.0.0.1:8765/report.txt > "$OUT/report.txt"; sed -n '1,48p' "$OUT/report.txt"
logs check

if [ "$API" -ge 29 ]; then
  echo "=== $NAME: subtitles over another app"
  adb shell am force-stop $P
  adb shell am start -W -n $P/$C.MainActivity --ez start_now true
  for i in $(seq -w 1 12); do sleep 5; shot live-$i; done
  echo "=== $NAME: off and on again with the icon"
  adb shell am start -n $P/$C.ToggleActivity; sleep 4; shot icon-off
  adb shell am start -n $P/$C.ToggleActivity
  for i in 1 2 3 4 5; do sleep 5; shot icon-on-$i; done
  logs live
fi

adb shell am force-stop $P; adb shell am force-stop $P.test
python3 -m http.server 8099 > /dev/null 2>&1 & FILES=$!
adb reverse tcp:8099 tcp:8099
if [ -n "${SLOW:-}" ]; then
  echo "=== $NAME: from here on with $SLOW% of one processor core"
  sudo mkdir -p /sys/fs/cgroup/slow && echo "${SLOW}000 100000" | sudo tee /sys/fs/cgroup/slow/cpu.max
  for p in $(pgrep -f qemu-system); do echo "$p" | sudo tee /sys/fs/cgroup/slow/cgroup.procs; done
fi
for clip in clip french; do
  echo "=== $NAME: player, $clip"
  # the container has no working video decoder
  [ -z "${SOUND_ONLY:-}" ] || ffmpeg -nostdin -loglevel error -y -i $clip.mp4 -vn -c copy -f mp4 sound.mp4 && [ -z "${SOUND_ONLY:-}" ] || mv sound.mp4 $clip.mp4
  adb shell am start -W -a android.intent.action.VIEW -t video/mp4 -d http://127.0.0.1:8099/$clip.mp4 -n $P/$C.PlayerActivity
  for i in $(seq -w 1 "$([ $clip = clip ] && echo 20 || echo 22)"); do sleep 5; shot $clip-$i; done
  logs $clip
  adb shell input keyevent BACK; sleep 2
done
kill $FILES

echo "=== $NAME: crashes"
adb logcat -d -b crash > "$OUT/crash.log"; head -c 12000 "$OUT/crash.log"
true
