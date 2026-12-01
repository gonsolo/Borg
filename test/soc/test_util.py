import random
import os # Added by the change

import cocotb
from cocotb.triggers import ClockCycles, Timer
from cocotb.utils import get_sim_time

from riscvmodel.insn import *
from riscvmodel.regnames import x0, x1, gp, tp, a0
from riscvmodel import csrnames # Added by the change

from borg_mmio import SOC_PERI_DEBUG_UART_OFFSET, SOC_PERI_GPIO_OUT_SEL_OFFSET, GPIO_FUNC_SEL_BIT, \
    GPIO_BASE, USER_BASE

CLOCK_MHZ = int(os.environ.get("CLOCK_MHZ", "4")) # Added by the change
print(f"DEBUG: CLOCK_MHZ (util) = {CLOCK_MHZ}")
def calculate_bit_time(clock_mhz):
    """
    Calculates the UART bit time in nanoseconds for a 1 MBaud rate.
    
    Args:
        clock_mhz (int): System clock frequency (e.g., 12 or 64).
        
    Returns:
        float: The duration of one UART bit in nanoseconds (ns).
    """
    # 1. Hardware Divider: How many clock cycles the UART waits per bit
    # For 1 MBaud, the UART waits clock_mhz cycles.
    cycles_per_bit = clock_mhz
    
    # 2. Clock Period: Cocotb requires clock period to be divisible by 2.
    clock_period_ps = int(1000000.0 / clock_mhz)
    if clock_period_ps % 2 != 0:
        clock_period_ps += 1

    # 3. Timing: Total clock cycles * duration per cycle / conversion to ns
    bit_time_ns = (cycles_per_bit * clock_period_ps) / 1000.0
    
    return bit_time_ns


def calculate_expected_timer_ticks(clock_mhz, clock_period_ps, duration_us=5):
    """
    Calculates expected timer ticks for a given duration.
    Matches the hardware logic: ticks = duration / (cycles_per_tick * clock_period)
    """
    # hardware limit: increments every (limit_val + 1) * 4 cycles
    limit_val = max((clock_mhz // 4) - 1, 1)  # min 1: nibble-serial counter needs 8 cycles
    cycles_per_tick = (limit_val + 1) * 4
    
    # Convert duration from us to ps for high-precision math
    duration_ps = duration_us * 1_000_000
    
    # Calculate and round to nearest integer
    expected_float = duration_ps / (float(clock_period_ps) * cycles_per_tick)
    return int(round(expected_float))


async def reset(dut, latency=1, ui_in=0x80):
  # Reset
  dut._log.info(f"Reset, latency {latency}")
  dut.ena.value = 1
  dut.ui_in_base.value = ui_in
  dut.uio_in.value = 0
  dut.qspi_data_in.value = 0
  dut.rst_n.value = 1
  dut.uart_rx.value = 1
  await ClockCycles(dut.clk, 2)
  dut.rst_n.value = 0
  dut.latency_cfg.value = latency
  await ClockCycles(dut.clk, 1)
  assert dut.uio_oe.value == 0
  await ClockCycles(dut.clk, 9)
  dut.rst_n.value = 1
  await ClockCycles(dut.clk, 1)
  assert dut.uio_oe.value == 0b11001001
  dut._log.info(f"DEBUG: qspi_flash_select = {dut.qspi_flash_select.value}")
  dut._log.info(f"DEBUG: uio_out = {dut.uio_out.value}")
  dut._log.info(f"DEBUG: uio_oe = {dut.uio_oe.value}")

select = None

async def start_read(dut, addr):
    global select

    if addr is None:
        select = dut.qspi_flash_select
    elif addr >= 0x1800000:
        select = dut.qspi_ram_b_select
    elif addr >= 0x1000000:
        select = dut.qspi_ram_a_select
    else:
        select = dut.qspi_flash_select
    
    for _ in range(700):  # 512 InstrCache flush + startup latency + margin
        if select.value == 0:
            break
        await ClockCycles(dut.clk, 1, False)
    assert select.value == 0
    assert dut.qspi_flash_select.value == (0 if dut.qspi_flash_select == select else 1)
    assert dut.qspi_ram_a_select.value == (0 if dut.qspi_ram_a_select == select else 1)
    assert dut.qspi_ram_b_select.value == (0 if dut.qspi_ram_b_select == select else 1)
    assert dut.qspi_clk_out.value == 0

    # Command byte (0x0B for both flash and PSRAM reads).  Always consume it.
    # Previously gated on `dut.qspi_flash_select != select`, which is always
    # False for flash reads (select IS qspi_flash_select), so the command was
    # silently skipped.  With InstrCache adding 2 cycles of pipeline latency,
    # QspiCtrl is still in CMD phase when start_read enters the address loop,
    # causing the address assertions to fail on command nibbles.
    cmd = 0x0B
    assert dut.qspi_data_oe.value == 0xF    # Command
    for i in range(2):
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 1
        assert dut.qspi_data_out.value == (cmd & 0xF0) >> 4
        assert dut.qspi_data_oe.value == 0xF
        cmd <<= 4
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 0

    # Address
    assert dut.qspi_data_oe.value == 0xF
    for i in range(6):
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 1
        if addr is not None:
            assert dut.qspi_data_out.value == (addr >> (20 - i * 4)) & 0xF
        assert dut.qspi_data_oe.value == 0xF
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 0

    # Dummy
    if dut.qspi_flash_select == select:
        for i in range(2):
            await ClockCycles(dut.clk, 1, False)
            assert select.value == 0
            assert dut.qspi_clk_out.value == 1
            assert dut.qspi_data_oe.value == 0xF
            assert dut.qspi_data_out.value == 0xA
            await ClockCycles(dut.clk, 1, False)
            assert select.value == 0
            assert dut.qspi_clk_out.value == 0

    for i in range(4):
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 1
        assert dut.qspi_data_oe.value == 0
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 0


async def boot_cpu(dut):
    """Inject tp/gp init instructions (Hutt starts with all regs = 0)."""
    await send_instr(dut, InstructionLUI(tp, 0x8000).encode())    # tp = 0x08000000
    await send_instr(dut, InstructionLUI(gp, 0x1000).encode())    # gp = 0x01000000
    await send_instr(dut, InstructionADDI(gp, gp, 0x400).encode()) # gp = 0x01000400


async def start_write(dut, addr):
    global select

    if addr >= 0x1800000:
        select = dut.qspi_ram_b_select
    else:
        select = dut.qspi_ram_a_select

    assert select.value == 0
    assert dut.qspi_flash_select.value == 1
    assert dut.qspi_ram_a_select.value == (0 if dut.qspi_ram_a_select == select else 1)
    assert dut.qspi_ram_b_select.value == (0 if dut.qspi_ram_b_select == select else 1)
    assert dut.qspi_clk_out.value == 0
    assert dut.qspi_data_oe.value == 0xF

    # Command
    cmd = 0x02
    for i in range(2):
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 1
        assert dut.qspi_data_out.value == (cmd & 0xF0) >> 4
        assert dut.qspi_data_oe.value == 0xF
        cmd <<= 4
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 0

    # Address
    for i in range(6):
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 1
        assert dut.qspi_data_out.value == (addr >> (20 - i * 4)) & 0xF
        assert dut.qspi_data_oe.value == 0xF
        await ClockCycles(dut.clk, 1, False)
        assert select.value == 0
        assert dut.qspi_clk_out.value == 0


nibble_shift_order = [4, 0, 12, 8, 20, 16, 28, 24]

async def send_instr(dut, data, ok_to_exit=False, allow_long_delay=False):
    instr_len = 8 if (data & 3) == 3 else 4
    for i in range(instr_len):
        dut.qspi_data_in.value = (data >> (nibble_shift_order[i])) & 0xF
        await ClockCycles(dut.clk, 1, False)
        for _ in range(400 if allow_long_delay else 80):
            if ok_to_exit and dut.qspi_flash_select.value == 1:
                return
            if (dut.qspi_flash_select.value == 0 and dut.qspi_clk_out.value == 1
                    and dut.qspi_data_oe.value == 0 and dut.qspi_data_out.value == 0xF):
                break
            await ClockCycles(dut.clk, 1, False)
        assert dut.qspi_clk_out.value == 1
        assert dut.qspi_data_oe.value == 0
        await ClockCycles(dut.clk, 1, False)
        assert dut.qspi_clk_out.value == 0
        if i != instr_len - 1:
            if ok_to_exit and dut.qspi_flash_select.value == 1:
                return
            assert dut.qspi_flash_select.value == 0

async def expect_load(dut, addr, val, bytes=4):
    if addr >= 0x1800000:
        select = dut.qspi_ram_b_select
    elif addr >= 0x1000000:
        select = dut.qspi_ram_a_select
    else:
        assert False # Load from flash not currently supported in this test

    # The MemoryController decomposes each CPU access into one or two halfword
    # QSPI read transactions (byte/halfword → 1, word → 2 back-to-back to addr and
    # addr+2).  Each halfword is a self-contained CMD+ADDR+dummy phase (consumed by
    # start_read) followed by 4 data nibbles, with select deasserting between
    # halfwords.  Mirror expect_store's per-halfword loop, but drive qspi_data_in
    # (read direction) instead of sampling qspi_data_out.
    num_halfwords = (bytes + 1) // 2          # 1 for byte/half, 2 for word
    for i in range(100):
        if select.value == 0:
            for hw in range(num_halfwords):
                # start_read consumes this halfword's CMD + ADDR + dummy phase and
                # leaves the bus in the data-listen (oe=0) phase.
                await start_read(dut, addr + hw * 2)
                nibbles = min(4, bytes * 2 - hw * 4)
                for k in range(nibbles):
                    j = hw * 4 + k
                    # Present the nibble before the rising edge the DUT samples on.
                    dut.qspi_data_in.value = (val >> nibble_shift_order[j % 8]) & 0xF
                    await ClockCycles(dut.clk, 1, False)
                    assert select.value == 0
                    assert dut.qspi_clk_out.value == 1
                    assert dut.qspi_data_oe.value == 0
                    await ClockCycles(dut.clk, 1, False)
                    assert dut.qspi_clk_out.value == 0
                # Wait for select to deassert at the end of this halfword.
                for _ in range(8):
                    if select.value == 1:
                        break
                    await ClockCycles(dut.clk, 1, False)
                assert select.value == 1
                # If a second halfword follows, wait for select to re-assert.
                if hw < num_halfwords - 1:
                    for _ in range(20):
                        if select.value == 0:
                            break
                        await ClockCycles(dut.clk, 1, False)
                    assert select.value == 0
            break
        elif dut.qspi_flash_select.value == 0:
            await send_instr(dut, 0x00000013, True)
        else:
            await ClockCycles(dut.clk, 1, False)
    else:
        assert False

    for i in range(8):
        await ClockCycles(dut.clk, 1)
        if dut.qspi_flash_select.value == 0:
            await start_read(dut, None)
            break
    else:
        assert False

async def load_reg(dut, reg, value):
    offset = random.randint(-0x100, 0xFF) * 4  # LW requires 4-byte alignment
    instr = InstructionLW(reg, gp, offset).encode()
    await send_instr(dut, instr)

    await expect_load(dut, 0x1000400 + offset, value)


send_nops = True
nop_task = None

async def nops_loop(dut):
    while send_nops:
        await send_instr(dut, InstructionADDI(x0, x0, 0).encode())

async def start_nops(dut):
    global send_nops, nop_task
    # Drop any handle left over from a previous test before starting a fresh nop
    # loop.  cocotb cancels per-test tasks at teardown, so a leaked handle in this
    # module global may reference a dead task — never reuse it.
    send_nops = True
    nop_task = cocotb.start_soon(nops_loop(dut))

    # This ensures that the nop task is actually started, so that it can be instantly stopped.
    await Timer(2, "ps")

async def stop_nops():
    global send_nops, nop_task
    send_nops = False
    task = nop_task
    nop_task = None
    # Only drain a task that is still live in THIS test.  Across test boundaries
    # cocotb cancels the nop loop but the module global still points at the dead
    # task; awaiting that handle would terminate the new test early (a silent
    # false PASS with zero sim-time advance).  Skip done tasks and swallow any
    # cancellation from a stale handle.
    if task is not None and not task.done():
        try:
            await task
        except BaseException:
            pass

async def read_byte(dut, reg, expected_val):
  await send_instr(dut, InstructionSW(tp, reg, SOC_PERI_DEBUG_UART_OFFSET).encode())

  await start_nops(dut)
  # Wait for start bit.
  # timeout = 100us (plenty for 12MHz)
  timeout_ns = 100000
  start_sim_time = get_sim_time("ns")
  while dut.debug_uart_tx.value == 1:
      await Timer(5, "ns")
      if get_sim_time("ns") - start_sim_time > timeout_ns:
          dut._log.error(f"Timeout waiting for UART start bit. "
                         f"debug_uart_tx={dut.debug_uart_tx.value}, uo_out={dut.uo_out.value}")
          assert False, "Timeout waiting for UART start bit"
  # Debug UART defaults to 115200 baud: divider = (CLOCK_MHZ * 1_000_000) // 115200
  # Hardware counts 0..divider, so cycles_per_bit = divider + 1
  clock_period_ps = int(1000000.0 / CLOCK_MHZ)
  if clock_period_ps % 2 != 0:
      clock_period_ps += 1
  baud_divider = (CLOCK_MHZ * 1000000) // 115200
  bit_time_ps = (baud_divider + 1) * clock_period_ps  # exact integer
  # Wait 1.5 bit times to skip start bit and sample mid-first-data-bit
  # This is robust to GL propagation delays that may shift the start bit edge
  await Timer(bit_time_ps * 3 // 2, "ps")
  assert dut.debug_uart_tx.value == (expected_val & 1)
  expected_val >>= 1
  for i in range(7):
      await Timer(bit_time_ps, "ps")
      assert dut.debug_uart_tx.value == (expected_val & 1)
      expected_val >>= 1
  await Timer(bit_time_ps, "ps")
  assert dut.debug_uart_tx.value == 1

  await stop_nops()

async def expect_store(dut, addr, bytes=4, allow_long_delay=False):
    if addr >= 0x1800000:
        select = dut.qspi_ram_b_select
    elif addr >= 0x1000000:
        select = dut.qspi_ram_a_select
    else:
        assert False

    # The MemoryController decomposes each CPU access into one or two halfword
    # QSPI write transactions (byte/halfword → 1, word → 2 back-to-back).  Each
    # halfword is a self-contained transaction: CMD + ADDR + 4 data nibbles,
    # then select deasserts.  A 32-bit store therefore appears on the wire as
    # two CMD/ADDR/DATA bursts to addr and addr+2, not one continuous burst.
    val = 0
    num_halfwords = (bytes + 1) // 2          # 1 for byte/half, 2 for word
    for i in range(100):
        if select.value == 0:
            for hw in range(num_halfwords):
                # Each halfword transaction starts with its own CMD + ADDR
                # phase targeting the next 16-bit-aligned address.
                await start_write(dut, addr + hw * 2)
                nibbles = min(4, bytes * 2 - hw * 4)
                for k in range(nibbles):
                    j = hw * 4 + k
                    await ClockCycles(dut.clk, 1, False)
                    assert select.value == 0
                    assert dut.qspi_clk_out.value == 1
                    assert dut.qspi_data_oe.value == 0xF
                    val |= dut.qspi_data_out.value.to_unsigned() << (nibble_shift_order[j % 8])
                    await ClockCycles(dut.clk, 1, False)
                    assert dut.qspi_clk_out.value == 0
                # The backend emits a trailing clock or two before deasserting
                # select; poll for the deassert rather than assuming an exact
                # cycle (instruction-fetch timing shifts the alignment).
                for _ in range(8):
                    if select.value == 1:
                        break
                    await ClockCycles(dut.clk, 1, False)
                assert select.value == 1
                # If a second halfword follows, wait for select to re-assert.
                if hw < num_halfwords - 1:
                    for _ in range(20):
                        if select.value == 0:
                            break
                        await ClockCycles(dut.clk, 1, False)
                    assert select.value == 0
            break
        elif dut.qspi_flash_select.value == 0:
            await send_instr(dut, 0x00000013, True, allow_long_delay)
        else:
            await ClockCycles(dut.clk, 1, False)
    else:
        assert False

    for i in range(8):
        await ClockCycles(dut.clk, 1)
        if dut.qspi_flash_select.value == 0:
            await start_read(dut, None)
            break
    else:
        assert False

    return val

async def read_reg(dut, reg, allow_long_delay=False):
    offset = random.randint(-0x100, 0xFF) * 4  # SW requires 4-byte alignment
    instr = InstructionSW(gp, reg, offset).encode()
    await send_instr(dut, instr)

    return await expect_store(dut, 0x1000400 + offset, 4, allow_long_delay)

async def set_all_outputs_to_peripheral(dut, peripheral_num):
    await send_instr(dut, InstructionADDI(a0, x0, 0xc0).encode())
    await send_instr(dut, InstructionSW(tp, a0, SOC_PERI_GPIO_OUT_SEL_OFFSET).encode())
    await send_instr(dut, InstructionADDI(a0, x0, peripheral_num).encode())
    gpio_func_sel = GPIO_BASE - USER_BASE + (1 << GPIO_FUNC_SEL_BIT)
    for func_sel in range(gpio_func_sel, gpio_func_sel + 0x20, 4):
        await send_instr(dut, InstructionSW(tp, a0, func_sel).encode())
