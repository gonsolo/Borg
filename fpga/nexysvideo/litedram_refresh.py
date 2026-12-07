# SPDX-FileCopyrightText: © 2026 Andreas Wendleder
# SPDX-License-Identifier: CERN-OHL-S-2.0
"""LiteDRAM's Refresher with registered timer outputs, for LiteDram.yml's refresh_cls: the timers'
count == 0 compare left the refresh request's path into every bank machine (50 MHz Borg build)."""

from migen import Module, Signal, If, Mux, bits_for
import litedram.core.refresher as refresher


class RegisteredTimer(Module):
    """RefreshTimer with `done` (count == 0) kept in a register, set from the next count: the same
    cycles as the original."""
    def __init__(self, trefi):
        assert trefi > 1
        self.wait  = Signal()
        self.done  = Signal()
        self.count = Signal(bits_for(trefi))
        count = Signal(bits_for(trefi), reset=trefi - 1)
        run = self.wait & ~self.done
        self.sync += [
            If(run, count.eq(count - 1)).Else(count.eq(count.reset)),
            self.done.eq(Mux(run, count == 1, 0)),
        ]
        self.comb += self.count.eq(count)


class Refresher(refresher.Refresher):
    def __init__(self, *args, **kwargs):
        orig = refresher.RefreshTimer
        refresher.RefreshTimer = RegisteredTimer
        try:
            super().__init__(*args, **kwargs)
        finally:
            refresher.RefreshTimer = orig
