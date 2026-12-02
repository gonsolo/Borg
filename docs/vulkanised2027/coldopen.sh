#!/usr/bin/env bash
# The cold open: the Quake clip up to the Grunt's shot, then that frame frozen and darkened under a
# worn "BORG" as wide as the 800x480 picture.
#   coldopen.sh -> build/coldopen.mp4 (no sound; video.list puts the music under it)
set -euo pipefail
cd "$(dirname "$0")"
o=build/coldopen; mkdir -p $o
clip=footage/quake_grunt.mp4; cut=9.2; hold=4.5   # cut: just after the muzzle flash appears
python3 -c "
import sys
from fontTools.ttLib import TTFont
from fontTools.varLib.instancer import instantiateVariableFont
f = TTFont(sys.argv[1]); instantiateVariableFont(f, {'wght': 900},
  inplace=True); f.save(sys.argv[2])" \
  fonts/Cinzel.ttf $o/cinzel-black.ttf
ffmpeg -hide_banner -loglevel error -y -ss $(echo "$cut - 0.1" | bc) -i $clip \
  -frames:v 1 $o/last.png
m() { magick "$@"; }
S=1920x1080
m $o/last.png -modulate 38,55 $o/dark.png
# The word: wide capitals, narrowed, with rough edges, pits, scratches and a light chisel shading.
m -size $S xc:none -font $o/cinzel-black.ttf -pointsize 200 -kerning 39 -fill white \
  -gravity center -annotate +0-11 BORG -resize 84x100% -background none -extent $S $o/text.png
m $o/text.png -alpha extract -seed 2 -spread 5 -blur 0x1.5 -threshold 52% $o/edge.png
m -size $S xc: -seed 11 +noise Random -blur 0x3.5 \
  -colorspace gray -auto-level -threshold 33% $o/pits.png
m -size $S xc: -seed 5 +noise Random -motion-blur 0x40+20 \
  -colorspace gray -auto-level -threshold 14% $o/scratch.png
m $o/edge.png $o/pits.png -compose multiply -composite \
  $o/scratch.png -compose multiply -composite $o/alpha.png
m $o/alpha.png -blur 0x3 -shade 135x35 -auto-level +level 68%,100% $o/bevel.png
m -size $S xc: -seed 3 +noise Random -blur 0x5 \
  -colorspace gray -auto-level +level 80%,100% $o/tone.png
m -size $S xc:'#f1e9d9' $o/tone.png -compose multiply -composite \
  $o/bevel.png -compose multiply -composite $o/alpha.png \
  -alpha off -compose copy_opacity -composite $o/word.png
m $o/word.png -alpha extract -blur 0x9 -level 0,55% $o/shadow-a.png
m -size $S xc:black $o/shadow-a.png -alpha off -compose copy_opacity -composite \
  -channel A -evaluate multiply 0.85 +channel $o/word.png -compose over -composite $o/layer.png
# Freeze: darken over 1 s; the word fades in from 0.6 s and settles from 8 % larger.
ffmpeg -hide_banner -loglevel error -y -t $cut -i $clip -loop 1 -t $hold -i $o/last.png \
  -loop 1 -t $hold -i $o/dark.png -loop 1 -t $hold -i $o/layer.png -filter_complex "
  [2:v]format=rgba,fade=in:st=0:d=1:alpha=1[d];
  [1:v][d]overlay=format=auto[bg];
  [3:v]format=rgba,fade=in:st=0.6:d=1:alpha=1,
    scale=w='trunc(iw*(1+0.08*pow(max(0,1-max(0,t-0.6)/1.6),2))/2)*2':h=-2:eval=frame[w];
  [bg][w]overlay=x='(W-w)/2':y='(H-h)/2':eval=frame:format=auto,fps=30,format=yuv420p,setsar=1[f];
  [0:v]fps=30,format=yuv420p,setsar=1[c];
  [c][f]concat=n=2:v=1:a=0[v]" -map '[v]' -c:v libx264 -crf 14 -preset slow build/coldopen.mp4
echo "build/coldopen.mp4: $(ffprobe -v error -show_entries format=duration -of csv=p=0 \
  build/coldopen.mp4) s"
