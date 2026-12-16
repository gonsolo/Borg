# SPDX-FileCopyrightText: © 2026 Ziad Mubarak
# Build and program the Nexys Video designs with Vivado (non-project mode).
# Run from fpga/nexysvideo inside `nix develop`.

ROOT      := ../..
VIVADO    ?= vivado
BUILD_DIR ?= build

# Machine-specific settings (Vivado path, build folder). Not in git.
-include local.mk

# Vivado needs paths it can open: Windows paths on WSL, normal paths on Linux.
ifneq ($(shell command -v wslpath),)
  host_path = $(shell wslpath -m $(abspath $(1)))
else
  host_path = $(abspath $(1))
endif

# All Chisel sources the designs depend on (board files, SoC, memory, CPU, Borg, scan-out)
CHISEL_SRCS  := $(shell find soc/src $(ROOT)/hardware -name '*.scala')

HDMI_VERILOG := $(ROOT)/out/nexysvideo_hdmi/verilog
HDMI_BIT     := $(BUILD_DIR)/hdmi/HdmiTop.bit

DDR3_VERILOG := $(ROOT)/out/nexysvideo_ddr3/verilog
DDR3_BIT     := $(BUILD_DIR)/ddr3/DDR3Top.bit
MIG_IP       := ip/mig_7series_0

# The open DDR3 controller (LiteDRAM), generated from LiteDram.yml; litedram_gen comes from nixpkgs.
LITEDRAM_V   := $(BUILD_DIR)/litedram/build/gateware/litedram_core.v
LITEDRAM_SIM_V := $(BUILD_DIR)/litedram-sim/build/gateware/litedram_sim.v
LITEDRAM_XDC := LiteDram.xdc LiteDramVivado.xdc

MINIMAL_VERILOG := $(ROOT)/out/nexysvideo_minimal/verilog
MINIMAL_BIT     := $(BUILD_DIR)/minimal/nexysvideo_minimal_top.bit

BORG_VERILOG := $(ROOT)/out/nexysvideo/verilog
BORG_BIT     := $(BUILD_DIR)/borg/nexysvideo_top.bit

# Borg alone, the host's device over the USB FIFO (borg_ftdi)
# WAFER=1: the 1x1 ASIC's Borg at 25 MHz
LINK          := link$(if $(WAFER),_wafer)
LINK_MAIN     := NexysLink$(if $(WAFER),Wafer,Top)Main
LINK_VERILOG  := $(ROOT)/out/nexysvideo_$(LINK)/verilog
LINK_BIT      := $(BUILD_DIR)/$(LINK)/NexysLinkTop.bit
LINUX_VERILOG := $(ROOT)/out/nexysvideo_linux/verilog
LINUX_BIT     := $(BUILD_DIR)/linux/NexysLinuxTop.bit

# Where the bootloader looks for the program in flash
FLASH_OFFSET := 0x00400000

# SoC clock in MHz: must match sysClock (Clocks) and nexysvideo_top's CLOCK_MHZ.
# The firmware uses it for timing and the UART baud rate.
SOC_MHZ := 25

# Andreas's Borg firmware (bare-metal C, runs on the CPU, receives drawing work over UART)
FIRMWARE_DIR := $(ROOT)/software/borg

# Andreas's test programs (run on the minimal SoC's CPU)
UART_HELLO_SRC := uart_hello.s
SDRAM_FB_SRC   := sdram_fb.s

# My UART check: message + SoC ID register + DDR3 write/read-back (runs on the minimal and full SoC)
UART_TEST_SRC  := uart_test.s

help:
	@echo "make hdmi             - Chisel -> Verilog -> bitstream (HDMI colour bars)"
	@echo "make program-hdmi     - build if needed, then load onto the board"
	@echo "make ddr3             - Chisel -> Verilog -> bitstream (DDR3 write/read-back test)"
	@echo "make program-ddr3     - build if needed, then load onto the board"
	@echo "make litedram         - generate the open DDR3 controller (litedram_gen, \
	LiteDram.yml)"
	@echo "make litedram-sim     - the same on LiteDRAM's DDR3 model, \
	under GpuMemMig (LiteDramSimTests)"
	@echo "make link             - bitstream: Borg alone, \
	the host's device over USB (borg_ftdi)"
	@echo "make program-link     - build if needed, then load onto the board"
	@echo "make vkquake QUAKE=<dir with id1/pak0.pak> [VKQUAKE=<binary>] - e1m1 on the link \
	bitstream"
	@echo "make linux            - bitstream: Hutt running Linux with Borg (software: make -C \
	../../software nexys)"
	@echo "make program-linux    - build if needed, then load onto the board"
	@echo "make minimal          - Chisel -> Verilog -> bitstream (minimal SoC: CPU + UART + \
	HDMI on DDR3)"
	@echo "make program-minimal  - build if needed, then load onto the board"
	@echo "make borg             - Chisel -> Verilog -> bitstream (full SoC: CPU + Borg GPU + \
	UART + HDMI on DDR3)"
	@echo "make program-borg     - build if needed, then load onto the board"
	@echo "make flash-slow-test  - write a 1 MB test file into flash (bootloader takes ~5-10 s \
	to copy it)"
	@echo "make flash-uart-hello - write Andreas's uart_hello program into flash (sends 'Z' \
	over UART)"
	@echo "make flash-sdram-fb   - write Andreas's sdram_fb program into flash (red square on \
	HDMI)"
	@echo "make flash-uart-test  - write the UART check into flash (message, ID 'A', DDR3 P/F)"
	@echo "make flash-firmware   - build Andreas's Borg firmware for $(SOC_MHZ) MHz and write \
	it into flash"
	@echo "make flash-replay     - build Andreas's replay firmware (one captured vkcube frame, \
	no host) and write it into flash"
	@echo "make clean            - delete build outputs"

# Regenerate Verilog only when a Chisel file has changed.
.verilog_stamp_hdmi: $(CHISEL_SRCS)
	cd $(ROOT) && mill fpga.nexysvideo.soc.runMain nexysvideo.HdmiTopMain
	touch $@

.verilog_stamp_ddr3: $(CHISEL_SRCS)
	cd $(ROOT) && mill fpga.nexysvideo.soc.runMain nexysvideo.DDR3TopMain
	touch $@

.verilog_stamp_minimal: $(CHISEL_SRCS)
	cd $(ROOT) && mill fpga.nexysvideo.soc.runMain nexysvideo.NexysVideoMinimalMain
	touch $@

.verilog_stamp_borg: $(CHISEL_SRCS)
	cd $(ROOT) && mill fpga.nexysvideo.soc.runMain nexysvideo.NexysVideoTopMain
	touch $@

.verilog_stamp_$(LINK): $(CHISEL_SRCS)
	cd $(ROOT) && mill fpga.nexysvideo.soc.runMain nexysvideo.$(LINK_MAIN)
	touch $@

# Hutt running Linux with Borg, and the host link
.verilog_stamp_linux: $(CHISEL_SRCS)
	cd $(ROOT) && mill fpga.nexysvideo.soc.runMain nexysvideo.NexysLinuxTopMain
	touch $@

hdmi: $(HDMI_BIT)

$(HDMI_BIT): .verilog_stamp_hdmi build.tcl NexysVideo.xdc
	mkdir -p $(BUILD_DIR)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log hdmi.log \
	    -source $(call host_path,build.tcl) \
	    -tclargs HdmiTop $(call host_path,$(HDMI_VERILOG)) $(call host_path,NexysVideo.xdc) hdmi

ddr3: $(DDR3_BIT)

$(DDR3_BIT): .verilog_stamp_ddr3 build.tcl DDR3Top.xdc $(wildcard $(MIG_IP)/*)
	mkdir -p $(BUILD_DIR)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log ddr3.log \
	    -source $(call host_path,build.tcl) \
	    -tclargs DDR3Top $(call host_path,$(DDR3_VERILOG)) $(call host_path,DDR3Top.xdc) ddr3 \
	    $(call host_path,$(MIG_IP))

minimal: $(MINIMAL_BIT)

$(MINIMAL_BIT): .verilog_stamp_minimal build.tcl NexysVideoMinimal.xdc $(wildcard $(MIG_IP)/*)
	mkdir -p $(BUILD_DIR)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log minimal.log \
	    -source $(call host_path,build.tcl) \
	    -tclargs nexysvideo_minimal_top $(call host_path,$(MINIMAL_VERILOG)) \
	    $(call host_path,NexysVideoMinimal.xdc) minimal \
	    $(call host_path,$(MIG_IP))

# Full SoC with the Borg GPU. Same pins as the minimal SoC, so it reuses its XDC.
borg: $(BORG_BIT)

$(BORG_BIT): .verilog_stamp_borg build.tcl NexysVideoMinimal.xdc $(wildcard $(MIG_IP)/*)
	mkdir -p $(BUILD_DIR)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log borg.log \
	    -source $(call host_path,build.tcl) \
	    -tclargs nexysvideo_top $(call host_path,$(BORG_VERILOG)) \
	    $(call host_path,NexysVideoMinimal.xdc) borg \
	    $(call host_path,$(MIG_IP))

link: $(LINK_BIT)

$(LINK_BIT): .verilog_stamp_$(LINK) build.tcl NexysLink.xdc $(LITEDRAM_XDC) $(LITEDRAM_V)
	mkdir -p $(BUILD_DIR)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log $(LINK).log \
	    -source $(call host_path,build.tcl) \
	    -tclargs NexysLinkTop $(call host_path,$(LINK_VERILOG)) \
	    "$(foreach f,NexysLink.xdc $(LITEDRAM_XDC),$(call host_path,$(f)))" $(LINK) "" \
	    $(call host_path,$(LITEDRAM_V))

program-link: $(LINK_BIT)
	openFPGALoader -b nexysVideo $<

# vkQuake (gonsolo/vkQuake, branch borg) on the board after program-link, with the paths Borg
# lacks off.
VKQUAKE ?= vkquake
vkquake:
	@test -f "$(QUAKE)/id1/pak0.pak" || \
	  { echo "set QUAKE to the folder holding id1/pak0.pak"; exit 1; }
	$(MAKE) -C host borg_ftdi
	$(MAKE) -C $(ROOT) mesa/build-borg/build.ninja
	ninja -C $(ROOT)/mesa/build-borg
	VK_DRIVER_FILES=$(abspath $(ROOT))/mesa/build-borg/src/borg/vulkan/\
	borg_devenv_icd.x86_64.json \
	VK_LOADER_LAYERS_DISABLE='~implicit~' SDL_AUDIODRIVER=dummy \
	BORGVK_HW=1 BORG_HW_RAW=$(abspath host/borg_ftdi) \
	$(VKQUAKE) -basedir $(abspath $(QUAKE)) -window -width 320 -height 200 \
	  +r_oit 0 +r_gpulightmapupdate 0 +r_waterwarpcompute 0 +r_waterwarp 0 +gl_polyblend 0 \
	  +vid_fsaa 0 +r_particles 0 +scr_showfps 1 +cl_startdemos 0 +map e1m1

linux: $(LINUX_BIT)

$(LINUX_BIT): .verilog_stamp_linux build.tcl NexysLinux.xdc $(LITEDRAM_XDC) $(LITEDRAM_V)
	mkdir -p $(BUILD_DIR)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log linux.log \
	    -source $(call host_path,build.tcl) \
	    -tclargs NexysLinuxTop $(call host_path,$(LINUX_VERILOG)) \
	    "$(foreach f,NexysLinux.xdc $(LITEDRAM_XDC),$(call host_path,$(f)))" linux "" \
	    $(call host_path,$(LITEDRAM_V))

program-linux: $(LINUX_BIT)
	openFPGALoader -b nexysVideo $<

program-hdmi: $(HDMI_BIT)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log program.log \
	    -source $(call host_path,program.tcl) -tclargs hdmi/HdmiTop.bit

program-ddr3: $(DDR3_BIT)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log program.log \
	    -source $(call host_path,program.tcl) -tclargs ddr3/DDR3Top.bit

program-minimal: $(MINIMAL_BIT)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log program.log \
	    -source $(call host_path,program.tcl) -tclargs minimal/nexysvideo_minimal_top.bit

program-borg: $(BORG_BIT)
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log program.log \
	    -source $(call host_path,program.tcl) -tclargs borg/nexysvideo_top.bit

# Flash test file: 4-byte size header + 1 MB ("jump to itself" instruction, then zeros).
# Copying 1 MB takes ~5-10 s, so LD6 (bootDone) comes on late only if flash reads work.
$(BUILD_DIR)/slow_test.bin:
	mkdir -p $(BUILD_DIR)
	python3 -c "import struct; fw=bytes([0x6f,0,0,0])+bytes(0x100000-4); \
	open('$@','wb').write(struct.pack('<I',len(fw))+fw)"

flash-slow-test: $(BUILD_DIR)/slow_test.bin flash.tcl
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log flash.log \
	    -source $(call host_path,flash.tcl) -tclargs slow_test.bin $(FLASH_OFFSET)

# UART test: Andreas's 4 build steps (assemble, link at address 0, raw bytes, size header),
# with this nix shell's riscv32-none-elf- tools.
$(BUILD_DIR)/uart_hello_fw.bin: $(UART_HELLO_SRC)
	mkdir -p $(BUILD_DIR)
	riscv32-none-elf-as -march=rv32i -mabi=ilp32 -o $(BUILD_DIR)/uart_hello.o $<
	riscv32-none-elf-ld -melf32lriscv -Ttext=0x0 -o $(BUILD_DIR)/uart_hello.elf \
	  $(BUILD_DIR)/uart_hello.o
	riscv32-none-elf-objcopy -O binary $(BUILD_DIR)/uart_hello.elf \
	  $(BUILD_DIR)/uart_hello_raw.bin
	python3 -c "import struct; d=open('$(BUILD_DIR)/uart_hello_raw.bin','rb').read(); \
	open('$@','wb').write(struct.pack('<I',len(d))+d); print(f'  {len(d)} bytes + header')"

flash-uart-hello: $(BUILD_DIR)/uart_hello_fw.bin flash.tcl
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log flash.log \
	    -source $(call host_path,flash.tcl) -tclargs uart_hello_fw.bin $(FLASH_OFFSET)

# HDMI picture test: Andreas's sdram_fb.s paints the framebuffer at 0x100000 red.
# Same 4 build steps as the UART test.
$(BUILD_DIR)/sdram_fb_fw.bin: $(SDRAM_FB_SRC)
	mkdir -p $(BUILD_DIR)
	riscv32-none-elf-as -march=rv32i -mabi=ilp32 -o $(BUILD_DIR)/sdram_fb.o $<
	riscv32-none-elf-ld -melf32lriscv -Ttext=0x0 -o $(BUILD_DIR)/sdram_fb.elf \
	  $(BUILD_DIR)/sdram_fb.o
	riscv32-none-elf-objcopy -O binary $(BUILD_DIR)/sdram_fb.elf $(BUILD_DIR)/sdram_fb_raw.bin
	python3 -c "import struct; d=open('$(BUILD_DIR)/sdram_fb_raw.bin','rb').read(); \
	open('$@','wb').write(struct.pack('<I',len(d))+d); print(f'  {len(d)} bytes + header')"

flash-sdram-fb: $(BUILD_DIR)/sdram_fb_fw.bin flash.tcl
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log flash.log \
	    -source $(call host_path,flash.tcl) -tclargs sdram_fb_fw.bin $(FLASH_OFFSET)

# UART check: same 4 build steps as the UART test.
$(BUILD_DIR)/uart_test_fw.bin: $(UART_TEST_SRC)
	mkdir -p $(BUILD_DIR)
	riscv32-none-elf-as -march=rv32i -mabi=ilp32 -o $(BUILD_DIR)/uart_test.o $<
	riscv32-none-elf-ld -melf32lriscv -Ttext=0x0 -o $(BUILD_DIR)/uart_test.elf \
	  $(BUILD_DIR)/uart_test.o
	riscv32-none-elf-objcopy -O binary $(BUILD_DIR)/uart_test.elf $(BUILD_DIR)/uart_test_raw.bin
	python3 -c "import struct; d=open('$(BUILD_DIR)/uart_test_raw.bin','rb').read(); \
	open('$@','wb').write(struct.pack('<I',len(d))+d); print(f'  {len(d)} bytes + header')"

flash-uart-test: $(BUILD_DIR)/uart_test_fw.bin flash.tcl
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log flash.log \
	    -source $(call host_path,flash.tcl) -tclargs uart_test_fw.bin $(FLASH_OFFSET)

# Borg firmware: built by Andreas's Makefile with his ULX3S settings (same address map:
# debug UART at 0x08000018, user UART for receiving, DRAM window at 16 MB) and our clock.
# Always handed to his Makefile, which only rebuilds what changed.
.PHONY: $(FIRMWARE_DIR)/kernel.bin
$(FIRMWARE_DIR)/kernel.bin:
	$(MAKE) -C $(FIRMWARE_DIR) CLOCK_MHZ=$(SOC_MHZ) EXTRA_CFLAGS="-DTARGET_ULX3S" kernel

# Add the 4-byte size header the bootloader reads first.
$(BUILD_DIR)/firmware_fw.bin: $(FIRMWARE_DIR)/kernel.bin
	mkdir -p $(BUILD_DIR)
	python3 -c "import struct; d=open('$<','rb').read(); \
	open('$@','wb').write(struct.pack('<I',len(d))+d); print(f'  {len(d)} bytes + header')"

flash-firmware: $(BUILD_DIR)/firmware_fw.bin flash.tcl
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log flash.log \
	    -source $(call host_path,flash.tcl) -tclargs firmware_fw.bin $(FLASH_OFFSET)

# Replay firmware: renders one captured vkcube frame with no host (borg_replay.c), shows it
# on HDMI and prints it over the UART between FRAME-BEGIN/FRAME-END. Compared with the
# simulation golden (simulation/golden/vkcube_cts_uart_00.ppm): the on-board golden-image test.
.PHONY: $(FIRMWARE_DIR)/replay.bin
$(FIRMWARE_DIR)/replay.bin:
	$(MAKE) -C $(FIRMWARE_DIR) CLOCK_MHZ=$(SOC_MHZ) EXTRA_CFLAGS="-DTARGET_ULX3S" replay

$(BUILD_DIR)/replay_fw.bin: $(FIRMWARE_DIR)/replay.bin
	mkdir -p $(BUILD_DIR)
	python3 -c "import struct; d=open('$<','rb').read(); \
	open('$@','wb').write(struct.pack('<I',len(d))+d); print(f'  {len(d)} bytes + header')"

flash-replay: $(BUILD_DIR)/replay_fw.bin flash.tcl
	cd $(BUILD_DIR) && $(VIVADO) -mode batch -nojournal -log flash.log \
	    -source $(call host_path,flash.tcl) -tclargs replay_fw.bin $(FLASH_OFFSET)

litedram: $(LITEDRAM_V)

$(LITEDRAM_V): LiteDram.yml litedram_refresh.py
	mkdir -p $(BUILD_DIR)/litedram
	cd $(BUILD_DIR)/litedram && PYTHONPATH=$(CURDIR) litedram_gen $(abspath $<) --no-compile \
	  > gen.log 2>&1

# The same core on LiteDRAM's DDR3 model, run under GpuMemMig by LiteDramSimTests. litedram_gen
# stops after the Verilog, wanting the simulator's network tap; the first line quiets Verilator.
litedram-sim: $(LITEDRAM_SIM_V)
	cd $(ROOT) && LITEDRAM_SIM_V=$(abspath $<) \
	  mill fpga.nexysvideo.soc.test.testOnly nexysvideo.LiteDramSimTests

$(LITEDRAM_SIM_V): LiteDram.yml litedram_refresh.py
	rm -rf $(BUILD_DIR)/litedram-sim && mkdir -p $(BUILD_DIR)/litedram-sim
	cd $(BUILD_DIR)/litedram-sim && \
	  { PYTHONPATH=$(CURDIR) litedram_gen $(abspath $<) --sim --name litedram_sim --no-compile > gen.log 2>&1 || \
	    test -f $(abspath $@); }
	sed -i '1i /* verilator lint_off WIDTHEXPAND */ /* verilator lint_off WIDTHTRUNC */ '\
	'/* verilator lint_off CASEINCOMPLETE */' $@

clean:
	rm -rf $(BUILD_DIR) .verilog_stamp_*

.PHONY: help hdmi program-hdmi ddr3 program-ddr3 litedram litedram-sim minimal program-minimal \
	borg program-borg link program-link vkquake linux program-linux flash-slow-test \
	flash-uart-hello flash-sdram-fb flash-uart-test flash-firmware flash-replay clean
