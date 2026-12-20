package me.tony.aetheriuscore;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;

/**
 * One custom block from config.yml (blocks.&lt;id&gt;).
 *
 * @param id       config key, also stored on the item and on the block's display entity
 * @param name     the item name
 * @param base     the real vanilla block that is placed (gives hitbox, sounds, redstone behaviour, light)
 * @param model    item model drawn over the block (resource pack: assets/&lt;ns&gt;/items/&lt;path&gt;.json);
 *                 null (model: none) = a plain vanilla block with only a custom item name - for slabs,
 *                 stairs, walls... whose look comes from a reskinned vanilla texture in the pack
 * @param litModel model while the base block is lit (redstone lamps) or, for a slab base, while it gets
 *                 redstone power (lamp slabs: only the look changes, they give no real light); null = the
 *                 block never changes
 * @param glow     0-15: the block is never drawn darker than this light level, like a magma block (3)
 *                 looks lit even in the dark. 0 = drawn with the light around it, like a normal block
 */
public record BlockType(String id, String name, Material base, NamespacedKey model, NamespacedKey litModel, int glow) {

    /** No model drawn over it: the base block is placed as it is (model: none). */
    public boolean isPlain() {
        return model == null;
    }

    /** A lamp: switches to litModel and glows while its base block is lit. */
    public boolean isLamp() {
        return litModel != null;
    }

    public NamespacedKey model(boolean lit) {
        return lit && litModel != null ? litModel : model;
    }
}
