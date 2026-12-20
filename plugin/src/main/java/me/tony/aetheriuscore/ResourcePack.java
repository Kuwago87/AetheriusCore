package me.tony.aetheriuscore;

import com.sun.net.httpserver.HttpServer;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.logging.Level;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The Aetherius resource pack: every plugin's textures in one pack (built by build_pack.py), sent to each
 * player when they join. Aetherius Core can host the file itself (a tiny web server on its own port) or
 * point players at a URL you host somewhere else.
 * <p>
 * While the pack is active, the plugins switch on their skins (menu backgrounds, block models) - they
 * ask through {@link AetheriusCorePlugin#resourcePackActive()}. Without Aetherius Core, or with the pack
 * turned off, everything keeps its vanilla look.
 * <p>
 * The combined Aetherius Core jar (plugin + Fabric mod) carries the whole pack in its mod half, so with
 * resource-pack.from-jar (default) pack.zip is written from the jar itself - nothing to download or copy.
 */
public final class ResourcePack implements Listener {

    private final AetheriusCorePlugin plugin;
    private HttpServer server;
    private String url;
    private byte[] hash;
    private byte[] bytes;
    /** Item model files in the pack ("ns:path"); null when the pack is only a URL (unknown content). */
    private Set<String> itemModels;
    /** Skins on although Aetherius Core doesn't send the pack (resource-pack.send: false - players add it themselves). */
    private boolean manual;

    public ResourcePack(AetheriusCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /** (Re)reads the pack and starts hosting it. */
    public void load() {
        stop();
        url = null;
        hash = null;
        bytes = null;
        itemModels = null;
        manual = false;
        if (!plugin.getConfig().getBoolean("resource-pack.enabled", true)) {
            plugin.getLogger().info("Resource pack is turned off - every plugin keeps its vanilla look");
            return;
        }
        File file = new File(plugin.getDataFolder(), plugin.getConfig().getString("resource-pack.file", "pack.zip"));
        writePackFromJar(file);
        if (file.isFile()) {
            try {
                bytes = Files.readAllBytes(file.toPath());
                hash = MessageDigest.getInstance("SHA-1").digest(bytes);
                itemModels = readItemModels(file);
            } catch (IOException | NoSuchAlgorithmException ex) {
                plugin.getLogger().log(Level.WARNING, "Could not read the resource pack " + file, ex);
                bytes = null;
                hash = null;
            }
        }

        if (!plugin.getConfig().getBoolean("resource-pack.send", true)) {
            manual = true;
            plugin.getLogger().info("Resource pack: not sent by Aetherius Core (resource-pack.send: false) - "
                    + "skins are on, players need the Aetherius pack installed themselves"
                    + (itemModels == null ? " (no " + file.getName() + " here, so every skin is assumed to be in their pack)" : ""));
            return;
        }
        String external = plugin.getConfig().getString("resource-pack.url", "").trim();
        if (!external.isEmpty()) {
            url = external;
            String sha1 = plugin.getConfig().getString("resource-pack.sha1", "").trim();
            if (!sha1.isEmpty()) {
                try {
                    hash = HexFormat.of().parseHex(sha1);
                } catch (IllegalArgumentException ex) {
                    plugin.getLogger().warning("resource-pack.sha1 isn't a valid SHA-1 - ignored");
                }
            }
            plugin.getLogger().info("Resource pack: sending players to " + url);
            return;
        }
        if (bytes == null) {
            plugin.getLogger().warning("No resource pack: put the pack from build_pack.py at " + file
                    + " (or use the combined Aetherius Core jar, which makes it itself, or set resource-pack.url,"
                    + " or resource-pack.send: false if players install the pack themselves). Skins stay off until then.");
            return;
        }
        String address = plugin.getConfig().getString("resource-pack.public-address", "").trim();
        if (address.isEmpty()) address = plugin.getServer().getIp();
        if (address == null || address.isEmpty()) {
            plugin.getLogger().warning("Set resource-pack.public-address in config.yml (your server's IP or domain, "
                    + "what players type to join) so players can download the pack - or resource-pack.send: false if "
                    + "players install the pack themselves. Skins stay off until then.");
            return;
        }
        int port = plugin.getConfig().getInt("resource-pack.port", 8163);
        String hex = HexFormat.of().formatHex(hash);
        String path = "/aetherius/" + hex + ".zip";
        try {
            server = HttpServer.create(new InetSocketAddress(port), 0);
            byte[] served = bytes;
            server.createContext("/", exchange -> {
                try (exchange) {
                    if (!"GET".equals(exchange.getRequestMethod()) || !path.equals(exchange.getRequestURI().getPath())) {
                        byte[] msg = "Not found".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(404, msg.length);
                        exchange.getResponseBody().write(msg);
                        return;
                    }
                    exchange.getResponseHeaders().set("Content-Type", "application/zip");
                    exchange.sendResponseHeaders(200, served.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(served);
                    }
                }
            });
            server.start();
            url = "http://" + address + ":" + port + path;
            plugin.getLogger().info("Hosting the resource pack (" + (bytes.length / 1024) + " KB) at " + url);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Could not host the resource pack on port " + port
                    + " - is the port in use or blocked? Skins stay off.", ex);
            server = null;
        }
    }

    /** Where the mod keeps the vanilla reskins (assets/minecraft) in the jar; in pack.zip they're plain assets/minecraft. */
    private static final String RESKINS = "resourcepacks/vanilla_reskins/";
    /** A fixed date on every zip entry, so the same jar always makes the same pack.zip (same SHA-1). */
    private static final LocalDateTime ENTRY_TIME = LocalDateTime.of(2020, 1, 1, 0, 0);

    /**
     * Writes pack.zip from this plugin's own jar when it's missing or was made from another jar (a
     * "&lt;file&gt;.source" note next to it says which). A pack.zip found there the first time is kept as
     * "&lt;file&gt;.bak-before-from-jar". Does nothing with resource-pack.from-jar: false, or for a plugin-only
     * jar that has no pack inside.
     */
    private void writePackFromJar(File file) {
        if (!plugin.getConfig().getBoolean("resource-pack.from-jar", true)) return;
        File jar = plugin.jarFile();
        File note = new File(file.getParentFile(), file.getName() + ".source");
        String source = jar.getName() + " " + plugin.getPluginMeta().getVersion() + " " + jar.length() + " " + jar.lastModified();
        try {
            if (file.isFile() && note.isFile() && Files.readString(note.toPath()).trim().equals(source)) return;
            byte[] zip = packFromJar(jar);
            if (zip == null) return; // the plugin-only jar: the pack comes from build_pack.py instead
            Files.createDirectories(file.getParentFile().toPath());
            if (file.isFile() && !note.isFile()) {
                File backup = new File(file.getParentFile(), file.getName() + ".bak-before-from-jar");
                if (!backup.exists()) Files.copy(file.toPath(), backup.toPath());
            }
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            Files.write(tmp.toPath(), zip);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(note.toPath(), source + System.lineSeparator());
            plugin.getLogger().info("Wrote the resource pack from the plugin jar: " + file + " (" + (zip.length / 1024) + " KB)");
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "Could not write the resource pack from the plugin jar", ex);
        }
    }

    /** The pack inside the combined jar as pack.zip bytes, or null when the jar has no pack. */
    static byte[] packFromJar(File jar) throws IOException {
        Map<String, byte[]> files = new TreeMap<>();
        String mcmeta = null;
        try (ZipFile zip = new ZipFile(jar)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (e.isDirectory()) continue;
                if (name.startsWith(RESKINS + "assets/")) {
                    files.put(name.substring(RESKINS.length()), zip.getInputStream(e).readAllBytes());
                } else if (name.startsWith("assets/")) {
                    files.put(name, zip.getInputStream(e).readAllBytes());
                } else if (name.equals(RESKINS + "pack.mcmeta")) {
                    mcmeta = new String(zip.getInputStream(e).readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        boolean hasPack = files.keySet().stream().anyMatch(n -> n.startsWith("assets/aetherius/items/"));
        if (!hasPack || mcmeta == null) return null;
        // same pack format as the mod's built-in pack, with the Aetherius name
        mcmeta = mcmeta.replaceFirst("\"description\"\\s*:\\s*\"[^\"]*\"", "\"description\": \"Aetherius\"");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            put(zip, "pack.mcmeta", mcmeta.getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, byte[]> f : files.entrySet()) put(zip, f.getKey(), f.getValue());
        }
        return out.toByteArray();
    }

    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTimeLocal(ENTRY_TIME);
        zip.putNextEntry(e);
        zip.write(data);
        zip.closeEntry();
    }

    public void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    /** True while players get the pack - the plugins' skins are on. */
    public boolean skinsActive() {
        return url != null || manual;
    }

    /** Is this item model in the pack? (Always true for a pack that's only a URL - its content is unknown.) */
    public boolean hasItemModel(NamespacedKey key) {
        return itemModels == null || itemModels.contains(key.getNamespace() + ":" + key.getKey());
    }

    private static Set<String> readItemModels(File file) throws IOException {
        Set<String> out = new HashSet<>();
        try (ZipFile zip = new ZipFile(file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                // assets/<namespace>/items/<path>.json
                if (!name.startsWith("assets/") || !name.endsWith(".json")) continue;
                String[] parts = name.split("/", 4);
                if (parts.length == 4 && parts[2].equals("items")) {
                    out.add(parts[1] + ":" + parts[3].substring(0, parts[3].length() - 5));
                }
            }
        }
        return out;
    }

    /** Players running the Aetherius mod have the whole pack inside the mod - they don't need it sent. */
    private boolean hasMod(Player p) {
        return plugin.getConfig().getBoolean("resource-pack.skip-mod-users", true)
                && p.getListeningPluginChannels().contains(TabSync.CHANNEL);
    }

    private UUID packId() {
        return UUID.nameUUIDFromBytes(("aetherius:" + url).getBytes(StandardCharsets.UTF_8));
    }

    public void send(Player p) {
        if (url == null || !p.isOnline() || hasMod(p)) return;
        UUID id = packId();
        Component prompt = Component.text(plugin.getConfig().getString("resource-pack.prompt",
                "Aetherius uses a resource pack for its custom blocks and menus."));
        p.setResourcePack(id, url, hash, prompt, plugin.getConfig().getBoolean("resource-pack.required", true));
    }

    public void sendAll() {
        for (Player p : plugin.getServer().getOnlinePlayers()) send(p);
    }

    // A moment after joining, so the Aetherius mod has announced itself (mod users get no pack).
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> send(p), 40L);
    }

    // The mod announced itself after the pack was already sent: take it back, the mod has it all.
    @EventHandler
    public void onRegister(PlayerRegisterChannelEvent e) {
        if (url != null && TabSync.CHANNEL.equals(e.getChannel()) && hasMod(e.getPlayer())) {
            e.getPlayer().removeResourcePack(packId());
        }
    }
}
