package me.tony.aetheriuscore;

import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

/** Clicking an item gives a copy (shift-click: a full stack). Nothing can be put into or taken out of the menu itself. */
public final class MenuListener implements Listener {

    private final AetheriusCorePlugin plugin;

    public MenuListener(AetheriusCorePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder(false) instanceof Menu menu)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p)) return;
        int raw = e.getRawSlot();
        if (raw < 0 || raw >= Menu.SIZE) return;

        if (raw == Menu.SLOT_PREVIOUS && menu.page() > 0) {
            p.openInventory(new Menu(plugin, plugin.sources(p), menu.page() - 1).getInventory());
            return;
        }
        if (raw == Menu.SLOT_NEXT && menu.page() < menu.pages() - 1) {
            p.openInventory(new Menu(plugin, plugin.sources(p), menu.page() + 1).getInventory());
            return;
        }
        ItemStack item = menu.itemAt(raw);
        if (item == null) return;
        if (!p.hasPermission("aetherius.use")) {
            p.closeInventory();
            return;
        }
        item.setAmount(e.getClick().isShiftClick() ? item.getMaxStackSize() : 1);
        p.getInventory().addItem(item).values()
                .forEach(left -> p.getWorld().dropItemNaturally(p.getLocation(), left));
        p.playSound(p.getLocation(), Sound.ENTITY_ITEM_PICKUP, 0.6f, 1.2f);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder(false) instanceof Menu) e.setCancelled(true);
    }
}
