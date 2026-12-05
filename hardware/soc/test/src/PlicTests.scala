// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package soc

import chisel3.{fromBooleanToLiteral, fromIntToLiteral, fromLongToLiteral}
import chisel3.simulator.EphemeralSimulator._
import utest._

object PlicTests extends TestSuite {
  // Linux's riscv,plic0 sequence on one source: unmask, claim, handle, complete.
  def rig(f: (Plic, (Long, Long) => Unit, Long => Long) => Unit): Unit =
    simulate(new Plic) { dut =>
      val m = dut.io.mmio
      dut.reset.poke(true.B); dut.clock.step(); dut.reset.poke(false.B)
      m.req.valid.poke(false.B); m.resp.ready.poke(true.B); dut.io.src.poke(false.B)
      def access(a: Long, write: Boolean, v: Long): Long = {
        m.req.valid.poke(true.B); m.req.bits.addr.poke(a.U); m.req.bits.write.poke(write.B)
        m.req.bits.size.poke(2.U); m.req.bits.data.poke(v.U)
        while (!m.req.ready.peek().litToBoolean) dut.clock.step()
        dut.clock.step(); m.req.valid.poke(false.B)
        while (!m.resp.valid.peek().litToBoolean) dut.clock.step()
        val r = m.resp.bits.peek().litValue.toLong
        dut.clock.step()
        r
      }
      f(dut, (a, v) => access(a, true, v), a => access(a, false, 0))
    }

  val tests = Tests {
    test("a level source interrupts once enabled and above the threshold") {
      rig { (dut, wr, rd) =>
        dut.io.src.poke(true.B); dut.clock.step()
        assert(!dut.io.irq.peek().litToBoolean)
        assert(rd(0x1000) == 2)
        wr(0x200000, 7); wr(0x2000, 2); wr(0x4, 1)
        assert(!dut.io.irq.peek().litToBoolean)
        wr(0x200000, 0)
        assert(dut.io.irq.peek().litToBoolean)
        assert(rd(0x4) == 1 && rd(0x2000) == 2 && rd(0x200000) == 0)
      }
    }

    test("claim takes the source until complete; a held level pends again") {
      rig { (dut, wr, rd) =>
        wr(0x4, 1); wr(0x2000, 2); wr(0x200000, 0)
        dut.io.src.poke(true.B); dut.clock.step()
        assert(rd(0x200004) == 1)
        assert(!dut.io.irq.peek().litToBoolean && rd(0x200004) == 0)
        dut.clock.step(5)
        assert(!dut.io.irq.peek().litToBoolean && rd(0x1000) == 0)
        wr(0x200004, 1); dut.clock.step()
        assert(dut.io.irq.peek().litToBoolean)
        assert(rd(0x200004) == 1)
        dut.io.src.poke(false.B)
        wr(0x200004, 1); dut.clock.step(3)
        assert(!dut.io.irq.peek().litToBoolean && rd(0x200004) == 0)
      }
    }

    test("priority 0 masks the source") {
      rig { (dut, wr, rd) =>
        wr(0x2000, 2); dut.io.src.poke(true.B); dut.clock.step()
        assert(!dut.io.irq.peek().litToBoolean && rd(0x200004) == 0)
        wr(0x4, 1); dut.clock.step()
        assert(dut.io.irq.peek().litToBoolean)
      }
    }
  }
}
