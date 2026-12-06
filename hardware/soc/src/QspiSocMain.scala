// SPDX-FileCopyrightText: © 2025-2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package soc

import borg.BorgConfig

/** Verilog for [[QspiSocTop]], with soc_files.txt for `make lint` and the cocotb SoC tests. */
object QspiSocMain extends App {
  val clockMhz = sys.env.getOrElse("CLOCK_MHZ", "4").toInt
  println(s"Generating Verilog with CLOCK_MHZ = $clockMhz")

  val targetDir = "out/hardware/borg/verilog"
  Emit.cleanTargetDir(targetDir)
  val allFiles = collection.mutable.Set[String]()

  // Same config, or the Default would overwrite BorgBinner.sv with the wrong size. The SoC goes
  // last: its files win where the two name a memory differently (Hutt's mem_16x32).
  Emit.emitAndCollect(new Peripherals(clockMhz, BorgConfig.Wafer), targetDir, allFiles)
  Emit.emitAndCollect(new QspiSocTop(clockMhz), targetDir, allFiles)

  val fw = new java.io.PrintWriter(new java.io.File(s"$targetDir/soc_files.txt"))
  allFiles.toList.sorted.foreach(fw.println)
  fw.close()
}
