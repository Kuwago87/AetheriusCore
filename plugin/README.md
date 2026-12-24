# Aetherius Core

The optional core of the Aetherius plugins (Energy Force Field, Redstone Generator, The Gate, and the ones
that come next). Every plugin works on its own. With Aetherius Core installed:

- **One resource pack for everything.** Core sends every player the Aetherius pack, hosting it itself or
  from a link you set. While it does, the plugins switch on their skins: menu backgrounds, and models on
  their blocks. Without Core, everything keeps its plain vanilla look, so nobody sees missing-texture boxes.
- **Block skins.** A model from the pack is drawn over other plugins' blocks:

  | Skin | Block |
  |---|---|
  | `dhd` | The Gate: lecterns linked as a DHD |
  | `eff_lectern` | Energy Force Field: force field lecterns |
  | `generator` | Redstone Generator: generators (once `generator.png` is in the pack) |
  | `transformer` | Redstone Generator: transformers |

  The block underneath stays a normal block, so the plugin that owns it works exactly the same.
- **Its own custom blocks:** 11 redstone lamps that glow when lit, the ancient block, the computer block
  and lava resin (with a faint glow like a magma block). Any block can get that with `glow: <0-15>` under
  `blocks.<id>` in `config.yml`: it's never drawn darker than that light level. It doesn't light up the
  blocks around it.
- **One menu, `/aetherius` (`/cb`),** with the custom blocks and tools of every plugin. Players running the
  Aetherius Fabric mod get the same items in an **Aetherius** creative tab.

Version **2.2.0**, Paper / Paper API **26.3**. This was called CustomBlocks before 2.0.0.

## Setup

1. Put the combined `AetheriusCore-<version>.jar` in `plugins` and start the server once. It writes
   `plugins\AetheriusCore\pack.zip` from the pack inside the jar by itself (`resource-pack.from-jar`, on by
   default), and rewrites it when the jar changes. With the plugin-only `target\AetheriusCore.jar` or
   `from-jar: false`, build the pack yourself: run `python build_pack.py` in `../resourcepack`, then copy
   `build\pack.zip` to `plugins\AetheriusCore\pack.zip`.
3. In `plugins\AetheriusCore\config.yml`, set `resource-pack.public-address` to your server's IP or
   domain (what players type to join). Open port `8163` (`resource-pack.port`) the same way as the game
   port. To host the pack somewhere else instead, set `resource-pack.url` (and `sha1`).
4. Run `/aetherius reload`. Players get the pack when they join, and the skins switch on.

**Players with the Aetherius mod** have the whole pack inside the mod, so Core doesn't send it to them
(`resource-pack.skip-mod-users`). Their own resource packs keep working alongside it. If every player
uses the mod, set `resource-pack.send: false` and skip step 3. Core then still turns the skins on.
Keep `pack.zip` from step 2 anyway: Core reads it to know which skins exist, so a missing texture,
like `generator.png` right now, doesn't show up as a missing-texture block.

After changing textures: run `build_pack.py` again, copy `pack.zip` again, and run `/aetherius reload`.

## Updates

`updates.mode` in `config.yml`: `download` (default) checks Modrinth (`modrinth.com/mod/aetheriuscore`) at
startup and every `check-hours`, puts a newer release for Paper into `plugins/update/` under this jar's file
name (SHA-512 checked, only from Modrinth's file server), and Paper installs it on the next restart.
`notify` only tells the console and ops; `off` never checks. Anonymous bStats metrics:
https://bstats.org/plugin/bukkit/Aethreius/36164 (opt out in `plugins/bStats/config.yml`).

## Commands and permissions

| Command | Permission | Default | |
|---|---|---|---|
| `/aetherius` (`/cb`, `/customblocks`) | `aetherius.use` | everyone | Open the menu and take items (also the creative tab) |
| `/aetherius reload` | `aetherius.reload` | op | Reload `config.yml` and the pack, resend the pack and creative tabs |

## Recipes

The `recipes:` section of `config.yml` adds crafting recipes for the Aetherius plugins' items. They're
optional: a recipe whose plugin isn't installed is skipped (one line in the log), and that plugin's items
are then only given out by its own command and `/aetherius`. Older config files get the section added.

```yaml
recipes:
  generator_mk2:
    enabled: true
    ingredients: ["RedstoneGenerator:generator", "minecraft:sticky_piston"]
    result: "RedstoneGenerator:generator_mk2"
```

Items are `minecraft:<item>` or `<Plugin>:<id>`. Recipes are shapeless (1-9 ingredients, anywhere in the
grid). Players learn them in the recipe book when they join. `/aetherius reload` reloads them.

## For plugins: hooks

Plugins never depend on Aetherius Core. Core looks these public methods up by name on a plugin's main class:

| Method | What Core does with it |
|---|---|
| `List<ItemStack> customItems(Player)` | Shows the items in `/aetherius` and the creative tab |
| `Map<Location, String> blockSkins()` | Draws skin `<id>` over each block, checked every 2 seconds |
| `String blockSkin(Block)` | The same, for blocks the plugin marks on the block itself. Asked for block entities when chunks load and for newly placed blocks |
| `String customItemId(ItemStack)` | Recipes: which of the plugin's items this is (like `generator`), or null |
| `ItemStack customItem(String id, List<ItemStack> ingredients)` | Recipes: makes item `<id>`; the ingredients are the crafting grid (empty for the recipe book), so it can copy data like fuel |

And a plugin asks Core things by calling these on the `AetheriusCore` plugin (see `AetheriusCore.java` in
EFF or the Redstone Generator):

| Method | Returns |
|---|---|
| `boolean resourcePackActive()` | Whether players get the Aetherius pack, so the plugin can show its skins |
| `String skinModel(String id)` | The item model of skin `<id>` (like `aetherius:transformer`), or null. Put it on the plugin's items so they look like the skinned block. Null without the pack, when the skin is off, or when its model isn't in the pack |

A skin id uses the model `aetherius:<id>` from the pack. Change it with `skins.<id>.model`, or turn a
skin off with `skins.<id>.enabled: false`. Skins whose model isn't in `pack.zip` are skipped.

## Building

```
mvn clean package
```

The jar is `target/AetheriusCore.jar`.
