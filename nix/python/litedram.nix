# LiteDRAM's litedram_gen makes fpga/nexysvideo's litedram_core.v; not in nixpkgs yet.
{
  buildPythonPackage,
  fetchFromGitHub,
  fetchpatch,
  setuptools,
  litex,
  pyyaml,
}: let
  commit = "https://github.com/enjoy-digital/litedram/commit";
in
  buildPythonPackage (finalAttrs: {
    pname = "litedram";
    version = "2026.08";
    pyproject = true;

    src = fetchFromGitHub {
      owner = "enjoy-digital";
      repo = "litedram";
      tag = finalAttrs.version;
      hash = "sha256-AsySWooAyTV1L6ottZqOXklq6hp6MO8ZQ5Cg/rPi3t0=";
    };

    # A DDR3/DDR4 rtt_nom setting was stored where the init sequence does not read it.
    patches = [
      (fetchpatch {
        url = "${commit}/e7c7fc5ea61422b83ed236e12450417d97a1b69f.patch";
        hash = "sha256-8PJAEBvnVmQx4ID8iu5ERTMAvBIRdfKKwaSA7h1Vl/E=";
      })
    ];

    build-system = [setuptools];
    dependencies = [litex pyyaml];
    doCheck = false;
    pythonImportsCheck = ["litedram" "litedram.gen"];
    meta.mainProgram = "litedram_gen";
  })
