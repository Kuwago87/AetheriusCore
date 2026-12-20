"""
Builds the Aetherius resource pack - every plugin's textures in one pack - from the PNGs in
"Aetherius core resourse pack/texture".

    python build_pack.py

Writes build/pack/ (the pack as a folder, to look at) and build/pack.zip. Copy pack.zip to
plugins/AetheriusCore/pack.zip on the server and run /aetherius reload: Aetherius Core sends it to
every player and switches the plugins' skins on.

What's in it:
  - Aetherius Core blocks: lamps (off + lit), lamp slabs and the ancient block
  - The Gate's event horizon (texture/block/the_gate/event_horizon.png: a square picture of the round
    horizon, transparent outside the circle; may be an animation strip with a .mcmeta)
  - block skins: The Gate's DHD, EFF's lectern, the Redstone Generator's generator, Mk2 (generator +
    lift piston) and transformer
  - menu backgrounds (fonts): EFF, Redstone Generator (+ transformer), The Gate's DHD
  - a few vanilla texture changes (resin bricks...)
Anything whose texture is missing is skipped with a note - export it and run this again.
"""
import hashlib
import json
import math
import shutil
import struct
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent
# the texture folder (still under its old misspelled name until it's renamed)
SRC = next((ROOT / n / "texture" for n in ("Aetherius core resourse pack", "Aethieus core resourse pack")
            if (ROOT / n / "texture").is_dir()), ROOT / "Aetherius core resourse pack" / "texture")
BLOCK = SRC / "block"
GUI = SRC / "gui" / "container"
OUT = ROOT / "build" / "pack"
ZIP = ROOT / "build" / "pack.zip"

# Minecraft 26.3 resource pack format
PACK_FORMAT = [97, 1]

# Aetherius Core blocks: id -> texture (lamps also use <name>_on.png)
BLOCKS = {
    "ancient_block": "ancient_block.png",
    "computer_block": "computer_block.png",
    "lava_resin": "lava_resin.png",
    "lamp_block": "lamps/redstone_lamp_Block.png",
    "lamp_clock": "lamps/redstone_lamp_clock.png",
    "lamp_fancy": "lamps/redstone_lamp_fancy.png",
    "lamp_medieval": "lamps/redstone_lamp_mediavel.png",
    "lamp_metal": "lamps/redstone_lamp_metal.png",
    "lamp_modern": "lamps/redstone_lamp_modern.png",
    "lamp_simple": "lamps/redstone_lamp_Simple.png",
    "sky_block": "Sky_block.png",
    "carpet_block": "carpet.png",
    "obsidian_machine": "obsidian_machine.png",
    "aetherius_deepslate": "Deepslate/deepslate.png",
    "aetherius_deepslate_bricks": "Deepslate/deepslate_bricks.png",
    "aetherius_deepslate_tiles": "Deepslate/deepslate_tiles.png",
    "aetherius_reinforced_deepslate": "Deepslate/reinforced_deepslate_top.png",
    "aetherius_chiseled_quartz": "Quartz/chiseled_quartz_block.png",
    "aetherius_quartz_block": "Quartz/quartz_block_top.png",
    "aetherius_quartz_bricks": "Quartz/quartz_bricks.png",
    "aetherius_quartz_pillar": "Quartz/quartz_pillar.png",
    "netherite_diamond_block": "netherite/netherite_diamond_block.png",
    "netherite_emerald_block": "netherite/netherite_emerald_block.png",
    "netherite_gold_block": "netherite/netherite_gold_block.png",
    "netherite_iron_block": "netherite/netherite_iron_block.png",
    "blue_plating": "si-fi/blue_plating.png",
    "blue_plating_2": "si-fi/blue_plating_2.png",
    "blue_plating_3": "si-fi/blue_plating_3.png",
    "orange_plating": "si-fi/orange_plating.png",
    "orange_plating_2": "si-fi/orange_plating_2.png",
    "orange_plating_3": "si-fi/orange_plating_3.png",
    "ancient_nether_bricks": "ancient_nether_Bricks.png",
    "ancient_cracked_nether_bricks": "ancient_cracked_nether_Bricks.png",
}

# Custom slabs, stairs and walls: "<prefix>_slab", "<prefix>_stairs", "<prefix>_wall", textured with the full
# block "<prefix>s" from BLOCKS. Aetherius Core places a real vanilla slab/stairs/wall (config.yml blocks:,
# base) and draws aetherius:<id>/<state> over it, the model for the block's current shape - see SHAPED below.
SHAPED_FAMILIES = ["ancient_nether_brick", "ancient_cracked_nether_brick"]

# Lectern-shaped skins: id -> (folder in texture/block, file prefix): <prefix>base/front/sides/top.png.
# A missing part keeps the vanilla lectern texture there; with none at all the skin is skipped.
LECTERN_SKINS = {
    "dhd": ("the_gate", "lectern_"),
    "eff_lectern": ("eff", "eff_lectern_"),
    "ancient_control_panel": ("redstone_generator", "ancient_control_panel_"),
    "orange_control_panel": ("redstone_generator", "orange_control_panel_"),
}

# Menu backgrounds: font -> {glyph: texture in texture/gui/container}. The plugins draw these as the
# window title (see gui.skin in their config.yml).
GUI_FONTS = {
    "eff:gui": {"": "eff_force_field_generator.png"},
    "redstonegenerator:gui": {"": "generator.png", "": "transformer.png",
                             "": "Control_panel_gui.png",
                             "\ue003": "generator_prototype_gui.png"},
    "thegate:gui": {"": "the_gate_font.png"},
}
# Font settings for 256x256 window art: 256 pixels high, top at the window's top edge.
GUI_HEIGHT = 256
GUI_ASCENT = 13

# Old item model names still on items made before a rename: old name -> current model (same look)
RENAMED_ITEMS = {
    "blue_control_panel": "ancient_control_panel",  # the blue control panel became the ancient one
}

# Invisible items the plugins use for empty-looking menu slots
BLANK_ITEMS = ["redstonegenerator:blank", "thegate:blank"]

# Vanilla textures to replace: file in texture/block -> minecraft texture (or a list of them)
VANILLA = {
    "resin_bricks.png": "block/resin_bricks.png",
    "repeating_command_block_side.png.mcmeta": "block/repeating_command_block_side.png.mcmeta",
}

notes = []


def write_json(path: Path, data) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, indent=2, ensure_ascii=True) + "\n", encoding="utf-8")


def copy_texture(src: Path, namespace: str, path: str, meta_fallback: Path | None = None) -> str:
    """Copies a PNG (and its .mcmeta animation, or meta_fallback's) to assets/<namespace>/textures/<path>.png."""
    dest = OUT / "assets" / namespace / "textures" / f"{path}.png"
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, dest)
    meta = src.with_name(src.name + ".mcmeta")
    if not meta.exists() and meta_fallback is not None:
        meta = meta_fallback
    if meta.exists():
        shutil.copyfile(meta, dest.with_name(dest.name + ".mcmeta"))
    return f"{namespace}:{path}"


def item_model(namespace: str, name: str, model: str) -> None:
    write_json(OUT / "assets" / namespace / "items" / f"{name}.json",
               {"model": {"type": "minecraft:model", "model": model}})


def block_model(name: str, data: dict) -> str:
    write_json(OUT / "assets" / "aetherius" / "models" / "block" / f"{name}.json", data)
    return f"aetherius:block/{name}"


def cube(name: str, texture: Path, meta_fallback: Path | None = None) -> None:
    """A full block used as a display model: one texture on every side, or - when <texture>_top.png and/or
    <texture>_bottom.png are next to it - those on the top/bottom and the texture on the sides."""
    tex = copy_texture(texture, "aetherius", f"block/{name}", meta_fallback)
    top = texture.with_name(texture.stem + "_top.png")
    bottom = texture.with_name(texture.stem + "_bottom.png")
    if top.exists() or bottom.exists():
        textures = {
            "side": tex,
            "top": copy_texture(top, "aetherius", f"block/{name}_top") if top.exists() else tex,
            "bottom": copy_texture(bottom, "aetherius", f"block/{name}_bottom") if bottom.exists() else tex,
        }
        model = block_model(name, {"parent": "minecraft:block/cube_bottom_top", "textures": textures})
    else:
        model = block_model(name, {"parent": "minecraft:block/cube_all", "textures": {"all": tex}})
    item_model("aetherius", name, model)


def core_blocks() -> None:
    for block_id, file in BLOCKS.items():
        off = BLOCK / file
        if not off.exists():
            notes.append(f"skipped {block_id}: missing {off.relative_to(SRC)}")
            continue
        cube(block_id, off)
        if block_id.startswith("lamp_"):
            on = off.with_name(off.stem + "_on.png")
            if on.exists():
                cube(block_id + "_on", on)
            else:
                notes.append(f"{block_id} has no lit texture ({on.name}) - it won't change when lit")
                cube(block_id + "_on", off)


# The vanilla lectern's parts (assets/minecraft/models/block/lectern.json, Minecraft 26.3).
LECTERN_ELEMENTS = [
    {"from": [0, 0, 0], "to": [16, 2, 16], "faces": {
        "north": {"uv": [0, 14, 16, 16], "texture": "#base"},
        "east": {"uv": [0, 6, 16, 8], "texture": "#base"},
        "south": {"uv": [0, 6, 16, 8], "texture": "#base"},
        "west": {"uv": [0, 6, 16, 8], "texture": "#base"},
        "up": {"uv": [0, 0, 16, 16], "rotation": 180, "texture": "#base"},
        "down": {"uv": [0, 0, 16, 16], "texture": "#bottom"}}},
    {"from": [4, 2, 4], "to": [12, 15, 12], "faces": {
        "north": {"uv": [0, 0, 8, 13], "texture": "#front"},
        "east": {"uv": [2, 16, 15, 8], "rotation": 90, "texture": "#sides"},
        "south": {"uv": [8, 3, 16, 16], "texture": "#front"},
        "west": {"uv": [2, 8, 15, 16], "rotation": 90, "texture": "#sides"}}},
    {"from": [0.0125, 12, 3], "to": [15.9875, 16, 16],
     "rotation": {"angle": -22.5, "axis": "x", "origin": [8, 8, 8]}, "faces": {
        "north": {"uv": [0, 0, 16, 4], "texture": "#sides"},
        "east": {"uv": [0, 4, 13, 8], "texture": "#sides"},
        "south": {"uv": [0, 4, 16, 8], "texture": "#sides"},
        "west": {"uv": [0, 4, 13, 8], "texture": "#sides"},
        "up": {"uv": [0, 1, 16, 14], "rotation": 180, "texture": "#top"},
        "down": {"uv": [0, 0, 16, 13], "texture": "#bottom"}}},
]

# How far (in pixels, 16 = a block) each part of a skin sticks out past the real block's part on every
# side, so the skin is always drawn instead of the block underneath.
GROW = 0.1


def grown(elements: list) -> list:
    """The parts, each made GROW pixels bigger on every side."""
    out = []
    for e in elements:
        e = json.loads(json.dumps(e))
        e["from"] = [round(v - GROW, 4) for v in e["from"]]
        e["to"] = [round(v + GROW, 4) for v in e["to"]]
        out.append(e)
    return out


# ---------- shaped custom blocks (slabs, stairs, walls) ----------
# The vanilla shapes (Minecraft 26.3 block/slab, stairs, inner_stairs, outer_stairs, template_wall_*), one
# texture everywhere. UVs are left out so Minecraft takes them from each face's position (like uvlock).
SLAB_BOTTOM = [([0, 0, 0], [16, 8, 16])]
SLAB_TOP = [([0, 8, 0], [16, 16, 16])]
FULL = [([0, 0, 0], [16, 16, 16])]
STAIRS = {
    "straight": [([0, 0, 0], [16, 8, 16]), ([8, 8, 0], [16, 16, 16])],
    "inner": [([0, 0, 0], [16, 8, 16]), ([8, 8, 0], [16, 16, 16]), ([0, 8, 8], [8, 16, 16])],
    "outer": [([0, 0, 0], [16, 8, 16]), ([8, 8, 8], [16, 16, 16])],
}
WALL_POST = ([4, 0, 4], [12, 16, 12])
WALL_SIDE = {1: ([5, 0, 0], [11, 14, 8]), 2: ([5, 0, 0], [11, 16, 8])}  # low, tall (north side)
WALL_INVENTORY = [WALL_POST, ([5, 0, 0], [11, 13, 16])]
# y rotation of each wall side (vanilla blockstate), and the stairs' base y rotation per facing
WALL_SIDE_Y = {"n": 0, "e": 90, "s": 180, "w": 270}
STAIRS_Y = {"east": 0, "south": 90, "west": 180, "north": 270}


def rotate_box(box, x: int = 0, y: int = 0):
    """A box turned like a blockstate's x (0/180) then y (0/90/180/270) rotation, around the block centre."""
    (x1, y1, z1), (x2, y2, z2) = box
    pts = [(x1, y1, z1), (x2, y2, z2)]
    if x == 180:
        pts = [(px, 16 - py, 16 - pz) for px, py, pz in pts]
    for _ in range((y // 90) % 4):  # 90 degrees: north -> east
        pts = [(16 - pz, py, px) for px, py, pz in pts]
    lo = [min(a[i] for a in pts) for i in range(3)]
    hi = [max(a[i] for a in pts) for i in range(3)]
    return lo, hi


def shaped_model(name: str, tex: str, boxes: list) -> str:
    """A block model made of boxes, every face with the one texture; returns the item model id."""
    faces = {d: {"texture": "#t"} for d in ("north", "east", "south", "west", "up", "down")}
    elements = [{"from": list(a), "to": list(b), "faces": faces} for a, b in boxes]
    model = block_model(name, {"parent": "minecraft:block/block", "textures": {"particle": tex, "t": tex},
                               "elements": grown(elements)})
    item_model("aetherius", name, model)
    return model


def lamp_slabs() -> None:
    """Lamp slabs: aetherius:<lamp>_slab and <lamp>_slab_on (+ /bottom, /top, /double), cut from each lamp's
    off and lit textures (copied by core_blocks). Aetherius Core places a real slab, switches to the _on
    model while it's powered and puts an invisible light block next to it."""
    for lamp in (b for b in BLOCKS if b.startswith("lamp_")):
        if not (BLOCK / BLOCKS[lamp]).exists():
            continue  # core_blocks already noted it
        for suffix, tex_name in (("", lamp), ("_on", f"{lamp}_on")):
            name, tex = f"{lamp}_slab{suffix}", f"aetherius:block/{tex_name}"
            shaped_model(name, tex, SLAB_BOTTOM)
            for state, boxes in (("bottom", SLAB_BOTTOM), ("top", SLAB_TOP), ("double", FULL)):
                shaped_model(f"{name}/{state}", tex, boxes)


def shaped_blocks() -> None:
    """Every state of each custom slab/stairs/wall: aetherius:<id>/<state>, plus aetherius:<id> for the item.
    The <state> names must match CustomBlockManager.stateKey in Aetherius Core."""
    for prefix in SHAPED_FAMILIES:
        full = f"{prefix}s"
        if full not in BLOCKS or not (BLOCK / BLOCKS[full]).exists():
            notes.append(f"skipped {prefix} slab/stairs/wall: no texture for {full}")
            continue
        tex = f"aetherius:block/{full}"  # copied by core_blocks()

        slab = f"{prefix}_slab"
        shaped_model(slab, tex, SLAB_BOTTOM)
        for state, boxes in (("bottom", SLAB_BOTTOM), ("top", SLAB_TOP), ("double", FULL)):
            shaped_model(f"{slab}/{state}", tex, boxes)

        stairs = f"{prefix}_stairs"
        shaped_model(stairs, tex, STAIRS["straight"])
        for facing, base_y in STAIRS_Y.items():
            for half in ("bottom", "top"):
                for shape in ("straight", "inner_left", "inner_right", "outer_left", "outer_right"):
                    kind = shape.split("_")[0]
                    if half == "bottom":
                        y = base_y - 90 if shape.endswith("_left") else base_y
                        x = 0
                    else:
                        y = base_y + 90 if shape.endswith("_right") else base_y
                        x = 180
                    boxes = [rotate_box(b, x, y % 360) for b in STAIRS[kind]]
                    shaped_model(f"{stairs}/{facing}_{half}_{shape}", tex, boxes)

        wall = f"{prefix}_wall"
        shaped_model(wall, tex, WALL_INVENTORY)
        for up in (0, 1):
            for n in range(3):
                for e in range(3):
                    for so in range(3):
                        for w in range(3):
                            boxes = [WALL_POST] if up else []
                            for side, h in zip("nesw", (n, e, so, w)):
                                if h:
                                    boxes.append(rotate_box(WALL_SIDE[h], 0, WALL_SIDE_Y[side]))
                            if not boxes:
                                boxes = [WALL_POST]  # never empty (a lone wall with no post can't happen)
                            shaped_model(f"{wall}/u{up}_n{n}_e{e}_s{so}_w{w}", tex, boxes)


def lectern_skins() -> None:
    for skin, (folder, prefix) in LECTERN_SKINS.items():
        textures = {"particle": "minecraft:block/lectern_sides", "bottom": "minecraft:block/oak_planks"}
        found = 0
        for part in ("base", "front", "sides", "top"):
            src = BLOCK / folder / f"{prefix}{part}.png"
            if part == "base" and not src.exists():
                src = BLOCK / folder / f"{prefix}bottom.png"  # the base slab can also be called "bottom"
            if src.exists():
                textures[part] = copy_texture(src, "aetherius", f"block/{skin}_{part}")
                found += 1
            else:
                textures[part] = f"minecraft:block/lectern_{part}"
        if found == 0:
            notes.append(f"skipped skin {skin}: no {prefix}*.png in texture/block/{folder}")
            continue
        if found < 4:
            notes.append(f"skin {skin}: {4 - found} part(s) missing in texture/block/{folder}, using the vanilla lectern there")
        if "sides" in textures and textures["sides"].startswith("aetherius:"):
            textures["particle"] = textures["sides"]
        item_model("aetherius", skin, block_model(skin, {
            "parent": "minecraft:block/block", "textures": textures, "elements": grown(LECTERN_ELEMENTS),
        }))


def generator_skins() -> None:
    folder = BLOCK / "redstone_generator"
    # skin -> (off texture, running textures - the first one there is used). Animated running textures
    # without their own .mcmeta use generator_on.png.mcmeta.
    anim = folder / "generator_on.png.mcmeta"
    anim = anim if anim.exists() else None
    tiers = {
        "generator": ("generator.png", ("generator_mk1_on.png", "generator_on.png")),  # Mk1
        "generator_mk2": ("generator_mk2.png", ("generator_mk2_on.png",)),             # Mk2
        "generator_prototype": ("generator_prototype.png", ("generator_prototype_on.png",)),
    }
    for name, (off_file, on_files) in tiers.items():
        off = folder / off_file
        if not off.exists():
            notes.append(f"skipped skin {name}: texture/block/redstone_generator/{off.name} missing")
            continue
        cube(name, off)
        on = next((folder / f for f in on_files if (folder / f).exists()), None)
        if on is not None:
            cube(name + "_on", on, anim)
        else:
            notes.append(f"{name} has no running texture ({on_files[0]}) - it looks the same on and off")
            cube(name + "_on", off)
    zpm_station_skins(folder)
    mk2_generator_skins(folder)
    # the transformer: animated stained-glass side on all four sides, control-interface top, vented bottom
    # (the old front/back/side design is kept in texture/block/redstone_generator/_old_transformer)
    parts = {p: folder / f"transformer_{p}.png" for p in ("side", "top", "bottom")}
    missing = [f.name for f in parts.values() if not f.exists()]
    if not missing:
        tex = {p: copy_texture(src, "aetherius", f"block/transformer_{p}") for p, src in parts.items()}
        model = block_model("transformer", {"parent": "minecraft:block/cube_bottom_top",
                                            "textures": {"side": tex["side"], "top": tex["top"],
                                                         "bottom": tex["bottom"]}})
        item_model("aetherius", "transformer", model)
    else:
        notes.append(f"skipped skin transformer: missing {', '.join(missing)}")


def face(tex: str, uv: list, rotation: int = 0) -> dict:
    f = {"uv": uv, "texture": tex}
    if rotation:
        f["rotation"] = rotation
    return f


def sides(tex: str, uv: list, rotation: int = 0) -> dict:
    return {d: face(tex, uv, rotation) for d in ("north", "east", "south", "west")}


def zpm_station_skins(folder: Path) -> None:
    """The Ancient ZPM Power Station: zpm_dark_top/side/bottom.png while off, zpm_on_*.png while running."""
    for name, prefix in (("zpm_station", "zpm_dark_"), ("zpm_station_on", "zpm_on_")):
        files = {p: folder / f"{prefix}{p}.png" for p in ("top", "side", "bottom")}
        missing = [f.name for f in files.values() if not f.exists()]
        if missing:
            notes.append(f"skipped skin {name}: missing {', '.join(missing)}")
            continue
        tex = {p: copy_texture(src, "aetherius", f"block/{name}_{p}") for p, src in files.items()}
        model = block_model(name, {"parent": "minecraft:block/cube_bottom_top",
                                   "textures": {"side": tex["side"], "top": tex["top"], "bottom": tex["bottom"]}})
        item_model("aetherius", name, model)


def mk2_generator_skins(folder: Path) -> None:
    """The Redstone Generator Mk2: its generator, and its lift piston (always facing up) in 3 shapes."""
    """(the Mk2's generator block itself is made in generator_skins)"""
    files = {p: folder / f"piston_{p}.png" for p in ("top", "side", "bottom", "inner")}
    missing = [f.name for f in files.values() if not f.exists()]
    if missing:
        notes.append(f"skipped the Mk2 piston skins: missing {', '.join(missing)}")
        return
    t = {p: "#" + p for p in files}
    textures = {p: copy_texture(src, "aetherius", f"block/mk2_piston_{p}") for p, src in files.items()}
    textures["particle"] = textures["side"]
    full = [0, 0, 16, 16]

    def skin(name: str, elements: list) -> None:
        item_model("aetherius", name, block_model(name, {
            "parent": "minecraft:block/block", "textures": textures, "elements": grown(elements)}))

    # retracted: a full block, platform on top
    skin("mk2_piston", [{"from": [0, 0, 0], "to": [16, 16, 16], "faces": {
        **sides(t["side"], full), "up": face(t["top"], full), "down": face(t["bottom"], full)}}])
    # extended: the base is 12 high, its open top shows the inside
    skin("mk2_piston_base", [{"from": [0, 0, 0], "to": [16, 12, 16], "faces": {
        **sides(t["side"], [0, 4, 16, 16]), "up": face(t["inner"], full), "down": face(t["bottom"], full)}}])
    # the head above it: the platform (4 high) and the arm reaching down into the base
    skin("mk2_piston_head", [
        {"from": [0, 12, 0], "to": [16, 16, 16], "faces": {
            **sides(t["side"], [0, 0, 16, 4]), "up": face(t["top"], full), "down": face(t["top"], full)}},
        {"from": [6, -4, 6], "to": [10, 12, 10], "faces": sides(t["side"], [0, 0, 16, 4], 90)},
    ])


def write_png(path: Path, width: int, height: int, rgba: bytes) -> None:
    """A plain RGBA PNG, without needing Pillow."""
    rows = b"".join(b"\x00" + rgba[y * width * 4:(y + 1) * width * 4] for y in range(height))

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)

    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0))
                     + chunk(b"IDAT", zlib.compress(rows, 9)) + chunk(b"IEND", b""))


def placeholder_horizon(dest: Path, size: int = 64, frames: int = 16) -> None:
    """A swirling blue disc (transparent corners), animated: used until event_horizon.png is drawn."""
    out = bytearray()
    half = size / 2
    for f in range(frames):
        t = f / frames
        for y in range(size):
            for x in range(size):
                dx, dy = (x + 0.5 - half) / half, (y + 0.5 - half) / half
                r = math.hypot(dx, dy)
                if r > 1.0:
                    out += b"\x00\x00\x00\x00"
                    continue
                a = math.atan2(dy, dx)
                swirl = 0.5 + 0.5 * math.sin(5 * a + 9 * r - 2 * math.pi * t)
                ripple = 0.5 + 0.5 * math.sin(16 * r - 4 * math.pi * t)
                v = 0.55 * swirl + 0.45 * ripple
                rim = max(0.0, (r - 0.85) / 0.15)  # a brighter edge
                v = min(1.0, v * (0.7 + 0.3 * (1 - r)) + 0.5 * rim)
                col = (int(15 + 140 * v), int(60 + 170 * v), int(190 + 65 * v))
                alpha = int(225 * min(1.0, (1.0 - r) / 0.04))
                out += bytes((*col, alpha))
    write_png(dest, size, size * frames, bytes(out))


def event_horizon() -> None:
    """The Gate's event horizon: one flat round surface (two-sided), drawn by The Gate while a gate is open."""
    src = BLOCK / "the_gate" / "event_horizon.png"
    tex_path = OUT / "assets" / "aetherius" / "textures" / "block" / "event_horizon.png"
    if src.exists():
        tex = copy_texture(src, "aetherius", "block/event_horizon")
    else:
        notes.append("event_horizon: no texture/block/the_gate/event_horizon.png yet - using a generated placeholder")
        placeholder_horizon(tex_path)
        write_json(tex_path.with_name("event_horizon.png.mcmeta"), {"animation": {"frametime": 2, "interpolate": True}})
        tex = "aetherius:block/event_horizon"
    flat_disc("event_horizon", tex)
    # the horizon forming from the edge inward (5 steps), shown before the kawoosh
    for step in range(1, 6):
        src = BLOCK / "the_gate" / f"event_horizon_form_{step}.png"
        if not src.exists():
            notes.append(f"skipped the forming horizon: no texture/block/the_gate/{src.name} (run make_event_horizon.py)")
            break
        flat_disc(f"event_horizon_form_{step}", copy_texture(src, "aetherius", f"block/event_horizon_form_{step}"))


def flat_disc(name: str, tex: str) -> None:
    """A flat, two-sided square (the texture makes it round) in the middle of the block, facing north/south."""
    full = [0, 0, 16, 16]
    item_model("aetherius", name, block_model(name, {
        "parent": "minecraft:block/block",
        "ambientocclusion": False,
        "textures": {"particle": tex, "horizon": tex},
        "elements": [{"from": [0, 0, 8], "to": [16, 16, 8], "shade": False, "faces": {
            "south": {"uv": full, "texture": "#horizon"},
            "north": {"uv": [16, 0, 0, 16], "texture": "#horizon"},
        }}],
    }))


# The kawoosh blob, in model pixels: (from z, to z, width, x offset, y offset). The horizon is at z=8 and the
# blob reaches out towards +z; The Gate stretches it in and out. Each slice is a square plus the same square
# turned 45 degrees, so it looks rounded and lumpy.
KAWOOSH_SLICES = [
    (8.05, 10.5, 13.0, 0.0, 0.0),
    (10.5, 13.0, 11.5, 0.4, -0.3),
    (13.0, 15.0, 10.0, -0.5, 0.4),
    (15.0, 16.5, 8.5, 0.3, 0.2),
    (16.5, 17.5, 5.5, 0.0, -0.2),
]


def kawoosh() -> None:
    """The burst of water that shoots out of The Gate's event horizon when a gate opens."""
    src = BLOCK / "the_gate" / "event_horizon_kawoosh.png"
    if not src.exists():
        notes.append("skipped event_horizon_kawoosh: no texture/block/the_gate/event_horizon_kawoosh.png (run make_event_horizon.py)")
        return
    tex = copy_texture(src, "aetherius", "block/event_horizon_kawoosh")
    full = [0, 0, 16, 16]
    faces = {d: {"uv": full, "texture": "#water"} for d in ("north", "east", "south", "west", "up", "down")}
    elements = []
    for z0, z1, w, ox, oy in KAWOOSH_SLICES:
        cx, cy = 8 + ox, 8 + oy
        box = {"from": [cx - w / 2, cy - w / 2, z0], "to": [cx + w / 2, cy + w / 2, z1], "shade": False, "faces": faces}
        elements.append(box)
        turned = dict(box)
        turned["rotation"] = {"angle": 45, "axis": "z", "origin": [cx, cy, (z0 + z1) / 2]}
        elements.append(turned)
    item_model("aetherius", "event_horizon_kawoosh", block_model("event_horizon_kawoosh", {
        "parent": "minecraft:block/block", "ambientocclusion": False,
        "textures": {"particle": tex, "water": tex}, "elements": elements,
    }))


def gui_fonts() -> None:
    #  = -1 pixel,  = -2 ...  = -128: the plugins use these to move the title around
    space = {"type": "space", "advances": {chr(0xF800 + n): -n for n in (1, 2, 4, 8, 16, 32, 64, 128)}}
    for font, glyphs in GUI_FONTS.items():
        namespace, name = font.split(":")
        providers = []
        for char, file in glyphs.items():
            src = GUI / file
            if not src.exists():
                notes.append(f"{font}: missing texture/gui/container/{file}")
                continue
            tex = copy_texture(src, namespace, f"gui/container/{src.stem.lower()}")  # pack paths must be lowercase
            providers.append({
                "type": "bitmap", "file": f"{tex}.png",
                "height": GUI_HEIGHT, "ascent": GUI_ASCENT, "chars": [char],
            })
        providers.append(space)
        write_json(OUT / "assets" / namespace / "font" / f"{name}.json", {"providers": providers})


def menu_icons() -> None:
    """Icons the plugins use in their menus: the unlit redstone torch (a control panel switch that's off)."""
    write_json(OUT / "assets" / "aetherius" / "models" / "item" / "redstone_torch_off.json",
               {"parent": "minecraft:item/generated", "textures": {"layer0": "minecraft:block/redstone_torch_off"}})
    item_model("aetherius", "redstone_torch_off", "aetherius:item/redstone_torch_off")


def blank_items() -> None:
    for key in BLANK_ITEMS:
        namespace, name = key.split(":")
        write_json(OUT / "assets" / namespace / "items" / f"{name}.json", {"model": {"type": "minecraft:empty"}})


def vanilla() -> None:
    for file, targets in VANILLA.items():
        src = BLOCK / file
        if not src.exists():
            continue
        for target in [targets] if isinstance(targets, str) else targets:
            dest = OUT / "assets" / "minecraft" / "textures" / target
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(src, dest)


def legacy_aliases() -> None:
    """
    Items made before the rename (Aethieus -> Aetherius) still ask for "aethieus:<name>" models - in chests,
    inventories, item frames. Every item model is also offered under that old name, pointing at the same
    model, so those items keep their look. Only small JSON files, no extra textures.
    """
    new = OUT / "assets" / "aetherius" / "items"
    old = OUT / "assets" / "aethieus" / "items"
    for old_name, current in RENAMED_ITEMS.items():
        src = new / f"{current}.json"
        if src.exists():
            shutil.copyfile(src, new / f"{old_name}.json")
    for f in new.glob("*.json"):
        old.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(f, old / f.name)


def main() -> None:
    if OUT.exists():
        shutil.rmtree(OUT)
    write_json(OUT / "pack.mcmeta", {
        "pack": {"description": "Aetherius", "min_format": PACK_FORMAT, "max_format": PACK_FORMAT}
    })
    core_blocks()
    lectern_skins()
    generator_skins()
    shaped_blocks()
    lamp_slabs()
    menu_icons()
    event_horizon()
    kawoosh()
    gui_fonts()
    blank_items()
    vanilla()
    legacy_aliases()

    ZIP.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(ZIP, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(OUT.rglob("*")):
            if f.is_file():
                z.write(f, f.relative_to(OUT).as_posix())
    for n in notes:
        print("note:", n)
    sha1 = hashlib.sha1(ZIP.read_bytes()).hexdigest()
    print(f"Wrote {ZIP} ({ZIP.stat().st_size // 1024} KB), SHA-1 {sha1}")
    print("Copy it to plugins/AetheriusCore/pack.zip and run /aetherius reload")



if __name__ == "__main__":
    main()
