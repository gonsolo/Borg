# LiteX for litedram_gen; not in nixpkgs yet. Tests ran in the nixpkgs packaging (11-21).
{
  buildPythonPackage,
  fetchFromGitHub,
  setuptools,
  migen,
  packaging,
  pyserial,
  requests,
}:
buildPythonPackage (finalAttrs: {
  pname = "litex";
  version = "2026.08";
  pyproject = true;

  src = fetchFromGitHub {
    owner = "enjoy-digital";
    repo = "litex";
    tag = finalAttrs.version;
    hash = "sha256-Z2QK3EvzZ/EypPzrOwhshInDXnDzG329p3+umkZpNX0=";
  };

  build-system = [setuptools];
  dependencies = [migen packaging pyserial requests];
  doCheck = false;
  pythonImportsCheck = ["litex" "litex.soc.integration.builder"];
})
