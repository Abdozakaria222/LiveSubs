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
  sleep 150                                      # Google's own apps update themselves right after the first start
  adb logcat -G 8M; adb logcat -b all -c
  adb shell am instrument -w -e minutes "${MINUTES:-6}" -e class $C.WebTranslateTest $P.test/androidx.test.runner.AndroidJUnitRunner
  adb logcat -d -s LiveSubs:V chromium:E AndroidRuntime:E | grep -v tile_manager > "$OUT/web.log"; tail -30 "$OUT/web.log"
  echo "=== why did a process end"
  adb logcat -d -b crash | tail -80
  adb logcat -d -b events | grep -E "am_kill|am_proc_died|am_crash|am_wtf|am_low" | tail -20
  adb logcat -d -b main,system | grep -v tile_manager | grep -E "livesubs|WebView|lowmemory|lmkd|Killing|died|DEBUG" | tail -60
  exit 0
fi

echo "=== screens"
adb shell am start -W -n $P/$C.MainActivity; sleep 4; shot 01-home
key DPAD_DOWN DPAD_DOWN; shot 02-home-focus
adb shell am start -W -n $P/$C.SettingsActivity; sleep 3; shot 03-settings
key DPAD_DOWN DPAD_DOWN DPAD_CENTER DPAD_CENTER; sleep 1; shot 04-settings-margin
adb shell am start -W -n $P/$C.CheckActivity; sleep 45; shot 05-check
key DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN DPAD_DOWN; sleep 1; shot 05-check-end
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

echo "=== a French channel, then an Arabic one"
adb shell am force-stop $P; adb shell am force-stop $P.test; adb logcat -c
adb shell am start -W -n $P/$C.MainActivity --ez start_now true; sleep 3
adb shell am start -S -n $P.test/$C.ChannelActivity --es clip languages.mp4
for i in $(seq -w 1 38); do sleep 5; shot lang-$i; done
adb logcat -d -s LiveSubs:V AndroidRuntime:E > "$OUT/lang.log"; grep -v page: "$OUT/lang.log" | cut -c1-260

echo "=== lines that a phone sends to the receiver"
adb shell am force-stop $P; adb shell am force-stop $P.test; adb shell am start -n $P.test/$C.ChannelActivity; sleep 2
adb shell am start-foreground-service -n $P/$C.CaptionService --ei mode 3; sleep 3; shot link-0
adb forward tcp:8765 tcp:8765
python3 - <<'PY' &
import socket, time
s = socket.create_connection(('127.0.0.1', 8765), 5)
say = lambda l: s.sendall((l + '\n').encode())
say('LIVESUBS/1 Galaxy Test'); print('LINK', s.recv(16))
time.sleep(4)
say('P\t1\tأخبرتك ألف مرة'); time.sleep(2)
say('D\t1\tأخبرتك ألف مرة ألا تفتح هذا الباب، لكنك لا تستمع إليّ أبدًا'); time.sleep(4)
s.close()
PY
sleep 2; shot link-1; sleep 3; shot link-2; sleep 1.5; shot link-3; wait $!; sleep 3; shot link-4
adb shell am force-stop $P

echo "=== the root helper records what another app plays"
adb shell am force-stop $P; adb shell am force-stop $P.test; adb shell am start -n $P.test/$C.ChannelActivity; sleep 3
APK=$(adb shell pm path $P | head -1 | sed 's/package://' | tr -d '\r')
for mode in mix 8; do
  adb shell "am force-stop $P.test; am start -n $P.test/$C.ChannelActivity > /dev/null; sleep 2; export CLASSPATH=$APK; timeout 9 app_process /system/bin $C.capture.RootRecorder $mode > /data/local/tmp/$mode.pcm 2> /data/local/tmp/$mode.err"
  adb pull /data/local/tmp/$mode.pcm /tmp/ > /dev/null; adb shell "tail -3 /data/local/tmp/$mode.err"
  python3 - /tmp/$mode.pcm $mode <<'PY'
import array, struct, sys
b = open(sys.argv[1], 'rb').read()
i = b.find(b'LSPCM1')
if i < 0: print('ROOT', sys.argv[2], 'no sound, bytes', len(b)); sys.exit()
rate, ch = struct.unpack('>ii', b[i+6:i+14])
x = array.array('h', b[i+14:i+14+(len(b)-i-14)//2*2])
print('ROOT', sys.argv[2], rate, 'Hz', ch, 'channels', round(len(x)/rate/ch, 1), 's, loudest', max(map(abs, x), default=0)/32768)
PY
done

echo "=== the same without the permission to draw over other apps"
adb shell am force-stop $P; adb shell appops set $P SYSTEM_ALERT_WINDOW deny
adb shell am start -W -n $P/$C.MainActivity --ez start_now true; sleep 4; shot pip-1
adb shell am start -n $P.test/$C.ChannelActivity; sleep 14; shot pip-2; sleep 6; shot pip-3
adb shell appops set $P SYSTEM_ALERT_WINDOW allow; adb shell am force-stop $P; adb shell am force-stop $P.test

echo "=== player with exact timing"
adb logcat -c
adb shell "rm -rf /data/data/$P/files/models/sherpa-onnx-streaming-zipformer-en-kroko* ; sed -i 's/name=.light. value=.true./name=\"light\" value=\"false\"/' /data/data/$P/shared_prefs/livesubs.xml"
python3 -m http.server 8099 > /dev/null 2>&1 & FILES=$!
adb shell am start -W -a android.intent.action.VIEW -t video/mp4 -d http://10.0.2.2:8099/clip.mp4 -n $P/$C.PlayerActivity
for i in $(seq -w 1 25); do sleep 2; shot player-$i; done
adb logcat -d -s LiveSubs:V AndroidRuntime:E ExoPlayerImplInternal:W > "$OUT/player.log"; cat "$OUT/player.log"
key BACK

echo "=== player with a live channel (MPEG transport stream, like most IPTV links)"
adb logcat -c
ffmpeg -nostdin -loglevel error -re -i clip.mp4 -c copy -f mpegts -listen 1 http://0.0.0.0:8098/live.ts & LIVE=$!
sleep 2
adb shell am start -W -a android.intent.action.VIEW -d http://10.0.2.2:8098/live.ts -n $P/$C.PlayerActivity
for i in $(seq -w 1 22); do sleep 2; shot stream-$i; done
adb logcat -d -s LiveSubs:V AndroidRuntime:E ExoPlayerImplInternal:W > "$OUT/stream.log"; cat "$OUT/stream.log"
kill $FILES $LIVE 2>/dev/null

echo "=== the release build, freshly installed; it must return to the channel by itself"
adb shell am force-stop $P.test
adb uninstall $P > /dev/null; adb install -r -g release-x86.apk
adb shell appops set $P SYSTEM_ALERT_WINDOW allow; adb shell appops set $P PROJECT_MEDIA allow
adb shell "mkdir -p /data/data/$P/shared_prefs && echo '<?xml version=\"1.0\" encoding=\"utf-8\"?><map><string name=\"channels_app\">$P.test</string></map>' > /data/data/$P/shared_prefs/livesubs.xml && chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/shared_prefs && restorecon -R /data/data/$P/shared_prefs"
adb logcat -c
adb shell am start -W -n $P/$C.MainActivity --ez start_now true
for i in $(seq -w 1 18); do sleep 2; shot release-$i; done
adb logcat -d -s LiveSubs:V AndroidRuntime:E > "$OUT/release.log"; cut -c1-250 "$OUT/release.log"

echo "=== crashes"
adb logcat -d -b crash > "$OUT/crash.log"; cat "$OUT/crash.log"
adb shell dumpsys meminfo $P | head -30; adb shell dumpsys meminfo | grep -iE "livesubs|webview" | head
[ ! -s "$OUT/crash.log" ] || ! grep -q "$P" "$OUT/crash.log"
