#!/usr/bin/env bash
# The Video Vault video from build/slides.pdf and video.list: build/video.mp4, 1080p30.
# usage: video.sh (after `make slides`; `make video` does both)
set -euo pipefail
cd "$(dirname "$0")"
out=build/video
mkdir -p $out
rm -f $out/cut*.mp4
page() {
  if [[ $1 =~ ^[0-9]+$ ]]; then echo "$1"; return; fi
  local p; p=$(sed -n "s/^\\\\newlabel{$1}{{[^}]*}{\([0-9]*\)}.*/\1/p" build/slides.aux)
  [[ -n $p ]] || { echo "video.sh: no frame labelled $1" >&2; exit 1; }
  echo "$p"
}
fit="scale=1920:1080:force_original_aspect_ratio=decrease,pad=1920:1080:(ow-iw)/2:(oh-ih)/2"
enc=(-c:v libx264 -crf 20 -preset medium -pix_fmt yuv420p -r 30 -c:a aac -b:a 192k -ar 48000 -ac 2)
fades() { echo "fade=t=in:d=0.3,fade=t=out:st=$(echo "$1 - 0.3" | bc):d=0.3"; }
slide() { local p; p=$(page "$1"); pdftoppm -f "$p" -l "$p" -r 240 -png -singlefile \
  build/slides.pdf "$2"; }
n=0
music=
while read -r frame media secs sound parts <&3; do
  [[ -z $frame || $frame == \#* ]] && continue
  [[ $frame == music ]] && { music=$media; loud=$secs; bed=$sound; mparts=$parts; continue; }
  n=$((n + 1)); cut=$out/cut$(printf %03d $n).mp4
  case $media in
    *.m4a|*.wav|*.flac)   # the slide, under its take: half a second before, a second after
      slide "$frame" $out/slide
      ./clean_voice.sh "$media" $out/voice.wav > /dev/null
      d=$(echo "$(ffprobe -v error -show_entries format=duration -of csv=p=0 \
        $out/voice.wav) + 1.5" | bc)
      ffmpeg -hide_banner -loglevel error -y -loop 1 -t "$d" -i $out/slide.png -i $out/voice.wav \
        -vf "$fit:white,$(fades "$d")" -af "adelay=500:all=1,apad" -t "$d" "${enc[@]}" "$cut" ;;
    -)                    # the slide, silent
      slide "$frame" $out/slide
      ffmpeg -hide_banner -loglevel error -y -loop 1 -t "$secs" -i $out/slide.png \
        -f lavfi -t "$secs" -i anullsrc=r=48000:cl=stereo \
        -vf "$fit:white,$(fades "$secs")" -t "$secs" "${enc[@]}" "$cut" ;;
    *)                    # footage instead of the slide, looped or cut to its seconds,
                          # its own sound off
      if [[ -n ${sound:-} ]]; then
        a=(-i "$sound"); af="afade=t=in:d=0.3,afade=t=out:st=$(echo "$secs - 0.8" | bc):d=0.8,apad"
      else a=(-f lavfi -t "$secs" -i anullsrc=r=48000:cl=stereo); af=anull; fi
      ffmpeg -hide_banner -loglevel error -y -stream_loop -1 -t "$secs" -i "$media" "${a[@]}" \
        -map 0:v -map 1:a -vf "$fit:black,$(fades "$secs")" -af "$af" \
        -t "$secs" "${enc[@]}" "$cut" ;;
  esac
done 3< video.list
ls $out/cut*.mp4 | sed 's|^build/video/|file |' > $out/cuts.txt
ffmpeg -hide_banner -loglevel error -y -f concat -i $out/cuts.txt -c copy $out/cuts.mp4
if [[ -n $music ]]; then   # loud until $loud, then muffled at $bed; out over the last 3 s
  d=$(ffprobe -v error -show_entries format=duration -of csv=p=0 $out/cuts.mp4)
  IFS=, read -ra ps <<< "$mparts"; g="[1:a]asplit=${#ps[@]}"
  for k in "${!ps[@]}"; do g+="[p$k]"; done; g+=";"
  for k in "${!ps[@]}"; do a=${ps[k]%-*}; b=${ps[k]#*-}
    g+="[p$k]atrim=start=$a${b:+:end=$b},asetpts=PTS-STARTPTS[q$k];"; done
  m=q0; for ((k = 1; k < ${#ps[@]}; k++)); do g+="[$m][q$k]acrossfade=d=2[x$k];"; m=x$k; done
  up="clip((t-$loud+1)/2,0,1)"
  g+="[$m]asplit[f][b];[f]volume='1-$up':eval=frame[fv];"
  g+="[b]lowpass=f=1200,lowpass=f=1200,volume='$bed*$up':eval=frame[bv];"
  g+="[fv][bv]amix=inputs=2:normalize=0,afade=t=out:st=$(echo "$d - 3" | bc):d=3,apad[m];"
  g+="[0:a][m]amix=inputs=2:duration=first:normalize=0[a]"
  ffmpeg -hide_banner -loglevel error -y -i $out/cuts.mp4 -i "$music" -filter_complex "$g" \
    -map 0:v -map '[a]' -c:v copy -c:a aac -b:a 192k -movflags +faststart build/video.mp4
else
  mv $out/cuts.mp4 build/video.mp4
fi
echo "build/video.mp4: $n cuts, $(ffprobe -v error -show_entries format=duration -of csv=p=0 \
  build/video.mp4) s"
