.PHONY: all clean opensbi linux flash-linux rootfs nexys nexys-run

all: opensbi linux

clean:
	rm -rf $(OPENSBI_OUT) $(LINUX_OUT)

# rootfs/toolchain build products are large (musl+compiler-rt+busybox source
# trees); not removed by plain `clean` above. Use `make -C rootfs clean` (or
# distclean, which also drops the downloaded tarballs) explicitly.

# ---------------------------------------------------------------------------
# OpenSBI — FW_PAYLOAD mode: loads Linux kernel directly.
#
# Requires:
#   OPENSBI_SRC  — path to an opensbi source tree (git clone riscv-software-src/opensbi)
#                  default: ../ext/opensbi
#   LINUX_IMAGE  — path to Image (uncompressed Linux kernel) to embed
#                  default: $(LINUX_OUT)/arch/riscv/boot/Image
#
# The borg platform files are in software/opensbi/platform/borg/ and are
# passed to OpenSBI via PLATFORM_DIR (supported in OpenSBI >= 1.3 as an
# override; older trees need the files copied into $(OPENSBI_SRC)/platform/).
#
# Build output lands in $(OPENSBI_OUT)/platform/borg/firmware/fw_payload.bin
# That binary is then wrapped for FlashBootLoader (4-byte LE size header)
# and flashed at offset 0x400000 in SPI flash.
#
# Toolchain: riscv64-unknown-elf-gcc (bare-metal, provided by Nix flake).
# ---------------------------------------------------------------------------

# OPENSBI_SRC and LINUX_SRC are exported by the Nix dev shell (flake.nix).
# They point to read-only Nix store paths — do not write into them.
OPENSBI_SRC  ?= $(error OPENSBI_SRC not set — enter the Nix dev shell first)
OPENSBI_OUT  ?= $(CURDIR)/../out/software/opensbi
# Pass the PARENT of platform/borg (not platform/borg itself) together with
# an explicit PLATFORM=borg below. OpenSBI's own Makefile derives PLATFORM
# via a lazily-expanded `PLATFORM=$(shell basename $(platform_dir_path))`
# when PLATFORM_DIR is given without PLATFORM — since that's a recursive
# (`=`) assignment, it re-shells-out on every reference to $(PLATFORM)
# throughout the build (once per compiled file), which is slow and, if
# platform_dir_path is ever empty on that expansion, prints spurious
# "basename: missing operand" warnings. Passing PLATFORM explicitly makes
# it a plain literal — no repeated shell-outs — and also avoids doubling
# the path (platform_parent_dir = PLATFORM_DIR itself when PLATFORM is set,
# so PLATFORM_DIR must be the parent dir here, not platform/borg).
BORG_PLATFORM_PARENT := $(CURDIR)/opensbi/platform

LINUX_SRC    ?= $(error LINUX_SRC not set — enter the Nix dev shell first)
LINUX_OUT    ?= $(CURDIR)/../out/software/linux

# DTS lives in software/linux/; dtc is provided by the Nix flake.
BORG_DTS     := $(CURDIR)/linux/borg.dts
BORG_DTB     := $(LINUX_OUT)/borg.dtb

LINUX_IMAGE  ?= $(LINUX_OUT)/arch/riscv/boot/Image

opensbi: $(BORG_DTB) linux
	@echo "[opensbi] building FW_PAYLOAD with Borg platform..."
	$(MAKE) -C $(OPENSBI_SRC) \
	    CROSS_COMPILE=$(CROSS64)- \
	    PLATFORM_DIR=$(BORG_PLATFORM_PARENT) \
	    PLATFORM=borg \
	    FW_TEXT_START=0x00000000 \
	    FW_PAYLOAD_OFFSET=0x00200000 \
	    FW_FDT_PATH=$(BORG_DTB) \
	    FW_PAYLOAD_PATH=$(LINUX_IMAGE) \
	    O=$(OPENSBI_OUT)
	@echo "[opensbi] done → $(OPENSBI_OUT)/platform/borg/firmware/fw_payload.bin"

# Compile the device tree source to a flat binary.
$(BORG_DTB): $(BORG_DTS)
	@mkdir -p $(dir $@)
	dtc -I dts -O dtb -o $@ $<

# ---------------------------------------------------------------------------
# rootfs — the busybox+musl initramfs embedded via CONFIG_INITRAMFS_SOURCE
# below. See software/rootfs/Makefile's own header for the full story; kept
# as a separate sub-make (its own toolchain, versions, and build graph)
# rather than inlined here.
# ---------------------------------------------------------------------------

rootfs:
	$(MAKE) -C rootfs rootfs

# ---------------------------------------------------------------------------
# Linux kernel — minimal RV64 build using borg_rv64_defconfig.
#
# CONFIG_INITRAMFS_SOURCE (in borg_rv64_defconfig) points at the rootfs
# built above; the kernel build fails outright if that tree doesn't exist
# yet, hence the order-only dependency on `rootfs` below.
#
# Toolchain: riscv64-unknown-linux-gnu-gcc (Linux ABI, provided by Nix flake).
# ---------------------------------------------------------------------------

LINUX_DEFCONFIG := $(CURDIR)/linux/configs/borg_rv64_defconfig

linux: $(LINUX_OUT)/.config | rootfs
	@echo "[linux] building kernel..."
	$(MAKE) -C $(LINUX_SRC) \
	    ARCH=riscv \
	    CROSS_COMPILE=riscv64-unknown-linux-gnu- \
	    O=$(LINUX_OUT) \
	    Image
	@echo "[linux] done → $(LINUX_IMAGE)"

$(LINUX_OUT)/.config: $(LINUX_DEFCONFIG)
	@mkdir -p $(LINUX_OUT)
	sed 's|^CONFIG_INITRAMFS_SOURCE=.*|'\
	'CONFIG_INITRAMFS_SOURCE="$(abspath $(CURDIR)/../out/software/rootfs)"|' \
	    $(LINUX_DEFCONFIG) > $(LINUX_OUT)/allconfig.frag
	$(MAKE) -C $(LINUX_SRC) \
	    ARCH=riscv \
	    CROSS_COMPILE=riscv64-unknown-linux-gnu- \
	    O=$(LINUX_OUT) \
	    KCONFIG_ALLCONFIG=$(LINUX_OUT)/allconfig.frag \
	    allnoconfig

# ---------------------------------------------------------------------------
# Flash: wrap fw_payload.bin for FlashBootLoader and write to SPI flash.
#
# FlashBootLoader protocol: first 4 bytes = LE uint32 byte length of payload,
# followed by the payload itself.  The ULX3S flash target reads from offset
# 0x400000; write the wrapped image there.
#
# The fpga/ulx3s/Makefile's `flash-vkcube` target is the model; this mirrors
# it for the Linux payload.
#
# Toolchain: openFPGALoader (provided by Nix flake).
# Flash offset: 0x400000 (4MB) — same offset used by flash-vkcube.
# ---------------------------------------------------------------------------

FW_PAYLOAD_BIN := $(OPENSBI_OUT)/platform/borg/firmware/fw_payload.bin
FW_WRAPPED     := $(OPENSBI_OUT)/platform/borg/firmware/fw_payload_wrapped.bin

flash-linux: $(FW_WRAPPED)
	@echo "[flash-linux] writing to SPI flash at 0x400000..."
	openFPGALoader -b ulx3s --write-flash --unprotect-flash -o 0x400000 $<
	openFPGALoader -b ulx3s -r
	@echo "[flash-linux] done — attach tio now."

$(FW_WRAPPED): $(FW_PAYLOAD_BIN)
	@python3 -c "import struct; d=open('$<','rb').read(); \
	open('$@','wb').write(struct.pack('<I',len(d))+d); \
	print(f'  {len(d)} bytes + header -> $@')"

$(FW_PAYLOAD_BIN): opensbi

# ---------------------------------------------------------------------------
# Linux on the Nexys Video (docs/B15_nexys_linux.md): OpenSBI with the kernel at
# 0x80000000 and borg-nexys.dts, and the shell initrd (linux/nexys/). The kernel
# comes from `make linux` (LINUX_IMAGE). `make nexys-run` loads both into the DDR3
# of a board running NexysLinuxTop and starts Hutt; the console is the UART.
# ---------------------------------------------------------------------------
NEXYS_OUT ?= $(CURDIR)/../out/software/nexys
NEXYS_HOST := $(CURDIR)/../fpga/nexysvideo/host
NEXYS_INITRD ?= $(NEXYS_OUT)/initrd.cpio   # nexys-run boots another one, padded to 16 MB, if given

nexys: $(NEXYS_OUT)/fw_payload.bin $(NEXYS_OUT)/initrd.cpio

$(NEXYS_OUT)/borg-nexys.dtb: linux/borg-nexys.dts
	@mkdir -p $(dir $@)
	dtc -I dts -O dtb -o $@ $<

# -B: OpenSBI does not notice a new devicetree or FW_TEXT_START by itself.
$(NEXYS_OUT)/fw_payload.bin: $(NEXYS_OUT)/borg-nexys.dtb $(LINUX_IMAGE) \
    $(wildcard opensbi/platform/borg/*)
	$(MAKE) -B -C $(OPENSBI_SRC) \
	    CROSS_COMPILE=$(CROSS64)- \
	    PLATFORM_DIR=$(BORG_PLATFORM_PARENT) \
	    PLATFORM=borg \
	    FW_TEXT_START=0x80000000 \
	    FW_PAYLOAD_OFFSET=0x00200000 \
	    FW_FDT_PATH=$(NEXYS_OUT)/borg-nexys.dtb \
	    FW_PAYLOAD_PATH=$(LINUX_IMAGE) \
	    O=$(NEXYS_OUT)/opensbi > $(NEXYS_OUT)/opensbi.log
	cp $(NEXYS_OUT)/opensbi/platform/borg/firmware/fw_payload.bin $@

# Padded to the 16 MB borg-nexys.dts gives it.
$(NEXYS_OUT)/initrd.cpio: linux/nexys/init linux/nexys/initrd.list
	@mkdir -p $(dir $@)
	cd linux/nexys && $(LINUX_OUT)/usr/gen_init_cpio initrd.list > $@
	truncate -s 16M $@

nexys-run: nexys
	python3 -I $(NEXYS_HOST)/hutt_run.py $(NEXYS_OUT)/fw_payload.bin \
	  --also $(NEXYS_INITRD)@0x01c00000
