// SPDX-FileCopyrightText: © 2026 Andreas Wendleder
// SPDX-License-Identifier: CERN-OHL-S-2.0

package borg

import chisel3._
import chisel3.reflect.DataMirror

/** A unit a config leaves out: every output 0, so synthesis removes the logic behind them. */
object Idle {
  def apply(d: Data): Unit = d match {
    case r: Record => r.elements.values.foreach(apply)
    case v: Vec[_] => v.foreach(apply)
    case e: Element =>
      if (DataMirror.directionOf(e) == ActualDirection.Output) e := 0.U.asTypeOf(e)
  }
}
