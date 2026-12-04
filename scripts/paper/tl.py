"""DIRECT_TIMELINE recordings of direct_sim: 88-byte records of a 64-cycle window each."""
import struct

REC = struct.Struct('<Q28H3I5H2x')
# Record fields: cycle, then busy, core, flush, DMA, memory, issued, ..., texture requests (20),
# tile (30), draw (31), quads to the edge test (32), empty (33), vertex runs (34), writes,
# blended writes.
CYCLE, BUSY, CORE, FLUSH, DMA, MEM, ISSUED, TEXREQ = 0, 1, 2, 3, 4, 5, 6, 20
TILE, DRAW, QUADS, EMPTY, VS, WRITES, BLENDS = 30, 31, 32, 33, 34, 35, 36
COLS = ['cycles', 'core', 'flush', 'dma', 'mem', 'I', 'T', 'F', 'empty', 'V', 'writes', 'B', 'P']


def records(path):
    data = open(path, 'rb').read()
    return [REC.unpack_from(data, i) for i in range(0, len(data) - REC.size + 1, REC.size)]


def sums(path):
    """Per-recording sums: cycles = sequencer busy; P = tile visits (a change of the tile number
    in a busy window)."""
    s = dict.fromkeys(COLS, 0)
    last = None
    for r in records(path):
        s['cycles'] += r[BUSY]; s['core'] += r[CORE]; s['flush'] += r[FLUSH]
        s['dma'] += r[DMA]; s['mem'] += r[MEM]; s['I'] += r[ISSUED]; s['T'] += r[TEXREQ]
        s['F'] += r[QUADS]; s['empty'] += r[EMPTY]; s['V'] += r[VS]; s['writes'] += r[WRITES]
        s['B'] += r[BLENDS]
        if r[BUSY] and r[TILE] != last:
            s['P'] += 1; last = r[TILE]
    return s
