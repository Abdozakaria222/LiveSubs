#!/usr/bin/env python3
"""Reduces Whisper tiny to what language detection needs.

Detection looks at one decoder step: the start token goes in and the scores of the language tokens come
out. The full decoder carries an 80 MB table for 51 865 words; only the rows of those few tokens are kept
here, which leaves the answers unchanged and the files about 20 MB.

usage: slim_lid.py <sherpa-onnx-whisper-tiny folder> <output folder>
"""
import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import numpy_helper

# languages a satellite viewer may meet; a shorter list also means fewer wild guesses on music
KEEP = ("en ar tr hi ur ko es fr de it pt ru ja zh fa he el nl pl uk ro bg sr hu cs sv da no fi az").split()


def main(src: Path, dst: Path) -> None:
    dst.mkdir(parents=True, exist_ok=True)
    enc = onnx.load(str(next(src.glob("*encoder.int8.onnx"))))
    dec = onnx.load(str(next(src.glob("*decoder.int8.onnx"))))
    meta = {p.key: p for p in enc.metadata_props}
    vocab = int(meta["n_vocab"].value)
    sot = int(meta["sot"].value)
    ids = [int(x) for x in meta["all_language_tokens"].value.split(",")]
    codes = meta["all_language_codes"].value.split(",")
    table = dict(zip(codes, ids))
    missing = [k for k in KEEP if k not in table]
    assert not missing, missing
    rows = [sot] + [table[k] for k in KEEP]

    touched = []
    for t in dec.graph.initializer:
        if len(t.dims) == 2 and t.dims[0] == vocab:
            small = numpy_helper.to_array(t)[rows]
        elif len(t.dims) == 2 and t.dims[1] == vocab:
            small = numpy_helper.to_array(t)[:, rows]
        elif len(t.dims) == 1 and t.dims[0] == vocab:
            small = numpy_helper.to_array(t)[rows]
        else:
            continue
        touched.append((t.name, list(t.dims)))
        t.CopyFrom(numpy_helper.from_array(np.ascontiguousarray(small), t.name))
    assert touched, "embedding table not found"
    print("reduced", touched)
    # shapes recorded for the old vocabulary would no longer match
    del dec.graph.value_info[:]
    for o in dec.graph.output:
        for d in o.type.tensor_type.shape.dim:
            if d.dim_value == vocab:
                d.dim_value = len(rows)

    new = {
        "n_vocab": len(rows), "sot": 0, "sot_sequence": "0,1,0", "eot": 0, "blank_id": 0, "translate": 0,
        "transcribe": 0, "no_timestamps": 0, "no_speech": 0, "non_speech_tokens": "0", "sot_prev": 0, "sot_lm": 0,
        "all_language_tokens": ",".join(str(i + 1) for i in range(len(KEEP))),
        "all_language_codes": ",".join(KEEP),
    }
    for k, v in new.items():
        if k in meta:
            meta[k].value = str(v)
    onnx.save(enc, str(dst / "encoder.int8.onnx"))
    onnx.save(dec, str(dst / "decoder.int8.onnx"))


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
