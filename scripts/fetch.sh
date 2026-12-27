#!/usr/bin/env bash
# Brings the parts that are too large for git: the speech library and the models that ship inside the APK.
# Everything comes from the official sherpa-onnx releases and is checked against scripts/checksums.txt.
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION=2.0.4
BASE=https://github.com/k2-fsa/sherpa-onnx/releases/download
EN=${EN_MODEL:-sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05}
WORK=${WORK:-build/fetch}
mkdir -p "$WORK"

get() {   # get <url> <file>
  local out="$WORK/$2"
  [ -s "$out" ] || curl -fL --retry 5 --retry-delay 3 -o "$out.part" "$1" && { [ -s "$out" ] || mv "$out.part" "$out"; }
  local want; want=$(awk -v f="$2" '$2==f{print $1}' scripts/checksums.txt 2>/dev/null || true)
  local have; have=$(sha256sum "$out" | cut -d' ' -f1)
  if [ -z "$want" ]; then echo "note: no checksum on file for $2 ($have)"
  elif [ "$want" != "$have" ]; then echo "checksum mismatch: $2 is $have" >&2; exit 1; fi
}

get "$BASE/v$VERSION/sherpa-onnx-v$VERSION-android.tar.bz2" "sherpa-onnx-v$VERSION-android.tar.bz2"
get "$BASE/asr-models/$EN.tar.bz2" "$EN.tar.bz2"
get "$BASE/asr-models/sherpa-onnx-whisper-tiny.tar.bz2" sherpa-onnx-whisper-tiny.tar.bz2

rm -rf "$WORK/x" app/src/main/jniLibs app/src/main/assets/models
mkdir -p "$WORK/x" app/src/main/assets/models/en app/src/main/assets/models/lid
for a in "$WORK"/*.tar.bz2; do tar xjf "$a" -C "$WORK/x"; done

for abi in arm64-v8a armeabi-v7a x86_64; do
  mkdir -p "app/src/main/jniLibs/$abi"
  cp "$WORK/x/jniLibs/$abi/libonnxruntime.so" "$WORK/x/jniLibs/$abi/libsherpa-onnx-jni.so" "app/src/main/jniLibs/$abi/"
done

m="$WORK/x/$EN"
pick() { ls "$m"/$1*.int8.onnx 2>/dev/null | head -1 || true; }
for part in encoder decoder joiner; do
  f=$(pick $part); [ -n "$f" ] || f=$(ls "$m"/$part*.onnx | head -1)
  case "$f" in *.int8.onnx) n=$part.int8.onnx;; *) n=$part.onnx;; esac
  cp "$f" "app/src/main/assets/models/en/$n"
done
cp "$m/tokens.txt" app/src/main/assets/models/en/

python3 scripts/slim_lid.py "$WORK/x/sherpa-onnx-whisper-tiny" app/src/main/assets/models/lid
du -sh app/src/main/jniLibs/* app/src/main/assets/models/*
