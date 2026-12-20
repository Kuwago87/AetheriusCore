# Aetherius Core (Fabric mod)

A client-only Fabric mod that adds two creative tabs. The items come from the server's
**Aetherius Core** plugin (`../plugin`):

- **Aetherius Blocks**: Core's own blocks (lamps, ancient block, computer block, lava resin...)
- **Aetherius Plugins**: the blocks and tools of Energy Force Field, the Redstone Generator and The Gate

Core's blocks are recognised by the `aetheriuscore:block` key Core puts on them, so renaming sections in
Core's config doesn't move anything. Each player only sees the items they're allowed to use. The tabs
are empty in singleplayer.

**The whole Aetherius resource pack is inside the mod**, so players with the mod don't need the server pack.
Aetherius Core doesn't send it to them, and their own resource packs keep working. The pack is taken from
`../resourcepack/build/pack` when the mod is built, so run `build_pack.py` there first
(the build stops with a message if it's missing).

The resource pack and its builder are in `../resourcepack` (`build_pack.py`).
The old `texture/`, `resourcepack/` and `build_pack.py` in this folder aren't used anymore.

## Install

Fabric Loader 0.20.1 and Fabric API for Minecraft 26.3, then put `build/libs/aetherius-<version>.jar` in
`.minecraft/mods`.

## Building

```
gradlew build
```

On this PC, set this first or Gradle fails with "Unable to establish loopback connection":

```
set GRADLE_OPTS=-Djdk.net.unixdomain.tmpdir=B:/GitHub/.tmp-gradle
```
