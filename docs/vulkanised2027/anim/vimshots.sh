#!/usr/bin/env bash
# Every shot in shots.list, or the ones named, through vimshot.py into footage/vim/.
#   ROOT=<Borg checkout> MESA=<mesa checkout> vimshots.sh [name ...]
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=${ROOT:-$(git rev-parse --show-toplevel)}; MESA=${MESA:-$ROOT/mesa}
mkdir -p footage/vim
while read -r name file line; do
  [[ -z $name || $name == \#* ]] && continue
  [[ $# -gt 0 && " $* " != *" $name "* ]] && continue
  [[ $file == mesa/* ]] && src=$MESA/${file#mesa/} || src=$ROOT/$file
  python3 anim/vimshot.py "$src" "$line" footage/vim/$name.png && echo "footage/vim/$name.png"
done < anim/shots.list
