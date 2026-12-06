#!/usr/bin/env python3
"""Load a binary into the Nexys DDR3 over the USB link (NexysLinuxTop) and start Hutt.

    hutt_run.py image.bin [--at ADDR] [--also FILE@ADDR ...] [--peek ADDR LEN] [--wait SECONDS]
"""
import argparse, os, struct, subprocess, time

p = argparse.ArgumentParser()
p.add_argument("image")
p.add_argument("--at", type=lambda s: int(s, 0), default=0)
p.add_argument("--also", nargs="*", default=[])
p.add_argument("--peek", nargs=2, type=lambda s: int(s, 0))
p.add_argument("--wait", type=float, default=1.0)
a = p.parse_args()

ftdi = os.path.join(os.path.dirname(os.path.abspath(__file__)), "borg_ftdi")
link = subprocess.Popen([ftdi], stdin=subprocess.PIPE, stdout=subprocess.PIPE)


def send(b):
    link.stdin.write(b)
    link.stdin.flush()


def run(on):
    send(b"W" + struct.pack("<III", 1, 0, int(on)))


def read(addr, n):
    send(b"m" + struct.pack("<II", addr, n))
    return link.stdout.read(n)


def reg(off, v):
    send(b"W" + struct.pack("<III", 1, off, v))


def rreg(off):
    send(b"R" + struct.pack("<I", off))
    return struct.unpack("<I", link.stdout.read(4))[0]


# LiteDRAM's DDR3 read leveling from the host, as borgvk's litedram.rs does it (window at 0x400).
CTRL, PHY, DFII = (lambda i: 0x400 + 4 * i), (lambda i: 0x480 + 4 * i), (lambda i: 0x500 + 4 * i)


def settle(ms):
    rreg(CTRL(31))
    time.sleep(ms / 1000)


def command(p, addr, bank, cmd):
    for i, v in ((3, addr), (4, bank), (1, cmd), (2, 1)):
        reg(DFII(i + 6 * p), v)


def action(m, r):
    reg(PHY(1), 1 << m); reg(r, 1); reg(PHY(1), 0)


def works(m):
    for x in (0x2a2a2a2a, 0x5470c0de):
        pat = []
        for _ in range(4):
            x ^= (x << 13) & 0xffffffff; x ^= x >> 17; x ^= (x << 5) & 0xffffffff
            pat.append(x)
        command(0, 0, 0, 0x09)
        for p, v in enumerate(pat):
            reg(DFII(5 + 6 * p), v)
        command(3, 0, 0, 0x17)
        command(3, 0, 0, 0x25)
        command(0, 0, 0, 0x0b)
        mask = 0xff << (8 * m) | 0xff << (16 + 8 * m)
        if any((rreg(DFII(6 + 6 * p)) ^ pat[p]) & mask for p in range(4)):
            return False
    return True


def level(m):
    best = (0, 0, 0)
    action(m, PHY(7))
    for bitslip in range(8):
        action(m, PHY(5))
        start = run_ = 0
        for delay in range(32):
            if works(m):
                start = delay if run_ == 0 else start
                run_ += 1
                if run_ > best[2]:
                    best = (bitslip, start, run_)
            else:
                run_ = 0
            action(m, PHY(6))
        action(m, PHY(8))
    bitslip, start, n = best
    action(m, PHY(7))
    for _ in range(bitslip):
        action(m, PHY(8))
    action(m, PHY(5))
    for _ in range(start + n // 2):
        action(m, PHY(6))
    return n > 0


def calibrate():
    if rreg(CTRL(31)) != 0x4c445231 or rreg(CTRL(0)) == 1:
        return
    reg(CTRL(1), 0); reg(PHY(11), 3); reg(PHY(12), 3); reg(DFII(0), 0xe); reg(PHY(0), 1)
    settle(1)
    reg(PHY(0), 0); settle(1)
    reg(DFII(0), 0xc); settle(1); reg(DFII(0), 0xe); settle(1)
    for a, b in ((0x0, 2), (0x0, 3), (0x46, 1), (0x920, 0)):
        command(0, a, b, 0x0f)
    settle(1)
    command(0, 0x400, 0, 0x03)
    settle(1)
    ok = all([level(m) for m in range(2)])
    reg(DFII(0), 1); reg(CTRL(1), int(not ok)); reg(CTRL(0), 1)
    settle(0)
    print(f"DDR3 calibrated: {'ok' if ok else 'FAILED'}")


calibrate()
run(False)
for path, at in [(a.image, a.at)] + [(f, int(x, 0)) for f, x in (s.rsplit("@", 1) for s in a.also)]:
    data = open(path, "rb").read()
    data += bytes(-len(data) % 4)
    t = time.time()
    send(b"M" + struct.pack("<II", at, len(data)) + data)
    assert read(at, len(data)) == data, f"{path}: read-back differs"
    print(f"loaded {len(data)} bytes at {at:#x} in {time.time() - t:.2f} s")
run(True)
if a.peek:
    time.sleep(a.wait)
    print(read(*a.peek))
link.stdin.close()
link.wait()
