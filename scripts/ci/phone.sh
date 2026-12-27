#!/usr/bin/env bash
# phone.sh <name>. The phone as a microphone: an emulated phone hears the film and sends the lines on.
set -uo pipefail
P=com.abdo.livesubs.tv C=com.abdo.livesubs OUT=out/$1
mkdir -p $OUT
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
tap() {   # tap <text on the screen, or a class name>
  local at=""
  for try in 1 2 3 4 5 6 7 8; do
    at=$(where "$1"); [ -n "$at" ] && break
    adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS > /dev/null; sleep 4      # "System is not responding"
  done
  echo "tap $1 at $at"; [ -n "$at" ] && adb shell input tap $at
}
where() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1; adb pull /sdcard/ui.xml /tmp/ui.xml > /dev/null 2>&1
  python3 - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as E
for n in E.parse('/tmp/ui.xml').iter('node'):
    if sys.argv[1] in n.get('text', '') or sys.argv[1] == n.get('class'):
        a, b, c, d = map(int, re.findall(r'\d+', n.get('bounds'))); print((a + c) // 2, (b + d) // 2); break
PY
}
adb root; sleep 4; adb wait-for-device
adb install -r -g release-x86.apk
adb logcat -G 8M; adb logcat -b all -c
python3 scripts/ci/receiver.py > $OUT/lines.txt 2>&1 & R=$!
adb emu avd hostmicon; adb shell getprop | grep -i "audio" | head -20
python3 scripts/ci/speak.py clip.mp4 > $OUT/speak.txt 2>&1 & TV=$!
adb shell am start -W -n $P/$C.MainActivity; sleep 4; shot home
tap "الهاتف كميكروفون"; sleep 3; shot listen
tap android.widget.EditText; sleep 2
adb shell input keyevent MOVE_END; adb shell input text 10.0.2.2; sleep 1; shot typed
adb shell input keyevent ENTER
for i in $(seq -w 1 14); do sleep 5; shot sending-$i; done
adb shell dumpsys audio | grep -i -A8 "recording activity" | head -20
adb shell dumpsys media.audio_flinger | grep -A14 "^Input thread" | head -30
tap "إيقاف"; sleep 2
echo "=== the voice"; tail -5 $OUT/speak.txt
echo "=== lines that reached the receiver"; cat $OUT/lines.txt
echo "=== without a receiver, on the phone itself"
adb shell am force-stop $P; adb shell am start -W -n $P/$C.ListenActivity; sleep 3
tap "على هذا الهاتف فقط"
kill $TV; sleep 8; python3 scripts/ci/speak.py clip.mp4 > $OUT/speak.txt 2>&1 & TV=$!
for i in $(seq -w 1 12); do sleep 4; shot alone-$i; done
adb shell dumpsys media.audio_flinger | grep -A30 "^Input thread" | head -50
tap "إيقاف"; sleep 2; tail -3 $OUT/speak.txt
kill $R $TV
adb logcat -d -s LiveSubs:V AndroidRuntime:E DEBUG:E > $OUT/phone.log; grep -v page: $OUT/phone.log | cut -c1-240
adb logcat -d -b crash > $OUT/crash.log; head -c 8000 $OUT/crash.log
true
