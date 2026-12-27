#!/usr/bin/env bash
# Screenshots become small JPEGs.
for f in out/*/*.png; do ffmpeg -nostdin -loglevel error -y -i "$f" -vf scale=1280:-2 -q:v 4 "${f%.png}.jpg"; rm -f "$f"; done
du -sh out
