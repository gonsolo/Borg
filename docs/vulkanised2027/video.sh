#!/usr/bin/env bash
# The Video Vault video from build/slides.pdf and video.list: build/video.mp4, 1080p30.
# usage: video.sh (after `make slides`; `make video` does both)
set -euo pipefail
cd "$(dirname "$0")"
out=build/video
mkdir -p $out
[[ -n ${MUSIC_ONLY:-} ]] || rm -f $out/cut[0-9]*.mp4 $out/cuts.mp4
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
mf=(); ml=(); mr=()
while read -r frame media secs sound parts <&3; do
  [[ -z $frame || $frame == \#* ]] && continue
  [[ $frame == music ]] && { mf+=("$media"); ml+=("$secs"); mr+=("${sound:--}"); continue; }
  n=$((n + 1)); cut=$out/cut$(printf %03d $n).mp4
  [[ -n ${MUSIC_ONLY:-} ]] && continue   # only the music again, on the cuts of the last run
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
    *.png)                # a vim shot, still: its top-left 84 columns at 16:9
      ffmpeg -hide_banner -loglevel error -y -loop 1 -t "$secs" -i "$media" \
        -f lavfi -t "$secs" -i anullsrc=r=48000:cl=stereo \
        -vf "crop=iw*0.84:iw*0.84*9/16:0:0,scale=1920:1080,$(fades "$secs")" -t "$secs" \
        "${enc[@]}" "$cut" ;;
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
[[ -n ${MUSIC_ONLY:-} ]] || ls $out/cut*.mp4 | sed 's|^build/video/|file |' > $out/cuts.txt
[[ -n ${MUSIC_ONLY:-} ]] ||
  ffmpeg -hide_banner -loglevel error -y -f concat -i $out/cuts.txt -c copy $out/cuts.mp4
if [[ ${#mf[@]} -gt 0 ]]; then   # the tracks one after another, 3 s crossfades, out at the end
  d=$(ffprobe -v error -show_entries format=duration -of csv=p=0 $out/cuts.mp4)
  ins=(); g=""; t=0; nm=${#mf[@]}
  for k in "${!mf[@]}"; do
    ins+=(-i "${mf[k]}"); r=${mr[k]}; a=0
    if [[ $r == - ]]; then
      b=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "${mf[k]}")
    else a=${r%-*}; b=${r#*-}; fi
    len=$(echo "$b - $a" | bc); fin=$([[ $k == 0 ]] && echo 0.3 || echo 3)
    g+="[$((k + 1)):a]atrim=start=$a:end=$b,asetpts=PTS-STARTPTS,aresample=48000,"
    g+="aformat=channel_layouts=stereo,loudnorm=I=-16:TP=-1.5,volume=${ml[k]},"
    g+="highshelf=f=3000:g=$([[ ${ml[k]} == 1 ]] && echo 0 || echo -6),"
    g+="afade=t=in:d=$fin,afade=t=out:st=$(echo "$len - 3" | bc):d=3,"
    g+="adelay=$(echo "$t * 1000 / 1" | bc):all=1[m$k];"
    t=$(echo "$t + $len - 3" | bc)
  done
  for k in "${!mf[@]}"; do g+="[m$k]"; done
  g+="amix=inputs=$nm:duration=longest:normalize=0,afade=t=out:st=$(echo "$d - 3" | bc):d=3,"
  g+="apad[m];[0:a][m]amix=inputs=2:duration=first:normalize=0[a]"
  ffmpeg -hide_banner -loglevel error -y -i $out/cuts.mp4 "${ins[@]}" -filter_complex "$g" \
    -map 0:v -map '[a]' -c:v copy -c:a aac -b:a 192k -movflags +faststart build/video.mp4
else
  mv $out/cuts.mp4 build/video.mp4
fi
echo "build/video.mp4: $n cuts, $(ffprobe -v error -show_entries format=duration -of csv=p=0 \
  build/video.mp4) s"
