# Vulkanised 2027: video and poster

Accepted 2026-11-10 as a Video Vault talk (pre-recorded, 20-25 min) and a poster in Kortrijk.
Deadlines, video format and poster size: asked, not known yet. Until then: A0 portrait, 1080p.

Both tell the same story as `abstract.tex`, updated to today. Wording: no "conformant" or
"compatible"; numbers only from runs that can be reproduced.

## Changed since the abstract (10-20)

- The serial path and the firmware are gone (11-04/05).
- ISA v2 is in: RISC-V encodings (RV32I, Zfinx, Zmmul, Zicond, some Zbb), GPU instructions in the
  custom opcode space, all from one opcode file.
- The Nexys Video (Artix-7, DDR3) is the main board: Hutt (RV64) boots Linux, the Rust DRM/KMS
  driver shows vkcube full screen on HDMI (11-17). The ULX3S is retired; the ASIC flow
  (LibreLane, GF180) stays. An early Borg (FP16, TinyQV) is on a Tiny Tapeout IHP chip, due 02/2027.
- The board is the conformance target (11-16): borgvk drives Borg over USB (`borg_ftdi`, the
  HostLink protocol, about 15 MB/s), Borg at 25 MHz against the simulator's ~120k cycles/s. Board
  and simulator agree byte for byte on the driver corpus (825 cases, 2,631 image hashes). Every
  known timeout passes on the board; the simulator's speed-ups (strips, pass cache, CTS packs)
  are gone (11-17).
- Device memory: one heap at the same GPU address on every target. Simulator: shared memory.
  USB: the host keeps a copy, uploads changed pages, the board reports the pages Borg wrote
  (a dirty bitmap in HostLink). Linux: GEM objects in Borg's window at their GPU address,
  coherent through Hutt's write-through cache, no copies (11-17).
- Compiler: per-draw fragment work hoisted into the vertex shader.
- CTS numbers: decided 12-01, the existing runs are good enough for now. WhereItStands shows
  fraction 0 of 16 of CTS 1.4.6.2's mustpass on the simulator, 10-22 (docs/conformance/STATUS.md);
  a clean full run on the board from one commit comes next.

## Video (12.5 min, no voice)

Decided 12-01: no voice. Manim animations carry the story, with short captions; a vim shot of
the real source once per part; the user's own music underneath. `video.list` is the cut list,
`make video` builds it. Footage is real time: each frame Borg rendered stays as long as it did.

Part (seconds): scenes, in `anim/part<N>.py` unless named otherwise

0. Cold open and title (19): vkQuake E1M1 on the Nexys Video, played by hand at 160x96, freezing
   on a Grunt's shot under a worn BORG (`coldopen.sh`); the title slide in Vulkanised's artwork.
1. What Borg is (80): Stack (the GPU, Hutt, Linux, borgvk and borgc, the applications); the
   `Borg.scala` shot; Backends (`part1b.py`: one command stream to the simulator, the board over
   USB and Linux on the board).
2. What Vulkan 1.0 asks of hardware (175): Requirements, Compute, Quads, the BorgLane DDX/DDY
   shot, Descriptors, DrawFrontEnd.
3. A driver and compiler for 32 registers (178): DriverCompiler, IsaSource, the `rv_i` shot,
   Hoist, OneHeap.
4. Running the CTS against the hardware (234): Simulator, Board, the `cts_par.sh` shot,
   Throughput, Bugs, WhereItStands (the 10-22 fraction run's totals and failures by group).
5. Lessons and what is next (90): Lessons, Next.
6. Links (11): Links (`part6.py`), with QR codes to the repository and the book.

Each part opens with its section page from `slides.tex` (Vulkanised's streaks); the other slides
are no longer in the video.

### 2. What Vulkan 1.0 asks of hardware
- A graphics queue implies compute: workgroups on the same core; the precision tests run as
  compute, so this path gates thousands of shader cases.
- Derivatives need quads: 2x2 on four lanes; implicit LOD uses the same quad.
- Descriptors become hardware tables: 51 formats, mipmaps, all address modes; render targets in
  the same layout, so render to texture needs no copy.
- The draw front end: one register write per draw, homogeneous setup without clipping.
- Formats beyond RGBA8 as raw attachments, blending by read-back; 4x MSAA in passes per tile.

### 3. A driver and compiler for 32 registers
- Mesa runtime and WSI; borgc consumes NIR after the standard lowering; one selector for
  graphics and compute.
- One opcode file in riscv-opcodes format generates the decoder, the header and the encoder.
- Refuse instead of guess; a corpus of recorded shaders checks every change.
- Example: what the fragment shader computes from push constants alone runs once per triangle in
  the vertex shader (`nir_opt_preamble`): 320 to 133 instructions per pixel.
- One device heap, every target: same GPU addresses in the simulator, over USB and under Linux.

### 4. Running the CTS against the hardware
- Simulator first: the RTL compiled with arcilator, about 120k cycles/s; where bring-up and
  debugging happen.
- Then the board: the same command stream over USB, Borg at 25 MHz; checked against the
  simulator byte for byte; the dirty-page bitmap keeps the link cheap.
  Footage: `footage/quake_walk.mp4`, a walk through E1M1 on the board, real time.
- Throughput decides: quad packing for compute (40 min to 2 min); the slowest known cases
  (explicit LOD 128x128, 1 MiB buffers) pass on the board in minutes to an hour.
- Bugs found before silicon: textureGather corners, integer bits through a float move, branch
  targets one word early, a constant placed after its use, a read that gave up too early.
- Numbers: the clean full run on the board (table and a bar chart by group).

## Poster (A0 portrait)

Top: title, name, the board photo. Then three columns:
1. Stack diagram; the back ends; the board running Linux.
2. Vulkan requirement to hardware table; the compiler (opcode file excerpt, the hoist).
3. CTS against the hardware: simulator and board, byte-identical; the results chart, bugs found.
Bottom: lessons, QR codes to the repository, the book and the video.

## Production

- `make video` renders what is missing and cuts it together: `anim/render.sh` (manim scenes,
  one at a time, outside the Nix shell), `coldopen.sh`, the vim camera moves
  (`anim/vimpan.py`, `anim/moves.list`), then `video.sh` (cuts, music). `MUSIC_ONLY=1 ./video.sh`
  remixes only the music on the last cuts.
- Vim shots: `anim/vimshots.sh` runs the user's vim in a hidden tmux window for each line of
  `anim/shots.list` and draws its screen with Adwaita Mono and GNOME's palette
  (`anim/vimshot.py`), at 2880 px wide, into `footage/vim/`.
- Music: 16 s of Home Fries, Alte Kaserne (2026), at full volume under the cold open; then eight
  tracks of the album Im Raum (Gon Solo) as a quiet bed, 3 s crossfades, each normalized
  (the `music` lines of `video.list`). Both are the user's own, fetched from SoundCloud by
  `music.sh` into `build/sound`, never committed.
- Fonts: Lato and Cinzel (SIL OFL) in `fonts/`.
- Slides and poster in LaTeX next to `abstract.tex` (beamer, tikzposter); `make slides poster`.

## Open

- Facts to check in the animations: example values the scenes invent (Quads' u values, the
  hashes and listings in Bugs, the bytes in Lessons) are marked as examples only by context.
- The clean full CTS run on the board, to replace the 10-22 fraction run in WhereItStands.
- Footage: vkcube full screen on HDMI on the Nexys Video; the walk clip
  (`footage/quake_walk.mp4`) is not placed yet.
- The submission deadline and format from the coordinator.
- `narration.md` is from the voiced plan and no longer used.
