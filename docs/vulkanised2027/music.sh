#!/usr/bin/env bash
# The music, fetched from SoundCloud into build/sound (the artists' own uploads, never committed):
# Home Fries' Alte Kaserne set, cut to the cold open's 16 s from 32:00, and eight tracks of Gon
# Solo's album Im Raum. Needs yt-dlp; a track already there is not fetched again.
set -euo pipefail
cd "$(dirname "$0")"
o=build/sound; mkdir -p $o/im_raum
kaserne=https://soundcloud.com/home-fries-472415724/home-fries-alte-kaserne-2026
[[ -f $o/alte_kaserne_32m00.m4a ]] || {
  yt-dlp -q --no-progress -f bestaudio -o "$o/alte_kaserne.%(ext)s" $kaserne
  mv $o/alte_kaserne.* $o/alte_kaserne.audio
  ffmpeg -hide_banner -loglevel error -y -ss 1920 -t 16 -i $o/alte_kaserne.audio \
    -c:a aac -b:a 192k $o/alte_kaserne_32m00.m4a
}
album=https://soundcloud.com/gon-solo-978373350/sets/im-raum
for t in 1:unendliche_weiten 5:geister 4:gluehen 2:abwaerts 9:klage 7:hammer_im_nebel \
         10:im_spiegel 8:schlusslicht; do
  f=$o/im_raum/${t#*:}.audio
  [[ -f $f ]] || { yt-dlp -q --no-progress -f bestaudio --playlist-items ${t%%:*} \
    -o "$f.%(ext)s" $album && mv "$f".* "$f"; }
done
echo "build/sound: the intro and $(ls $o/im_raum | wc -l) album tracks"
