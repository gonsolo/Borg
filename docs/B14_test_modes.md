# Test and demo modes

The ways Borg runs under Mesa, from all-simulated to all-hardware. Each mode puts the same
pieces, borgvk (Mesa), the Borg DRM driver, Linux and the GPU, in different places. Status as
of 2026-11-05.

- 1: host Mesa, no kernel driver; GPU: `direct_sim` (Arcilator); Link: pipe; Status: works: CTS,
  corpus, vkcube golden
- 2: host Mesa, no kernel driver; GPU: `direct_sim_v` (Verilator); Link: pipe; Status: works:
  slower, the one with `BORG_TRACE` printfs
- 3: User Mode Linux: Mesa, DRM driver; GPU: `direct_sim`; Link: register region forwarded
  (`logic_iomem`); Status: planned
- 4: User Mode Linux: Mesa, DRM driver; GPU: `direct_sim_v`; Link: as 3; Status: planned, free with
  3
- 7: Linux on Hutt: Mesa, DRM driver; GPU: ULX3S; Link: on chip; Status: worked 2026-10-06; RV64
  with Sv39 no longer fits next to the FP32 Borg on the ECP5-85K
- 8: host Mesa; GPU: ULX3S, Borg only; Link: USB UART; Status: needs a link (the serial path went
  2026-11-04)
- 10: host Mesa; GPU: NiteFury II, Borg only; Link: PCIe; Status: planned
- 11: host Linux: DRM driver as a PCIe driver, host Mesa; GPU: NiteFury II, Borg only; Link: PCIe;
  Status: planned
- 12: Linux on Hutt: Mesa, DRM driver; GPU: NiteFury II; Link: on chip; Status: planned; no display,
  frames read back over PCIe

The two simulators run the same Chisel; `direct_sim` and `direct_sim_v` speak one protocol
(register writes, reads and polls, memory writes and reads, start), so a mode built for one runs
on the other.

**User Mode Linux (3, 4)** runs the DRM driver in a process on the host, its register region
forwarded to the simulator: the fast tier for the kernel driver. Open: whether the Rust driver
builds for UML in our kernel version.

QEMU (Linux on QEMU's RISC-V CPU, the simulator behind a device model) was removed 2026-11-17:
Linux on Hutt on the Nexys Video runs the same stack on real hardware.

**ULX3S (7, 8)** is demo mode 3. Mode 7 comes back when the SoC fits again. Mode 8 needs
a host-to-board link speaking the simulator's protocol; the USB UART runs at a few Mbit/s, enough
for correctness, slow for the CTS.

**NiteFury II (10 to 12)** is an Artix-7 XC7A200T on an M.2 card with PCIe Gen2 x4 and 512 MB of
DDR3. PCIe makes hardware runs fast enough for the CTS; mode 11 tests the DRM driver with a real
kernel on real hardware behind a real bus, and comes first. The 200T (about 134k 6-input LUTs)
may fit RV64 with Sv39 next to Borg again, for mode 12. Needed: a DDR3 memory backend
(LiteDRAM or MIG), a PCIe bridge to Borg's registers and memory, a PCIe probe in the DRM driver
(11) or a VFIO mapping (10), and a toolchain for the PCIe block (openXC7's support to be checked,
else Vivado). The Nexys Video port (same FPGA) is a starting point.

Below Mesa: Chisel unit tests, cocotb SoC tests, the `MinimalSocSimTop` Linux boot harness
([Simulation](06_simulation.md)), and the wafer.space link tests on RTL, the synthesis netlist
and the final netlist ([ASIC](05_asic.md)). The chip itself, once made, runs as 8 and 9 do.
