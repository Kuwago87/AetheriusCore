"""
Merges the Aetherius client mod and the Aetherius Core plugin into one jar that works as both:

    python merge_with_core.py

  - put it in a player's mods/ folder: Fabric reads fabric.mod.json and loads the mod (client only)
  - put it in the server's plugins/ folder: Paper reads plugin.yml and loads Aetherius Core

Each side ignores the other's files (different packages: me.tony.aetherius / me.tony.aetheriuscore), so
nothing clashes except META-INF/MANIFEST.MF, whose lines are combined.

Inputs (build them first):
  build/libs/aetherius-<version>.jar                    - the mod (gradlew build, or repack_assets.py)
  ../plugin/target/AetheriusCore.jar                    - the plugin (mvn package in ../plugin)
Output:
  build/libs/combined/AetheriusCore-<version>.jar   (version from gradle.properties)
"""
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
VERSION = next(l.split("=", 1)[1].strip() for l in (ROOT / "gradle.properties").read_text().splitlines()
               if l.startswith("version="))
MOD = ROOT / "build" / "libs" / f"aetherius-{VERSION}.jar"
CORE = ROOT.parent / "plugin" / "target" / "AetheriusCore.jar"
OUT = ROOT / "build" / "libs" / "combined" / f"AetheriusCore-{VERSION}.jar"
MANIFEST = "META-INF/MANIFEST.MF"


def manifest_lines(z: zipfile.ZipFile) -> list[tuple[str, str]]:
    text = z.read(MANIFEST).decode("utf-8") if MANIFEST in z.namelist() else ""
    out = []
    for line in text.replace("\r\n", "\n").split("\n"):
        if ": " in line:
            k, v = line.split(": ", 1)
            out.append((k, v))
    return out


def main() -> None:
    for jar in (MOD, CORE):
        if not jar.exists():
            raise SystemExit(f"Missing {jar} - build it first")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    tmp = OUT.with_suffix(".tmp")
    with zipfile.ZipFile(MOD) as mod, zipfile.ZipFile(CORE) as core:
        fields = {}
        for k, v in manifest_lines(mod) + manifest_lines(core):
            fields.setdefault(k, v)
        fields["Manifest-Version"] = "1.0"
        manifest = "Manifest-Version: 1.0\r\n" + "".join(
            f"{k}: {v}\r\n" for k, v in fields.items() if k != "Manifest-Version") + "\r\n"

        seen = {MANIFEST}
        with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as out:
            out.writestr(MANIFEST, manifest)
            for src in (mod, core):
                for info in src.infolist():
                    n = info.filename
                    if n.endswith("/") or n in seen:
                        continue
                    seen.add(n)
                    out.writestr(info, src.read(n))
    tmp.replace(OUT)

    with zipfile.ZipFile(OUT) as z:
        names = set(z.namelist())
        for need in ("fabric.mod.json", "plugin.yml", "config.yml"):
            assert need in names, f"{need} missing from the merged jar"
        mod_v = f'"version": "{VERSION}"'
        assert mod_v in z.read("fabric.mod.json").decode(), "fabric.mod.json has another version"
        core_v = next(l for l in z.read("plugin.yml").decode().splitlines() if l.startswith("version:"))
        if VERSION not in core_v:
            print(f"warning: the plugin is {core_v.strip()} but the mod is {VERSION} - check AetheriusCore's pom.xml")
    print(f"Wrote {OUT} ({OUT.stat().st_size // 1024} KB, {len(names)} files)")
    print("Same file for players (mods/) and the server (plugins/). Remove the old separate jars:")
    print("  mods/aetherius-*.jar, plugins/AetheriusCore.jar, and the older Aetherius.jar / Aetherius-<version>.jar")


if __name__ == "__main__":
    main()
