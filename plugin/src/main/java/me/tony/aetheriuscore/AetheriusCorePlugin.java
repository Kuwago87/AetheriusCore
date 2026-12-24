package me.tony.aetheriuscore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bstats.bukkit.Metrics;
import org.bstats.charts.AdvancedPie;
import org.bstats.charts.SimplePie;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/**
 * Aetherius Core, the optional core of the Aetherius plugins. It sends everyone the one Aetherius resource
 * pack (see {@link ResourcePack}) - while it does, the other plugins switch on their skins - draws block
 * skins for them (see {@link BlockSkins}), adds its own custom blocks, and has one menu (/aetherius, /cb) with this plugin's own custom blocks (see {@link CustomBlockManager})
 * and every custom block and tool of the installed plugins. Players running the Aetherius Fabric mod
 * get the same items in a creative tab (see {@link TabSync}). Any plugin
 * that has a public {@code List<ItemStack> customItems(Player)} method on its main class shows up -
 * Energy Force Field, RedstoneGenerator and The Gate do. Looked up by reflection, so none of them
 * depends on this plugin or the other way round.
 */
public final class AetheriusCorePlugin extends JavaPlugin {

    /** One plugin's section of the menu. */
    public record Source(String label, List<ItemStack> items) { }

    private final Map<Class<?>, Method> methods = new HashMap<>();
    private final Map<Class<?>, Boolean> missing = new HashMap<>();
    private CustomBlockManager blocks;
    private TabSync tabSync;
    /** bStats: https://bstats.org/plugin/bukkit/Aethreius/36164 (server owners can opt out in plugins/bStats/config.yml). */
    private static final int BSTATS_PLUGIN_ID = 36164;
    private static final String[] AETHERIUS_PLUGINS = {"EFF", "RedstoneGenerator", "The_Gate"};
    private ResourcePack pack;
    private Metrics metrics;
    private UpdateChecker updates;
    private BlockSkins skins;
    private Recipes recipes;

    @Override
    public void onEnable() {
        migrateOldDataFolder();
        saveDefaultConfig();
        pack = new ResourcePack(this);
        pack.load();
        pack.register();
        getServer().getPluginManager().registerEvents(new MenuListener(this), this);
        removeLampSlabs();
        addNewBlocks();
        blocks = new CustomBlockManager(this);
        blocks.load();
        getServer().getPluginManager().registerEvents(blocks, this);
        blocks.start();
        tabSync = new TabSync(this);
        tabSync.register();
        skins = new BlockSkins(this);
        skins.start();
        addMissingRecipesSection();
        recipes = new Recipes(this);
        getServer().getPluginManager().registerEvents(recipes, this);
        getServer().getScheduler().runTask(this, recipes::load); // once every plugin is enabled
        startMetrics();
        addMissingUpdatesSection();
        updates = new UpdateChecker(this, getFile().getName());
        getServer().getPluginManager().registerEvents(updates, this);
        updates.start();
    }

    /** Older config files get the updates section (with its comments) added at the end. */
    private void addMissingUpdatesSection() {
        if (getConfig().isSet("updates")) return;
        java.io.File f = new java.io.File(getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        String nl = System.lineSeparator();
        try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
            w.write(nl + "# --- Added automatically by an Aetherius Core update ---" + nl);
            w.write("# Update check: asks Modrinth (modrinth.com/mod/aetheriuscore) for a newer release, at startup and every check-hours." + nl);
            w.write("#   mode: download = the new jar goes into plugins/update and is installed on the next restart" + nl);
            w.write("#         notify   = only tell the console and ops when they join;  off = never check" + nl);
            w.write("updates:" + nl + "  mode: download" + nl + "  check-hours: 6" + nl + "  project: \"aetheriuscore\"" + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the updates section to config.yml", ex);
            return;
        }
        reloadConfig();
    }

    /**
     * Anonymous bStats metrics. Two custom charts (add them on bstats.org with the same ids to see them):
     * "aetherius_plugins" - which other Aetherius plugins run alongside Core - and "resource_pack" - whether
     * Core sends the pack itself.
     */
    private void startMetrics() {
        metrics = new Metrics(this, BSTATS_PLUGIN_ID);
        metrics.addCustomChart(new AdvancedPie("aetherius_plugins", () -> {
            Map<String, Integer> out = new HashMap<>();
            for (String name : AETHERIUS_PLUGINS) {
                if (getServer().getPluginManager().isPluginEnabled(name)) out.put(name, 1);
            }
            if (out.isEmpty()) out.put("None", 1);
            return out;
        }));
        metrics.addCustomChart(new SimplePie("resource_pack", () -> {
            if (!getConfig().getBoolean("resource-pack.enabled", true)) return "Off";
            return getConfig().getBoolean("resource-pack.send", true) ? "Sent by Aetherius" : "Mod / own pack";
        }));
    }

    /**
     * This plugin used to be called AethieusCore (a misspelling). On the first start as AetheriusCore its old
     * folder (config.yml, pack.zip...) is copied over, and the resource pack models in config.yml are moved
     * to the new "aetherius:" names. The old folder is left as it was (delete it once everything works).
     */
    private void migrateOldDataFolder() {
        java.io.File old = new java.io.File(getDataFolder().getParentFile(), "AethieusCore");
        if (!old.isDirectory() || getDataFolder().exists()) return;
        java.nio.file.Path from = old.toPath();
        java.nio.file.Path to = getDataFolder().toPath();
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.walk(from)) {
            for (java.nio.file.Path p : (Iterable<java.nio.file.Path>) files::iterator) {
                java.nio.file.Path dest = to.resolve(from.relativize(p).toString());
                if (java.nio.file.Files.isDirectory(p)) java.nio.file.Files.createDirectories(dest);
                else java.nio.file.Files.copy(p, dest, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
            }
            java.nio.file.Path cfg = to.resolve("config.yml");
            if (java.nio.file.Files.isRegularFile(cfg)) {
                String text = java.nio.file.Files.readString(cfg);
                java.nio.file.Files.writeString(cfg, text.replace("\"aethieus:", "\"aetherius:").replace(" aethieus:", " aetherius:"));
            }
            getLogger().info("Copied your settings from plugins/AethieusCore (the old name). "
                    + "Remove the old AethieusCore.jar, and delete that folder once everything works.");
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not copy the settings from plugins/AethieusCore", ex);
        }
        reloadConfig();
    }

    /**
     * The lamp slabs were removed (no vanilla slab can give light): an existing config.yml loses them too, as
     * the pack no longer has their models. One that was given another model is kept.
     */
    private void removeLampSlabs() {
        List<String> removed = removeLampSlabs(getConfig());
        if (removed.isEmpty()) return;
        saveConfig();
        getLogger().info("Removed the lamp slabs from config.yml (placed ones become plain slabs): " + String.join(", ", removed));
    }

    static List<String> removeLampSlabs(org.bukkit.configuration.file.FileConfiguration config) {
        List<String> removed = new java.util.ArrayList<>();
        for (String lamp : List.of("block", "clock", "fancy", "medieval", "metal", "modern", "simple")) {
            String id = "lamp_" + lamp + "_slab";
            if (!("aetherius:" + id).equals(config.getString("blocks." + id + ".model"))) continue;
            config.set("blocks." + id, null);
            removed.add(id);
        }
        return removed;
    }

    /**
     * Blocks added to the default config.yml by an update are copied into an existing config.yml, once:
     * the ids already offered are kept in known-blocks.txt, so a block you removed doesn't come back.
     */
    private void addNewBlocks() {
        org.bukkit.configuration.Configuration defaults = getConfig().getDefaults();
        org.bukkit.configuration.ConfigurationSection def = defaults == null ? null : defaults.getConfigurationSection("blocks");
        if (def == null) return;
        java.io.File known = new java.io.File(getDataFolder(), "known-blocks.txt");
        java.util.Set<String> offered = new java.util.LinkedHashSet<>();
        try {
            if (known.isFile()) {
                for (String line : java.nio.file.Files.readAllLines(known.toPath())) {
                    if (!line.isBlank()) offered.add(line.trim());
                }
            }
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not read known-blocks.txt", ex);
            return;
        }
        List<String> added = new java.util.ArrayList<>();
        for (String id : def.getKeys(false)) {
            if (offered.add(id) && !getConfig().contains("blocks." + id, true)) {
                for (Map.Entry<String, Object> e : def.getConfigurationSection(id).getValues(false).entrySet()) {
                    getConfig().set("blocks." + id + "." + e.getKey(), e.getValue());
                }
                added.add(id);
            }
        }
        try {
            if (!added.isEmpty()) {
                saveConfig();
                getLogger().info("Added new blocks to config.yml: " + String.join(", ", added));
            }
            java.nio.file.Files.write(known.toPath(), offered);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not save the new blocks", ex);
        }
    }

    /** A config.yml from before the recipes gets the default recipes section (its comments are kept). */
    private void addMissingRecipesSection() {
        if (getConfig().isSet("recipes")) {
            migrateOldMk2Recipe();
            return;
        }
        java.io.File f = new java.io.File(getDataFolder(), "config.yml");
        if (!f.isFile()) return;
        String nl = System.lineSeparator();
        try (java.io.FileWriter w = new java.io.FileWriter(f, true)) {
            w.write(nl + "# --- Added automatically by an Aetherius Core update ---" + nl);
            w.write("# Crafting recipes for the Aetherius plugins' items. A recipe whose plugin isn't installed is skipped." + nl);
            w.write("# Items: minecraft:<item> or <Plugin>:<id>. All recipes are shapeless (any place in the grid)." + nl);
            for (String line : defaultRecipesSection()) w.write(line + nl);
        } catch (java.io.IOException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not add the recipes to config.yml", ex);
            return;
        }
        reloadConfig();
    }

    /** The "recipes:" section of the default config.yml in the jar, line by line. */
    private java.util.List<String> defaultRecipesSection() throws java.io.IOException {
        java.util.List<String> out = new java.util.ArrayList<>();
        try (java.io.InputStream in = getResource("config.yml")) {
            if (in == null) return out;
            boolean inside = false;
            for (String line : new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).split("\\R")) {
                if (line.startsWith("recipes:")) inside = true;
                else if (inside && !line.isEmpty() && !line.startsWith(" ") && !line.startsWith("#")) break;
                if (inside) out.add(line);
            }
        }
        return out;
    }

    /**
     * The first "Mk2" (generator + sticky piston) is now Redstone Generator's Ancient ZPM Power Station,
     * and "generator_mk2" is a new, late-game generator. A config.yml still holding the old recipe would
     * make the new Mk2 from a sticky piston: move it to zpm_station and give generator_mk2 its new recipe.
     * The other new recipes (prototype, Mk1, repair, transformer) are added if missing.
     */
    private void migrateOldMk2Recipe() {
        org.bukkit.configuration.file.FileConfiguration c = getConfig();
        java.util.List<String> oldMk2 = java.util.List.of("RedstoneGenerator:generator", "minecraft:sticky_piston");
        boolean changed = false;
        if (oldMk2.equals(c.getStringList("recipes.generator_mk2.ingredients"))) {
            if (!c.isSet("recipes.zpm_station")) {
                c.set("recipes.zpm_station.enabled", c.getBoolean("recipes.generator_mk2.enabled", true));
                c.set("recipes.zpm_station.ingredients", oldMk2);
                c.set("recipes.zpm_station.result", "RedstoneGenerator:zpm_station");
            }
            c.set("recipes.generator_mk2", null);
            changed = true;
        }
        // the station is only the socket for a ZPM now, not a whole generator: it gets its new recipe
        if (oldMk2.equals(c.getStringList("recipes.zpm_station.ingredients"))) {
            boolean on = c.getBoolean("recipes.zpm_station.enabled", true);
            c.set("recipes.zpm_station", null);
            addDefaultRecipes(c);
            c.set("recipes.zpm_station.enabled", on);
            changed = true;
        }
        if (addDefaultRecipes(c)) changed = true;
        if (changed) {
            saveConfig();
            getLogger().info("Recipes updated: new recipes were added, and the Ancient ZPM Power Station has its new one.");
        }
    }

    /** Adds the default recipes this config doesn't have. True if there were any. */
    private boolean addDefaultRecipes(org.bukkit.configuration.file.FileConfiguration c) {
        boolean changed = false;
        try {
            org.bukkit.configuration.file.YamlConfiguration defaults = new org.bukkit.configuration.file.YamlConfiguration();
            defaults.loadFromString(String.join("\n", defaultRecipesSection()));
            org.bukkit.configuration.ConfigurationSection all = defaults.getConfigurationSection("recipes");
            if (all != null) {
                for (String name : all.getKeys(false)) {
                    if (c.contains("recipes." + name, true)) continue;
                    c.createSection("recipes." + name, all.getConfigurationSection(name).getValues(false));
                    changed = true;
                }
            }
        } catch (java.io.IOException | org.bukkit.configuration.InvalidConfigurationException ex) {
            getLogger().log(java.util.logging.Level.WARNING, "Could not read the default recipes", ex);
        }
        return changed;
    }

    @Override
    public void onDisable() {
        if (pack != null) pack.stop();
        if (metrics != null) metrics.shutdown();
        if (updates != null) updates.stop();
    }

    /** This plugin's jar file (the combined jar carries the resource pack - see ResourcePack). */
    public java.io.File jarFile() {
        return getFile();
    }

    public CustomBlockManager blocks() {
        return blocks;
    }

    public ResourcePack pack() {
        return pack;
    }

    /**
     * API for the other plugins (looked up by name, no compile dependency): true while Aetherius Core sends
     * players the resource pack, so they can switch on their skins (menu backgrounds...). False - or no
     * Aetherius Core at all - means they keep the vanilla look.
     */
    public boolean resourcePackActive() {
        return pack != null && pack.skinsActive();
    }

    /**
     * API for other plugins (looked up by name): the item model of skin {@code id} (e.g. "transformer"),
     * as "namespace:path", so their items can look like their skinned blocks. Null while players don't
     * get the resource pack, when the skin is turned off in config.yml, or when its model isn't in the pack.
     */
    public String skinModel(String id) {
        if (!resourcePackActive() || skins == null || id == null) return null;
        org.bukkit.NamespacedKey key = skins.model(id);
        return key == null ? null : key.toString();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("aetherius.reload")) {
                sender.sendMessage(Component.text("You don't have permission to do that.", NamedTextColor.RED));
                return true;
            }
            reloadConfig();
            boolean wasActive = pack.skinsActive();
            pack.load();
            if (wasActive && !pack.skinsActive()) skins.clear();
            pack.sendAll();
            blocks.load();
            recipes.load();
            updates.start();
            tabSync.sendAll();
            sender.sendMessage(Component.text("Aetherius Core reloaded (" + blocks.types().size() + " blocks, resource pack "
                    + (pack.skinsActive() ? "on" : "off") + "). Creative tabs were updated.", NamedTextColor.GREEN));
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage(Component.text("Only players can open the menu.", NamedTextColor.RED));
            return true;
        }
        List<Source> sources = sources(p);
        if (sources.isEmpty()) {
            p.sendMessage(Component.text("No plugin has custom blocks for you right now.", NamedTextColor.YELLOW));
            return true;
        }
        p.openInventory(new Menu(this, sources, 0).getInventory());
        return true;
    }

    /** Every enabled plugin with a customItems(Player) method, and the items it offers this player. */
    public List<Source> sources(Player viewer) {
        List<Source> out = new ArrayList<>();
        for (Plugin plugin : getServer().getPluginManager().getPlugins()) {
            if (plugin == this || !plugin.isEnabled()) continue;
            Method m = method(plugin.getClass());
            if (m == null) continue;
            try {
                Object result = m.invoke(plugin, viewer);
                if (!(result instanceof List<?> list)) continue;
                List<ItemStack> items = new ArrayList<>();
                for (Object o : list) {
                    if (o instanceof ItemStack st && !st.getType().isAir()) items.add(st.clone());
                }
                if (!items.isEmpty()) out.add(new Source(label(plugin), items));
            } catch (ReflectiveOperationException | RuntimeException ex) {
                getLogger().log(Level.WARNING, "Could not get the custom items of " + plugin.getName(), ex);
            }
        }
        out.sort(Comparator.comparing(Source::label, String.CASE_INSENSITIVE_ORDER));
        // this plugin's own blocks come first
        List<ItemStack> own = blocks.items();
        if (!own.isEmpty()) out.addFirst(new Source(label(this), own));
        return out;
    }

    private Method method(Class<?> type) {
        Method cached = methods.get(type);
        if (cached != null || missing.containsKey(type)) return cached;
        try {
            Method m = type.getMethod("customItems", Player.class);
            methods.put(type, m);
            return m;
        } catch (NoSuchMethodException ex) {
            missing.put(type, true);
            return null;
        }
    }

    /** The section title: labels.<PluginName> in config.yml, or the plugin's own name. */
    private String label(Plugin plugin) {
        return getConfig().getString("labels." + plugin.getName(), plugin.getName());
    }
}
