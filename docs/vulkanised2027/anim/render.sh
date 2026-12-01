#!/usr/bin/env bash
# The manim scenes video.list uses, rendered when missing or older than their part file. One at a
# time: manim's text cache does not survive parallel runs. Outside the Nix shell, whose libraries
# break manim.
set -euo pipefail
cd "$(dirname "$0")"
for v in $(grep -o 'build/anim/videos/[^ ]*\.mp4' ../video.list); do
  part=$(echo "$v" | cut -d/ -f4); scene=$(basename "$v" .mp4)
  [[ -f ../$v && ../$v -nt $part.py && ../$v -nt style.py ]] && continue
  env -i HOME="$HOME" PATH=/usr/bin:/bin manim -r 1920,1080 --fps 30 --media_dir ../build/anim \
    --progress_bar none -v WARNING "$part.py" "$scene"
done
