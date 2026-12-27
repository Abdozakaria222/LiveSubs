#!/usr/bin/env bash
set -uo pipefail
P=com.abdo.livesubs.tv C=com.abdo.livesubs OUT=forensic; mkdir -p $OUT
adb root; sleep 3; adb wait-for-device
{ adb shell cat /system/etc/cpuinfo.arm64.txt; adb shell cat /system/etc/cpuinfo.arm.txt; adb shell cat /proc/cpuinfo
  adb shell 'ls -la /sys/devices/system/cpu /sys/devices/system/cpu/cpu0 /sys/devices/system/cpu/cpu0/*; for f in possible present online kernel_max; do echo "$f: $(cat /sys/devices/system/cpu/$f)"; done; cat /sys/devices/system/cpu/cpu*/topology/*'; } > $OUT/cpu.txt 2>&1
for abi in arm64-v8a armeabi-v7a; do
  adb uninstall $P > /dev/null 2>&1; adb shell 'rm -f /data/tombstones/*'
  adb install -r -g --abi $abi LiveSubs.apk
  adb logcat -c
  adb shell am start -W -n $P/$C.CheckActivity; sleep 25
  adb logcat -d > $OUT/$abi.log
  mkdir -p $OUT/$abi; adb pull /data/tombstones $OUT/$abi/ > /dev/null; ls -la $OUT/$abi/tombstones
done
true
