#!/usr/bin/env bash
# OpenROAD's global placement of Borg (docs/images/placement_animation.gif) in the video's look:
# dark ground, the section label, a caption; the last frame held 2 s. -> build/placement.mp4
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p build
B=fonts/Lato-Bold.ttf; R=fonts/Lato-Regular.ttf
t() {   # a line of text at y = $6, from a file so that no character needs escaping
  printf '%s' "$2" > build/placement-$6.txt
  echo "drawtext=fontfile=$1:textfile=build/placement-$6.txt:fontsize=$3:fontcolor=$4:"`
    `"x=$5:y=$6:alpha='$7'"
}
in="min(1,max(0,(t-1.5)/0.8))"
ffmpeg -hide_banner -loglevel error -y -i ../images/placement_animation.gif -filter_complex "
  [0:v]scale=1760:-2:flags=lanczos,tpad=stop_mode=clone:stop_duration=2,fps=30[g];
  color=c=0x121212:s=1920x1080:r=30[bg]; [bg][g]overlay=(W-w)/2:140:shortest=1,
  $(t $B 'WHAT BORG IS' 32 0xD8435A 59 50 1),
  $(t $B 'An earlier Borg, placed as a chip' 42 0xEDE7DC 80 920 "$in"),
  $(t $R "OpenROAD's global placement (April 2026, with TinyQV); colours are Chisel modules" \
      32 0x8E8880 80 980 "$in"),format=yuv420p" \
  -c:v libx264 -crf 16 -preset slow build/placement.mp4
echo "build/placement.mp4: $(ffprobe -v error -show_entries format=duration -of csv=p=0 \
  build/placement.mp4) s"
