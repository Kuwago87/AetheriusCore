"""
Puts the current Aetherius resource pack (and freshly compiled classes) into the already-built mod jar,
without Gradle.

    python repack_assets.py

Does what processResources in build.gradle does: assets/ from the pack (except assets/minecraft), and the
pack's assets/minecraft (changes to vanilla textures) in resourcepacks/vanilla_reskins/, the built-in pack
that loads on top. Keeps the mod's own files (lang, fabric.mod.json, pack.mcmeta from src/main/resources).
Classes compiled without Gradle into build/javac-out (if any) are added/replace the jar's, and
fabric.mod.json comes from src/main/resources (version from gradle.properties), so new entrypoints count.
Pack: "../resourcepack/build/pack" (run build_pack.py there first).
The jar is build/libs/aetherius-<version>.jar (version from gradle.properties); after a version change it's
made from the newest existing aetherius-*.jar. The previous jar is kept as <jar>.bak.
"""
import shutil
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
version = next(l.split("=", 1)[1].strip() for l in (ROOT / "gradle.properties").read_text().splitlines()
               if l.startswith("version="))
JAR = ROOT / "build" / "libs" / f"aetherius-{version}.jar"
PACK = ROOT.parent / "resourcepack" / "build" / "pack" / "assets"
RES = ROOT / "src" / "main" / "resources"
CLASSES = ROOT / "build" / "javac-out"
RESKINS = "resourcepacks/vanilla_reskins/"

if not PACK.is_dir():
    raise SystemExit(f"No resource pack at {PACK} - run build_pack.py first")

if not JAR.exists():  # new version: start from the newest jar there is
    older = sorted(JAR.parent.glob("aetherius-*.jar"), key=lambda f: f.stat().st_mtime)
    if not older:
        raise SystemExit(f"No mod jar in {JAR.parent} - run gradlew build once")
    shutil.copyfile(older[-1], JAR)
backup = JAR.with_name(JAR.name + ".bak")
shutil.copyfile(JAR, backup)
tmp = JAR.with_name(JAR.name + ".tmp")
entries = {}  # name -> bytes, later ones win

with zipfile.ZipFile(backup) as old:
    for info in old.infolist():
        n = info.filename
        if n.endswith("/") or n.startswith("assets/") or n.startswith("resourcepacks/"):
            continue
        entries[n] = old.read(n)
if CLASSES.is_dir():
    for f in CLASSES.rglob("*.class"):
        entries[f.relative_to(CLASSES).as_posix()] = f.read_bytes()
for f in RES.rglob("*"):
    if f.is_file():
        data = f.read_bytes()
        if f.name == "fabric.mod.json":  # like Gradle's expand: fill in the version
            data = data.replace(b"${version}", version.encode())
        entries[f.relative_to(RES).as_posix()] = data
for f in PACK.rglob("*"):
    if f.is_file():
        rel = f.relative_to(PACK).as_posix()
        if rel.startswith("minecraft/"):
            entries[RESKINS + "assets/" + rel] = f.read_bytes()
        else:
            entries["assets/" + rel] = f.read_bytes()

with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as new:
    if "META-INF/MANIFEST.MF" in entries:
        new.writestr("META-INF/MANIFEST.MF", entries.pop("META-INF/MANIFEST.MF"))
    for n in sorted(entries):
        new.writestr(n, entries[n])
tmp.replace(JAR)
print(f"Updated {JAR} (old jar kept as {backup.name})")
