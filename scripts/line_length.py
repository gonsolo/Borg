#!/usr/bin/env python3
"""Lines of at most 100 columns (tabs to multiples of 8) in the tracked sources.

usage: line_length.py [path ...]     (run in a git checkout; default: every tracked file)
Data, vendor and generated files are left out (SKIP), and so are a line that is one word
and a line with a URL. Prints file:line:width for each longer line; exits 1 if there is one.
"""
import fnmatch, re, subprocess, sys

MAX = 100
SKIP = ['LICENSES/*', '*.svg', '*.xci', '*.prj', '*.xdc', '*.lpf', '*.patch', '*.log', '*.png',
        'scripts/borgc_corpus/*.txt', 'scripts/borgc_corpus/*/*.txt', 'scripts/borgvk_corpus/*.txt',
        'scripts/borgvk_corpus/*/*.txt', 'docs/evidence/*', '*/fonts/*']
# Lines an outside format keeps whole: `make help` greps one line per target, a PDK path in
# YAML cannot fold, riscv-opcodes has no line continuation.
KEEP = re.compile(r'^[\w./%-]+:.*## |pdk_dir::|^\$pseudo_op ')


def main():
    files = subprocess.run(['git', 'ls-files', '-z', '--', *sys.argv[1:]], capture_output=True,
                           text=True, check=True).stdout.split('\0')
    bad = 0
    for f in files:
        if not f or any(fnmatch.fnmatch(f, p) for p in SKIP):
            continue
        try:
            lines = open(f, encoding='utf-8').read().split('\n')
        except (UnicodeDecodeError, IsADirectoryError, FileNotFoundError):
            continue
        for i, l in enumerate(lines, 1):
            w = len(l.expandtabs(8))
            if w > MAX and len(l.split()) > 1 and '://' not in l and not KEEP.search(l):
                print(f'{f}:{i}:{w}'); bad += 1
    sys.exit(1 if bad else 0)


main()
