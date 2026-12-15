{
  inputs = {
    nixpkgs.url = "github:NixOS/nixpkgs/8ffbc60b79e394393670d18a3c9a6b3d72aac6eb"; # nixos-26.11
    alejandra.url = "github:kamadorueda/alejandra/4.0.0";
    alejandra.inputs.nixpkgs.follows = "nixpkgs";
  };

  outputs = {
    self,
    nixpkgs,
    alejandra,
  }: let
    system = "x86_64-linux";
    # Only the overlays and config written here, none from the user's home.
    pkgs = import nixpkgs {
      inherit system;
      overlays = [
        # nixos-26.11's pdk-ciel 3.2.0 pins click<8.5, but the release has click 8.5.1; librelane
        # already relaxes the same pin.
        (_: prev: {
          pdk-ciel = prev.pdk-ciel.overridePythonAttrs (old: {
            pythonRelaxDeps = (old.pythonRelaxDeps or []) ++ ["click"];
          });
        })
        # mill-version 1.4.1 in build.mill; nixos-26.11 has 1.3.1.
        (_: prev: {
          mill = prev.mill.overrideAttrs (finalAttrs: old: {
            version = "1.4.1";
            src = prev.fetchurl {
              url = "https://repo1.maven.org/maven2/com/lihaoyi/mill-dist-native-linux-amd64/"
                + "${finalAttrs.version}/mill-dist-native-linux-amd64-${finalAttrs.version}.exe";
              hash = "sha256-Kya1PhMeFIPhbie3e5riZxlT0r2vc2WnDCbCcmmSbW4=";
            };
          });
        })
      ];
      config = {};
    };

    # cocotb 2.1.0 supports Python 3.14; nixpkgs still has 2.0.1.
    python3 = pkgs.python3.override {
      packageOverrides = self: super: {
        litex = self.callPackage ./nix/python/litex.nix {};
        litedram = self.callPackage ./nix/python/litedram.nix {};
        cocotb = super.cocotb.overridePythonAttrs (old: rec {
          version = "2.1.0";
          meta = old.meta // {
            problems = builtins.removeAttrs (old.meta.problems or {}) ["unsupportedPython"];
          };
          src = pkgs.fetchFromGitHub {
            owner = "cocotb";
            repo = "cocotb";
            tag = "v${version}";
            hash = "sha256-MND6d+5ymlGT597kt6rWN9ylmoGvexIylzsgjY0NRe8=";
          };
          # The version comes from VERSION; the tarball's .git_archival.txt has a tag it cannot
          # parse.
          nativeBuildInputs = old.nativeBuildInputs ++ [super.setuptools-git-versioning];
          postPatch = old.postPatch + "rm -f .git_archival.txt\n";
          propagatedBuildInputs =
            old.propagatedBuildInputs ++ [super.pytest]; # imported by cocotb 2.1
          doCheck = false;
        });
      };
    };

    pythonEnv = python3.withPackages (p: [
      p.cairosvg
      p.chevron
      p.cocotb
      p.gdstk
      p.gitpython
      p.graphviz # gen_hw_diagram.py
      p.jinja2
      p.klayout
      p.matplotlib
      p.mistune
      p.numpy
      p.peakrdl-cli
      p.peakrdl-cheader
      p.pip
      p.pygame
      p.pyaml
      p.pytest
      p.requests
      p.riscv-model
      p.systemrdl-compiler
      p.nanobind
      p.evdev
      p.pyserial
      p.mako # Mesa build
      p.pyyaml # Mesa build
      p.pikepdf # docs/orconf2026: scripts/add_video_annotation.py
      p.litedram # litedram_gen for fpga/nexysvideo
    ]);

    # Named interpreters: a bare python3 on PATH can be any input's own.
    #  python3-borg-rdl:  pythonEnv, for `make rdl`.
    #  python3-librelane: pythonEnv plus librelane's own PYTHONPATH, for padring.py.
    pythonBorgRdl = pkgs.runCommand "python3-borg-rdl" {} ''
      mkdir -p $out/bin
      ln -s ${pythonEnv}/bin/python3 $out/bin/python3-borg-rdl
    '';
    pythonLibrelane = pkgs.writeShellScriptBin "python3-librelane" ''
      export PYTHONPATH="$(source <(head -n -1 ${pkgs.librelane}/bin/librelane); \
        echo "$PYTHONPATH")"
      exec ${pythonEnv}/bin/python3 "$@"
    '';

    # TeX Live for docs/hpg2026 and docs/orconf2026 only, kept out of the default shell (CI).
    borgTexlive = pkgs.texlive.combine {
      inherit
        (pkgs.texlive)
        scheme-small
        latexmk
        biber
        biblatex
        acmart
        tikzposter
        beamer
        qrcode
        microtype
        enumitem
        booktabs
        pgf
        xcolor
        lm
        ;
    };

    # The RISC-V cross compilers on PATH only: their setup hooks would point CC, CXX, LD and
    # friends at riscv64-unknown-linux-gnu-* for every native build in the shell.
    riscvToolchains = pkgs.symlinkJoin {
      name = "riscv-toolchains";
      paths = with pkgs.pkgsCross; [
        riscv32-embedded.buildPackages.gcc
        riscv32-embedded.buildPackages.binutils
        riscv64-embedded.buildPackages.gcc # bare-metal test programs (fpga/ulx3s)
        riscv64-embedded.buildPackages.binutils
        riscv64.buildPackages.gcc # Linux userspace and borgvk for RV64 ($CROSS64)
        riscv64.buildPackages.binutils
      ];
      # The joined nix-support would carry the riscv32 wrapper's setup hook along.
      postBuild = "rm -r $out/nix-support";
    };

    opensbiSrc = pkgs.opensbi.src;

    # Newer than nixpkgs' linux: the Rust DRM driver needs a kernel that supports the current rustc.
    linuxSrc = let
      tarball = pkgs.fetchurl {
        url = "https://cdn.kernel.org/pub/linux/kernel/v7.x/linux-7.2.9.tar.xz";
        hash = "sha256-tMXfvlGjZKbH8DhpIA+IyOH3dANTkAXxS3/GvJG42Lo=";
      };
    in
      pkgs.runCommand "linux-7.2.9-src" {} ''
        mkdir $out
        tar -xJf ${tarball} -C $out --strip-components=1
      '';

  in {
    devShells.${system} = {
      default = pkgs.mkShell {
        # The kernel does its own hardening; the wrapper's -fzero-call-used-regs is rejected for
        # riscv64.
        hardeningDisable = ["all"];
        nativeBuildInputs = [
          pkgs.bash-completion
          pkgs.bc # Linux kernel build scripts
          pkgs.bear
          pkgs.bzip2
          pkgs.dtc # borg.dts -> borg.dtb
          pkgs.circt
          pkgs.circt.llvm
          pkgs.cmake
          pkgs.coreutils
          pkgs.gcc
          pkgs.git
          pkgs.glslang
          pkgs.gnugrep
          pkgs.gnumake
          pkgs.gnused
          pkgs.graphviz
          pkgs.inkscape
          pkgs.iverilog # cocotb's simulator (test/soc)
          pkgs.jdk21
          pkgs.klayout
          pkgs.librelane
          pythonBorgRdl
          pythonLibrelane
          pkgs.magic-vlsi
          pkgs.mill
          pkgs.meson # Mesa
          pkgs.ninja # Mesa
          pkgs.bison # Mesa
          pkgs.flex # Mesa
          pkgs.rustc
          pkgs.cargo
          pkgs.rustfmt
          pkgs.rust-bindgen
          pkgs.rust-cbindgen
          # Kernel LLVM=1 build with Rust: clang/lld/llvm must match rustc's LLVM and bindgen's
          # libclang.
          pkgs.llvmPackages_21.clang-unwrapped
          pkgs.llvmPackages_21.lld
          pkgs.llvmPackages_21.llvm
          pkgs.rustPlatform.rustLibSrc # the Rust kernel build (borg DRM driver)
          pkgs.vulkan-tools # vulkaninfo
          pkgs.netgen-vlsi
          pkgs.nextpnr
          pkgs.openfpgaloader
          pkgs.openroad
          pkgs.pandoc
          pkgs.pkg-config
          pkgs.scalafmt
          pkgs.trellis
          pkgs.tio
          pkgs.verilator
          pkgs.which
          pkgs.yosys
          riscvToolchains
          pythonEnv
          pkgs.ffmpeg # docs/orconf2026: make video
        ];

        # Mesa's borgvk; X11/xcb and Wayland host the unmodified Vulkan-Tools cube.c.
        buildInputs = [
          pkgs.vulkan-headers
          pkgs.vulkan-loader
          pkgs.libdrm
          pkgs.libftdi1 # fpga/nexysvideo/host: the board's sync FIFO link
          pkgs.spirv-headers
          pkgs.spirv-tools
          pkgs.expat
          pkgs.zlib
          pkgs.zstd
          pkgs.libffi
          pkgs.libxml2
          pkgs.libxcb
          pkgs.libx11
          pkgs.libxext
          pkgs.libxrandr
          pkgs.libxfixes
          pkgs.libxshmfence
          pkgs.libxcb-keysyms
          pkgs.wayland.dev
          pkgs.wayland-protocols
          pkgs.wayland-scanner
        ];

        shellHook = ''
          export OPENSBI_SRC="${opensbiSrc}"
          export LINUX_SRC="${linuxSrc}"
          export RUST_LIB_SRC="${pkgs.rustPlatform.rustLibSrc}"
          export KERNEL_BINDGEN="${pkgs.rust-bindgen-unwrapped}/bin/bindgen"
          export CROSS64=riscv64-unknown-linux-gnu

          # Pure mode: Mill and Java need a HOME for their caches.
          if [ -z "$HOME" ] || [ "$HOME" = "/" ]; then
            export HOME=$(pwd)/.nix-home
            mkdir -p $HOME
            echo "Notice: Pure mode detected. Using local $HOME for caches."
          fi
          export JAVA_HOME=${pkgs.jdk21}
          export LIBCLANG_PATH="${pkgs.llvmPackages.libclang.lib}/lib"


          # Nix keeps wayland.xml in wayland-scanner; point wayland-client's pkgdatadir there.
          _wl_pc=$(mktemp -d)
          sed 's|pkgdatadir=.*|pkgdatadir=${pkgs.wayland-scanner}/share/wayland|' \
            ${pkgs.wayland.dev}/lib/pkgconfig/wayland-client.pc > "$_wl_pc/wayland-client.pc"
          export PKG_CONFIG_PATH="$_wl_pc''${PKG_CONFIG_PATH:+:''${PKG_CONFIG_PATH}}"

          # Meson cross file for borgvk on riscv64 Linux.
          export BORG_RV64_PCPATH="${pkgs.pkgsCross.riscv64.libdrm.dev}/lib/pkgconfig:\
          ${pkgs.pkgsCross.riscv64.expat.dev}/lib/pkgconfig:\
          ${pkgs.pkgsCross.riscv64.zlib.dev}/lib/pkgconfig:\
          ${pkgs.pkgsCross.riscv64.zstd.dev}/lib/pkgconfig"
          cat > "$(pwd)/mesa/riscv64-cross.txt" <<CROSSEOF
          [binaries]
          c = '${pkgs.pkgsCross.riscv64.buildPackages.gcc}/bin/riscv64-unknown-linux-gnu-gcc'
          cpp = '${pkgs.pkgsCross.riscv64.buildPackages.gcc}/bin/riscv64-unknown-linux-gnu-g++'
          ar = '${pkgs.pkgsCross.riscv64.buildPackages.binutils}/bin/riscv64-unknown-linux-gnu-ar'
          strip = '${pkgs.pkgsCross.riscv64.buildPackages.binutils}/bin/\
          riscv64-unknown-linux-gnu-strip'
          pkg-config = '${pkgs.pkg-config}/bin/pkg-config'

          [built-in options]
          pkg_config_path = '$BORG_RV64_PCPATH'

          [host_machine]
          system = 'linux'
          cpu_family = 'riscv64'
          cpu = 'riscv64'
          endian = 'little'
          CROSSEOF
        '';
      };

      # The default shell plus TeX Live: nix develop .#poster --command make -C docs/hpg2026
      poster = pkgs.mkShell {
        inputsFrom = [self.devShells.${system}.default];
        nativeBuildInputs = [borgTexlive];
      };
    };

    formatter.${system} = alejandra.defaultPackage.${system};
  };
}
