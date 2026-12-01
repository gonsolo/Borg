#!/usr/bin/env python3
# SPDX-FileCopyrightText: © 2026 Andreas Wendleder
# SPDX-License-Identifier: GPL-3.0-or-later
"""Compile every SPIR-V module under a directory with borgc-cli and list the results.

    scripts/borgc_spv_ab.py CLI SPV_DIR OUT.txt

One line per entry point: module, entry, stage, exit code, blob size, md5 of the blob.
Run it with two borgc-cli builds and diff the two lists. The modules come from the
CTS, run from its external/vulkancts/modules/vulkan build directory:

    ./vk-build-programs -d SPV_DIR -n 'dEQP-VK.texture.*' -t 1.0
"""
import hashlib, os, re, subprocess, sys, tempfile
from concurrent.futures import ThreadPoolExecutor

STAGES = {"Vertex": "vert", "Fragment": "frag", "GLCompute": "comp"}
if len(sys.argv) != 4:
    sys.exit(__doc__)
cli, spv_dir, out = sys.argv[1:4]
env = dict(os.environ, BORGC_VFETCH="1")


def entries(path):
    dis = subprocess.run(["spirv-dis", path], capture_output=True, text=True,
                         errors="replace").stdout
    return [(STAGES[m[1]], m[2]) for m in re.finditer(r'OpEntryPoint (\w+) %\w+ "([^"]+)"', dis)
            if m[1] in STAGES]


def one(path):
    rel, lines = os.path.relpath(path, spv_dir), []
    for stage, entry in entries(path):
        with tempfile.NamedTemporaryFile(suffix=".borg") as t:
            rc = subprocess.run([cli, "-s", stage, "-e", entry, "-o", t.name, path], env=env,
                                capture_output=True, timeout=120).returncode
            blob = open(t.name, "rb").read() if rc == 0 else b""
        lines.append(f"{rel} {entry} {stage} {rc} {len(blob)} {hashlib.md5(blob).hexdigest()}")
    return lines


paths = sorted(os.path.join(d, f) for d, _, fs in os.walk(spv_dir) for f in fs
               if f.endswith(".spv"))
with ThreadPoolExecutor(os.cpu_count()) as ex:
    res = [l for ls in ex.map(one, paths) for l in ls]
open(out, "w").write("\n".join(res) + "\n")
ok = sum(1 for l in res if l.split()[3] == "0")
print(f"{len(paths)} modules, {len(res)} entry points, {ok} compiled")
