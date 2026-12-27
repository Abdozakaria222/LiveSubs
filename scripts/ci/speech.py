#!/usr/bin/env python3
"""Compares streaming English models on open films (Blender, CC BY) and checks the slimmed language detector.
Prints everything to the log. Used while choosing the model that ships in the APK."""
import glob
import re
import subprocess
import sys
import time
from pathlib import Path

import numpy as np
import sherpa_onnx
import soundfile as sf

W = Path("build/speech")
W.mkdir(parents=True, exist_ok=True)
REL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models"

FILMS = {
    "tears_of_steel": ["https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov",
                       "https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt"],
    "sintel": ["https://download.blender.org/durian/movies/Sintel.2010.720p.mkv",
               "https://durian.blender.org/wp-content/content/subtitles/sintel_en.srt"],
    "elephants_dream": ["https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4", ""],
}
MODELS = {
    "x-asr-480": "sherpa-onnx-x-asr-480ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05",
    "x-asr-160": "sherpa-onnx-x-asr-160ms-streaming-zipformer-transducer-zh-en-punct-int8-2026-06-05",
    "kroko": "sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06",
}


def sh(cmd):
    print("+", cmd, flush=True)
    return subprocess.run(cmd, shell=True).returncode


def fetch(url, name):
    p = W / name
    if not p.exists() or p.stat().st_size == 0:
        sh(f"curl -fL --retry 3 -sS -o '{p}' '{url}'")
    return p if p.exists() and p.stat().st_size > 0 else None


def model(name):
    d = W / name
    if not d.exists():
        p = fetch(f"{REL}/{name}.tar.bz2", name + ".tar.bz2")
        sh(f"tar xjf '{p}' -C '{W}'")
        p.unlink()
    return d


def recognizer(d, threads):
    def pick(part):
        c = sorted(glob.glob(f"{d}/{part}*.int8.onnx")) or sorted(glob.glob(f"{d}/{part}*.onnx"))
        return c[0]
    return sherpa_onnx.OnlineRecognizer.from_transducer(
        tokens=f"{d}/tokens.txt", encoder=pick("encoder"), decoder=pick("decoder"), joiner=pick("joiner"),
        num_threads=threads, enable_endpoint_detection=True, rule1_min_trailing_silence=2.4,
        rule2_min_trailing_silence=0.7, rule3_min_utterance_length=25)


def transcribe(rec, x):
    s = rec.create_stream()
    out, probs, step = [], [], 800
    t0 = time.time()
    for i in range(0, len(x), step):
        s.accept_waveform(16000, x[i:i + step])
        while rec.is_ready(s):
            rec.decode_stream(s)
        if rec.is_endpoint(s):
            t = rec.get_result(s)
            if t.strip():
                out.append(t.strip())
                try:
                    probs += list(rec.ys_probs(s))
                except Exception:
                    pass
            rec.reset(s)
    t = rec.get_result(s)
    if t.strip():
        out.append(t.strip())
    return out, time.time() - t0, probs


def words(t):
    t = t.lower().replace("’", "'")
    t = re.sub(r"<[^>]+>|\[[^\]]*\]|\([^)]*\)", " ", t)
    return re.sub(r"[^a-z0-9' ]", " ", t).split()


def wer(ref, hyp):
    d = np.arange(len(hyp) + 1)
    for i, r in enumerate(ref, 1):
        prev, d[0] = d[0], i
        for j, h in enumerate(hyp, 1):
            prev, d[j] = d[j], min(d[j] + 1, d[j - 1] + 1, prev + (r != h))
    return d[-1] / max(1, len(ref))


def srt(p):
    keep = []
    for line in p.read_text(encoding="utf-8", errors="replace").splitlines():
        line = line.strip("\ufeff \t")
        if not line or line.isdigit() or "-->" in line:
            continue
        keep.append(line)
    return " ".join(keep)


def main():
    audio, refs = {}, {}
    for name, (video, sub) in FILMS.items():
        v = fetch(video, name + Path(video).suffix)
        if not v:
            print("no film", name)
            continue
        wav = W / f"{name}.wav"
        if not wav.exists():
            sh(f"ffmpeg -nostdin -loglevel error -y -i '{v}' -vn -ac 1 -ar 16000 '{wav}'")
        audio[name] = sf.read(str(wav), dtype="float32")[0]
        s = fetch(sub, name + ".srt") if sub else None
        if s:
            refs[name] = words(srt(s))
        print(name, f"{len(audio[name]) / 16000:.0f} s, reference words:", len(refs.get(name, [])))

    for label, repo in MODELS.items():
        try:
            d = model(repo)
        except Exception as e:
            print("no model", label, e)
            continue
        size = sum(f.stat().st_size for f in Path(d).glob("*") if f.is_file()) / 1e6
        for threads in (1, 2, 3):
            rec = recognizer(d, threads)
            x = audio.get("sintel", next(iter(audio.values())))[:16000 * 120]
            _, took, _ = transcribe(rec, x)
            print(f"SPEED {label}: {threads} threads, rtf {took / (len(x) / 16000):.3f}, {size:.0f} MB on disk", flush=True)
        rec = recognizer(d, 3)
        for name, x in audio.items():
            out, took, probs = transcribe(rec, x)
            w = f"{100 * wer(refs[name], words(' '.join(out))):.1f}%" if name in refs else "-"
            print(f"RESULT {label} {name}: wer {w}, mean log prob {np.mean(probs) if probs else 0:.2f}")
            (W / f"{name}.{label}.txt").write_text("\n".join(out))
            print("\n".join("    " + o for o in out), flush=True)

    # language detection: the slim files must agree with the original ones
    sh("bash -c 'cd build/speech && [ -d spoken-language-identification-test-wavs ] || "
       f"(curl -fL -sS {REL}/spoken-language-identification-test-wavs.tar.bz2 | tar xj)'")
    full = model("sherpa-onnx-whisper-tiny")

    def lid(enc, dec):
        return sherpa_onnx.SpokenLanguageIdentification(sherpa_onnx.SpokenLanguageIdentificationConfig(
            whisper=sherpa_onnx.SpokenLanguageIdentificationWhisperConfig(encoder=str(enc), decoder=str(dec), tail_paddings=300),
            num_threads=2))
    a = lid(full / "tiny-encoder.int8.onnx", full / "tiny-decoder.int8.onnx")
    b = lid("app/src/main/assets/models/lid/encoder.int8.onnx", "app/src/main/assets/models/lid/decoder.int8.onnx")

    def ask(s, x):
        st = s.create_stream()
        st.accept_waveform(16000, x)
        t0 = time.time()
        return s.compute(st), time.time() - t0
    good = same = n = 0
    for f in sorted(glob.glob(str(W / "spoken-language-identification-test-wavs/*.wav"))):
        x, sr = sf.read(f, dtype="float32")
        if x.ndim > 1:
            x = x[:, 0]
        if sr != 16000:
            x = np.interp(np.arange(0, len(x), sr / 16000), np.arange(len(x)), x).astype("float32")
        want = Path(f).name.split("-")[0]
        la, _ = ask(a, x[:16000 * 8])
        lb, t = ask(b, x[:16000 * 8])
        n += 1
        good += lb == want
        same += la == lb
        print(f"LID {want}: full {la}, slim {lb}, {t * 1000:.0f} ms")
    print(f"LID slim correct {good}/{n}, same as full {same}/{n}")


if __name__ == "__main__":
    sys.exit(main())
