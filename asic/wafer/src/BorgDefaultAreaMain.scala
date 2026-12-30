// SPDX-License-Identifier: CERN-OHL-S-2.0

package asic.wafer

import borg.{Borg, BorgConfig}
import soc.Emit

/** Borg alone at [[BorgConfig.Nexys]] (the FPGA and direct_sim configuration)
  * into the directory args(0), for the GF180 area flow
  * (scripts/paper/area_asic.sh).
  */
object BorgDefaultAreaMain {
  def main(args: Array[String]): Unit = {
    val targetDir = args(0)
    Emit.cleanTargetDir(targetDir)
    val allFiles = collection.mutable.Set[String]()
    Emit.emitAndCollect(new Borg(BorgConfig.Nexys), targetDir, allFiles)
  }
}
