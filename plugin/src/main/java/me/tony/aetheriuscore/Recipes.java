package me.tony.aetheriuscore;

import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Level;

/**
 * Crafting recipes for the Aetherius plugins' items, from the "recipes" section of config.yml. They're
 * optional: a recipe whose plugin isn't installed is skipped, and that plugin's items are then only
 * given out by its own command and the /aetherius menu.
 * <p>
 * Ingredients and results are "minecraft:&lt;item&gt;" or "&lt;Plugin&gt;:&lt;id&gt;". A plugin item needs
 * two methods on the plugin's main class (looked up by name, no compile dependency):
 * {@code String customItemId(ItemStack)} - which of its items this is, or null - and
 * {@code ItemStack customItem(String id, List<ItemStack> ingredients)} - makes the item, and may copy
 * data (fuel...) from the ingredients.
 * <p>
 * The recipes are shapeless. Paper only matches them by material, so the real check - is that netherite
 * block really a generator? - is done when the grid changes, and the result is made then from the grid.
 */
final class Recipes implements Listener {

    private record Ingredient(String spec, Plugin plugin, String id, Material material) {
        boolean isPluginItem() {
            return plugin != null;
        }
    }

    private record Def(NamespacedKey key, List<Ingredient> ingredients, Ingredient result) { }

    private final AetheriusCorePlugin plugin;
    private final Map<NamespacedKey, Def> active = new LinkedHashMap<>();

    Recipes(AetheriusCorePlugin plugin) {
        this.plugin = plugin;
    }

    /** (Re)registers the recipes from config.yml. Call after every plugin is enabled. */
    void load() {
        for (NamespacedKey key : active.keySet()) Bukkit.removeRecipe(key, false);
        active.clear();
        ConfigurationSection all = plugin.getConfig().getConfigurationSection("recipes");
        if (all != null) {
            for (String name : all.getKeys(false)) {
                ConfigurationSection r = all.getConfigurationSection(name);
                if (r == null || !r.getBoolean("enabled", true)) continue;
                try {
                    register(name, r);
                } catch (Exception ex) {
                    plugin.getLogger().log(Level.WARNING, "Recipe " + name + " could not be added", ex);
                }
            }
        }
        Bukkit.updateRecipes();
        for (Player p : Bukkit.getOnlinePlayers()) p.discoverRecipes(active.keySet());
        if (!active.isEmpty()) plugin.getLogger().info("Added " + active.size() + " recipe(s).");
    }

    private void register(String name, ConfigurationSection r) {
        List<Ingredient> ingredients = new ArrayList<>();
        for (String spec : r.getStringList("ingredients")) {
            Ingredient in = parse(name, spec);
            if (in == null) return;
            ingredients.add(in);
        }
        Ingredient result = parse(name, r.getString("result", ""));
        if (result == null) return;
        if (ingredients.isEmpty() || ingredients.size() > 9) {
            plugin.getLogger().warning("Recipe " + name + " needs 1 to 9 ingredients.");
            return;
        }
        ItemStack preview = make(result, List.of());
        if (preview == null) {
            plugin.getLogger().warning("Recipe " + name + ": " + result.spec() + " couldn't be made.");
            return;
        }
        NamespacedKey key = new NamespacedKey(plugin, name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_./-]", "_"));
        ShapelessRecipe recipe = new ShapelessRecipe(key, preview);
        for (Ingredient in : ingredients) recipe.addIngredient(new RecipeChoice.MaterialChoice(in.material()));
        Bukkit.addRecipe(recipe, false);
        active.put(key, new Def(key, ingredients, result));
    }

    /** "minecraft:sticky_piston" or "RedstoneGenerator:generator_mk2". Null (with a log line) if unusable. */
    private Ingredient parse(String recipe, String spec) {
        int colon = spec.indexOf(':');
        if (colon <= 0) {
            plugin.getLogger().warning("Recipe " + recipe + ": \"" + spec + "\" should be minecraft:<item> or <Plugin>:<id>.");
            return null;
        }
        String ns = spec.substring(0, colon);
        String id = spec.substring(colon + 1);
        if (ns.equalsIgnoreCase("minecraft")) {
            Material m = Material.matchMaterial(id);
            if (m == null || !m.isItem() || m.isAir()) {
                plugin.getLogger().warning("Recipe " + recipe + ": unknown item " + spec + ".");
                return null;
            }
            return new Ingredient(spec, null, id, m);
        }
        Plugin owner = findPlugin(ns);
        if (owner == null) {
            plugin.getLogger().info("Recipe " + recipe + " skipped: " + ns + " isn't installed.");
            return null;
        }
        Ingredient in = new Ingredient(spec, owner, id, Material.AIR);
        ItemStack sample = make(in, List.of());
        if (sample == null) {
            plugin.getLogger().warning("Recipe " + recipe + ": " + ns + " has no item \"" + id + "\" (or no recipe support).");
            return null;
        }
        return new Ingredient(spec, owner, id, sample.getType());
    }

    private static Plugin findPlugin(String name) {
        for (Plugin p : Bukkit.getPluginManager().getPlugins()) {
            if (p.isEnabled() && p.getName().equalsIgnoreCase(name)) return p;
        }
        return null;
    }

    private ItemStack make(Ingredient what, List<ItemStack> grid) {
        if (!what.isPluginItem()) return new ItemStack(what.material());
        try {
            Method m = what.plugin().getClass().getMethod("customItem", String.class, List.class);
            Object out = m.invoke(what.plugin(), what.id(), grid);
            return out instanceof ItemStack st ? st : null;
        } catch (NoSuchMethodException ex) {
            return null;
        } catch (Exception ex) {
            plugin.getLogger().log(Level.WARNING, what.plugin().getName() + " failed to make " + what.id(), ex);
            return null;
        }
    }

    /** The plugin's id for this item, or null if it isn't one of that plugin's items. */
    private static String idOf(Plugin owner, ItemStack item) {
        try {
            Method m = owner.getClass().getMethod("customItemId", ItemStack.class);
            Object out = m.invoke(owner, item);
            return out instanceof String s ? s : null;
        } catch (Exception ex) {
            return null;
        }
    }

    // ---------- crafting ----------
    @EventHandler
    public void onPrepare(PrepareItemCraftEvent e) {
        if (!(e.getRecipe() instanceof Keyed keyed)) return;
        Def def = active.get(keyed.getKey());
        if (def == null) return;
        List<ItemStack> grid = new ArrayList<>();
        for (ItemStack st : e.getInventory().getMatrix()) {
            if (st != null && !st.getType().isAir()) grid.add(st);
        }
        e.getInventory().setResult(matches(def, grid) ? make(def.result(), grid) : null);
    }

    /** Every ingredient is in the grid once, plugin items being the real thing (not a plain block). */
    private static boolean matches(Def def, List<ItemStack> grid) {
        if (grid.size() != def.ingredients().size()) return false;
        List<ItemStack> left = new ArrayList<>(grid);
        // plugin items first, so a plain block can't take a custom item's place
        List<Ingredient> order = new ArrayList<>(def.ingredients());
        order.sort((a, b) -> Boolean.compare(b.isPluginItem(), a.isPluginItem()));
        for (Ingredient in : order) {
            ItemStack found = null;
            for (ItemStack st : left) {
                if (st.getType() != in.material()) continue;
                boolean ok = in.isPluginItem() ? in.id().equals(idOf(in.plugin(), st)) : true;
                if (ok) { found = st; break; }
            }
            if (found == null) return false;
            left.remove(found);
        }
        return true;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (!active.isEmpty()) e.getPlayer().discoverRecipes(active.keySet());
    }
}
