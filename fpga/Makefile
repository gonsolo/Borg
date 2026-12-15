# SPDX-FileCopyrightText: © 2026 Andreas Wendleder
# SPDX-License-Identifier: GPL-3.0-or-later

# Top-level FPGA dispatcher.
# Per-board build systems live in subdirectories:
#   fpga/nexysvideo/ — Nexys Video (Artix-7 200T)

.PHONY: all nexysvideo clean

all: nexysvideo

nexysvideo:
	$(MAKE) -C nexysvideo

clean:
	$(MAKE) -C nexysvideo clean
