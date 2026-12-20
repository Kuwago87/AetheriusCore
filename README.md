# Aetherius Core

The core of the Aetherius plugins, shipped as **one jar** that is both a **Paper plugin** (server) and a
**Fabric mod** (client). Put the same `AetheriusCore-<version>.jar` in the server's `plugins/` folder
and in players' `mods/` folder.

Modrinth: https://modrinth.com/mod/aetheriuscore

| Folder | What | Build |
|---|---|---|
| `plugin/` | The Paper plugin: custom blocks, resource pack hosting, block skins, recipes, `/aetherius` menu, update check, bStats | `mvn package` |
| `mod/` | The Fabric client mod: creative tabs, the built-in resource pack, update notice | `gradlew build` (or `python repack_assets.py`) |
| `resourcepack/` | Textures and `build_pack.py`, which builds the Aetherius resource pack | `python build_pack.py` |

## Building the jar

```
cd resourcepack && python build_pack.py      # 1. the resource pack (the mod bundles it)
cd ../plugin && mvn package                  # 2. the plugin
cd ../mod && gradlew build                   # 3. the mod (or: python repack_assets.py)
python merge_with_core.py                    # 4. both in one jar
```

The result is `mod/build/libs/combined/AetheriusCore-<version>.jar`. The version is set in
`mod/gradle.properties` (mod) and `plugin/pom.xml` (plugin) - keep them the same.

Minecraft / Paper / Fabric **26.3**, Java **25**.
