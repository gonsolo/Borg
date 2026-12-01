# The Hutt CPU

Hutt (**H**ave **U** **T**ried **T**urning it off and on again?) is a clean
multi-cycle RV32I/RV64I processor written in Chisel, parameterized by XLEN.
It replaced the older TinyQV nibble-serial design to give the Borg SoC a
full-width datapath and a simple Decoupled bus interface that the memory
controller and peripheral fabric can integrate against directly. The
ULX3S vkcube SoC uses the RV32I default (the wafer.space ASIC carries no
CPU at all); the Linux harness (`MinimalSoC`) overrides `xlen = 64`, running
RV64IA with the MMU described below.

**Linux boots on the RV64 build.** OpenSBI + a mainline Linux kernel reach
an interactive shell on real ULX3S hardware and in the cycle-accurate
Verilator simulator (`simulation/verilator/main_minimal_linux_realsdram.cpp`
against `MinimalSocRealSdramSimTop` — Hutt + CLINT only, no Borg/HDMI, an
isolation build for boot bring-up), cross-validated at matching cycle
counts between the two. Getting here needed one real fix: this platform has
no hardware RNG, so the kernel's CSPRNG could only be seeded by
interrupt-timing jitter — absent in a bit-exact simulator and scarce on
real hardware's unusually clean FPGA clock — which stalled boot
indefinitely waiting for entropy. `software/linux/borg.dts` now seeds the
CSPRNG via a `/chosen/rng-seed` device-tree property (regenerated from
`/dev/urandom` at each image build), which Linux already trusts by
default (`drivers/char/random.c`'s `trust_bootloader`) — no kernel config
change needed. See `software/opensbi/` and `software/linux/`.

One known characteristic, not a bug: `execve()` itself is slow on this
platform (tens of seconds to a few minutes, dominated by VMA/page-table
management under real SDRAM access latency — confirmed via instruction-level
tracing, not scheduler starvation or a stuck timeout). Steady-state syscalls
that don't touch the VMA tree (e.g. `getpid()`) cost under a millisecond;
`mmap`/`munmap` costs roughly 200ms. This is relevant to the planned native
DRM driver: buffer mappings should happen once at setup and stay mapped
through steady-state rendering, not be repeated per frame.

Hutt implements the base RV32I/RV64I instruction set (xlen parameter selects 32 or 64), plus the
full A extension (LR/SC + all nine AMO* ops) on xlen=64 builds — required for OpenSBI, whose sbi
library needs real atomics to compile at all. No M extension, no compressed (RV32C/RV64C)
instructions: GCC must be told `-march=...` *without* `c`, or it emits compressed forms by default,
which desyncs Hutt's fixed 4-byte fetch/PC-increment and silently misexecutes everything after the
first one (found the hard way debugging the first OpenSBI boot attempt — see
`software/opensbi/platform/borg/objects.mk`). FENCE is a no-op. Privilege levels: M-mode (reset) and
S-mode. CSRs and traps are fully implemented: ECALL (cause 8/9/11 by privilege), EBREAK (cause 3),
M/S timer IRQs, page faults (cause 12/13/15). M-mode CSRs: mstatus, mtvec, mscratch, mepc, mcause,
mtval, mie, mip, medeleg, mideleg, mhartid, misa. S-mode CSRs: sstatus, stvec, sscratch, sepc,
scause, stval, sie, sip, satp. MRET and SRET restore privilege from MPP/SPP. SFENCE.VMA flushes the
TLB. An Sv39 MMU (3-level page table, 16-entry direct-mapped TLB) is active in the xlen=64 build
when satp.MODE=8. LR/SC use a single-hart reservation (valid bit + address register, no snooping) —
correct on this SoC since only one hart exists and Hutt is non-pipelined, but would need real
coherence if a second bus master (e.g. Borg) ever raced on the same address.

## Module Hierarchy

```text
Hutt
├── HuttRegFile  — 32 × XLEN-bit integer register file
├── HuttAlu      — combinational RV32I/RV64I ALU
└── HuttDecode   — combinational instruction decoder (inline, stateless)
```

`Hutt` is the only stateful module. `HuttAlu` and `HuttDecode` are pure
combinational logic; `HuttRegFile` holds the architectural register state.

## Bus Interface

Hutt exposes two Decoupled buses through `HuttIO`:

### Instruction bus (`HuttInstrBus`)

```
req  : Decoupled(UInt(instrAddrWidth.W))   — word address (units of 4 bytes)
resp : Flipped(Decoupled(UInt(32.W)))      — 32-bit instruction word
```

The CPU drives `req.valid` in `sFetchReq`, waits for `req.fire`, then
accepts `resp` in `sFetchResp`. Branch redirect is expressed by presenting a
new `req` before the previous `resp` has been consumed; the memory controller
must accept it.

Default `instrAddrWidth` is 23, addressing 32 MB of SDRAM word-by-word
(8 M words × 4 bytes).

### Data bus (`HuttBus`)

```
req  : Decoupled(HuttBusReq)               — addr, write, size (0=B/1=H/2=W), data
resp : Flipped(Decoupled(UInt(32.W)))
```

Bus contract:
- **Store**: CPU sends data unshifted in the low bits of `req.bits.data`;
  the memory controller positions bytes in the word using `addr[1:0]` and
  `size`.
- **Load**: memory controller returns the addressed bytes already extracted
  to the low bits of `resp.bits`; Hutt sign- or zero-extends the result
  based on `funct3`.

Default `dataAddrWidth` is 28, covering the full SoC address space.

## Seven-State FSM

Each instruction executes in a fixed sequence of FSM states:

```
sFetchReq → sFetchResp → sExec ─┬─ ALU/branch/JAL/JALR/LUI/AUIPC/CSR → sFetchReq
                                 └─ load/store
                                    ├─ TLB hit  → sMemReq → sMemResp → sFetchReq
                                    └─ TLB miss → sPtwReq → sPtwResp
                                                            ├─ leaf PTE → sMemReq / sFetchReq
                                                            └─ non-leaf → sPtwReq (loop)
```

- `sFetchReq`: Check interrupts; assert `instr.req.valid` (via TLB if MMU enabled); advance on
  `req.fire`
- `sFetchResp`: Assert `instr.resp.ready`; latch instruction word on `resp.fire`
- `sExec`: Decode, compute results; handle ECALL/EBREAK/MRET/SRET/SFENCE.VMA/CSR; if load/store go
  to `sMemReq` (or `sPtwReq` on TLB miss); otherwise writeback + advance PC
- `sMemReq`: Assert `data.req.valid`; advance on `req.fire`
- `sMemResp`: Assert `data.resp.ready`; on `resp.fire`: sign/zero-extend and writeback load result,
  advance PC
- `sPtwReq`: Assert `data.req.valid` to read a PTE from the page table (xlen=64 only)
- `sPtwResp`: On PTE response: install TLB entry and proceed to fetch/data, descend to next level,
  or raise a page fault

ALU instructions, branches, JAL, JALR, LUI, AUIPC, and CSR instructions all complete in `sExec` —
three FSM cycles after the start of the instruction. Loads and stores add two more cycles
(`sMemReq` + `sMemResp`), plus two more per page-table level on a TLB miss (`sPtwReq` + `sPtwResp`).

## Combinational Decoder (`HuttDecode`)

`HuttDecode.apply(instr)` is a purely combinational function. It extracts
all five immediate encodings (I, S, B, U, J — sign-extended to 32 bits) and
produces one-hot instruction-class flags (`isLui`, `isBranch`, `isLoad`, …)
directly from the 7-bit opcode field. No clock, no registers.

The decoder runs continuously over the `instr` register held by the CPU. Its
outputs are wires, so the FSM can safely read decoded fields in any state
after `sFetchResp` has latched the instruction.

## ALU (`HuttAlu`)

A full XLEN-bit combinational ALU supporting all ten RV32I operations:

| `AluOp` | Operation |
|---------|-----------|
| `Add` | `a + b` |
| `Sub` | `a - b` |
| `Sll` | `a << b[4:0]` |
| `Slt` | `a <ₛ b` → 0 or 1 |
| `Sltu` | `a <ᵤ b` → 0 or 1 |
| `Xor` | `a ^ b` |
| `Srl` | `a >> b[4:0]` (logical) |
| `Sra` | `a >>ₛ b[4:0]` (arithmetic) |
| `Or` | `a \| b` |
| `And` | `a & b` |

`HuttAluDecode` maps `(funct3, funct7[5])` to an `AluOp` for OP and OP-IMM
instructions. Load, store, JALR, and AUIPC all compute addresses with `Add`
as the default.

## Register File (`HuttRegFile`)

32 entries × XLEN bits (32 bits for RV32I, 64 bits for RV64I). Both read ports (`rs1`, `rs2`) are
asynchronous (inferred as TRELLIS_DPR16X4 on ECP5 to save LUTs). Writes are synchronous on the
rising clock edge when `wen` is asserted. `x0` is hardwired to zero: writes are silently dropped,
reads always return 0.

## Writeback and PC Advance

Non-memory instructions commit in `sExec`:

| Instruction class | Writeback value | Next PC |
|-------------------|----------------|---------|
| OP / OP-IMM | ALU result | PC + 4 |
| JAL | PC + 4 (link) | PC + J-imm |
| JALR | PC + 4 (link) | (rs1 + I-imm) & ~1 |
| LUI | U-imm | PC + 4 |
| AUIPC | PC + U-imm | PC + 4 |
| Branch (not taken) | — | PC + 4 |
| Branch (taken) | — | PC + B-imm |
| FENCE / unknown SYSTEM | — | PC + 4 |
| CSR (CSRRW/CSRRS/CSRRC/…) | csrReadData | PC + 4 |
| ECALL | — | mtvec or stvec (trap) |
| EBREAK | — | mtvec or stvec (trap) |
| MRET | — | mepc (restore from M-mode trap) |
| SRET | — | sepc (restore from S-mode trap) |
| SFENCE.VMA | — | PC + 4 (flushes TLB) |

Load writeback happens in `sMemResp` after sign/zero extension:

| `funct3` | Operation |
|---------|-----------|
| `000` LB | Sign-extend byte |
| `001` LH | Sign-extend halfword |
| `010` LW | Full word |
| `100` LBU | Zero-extend byte |
| `101` LHU | Zero-extend halfword |
