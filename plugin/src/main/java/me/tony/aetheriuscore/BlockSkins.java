package me.tony.aetheriuscore;

import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Block skins for other plugins: a model from the resource pack drawn over one of their blocks (The Gate's
 * DHD lecterns, EFF's lecterns, the Redstone Generator's transformers...). The block itself stays a normal
 * vanilla block, so the plugin that owns it keeps working the same - with or without Aetherius Core.
 * <p>
 * A plugin offers skins with one or both of these public methods on its main class (looked up by name, so
 * no plugin depends on Aetherius Core):
 * <ul>
 *   <li>{@code Map<Location, String> blockSkins()} - every skinned block it knows about and its skin id.
 *       Asked every 2 seconds.</li>
 *   <li>{@code String blockSkin(Block)} - the skin id for this block, or null. For blocks the plugin marks
 *       on the block itself (it has no list): asked for every block entity when a chunk loads, for every
 *       placed block, and again every 2 seconds for blocks that have a skin.</li>
 * </ul>
 * A skin id ("dhd", "eff_lectern", ...) uses the model {@code skins.<id>.model} from config.yml, by
 * default {@code aetherius:<id>}. Skins whose model isn't in the resource pack are left out, so a texture
 * that isn't made yet never shows as a missing-texture block.
 */
public final class BlockSkins implements Listener {

    /**
     * Full blocks: just over the block. Other shapes (lecterns...) are drawn at their real size: their models
     * in the pack are already a bit bigger part by part (build_pack.py, GROW). Scaling the whole model would
     * push faces that point at the block's middle - like the lectern base's top - into the real block.
     */
    private static final float SCALE_FULL = 1.002f;
    private static final float SCALE_SHAPE = 1.0f;

    private record Pos(UUID world, int x, int y, int z) {
        static Pos of(Location l) {
            return new Pos(l.getWorld().getUID(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
        }
    }

    private record Hooks(Method list, Method single) { }

    private final AetheriusCorePlugin plugin;
    private final NamespacedKey keySkin;
    /** DHD overlays from CustomBlocks (before 2.0.0): replaced by the "dhd" skin, so they're removed. */
    private static final NamespacedKey LEGACY_DHD = new NamespacedKey("customblocks", "dhd");
    /** Skins drawn under this plugin's old (misspelled) name: removed, they're drawn again under the new one. */
    private static final NamespacedKey LEGACY_SKIN = new NamespacedKey("aethieuscore", "skin");
    /** Displays by block (loaded ones). */
    private final Map<Pos, ItemDisplay> displays = new HashMap<>();
    /** Blocks found through a blockSkin(Block) method: block -> location, re-checked every sync. */
    private final Map<Pos, Location> marked = new HashMap<>();
    private final Map<Class<?>, Hooks> hooks = new HashMap<>();
    /** A sync is already planned (after a piston move). */
    private boolean syncSoon;

    public BlockSkins(AetheriusCorePlugin plugin) {
        this.plugin = plugin;
        this.keySkin = new NamespacedKey(plugin, "skin");
    }

    public void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        for (World w : plugin.getServer().getWorlds()) {
            for (ItemDisplay d : w.getEntitiesByClass(ItemDisplay.class)) track(d);
        }
        // a moment after startup, once every plugin has loaded its data
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            for (World w : plugin.getServer().getWorlds()) {
                for (Chunk c : w.getLoadedChunks()) scan(c);
            }
        }, 20L);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::sync, 40L, 40L);
    }

    // ---------- asking the plugins ----------

    private Hooks hooks(Plugin p) {
        return hooks.computeIfAbsent(p.getClass(), type -> new Hooks(method(type, "blockSkins"), method(type, "blockSkin", Block.class)));
    }

    private static Method method(Class<?> type, String name, Class<?>... params) {
        try {
            return type.getMethod(name, params);
        } catch (NoSuchMethodException ex) {
            return null;
        }
    }

    private Iterable<Plugin> providers() {
        return java.util.Arrays.stream(plugin.getServer().getPluginManager().getPlugins())
                .filter(p -> p != plugin && p.isEnabled())
                .filter(p -> {
                    Hooks h = hooks(p);
                    return h.list() != null || h.single() != null;
                })
                .toList();
    }

    /** The skin id another plugin gives this block, or null. */
    private String askBlock(Block b) {
        for (Plugin p : providers()) {
            Method m = hooks(p).single();
            if (m == null) continue;
            try {
                if (m.invoke(p, b) instanceof String id && !id.isBlank()) return id;
            } catch (ReflectiveOperationException | RuntimeException ex) {
                plugin.getLogger().log(Level.WARNING, "blockSkin(Block) of " + p.getName() + " failed", ex);
            }
        }
        return null;
    }

    /** Checks the block entities of a chunk (lecterns, chests...) for skins. */
    private void scan(Chunk c) {
        if (!plugin.pack().skinsActive()) return;
        boolean any = false;
        for (Plugin p : providers()) {
            if (hooks(p).single() != null) {
                any = true;
                break;
            }
        }
        if (!any) return;
        for (BlockState state : c.getTileEntities(false)) {
            Block b = state.getBlock();
            if (askBlock(b) != null) marked.put(Pos.of(b.getLocation()), b.getLocation());
        }
    }

    // ---------- keeping the displays right ----------

    private void sync() {
        Map<Pos, String> wanted = new HashMap<>();
        Map<Pos, Location> where = new HashMap<>();
        if (plugin.pack().skinsActive()) {
            for (Plugin p : providers()) {
                Method m = hooks(p).list();
                if (m == null) continue;
                try {
                    if (!(m.invoke(p) instanceof Map<?, ?> map)) continue;
                    for (Map.Entry<?, ?> e : map.entrySet()) {
                        if (e.getKey() instanceof Location l && l.getWorld() != null && e.getValue() instanceof String id) {
                            Pos pos = Pos.of(l);
                            wanted.put(pos, id);
                            where.put(pos, l);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException ex) {
                    plugin.getLogger().log(Level.WARNING, "blockSkins() of " + p.getName() + " failed", ex);
                }
            }
            Iterator<Map.Entry<Pos, Location>> it = marked.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Pos, Location> e = it.next();
                if (!e.getValue().isChunkLoaded()) continue;
                String id = askBlock(e.getValue().getBlock());
                if (id == null) {
                    it.remove();
                } else {
                    wanted.put(e.getKey(), id);
                    where.put(e.getKey(), e.getValue());
                }
            }
        } else {
            marked.clear();
        }

        for (Map.Entry<Pos, String> e : wanted.entrySet()) {
            Location l = where.get(e.getKey());
            if (!l.isChunkLoaded()) continue;
            Block b = l.getBlock();
            NamespacedKey model = model(e.getValue());
            if (b.getType().isAir() || model == null) {
                remove(e.getKey());
                continue;
            }
            ItemDisplay d = displays.get(e.getKey());
            if (d != null && !d.isValid()) {
                remove(e.getKey());
                d = null;
            } else if (d != null && !e.getValue().equals(skinOf(d))) {
                // another skin for the same block (a generator switched on/off): just change the model
                d.getPersistentDataContainer().set(keySkin, PersistentDataType.STRING, e.getValue());
            }
            if (d == null) d = spawn(b, e.getKey(), e.getValue());
            apply(d, b, model, glow(e.getValue()));
        }
        for (Pos pos : java.util.List.copyOf(displays.keySet())) {
            if (!wanted.containsKey(pos)) remove(pos);
        }
    }

    /** The model of this skin id, or null if it's turned off or not in the resource pack. */
    NamespacedKey model(String id) {
        if (!plugin.getConfig().getBoolean("skins." + id + ".enabled", true)) return null;
        // "<id>_on" (a running generator) follows "<id>"
        if (id.endsWith("_on") && !plugin.getConfig().getBoolean("skins." + id.substring(0, id.length() - 3) + ".enabled", true)) return null;
        NamespacedKey key = NamespacedKey.fromString(plugin.getConfig().getString("skins." + id + ".model", "aetherius:" + id));
        if (key == null || !plugin.pack().hasItemModel(key)) return null;
        return key;
    }

    private String skinOf(ItemDisplay d) {
        return d.getPersistentDataContainer().get(keySkin, PersistentDataType.STRING);
    }

    private ItemDisplay spawn(Block b, Pos pos, String id) {
        ItemDisplay d = b.getWorld().spawn(b.getLocation().add(0.5, 0.5, 0.5), ItemDisplay.class, e -> {
            e.getPersistentDataContainer().set(keySkin, PersistentDataType.STRING, id);
            e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            e.setPersistent(true);
            e.setInvulnerable(true);
            e.setShadowRadius(0f);
            e.setViewRange((float) plugin.getConfig().getDouble("view-range", 1.0));
        });
        displays.put(pos, d);
        return d;
    }

    /** Model, rotation (with the block's facing, like vanilla models) and light. */
    /** skins.<id>.glow: 0-15, the skin is never drawn darker than this (a running generator glows). */
    private int glow(String id) {
        return Math.max(0, Math.min(15, plugin.getConfig().getInt("skins." + id + ".glow", 0)));
    }

    private void apply(ItemDisplay d, Block b, NamespacedKey model, int glow) {
        ItemStack shown = d.getItemStack();
        NamespacedKey has = shown.hasItemMeta() ? shown.getItemMeta().getItemModel() : null;
        if (!model.equals(has)) {
            ItemStack it = new ItemStack(Material.PAPER);
            ItemMeta meta = it.getItemMeta();
            meta.setItemModel(model);
            it.setItemMeta(meta);
            d.setItemStack(it);
        }
        BlockFace facing = b.getBlockData() instanceof Directional dir ? dir.getFacing() : BlockFace.NORTH;
        // vanilla blockstates turn models clockwise by this much (seen from above)
        int y = switch (facing) {
            case EAST -> 90;
            case SOUTH -> 180;
            case WEST -> 270;
            default -> 0;
        };
        boolean full = b.getType().isOccluding();
        float scale = full ? SCALE_FULL : SCALE_SHAPE;
        // JOML angles are counter-clockwise, and the client already turns item displays by 180 degrees
        float angle = (float) Math.toRadians(-(y + 180));
        Transformation want = new Transformation(new Vector3f(), new AxisAngle4f(angle, 0, 1, 0),
                new Vector3f(scale, scale, scale), new AxisAngle4f());
        if (!want.equals(d.getTransformation())) d.setTransformation(want);
        // a display inside a full block would be drawn black: give it the light around the block
        Display.Brightness light = full ? CustomBlockManager.ambient(b) : null;
        if (glow > 0) {
            Display.Brightness around = light != null ? light : CustomBlockManager.ambient(b);
            if (glow > around.getBlockLight()) light = new Display.Brightness(glow, around.getSkyLight());
            else light = around;
        }
        if (!java.util.Objects.equals(light, d.getBrightness())) d.setBrightness(light);
    }

    private void remove(Pos pos) {
        ItemDisplay d = displays.remove(pos);
        if (d != null) d.remove();
    }

    private void track(ItemDisplay d) {
        if (d.getPersistentDataContainer().has(LEGACY_DHD, PersistentDataType.BYTE)
                || d.getPersistentDataContainer().has(LEGACY_SKIN, PersistentDataType.STRING)) {
            d.remove();
            return;
        }
        if (!d.getPersistentDataContainer().has(keySkin, PersistentDataType.STRING)) return;
        Pos pos = Pos.of(d.getLocation());
        ItemDisplay existing = displays.get(pos);
        if (existing != null && existing.isValid() && !existing.equals(d)) {
            d.remove();
            return;
        }
        displays.put(pos, d);
    }

    /** Removes every skin (Aetherius Core turned the skins off). */
    public void clear() {
        for (Pos pos : java.util.List.copyOf(displays.keySet())) remove(pos);
        marked.clear();
    }

    // ---------- events ----------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Pos pos = Pos.of(e.getBlock().getLocation());
        marked.remove(pos);
        remove(pos);
    }

    // A newly placed block may be one with a skin (an EFF lectern...): check it once it's set up.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Block b = e.getBlockPlaced();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (!plugin.pack().skinsActive() || b.getType().isAir()) return;
            Optional.ofNullable(askBlock(b)).ifPresent(id -> {
                marked.put(Pos.of(b.getLocation()), b.getLocation());
                sync();
            });
        }, 2L);
    }

    // Pistons: skins slide along with the blocks they move (like the Redstone Generator Mk2 on its lift),
    // then everything is checked again once the move is done - a piston's own skin may change shape.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        slide(e.getBlocks(), e.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        slide(e.getBlocks(), e.getDirection());
    }

    /** How long a piston takes to move blocks, in ticks: the skins glide over the same time. */
    private static final int PISTON_TICKS = 2;

    private void slide(List<Block> moved, BlockFace dir) {
        if (displays.isEmpty()) return;
        List<ItemDisplay> moving = new ArrayList<>();
        List<Pos> targets = new ArrayList<>();
        for (Block b : moved) {
            ItemDisplay d = displays.remove(Pos.of(b.getLocation()));
            if (d == null || !d.isValid()) continue;
            moving.add(d);
            targets.add(Pos.of(b.getRelative(dir).getLocation()));
        }
        for (int i = 0; i < moving.size(); i++) {
            remove(targets.get(i)); // whatever skin was where it's going
            ItemDisplay d = moving.get(i);
            d.setTeleportDuration(PISTON_TICKS);
            d.teleport(d.getLocation().add(dir.getModX(), dir.getModY(), dir.getModZ()));
            displays.put(targets.get(i), d);
        }
        if (!syncSoon) {
            syncSoon = true;
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                syncSoon = false;
                sync();
            }, PISTON_TICKS + 1L);
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        scan(e.getChunk());
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent e) {
        for (Entity ent : e.getEntities()) {
            if (ent instanceof ItemDisplay d) track(d);
        }
    }

    @EventHandler
    public void onEntitiesUnload(EntitiesUnloadEvent e) {
        for (Entity ent : e.getEntities()) {
            if (ent instanceof ItemDisplay d && d.getPersistentDataContainer().has(keySkin, PersistentDataType.STRING)) {
                displays.remove(Pos.of(d.getLocation()), d);
            }
        }
    }
}
