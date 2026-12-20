package me.tony.aetheriuscore;

import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;
import org.bukkit.inventory.ItemStack;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Sends the menu's items to players running the Aetherius Fabric mod, which shows them in a creative
 * tab. The mod announces the channel when it joins (Paper fires PlayerRegisterChannelEvent); the list
 * is sent then, and again whenever the player switches to creative (permissions may have changed).
 * <p>
 * Format (same as Minecraft's own buffers, so the mod reads it with FriendlyByteBuf):
 * VarInt sections, then per section: String label, VarInt items, then per item: VarInt length + the
 * bytes of {@link ItemStack#serializeAsBytes()} (gzipped NBT).
 */
public final class TabSync implements Listener {

    public static final String CHANNEL = "aetherius:custom_items";
    /** Minecraft's limit for a server-to-client custom payload. */
    private static final int MAX_SIZE = 1_048_576;

    private final AetheriusCorePlugin plugin;

    public TabSync(AetheriusCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void register() {
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    public void onRegister(PlayerRegisterChannelEvent e) {
        if (!CHANNEL.equals(e.getChannel())) return;
        // a moment later, so plugins that set things up on join are ready
        Player p = e.getPlayer();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> send(p), 20L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent e) {
        if (e.getNewGameMode() != GameMode.CREATIVE) return;
        Player p = e.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, () -> send(p));
    }

    /** Sends the list to this player, if they run the mod. Empty if they may not use the menu. */
    public void send(Player p) {
        if (!p.isOnline() || !p.getListeningPluginChannels().contains(CHANNEL)) return;
        List<AetheriusCorePlugin.Source> sources = p.hasPermission("aetherius.use") ? plugin.sources(p) : List.of();
        byte[] data = encode(sources);
        if (data.length > MAX_SIZE) {
            plugin.getLogger().warning("The creative tab list for " + p.getName() + " is too big to send (" + data.length + " bytes)");
            return;
        }
        p.sendPluginMessage(plugin, CHANNEL, data);
    }

    /** Sends the list to every online player running the mod. */
    public void sendAll() {
        for (Player p : plugin.getServer().getOnlinePlayers()) send(p);
    }

    private static byte[] encode(List<AetheriusCorePlugin.Source> sources) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, sources.size());
        for (AetheriusCorePlugin.Source s : sources) {
            byte[] label = s.label().getBytes(StandardCharsets.UTF_8);
            writeVarInt(out, label.length);
            out.writeBytes(label);
            writeVarInt(out, s.items().size());
            for (ItemStack item : s.items()) {
                byte[] bytes = item.serializeAsBytes();
                writeVarInt(out, bytes.length);
                out.writeBytes(bytes);
            }
        }
        return out.toByteArray();
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }
}
