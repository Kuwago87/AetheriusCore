package me.tony.aetheriuscore;

import io.papermc.paper.event.player.PlayerPickBlockEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Lightable;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.Wall;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Custom blocks without a mod: a real vanilla block (the "base", e.g. a redstone lamp) with an item
 * display entity drawn just over it that shows the custom model from the resource pack. The base
 * block keeps all its vanilla behaviour - a lamp base still lights up from redstone and gives real
 * light - and the display switches to the lit model and full brightness (the glow) while it's lit.
 * <p>
 * The display entity is the saved state: it carries the block id in its data, so nothing extra is
 * written to disk. Loaded displays are indexed by block position.
 * <p>
 * A base that's a slab, stairs or wall changes shape (slab half/double, stair facing and corners, wall
 * connections), so its display shows "&lt;model&gt;/&lt;state&gt;" - the pack has one model per state
 * (build_pack.py: shaped_blocks). Players without the pack just see the vanilla block.
 * <p>
 * A lamp slab is a slab base with a lit-model: no vanilla slab can be lit, so it counts as lit while it
 * gets redstone power (the same check a redstone lamp makes) and only its look changes - the lit model at
 * full brightness. It gives no real light to the blocks around it.
 */
public final class CustomBlockManager implements Listener {

    /** Slightly bigger than a block so the model covers the base block's faces without flickering. */
    private static final float SCALE = 1.002f;
    private static final BlockFace[] FACES = {
            BlockFace.UP, BlockFace.DOWN, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST};

    private record Pos(UUID world, int x, int y, int z) {
        static Pos of(Block b) {
            return new Pos(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
        }
        static Pos of(Location l) {
            return new Pos(l.getWorld().getUID(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
        }
    }

    private final AetheriusCorePlugin plugin;
    private final NamespacedKey keyBlock;
    /** The same data under the plugin's old name (CustomBlocks, before 2.0.0): lamps placed back then. */
    private static final NamespacedKey LEGACY_BLOCK = new NamespacedKey("customblocks", "block");
    /** The same key under this plugin's old (misspelled) name, from before Aethieus Core became Aetherius Core. */
    private static final NamespacedKey LEGACY_BLOCK_AETHIEUS = new NamespacedKey("aethieuscore", "block");
    private final Map<String, BlockType> types = new LinkedHashMap<>();
    private final Map<Pos, ItemDisplay> displays = new HashMap<>();
    /** Lamp slabs waiting for their next-tick refresh after a redstone change (so each is done once). */
    private final Set<Pos> pendingLamps = new HashSet<>();

    public CustomBlockManager(AetheriusCorePlugin plugin) {
        this.plugin = plugin;
        this.keyBlock = new NamespacedKey(plugin, "block");
    }

    // ---------- setup ----------

    /** Reads blocks.* from config.yml. */
    public void load() {
        types.clear();
        ConfigurationSection sec = plugin.getConfig().getConfigurationSection("blocks");
        if (sec == null) return;
        for (String id : sec.getKeys(false)) {
            ConfigurationSection b = sec.getConfigurationSection(id);
            if (b == null) continue;
            Material base = Material.matchMaterial(b.getString("base", "STONE"));
            String modelName = b.getString("model", "");
            boolean plain = modelName.equalsIgnoreCase("none"); // a named vanilla block, nothing drawn over it
            NamespacedKey model = plain ? null : NamespacedKey.fromString(modelName);
            String lit = plain ? null : b.getString("lit-model");
            NamespacedKey litModel = lit == null || lit.isBlank() ? null : NamespacedKey.fromString(lit);
            if (base == null || !base.isBlock() || !base.isItem() || (model == null && !plain) || (lit != null && !lit.isBlank() && litModel == null)) {
                plugin.getLogger().warning("blocks." + id + ": needs a placeable 'base' block and a valid 'model' (namespace:path or none) - skipped");
                continue;
            }
            if (litModel != null && !(base.createBlockData() instanceof Lightable) && !(base.createBlockData() instanceof Slab)) {
                plugin.getLogger().warning("blocks." + id + ": 'lit-model' needs a base that can be lit (e.g. REDSTONE_LAMP) or a slab - ignored");
                litModel = null;
            }
            int glow = Math.max(0, Math.min(15, b.getInt("glow")));
            types.put(id, new BlockType(id, b.getString("name", id), base, model, litModel, glow));
        }
        plugin.getLogger().info("Loaded " + types.size() + " custom block(s)");
    }

    /** Indexes the displays that are already loaded and starts the refresh timer. */
    public void start() {
        for (World w : plugin.getServer().getWorlds()) {
            for (ItemDisplay d : w.getEntitiesByClass(ItemDisplay.class)) track(d);
        }
        // fallback for lamp changes that fire no event, plus following the light around unlit blocks
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::refreshAll, 20L, 20L);
    }

    public Collection<BlockType> types() {
        return types.values();
    }

    // ---------- items ----------

    /** The item that places this block. */
    public ItemStack createItem(BlockType type, int amount) {
        ItemStack item = new ItemStack(type.base(), amount);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(type.name(), NamedTextColor.WHITE).decoration(TextDecoration.ITALIC, false));
        if (type.isLamp()) {
            String lore = type.base().createBlockData() instanceof Slab
                    ? "Glows when powered (gives no light)" : "Lights up when powered, like a redstone lamp";
            meta.lore(List.of(Component.text(lore, NamedTextColor.GRAY)
                    .decoration(TextDecoration.ITALIC, false)));
        }
        if (!type.isPlain()) meta.setItemModel(type.model());
        meta.getPersistentDataContainer().set(keyBlock, PersistentDataType.STRING, type.id());
        item.setItemMeta(meta);
        return item;
    }

    /** One of each block, for the /cb menu and the creative tab. */
    public List<ItemStack> items() {
        List<ItemStack> out = new ArrayList<>();
        for (BlockType t : types.values()) out.add(createItem(t, 1));
        return out;
    }

    private BlockType typeOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        var pdc = item.getItemMeta().getPersistentDataContainer();
        String id = pdc.get(keyBlock, PersistentDataType.STRING);
        if (id == null) id = pdc.get(LEGACY_BLOCK, PersistentDataType.STRING); // an item from CustomBlocks
        if (id == null) id = pdc.get(LEGACY_BLOCK_AETHIEUS, PersistentDataType.STRING); // from Aethieus Core
        return id == null ? null : types.get(id);
    }

    private BlockType typeOf(Entity e) {
        String id = e.getPersistentDataContainer().get(keyBlock, PersistentDataType.STRING);
        return id == null ? null : types.get(id);
    }

    /** The custom block type at this block, or null for a normal block. */
    public BlockType typeAt(Block b) {
        ItemDisplay d = displayAt(b);
        return d == null ? null : typeOf(d);
    }

    private ItemDisplay displayAt(Block b) {
        ItemDisplay d = displays.get(Pos.of(b));
        if (d != null && !d.isValid()) {
            displays.remove(Pos.of(b));
            return null;
        }
        return d;
    }

    // ---------- displays ----------

    private ItemDisplay spawn(Block b, BlockType type) {
        ItemDisplay old = displayAt(b);
        if (old != null) old.remove();
        Location at = b.getLocation().add(0.5, 0.5, 0.5);
        ItemDisplay d = b.getWorld().spawn(at, ItemDisplay.class, e -> {
            e.getPersistentDataContainer().set(keyBlock, PersistentDataType.STRING, type.id());
            e.setItemDisplayTransform(ItemDisplay.ItemDisplayTransform.NONE);
            e.setTransformation(new Transformation(new Vector3f(), new AxisAngle4f(),
                    new Vector3f(SCALE, SCALE, SCALE), new AxisAngle4f()));
            e.setPersistent(true);
            e.setInvulnerable(true);
            e.setShadowRadius(0f);
            e.setViewRange((float) plugin.getConfig().getDouble("view-range", 1.0));
            e.setItemStack(displayItem(type.model()));
        });
        displays.put(Pos.of(b), d);
        refresh(b, d, true);
        return d;
    }

    private static ItemStack displayItem(NamespacedKey model) {
        ItemStack it = new ItemStack(Material.PAPER);
        ItemMeta meta = it.getItemMeta();
        meta.setItemModel(model);
        it.setItemMeta(meta);
        return it;
    }

    private void track(ItemDisplay d) {
        migrate(d);
        if (!d.getPersistentDataContainer().has(keyBlock, PersistentDataType.STRING)) return;
        Pos pos = Pos.of(d.getLocation());
        ItemDisplay existing = displays.get(pos);
        if (existing != null && existing.isValid() && !existing.equals(d)) {
            d.remove(); // a duplicate at the same block
            return;
        }
        displays.put(pos, d);
    }

    /** A display placed by CustomBlocks or Aethieus Core (before the renames): moves its data to Aetherius Core's name. */
    private void migrate(ItemDisplay d) {
        var pdc = d.getPersistentDataContainer();
        for (NamespacedKey legacy : new NamespacedKey[] {LEGACY_BLOCK, LEGACY_BLOCK_AETHIEUS}) {
            String id = pdc.get(legacy, PersistentDataType.STRING);
            if (id == null) continue;
            if (!pdc.has(keyBlock, PersistentDataType.STRING)) pdc.set(keyBlock, PersistentDataType.STRING, id);
            pdc.remove(legacy);
        }
    }

    /**
     * Brings the display in line with its block: removed if the block is gone (/setblock, WorldEdit,
     * a block type removed from the config), lit model + full brightness while a lamp is lit, otherwise
     * the light around the block (a display inside a solid block would be drawn black).
     */
    private void refresh(Block b, ItemDisplay d, boolean force) {
        BlockType type = typeOf(d);
        if (type == null || b.getType() != type.base()) {
            displays.remove(Pos.of(b));
            d.remove();
            return;
        }
        boolean lit = isLit(b, type);
        NamespacedKey want = shaped(type.model(lit), b.getBlockData());
        ItemStack shown = d.getItemStack();
        NamespacedKey has = shown.hasItemMeta() ? shown.getItemMeta().getItemModel() : null;
        if (force || !want.equals(has)) d.setItemStack(displayItem(want));
        Transformation turn = transformation(b.getBlockData());
        if (force || !turn.equals(d.getTransformation())) d.setTransformation(turn);

        Display.Brightness brightness = lit ? new Display.Brightness(15, 15) : glow(ambient(b), type.glow());
        if (force || !brightness.equals(d.getBrightness())) d.setBrightness(brightness);
    }

    /** A lamp is lit like its base block; a lamp slab while it gets redstone power (like a redstone lamp would). */
    private static boolean isLit(Block b, BlockType type) {
        if (!type.isLamp()) return false;
        BlockData data = b.getBlockData();
        if (data instanceof Lightable l) return l.isLit();
        return data instanceof Slab && b.isBlockIndirectlyPowered();
    }

    /**
     * The model for a slab, stairs or wall in its current shape: "&lt;model&gt;/&lt;state&gt;" (the names
     * build_pack.py's shaped_blocks writes). Any other block keeps its one model.
     */
    static NamespacedKey shaped(NamespacedKey model, BlockData data) {
        String state = stateKey(data);
        return state == null ? model : new NamespacedKey(model.getNamespace(), model.getKey() + "/" + state);
    }

    /**
     * Slightly bigger than the block; a slab, stairs or wall is also turned 180 degrees, because the client
     * draws item displays turned by 180 degrees and their shaped models are made facing like block models.
     */
    static Transformation transformation(BlockData data) {
        AxisAngle4f turn = stateKey(data) == null ? new AxisAngle4f() : new AxisAngle4f((float) Math.PI, 0, 1, 0);
        return new Transformation(new Vector3f(), turn, new Vector3f(SCALE, SCALE, SCALE), new AxisAngle4f());
    }

    /** bottom / top / double; east_bottom_inner_left...; u1_n0_e1_s2_w0 (wall: post, then none/low/tall per side). */
    static String stateKey(BlockData data) {
        if (data instanceof Slab s) return lower(s.getType());
        if (data instanceof Stairs st) return lower(st.getFacing()) + "_" + lower(st.getHalf()) + "_" + lower(st.getShape());
        if (data instanceof Wall w) {
            return "u" + (w.isUp() ? 1 : 0) + "_n" + w.getHeight(BlockFace.NORTH).ordinal()
                    + "_e" + w.getHeight(BlockFace.EAST).ordinal() + "_s" + w.getHeight(BlockFace.SOUTH).ordinal()
                    + "_w" + w.getHeight(BlockFace.WEST).ordinal();
        }
        return null;
    }

    private static String lower(Enum<?> e) {
        return e.name().toLowerCase(Locale.ROOT);
    }

    /**
     * Next tick (once the blocks have their new shape): updates the custom blocks at and around b - a stair
     * turning into a corner, a wall connecting - instead of waiting for the once-a-second refresh.
     */
    private void refreshAround(Block b) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            List<Block> around = new ArrayList<>(List.of(b));
            for (BlockFace f : FACES) around.add(b.getRelative(f));
            for (Block n : around) {
                ItemDisplay d = displayAt(n);
                if (d != null) refresh(n, d, false);
            }
        });
    }

    /** At least {@code glow} block light (a magma-like glow); unchanged for glow 0. */
    private static Display.Brightness glow(Display.Brightness light, int glow) {
        if (glow <= light.getBlockLight()) return light;
        return new Display.Brightness(glow, light.getSkyLight());
    }

    /** The brightest light next to the block, like a normal full block is drawn. */
    static Display.Brightness ambient(Block b) {
        int block = 0;
        int sky = 0;
        for (BlockFace f : FACES) {
            Block n = b.getRelative(f);
            block = Math.max(block, n.getLightFromBlocks());
            sky = Math.max(sky, n.getLightFromSky());
        }
        return new Display.Brightness(block, sky);
    }

    private void refreshAll() {
        Iterator<Map.Entry<Pos, ItemDisplay>> it = displays.entrySet().iterator();
        List<Map.Entry<Pos, ItemDisplay>> todo = new ArrayList<>();
        while (it.hasNext()) {
            Map.Entry<Pos, ItemDisplay> e = it.next();
            if (!e.getValue().isValid()) it.remove();
            else todo.add(e);
        }
        for (Map.Entry<Pos, ItemDisplay> e : todo) {
            Location l = e.getValue().getLocation();
            if (!l.isChunkLoaded()) continue;
            refresh(l.getBlock(), e.getValue(), false);
        }
    }

    /** Removes the custom block's display and drops its item (if drop is true; 2 for a double slab). Call before the block is gone. */
    private void destroy(Block b, ItemDisplay d, BlockType type, boolean drop) {
        int amount = b.getBlockData() instanceof Slab s && s.getType() == Slab.Type.DOUBLE ? 2 : 1;
        displays.remove(Pos.of(b));
        d.remove();
        if (drop) b.getWorld().dropItemNaturally(b.getLocation().add(0.5, 0.5, 0.5), createItem(type, amount));
    }

    // ---------- events ----------

    /**
     * Placing a slab into a slab of a different kind (a vanilla slab onto a custom one, or two different
     * custom slabs with the same base) would make one double slab of mixed halves that breaks into the
     * wrong items - so only matching halves join.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSlabJoin(BlockPlaceEvent e) {
        if (!(e.getBlockReplacedState().getBlockData() instanceof Slab)
                || e.getBlockReplacedState().getType() != e.getBlockPlaced().getType()) return;
        BlockType placing = typeOf(e.getItemInHand());
        String placingId = placing == null || placing.isPlain() ? null : placing.id();
        BlockType there = typeAt(e.getBlockPlaced());
        String thereId = there == null ? null : there.id();
        if (placingId == null ? thereId != null : !placingId.equals(thereId)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        BlockType type = typeOf(e.getItemInHand());
        if (type != null && !type.isPlain() && e.getBlockPlaced().getType() == type.base()) spawn(e.getBlockPlaced(), type);
        refreshAround(e.getBlockPlaced()); // neighbouring stairs/walls may change shape
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Block b = e.getBlock();
        refreshAround(b); // neighbouring custom stairs/walls may change shape
        ItemDisplay d = displayAt(b);
        if (d == null) return;
        BlockType type = typeOf(d);
        if (type == null) {
            d.remove();
            displays.remove(Pos.of(b));
            return;
        }
        Player p = e.getPlayer();
        boolean drop = e.isDropItems() && p.getGameMode() != GameMode.CREATIVE
                && !b.getDrops(p.getInventory().getItemInMainHand(), p).isEmpty();
        e.setDropItems(false);
        destroy(b, d, type, drop);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        explode(e.blockList());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        explode(e.blockList());
    }

    /** Custom blocks in an explosion: taken out of the list (no vanilla drop), removed, and their own item dropped. */
    private void explode(List<Block> blocks) {
        Iterator<Block> it = blocks.iterator();
        while (it.hasNext()) {
            Block b = it.next();
            ItemDisplay d = displayAt(b);
            if (d == null) continue;
            BlockType type = typeOf(d);
            it.remove();
            if (type != null) destroy(b, d, type, true);
            else d.remove();
            b.setType(Material.AIR);
        }
    }

    // Moving a custom block would leave its display behind, so pistons can't push or pull them.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        for (Block b : e.getBlocks()) {
            if (displayAt(b) != null) {
                e.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        for (Block b : e.getBlocks()) {
            if (displayAt(b) != null) {
                e.setCancelled(true);
                return;
            }
        }
    }

    // Endermen, withers, ravagers, falling blocks...: custom blocks stay put.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent e) {
        if (displayAt(e.getBlock()) != null) e.setCancelled(true);
    }

    // A lamp switching on or off: update right away (next tick, once the block state has changed).
    @EventHandler(priority = EventPriority.MONITOR)
    public void onRedstone(BlockRedstoneEvent e) {
        Block b = e.getBlock();
        if (displayAt(b) == null) return;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            ItemDisplay d = displayAt(b);
            if (d != null) refresh(b, d, false);
        });
    }

    // A lamp slab's redstone power changed (a slab fires no redstone event): update it next tick, once.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPhysics(BlockPhysicsEvent e) {
        if (displays.isEmpty()) return;
        Block b = e.getBlock();
        Pos pos = Pos.of(b);
        ItemDisplay d = displays.get(pos);
        if (d == null || !pendingLamps.add(pos)) return;
        BlockType type = typeOf(d);
        if (type == null || !type.isLamp() || !(b.getBlockData() instanceof Slab)) {
            pendingLamps.remove(pos);
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            pendingLamps.remove(pos);
            ItemDisplay now = displayAt(b);
            if (now != null) refresh(b, now, false);
        });
    }

    // Middle-click in creative gives the custom block, not the plain base block.
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPickBlock(PlayerPickBlockEvent e) {
        Player p = e.getPlayer();
        if (p.getGameMode() != GameMode.CREATIVE) return;
        BlockType type = typeAt(e.getBlock());
        if (type == null) return;
        e.setCancelled(true);
        p.getInventory().setItemInMainHand(createItem(type, 1));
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
            if (ent instanceof ItemDisplay d && d.getPersistentDataContainer().has(keyBlock, PersistentDataType.STRING)) {
                displays.remove(Pos.of(d.getLocation()), d);
            }
        }
    }
}
