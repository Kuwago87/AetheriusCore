package me.tony.aetheriuscore;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The custom blocks window: one row per plugin (its name in the first slot, then its items; a plugin
 * with more than 8 items carries on in the next row). Five rows of items per page, the bottom row
 * holds Previous / Next when there's more than one page.
 */
public final class Menu implements InventoryHolder {

    public static final int SIZE = 54;
    public static final int ROWS_PER_PAGE = 5;
    public static final int SLOT_PREVIOUS = 45;
    public static final int SLOT_NEXT = 53;

    private final List<AetheriusCorePlugin.Source> sources;
    private final int page;
    private final int pages;
    private final Inventory inventory;
    private final Map<Integer, ItemStack> items = new HashMap<>();

    public Menu(AetheriusCorePlugin plugin, List<AetheriusCorePlugin.Source> sources, int page) {
        this.sources = sources;
        List<List<ItemStack>> rows = new ArrayList<>();
        List<String> rowLabels = new ArrayList<>();
        for (AetheriusCorePlugin.Source s : sources) {
            List<ItemStack> list = s.items();
            for (int i = 0; i < list.size(); i += 8) {
                rows.add(list.subList(i, Math.min(list.size(), i + 8)));
                rowLabels.add(i == 0 ? s.label() : null);
            }
        }
        this.pages = Math.max(1, (rows.size() + ROWS_PER_PAGE - 1) / ROWS_PER_PAGE);
        this.page = Math.max(0, Math.min(page, pages - 1));
        this.inventory = Bukkit.createInventory(this, SIZE, Component.text(
                plugin.getConfig().getString("title", "Custom Blocks") + (pages > 1 ? " (" + (this.page + 1) + "/" + pages + ")" : ""),
                NamedTextColor.DARK_AQUA));

        ItemStack filler = item(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY);
        for (int i = 0; i < SIZE; i++) inventory.setItem(i, filler);

        int first = this.page * ROWS_PER_PAGE;
        for (int r = 0; r < ROWS_PER_PAGE && first + r < rows.size(); r++) {
            String label = rowLabels.get(first + r);
            inventory.setItem(r * 9, label != null
                    ? item(Material.BOOK, label, NamedTextColor.GOLD, "Click an item to take one.", "Shift-click to take a stack.")
                    : item(Material.GRAY_STAINED_GLASS_PANE, " ", NamedTextColor.GRAY));
            List<ItemStack> row = rows.get(first + r);
            for (int c = 0; c < row.size(); c++) {
                int slot = r * 9 + 1 + c;
                items.put(slot, row.get(c));
                inventory.setItem(slot, row.get(c));
            }
        }
        if (this.page > 0) {
            inventory.setItem(SLOT_PREVIOUS, item(Material.ARROW, "Previous page", NamedTextColor.YELLOW));
        }
        if (this.page < pages - 1) {
            inventory.setItem(SLOT_NEXT, item(Material.ARROW, "Next page", NamedTextColor.YELLOW));
        }
    }

    @Override
    public Inventory getInventory() { return inventory; }

    public List<AetheriusCorePlugin.Source> sources() { return sources; }

    public int page() { return page; }

    public int pages() { return pages; }

    /** The real item behind this slot (null for labels, fillers and buttons). */
    public ItemStack itemAt(int slot) {
        ItemStack st = items.get(slot);
        return st == null ? null : st.clone();
    }

    private static ItemStack item(Material mat, String name, NamedTextColor color, String... lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, color).decoration(TextDecoration.ITALIC, false));
        if (lore.length > 0) {
            List<Component> lines = new ArrayList<>();
            for (String l : lore) {
                lines.add(Component.text(l, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
            }
            meta.lore(lines);
        }
        stack.setItemMeta(meta);
        return stack;
    }
}
