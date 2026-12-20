package me.tony.aetheriuscore;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.logging.Level;

/**
 * Checks Modrinth for a newer Aetherius Core (updates.* in config.yml) on startup and every few hours.
 * <ul>
 *   <li>{@code download} (default): the new jar goes into the server's update folder (plugins/update) under
 *       this jar's file name, checked against Modrinth's SHA-512. The server swaps it in on the next restart.</li>
 *   <li>{@code notify}: only tells the console and ops (aetherius.reload) when they join.</li>
 *   <li>{@code off}: no requests at all.</li>
 * </ul>
 * Only release versions for Paper and this server's Minecraft version count. Downloads are only taken from
 * Modrinth's own file server.
 */
final class UpdateChecker implements Listener {

    private static final String API = "https://api.modrinth.com/v2/project/%s/version?loaders=%s&game_versions=%s";
    private static final String CDN = "https://cdn.modrinth.com/";

    private final AetheriusCorePlugin plugin;
    private final String jarName;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private BukkitTask task;
    /** The newer version found (null = up to date / not checked), its page, and whether it's downloaded. */
    private volatile String latest;
    private volatile String latestPage;
    private volatile String downloaded;
    private volatile boolean warnedOffline;

    UpdateChecker(AetheriusCorePlugin plugin, String jarName) {
        this.plugin = plugin;
        this.jarName = jarName;
    }

    /** (Re)starts the checks with the current config. */
    void start() {
        stop();
        if (mode().equals("off")) return;
        long hours = Math.max(1, plugin.getConfig().getLong("updates.check-hours", 6));
        task = plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, this::check, 20L * 30, hours * 72000L);
    }

    void stop() {
        if (task != null) task.cancel();
        task = null;
    }

    private String mode() {
        String m = plugin.getConfig().getString("updates.mode", "download").toLowerCase(Locale.ROOT);
        return m.equals("download") || m.equals("notify") || m.equals("off") ? m : "notify";
    }

    private String project() {
        return plugin.getConfig().getString("updates.project", "aetheriuscore");
    }

    // ---------- the check (async) ----------

    private void check() {
        try {
            String mc = plugin.getServer().getMinecraftVersion();
            URI uri = URI.create(API.formatted(enc(project()), enc("[\"paper\"]"), enc("[\"" + mc + "\"]")));
            HttpResponse<String> res = http.send(request(uri), HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 404) return; // not published (yet), or a wrong updates.project
            if (res.statusCode() != 200) throw new IOException("Modrinth answered " + res.statusCode());
            warnedOffline = false;

            JsonObject newest = newestRelease(JsonParser.parseString(res.body()).getAsJsonArray());
            String current = plugin.getPluginMeta().getVersion();
            if (newest == null || !isNewer(newest.get("version_number").getAsString(), current)) {
                latest = null;
                return;
            }
            String version = newest.get("version_number").getAsString();
            boolean first = !version.equals(latest);
            latest = version;
            latestPage = "https://modrinth.com/mod/" + project() + "/version/" + version;
            if (first) plugin.getLogger().warning("Aetherius Core " + version + " is out (you have " + current + "): " + latestPage);

            if (mode().equals("download") && !version.equals(downloaded)) download(newest, version);
            if (first) plugin.getServer().getScheduler().runTask(plugin, () -> {
                for (Player p : plugin.getServer().getOnlinePlayers()) tell(p);
            });
        } catch (Exception e) {
            if (!warnedOffline) plugin.getLogger().info("Update check failed: " + e.getMessage());
            warnedOffline = true;
        }
    }

    /** The release with the newest publish date (ISO-8601 dates sort as text). */
    private static JsonObject newestRelease(JsonArray versions) {
        JsonObject best = null;
        for (JsonElement el : versions) {
            JsonObject v = el.getAsJsonObject();
            if (!"release".equals(v.get("version_type").getAsString())) continue;
            if (best == null || v.get("date_published").getAsString().compareTo(best.get("date_published").getAsString()) > 0) best = v;
        }
        return best;
    }

    private void download(JsonObject version, String number) throws Exception {
        JsonObject file = null;
        for (JsonElement el : version.getAsJsonArray("files")) {
            JsonObject f = el.getAsJsonObject();
            if (file == null || f.get("primary").getAsBoolean()) file = f;
        }
        if (file == null) return;
        String url = file.get("url").getAsString();
        if (!url.startsWith(CDN)) {
            plugin.getLogger().warning("Update " + number + " isn't on Modrinth's file server - not downloaded: " + url);
            return;
        }
        String sha512 = file.getAsJsonObject("hashes").get("sha512").getAsString();
        byte[] data = http.send(request(URI.create(url)), HttpResponse.BodyHandlers.ofByteArray()).body();
        String got = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(data));
        if (!got.equalsIgnoreCase(sha512)) {
            plugin.getLogger().warning("Update " + number + " didn't match Modrinth's checksum - not installed");
            return;
        }
        File folder = plugin.getServer().getUpdateFolderFile();
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("can't create " + folder);
        File part = new File(folder, jarName + ".part");
        Files.write(part.toPath(), data);
        Files.move(part.toPath(), new File(folder, jarName).toPath(), StandardCopyOption.REPLACE_EXISTING);
        downloaded = number;
        plugin.getLogger().info("Downloaded Aetherius Core " + number + " - it's installed on the next restart");
    }

    private HttpRequest request(URI uri) {
        // Modrinth asks API clients for a User-Agent that names the project
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
                .header("User-Agent", "AetheriusCore/" + plugin.getPluginMeta().getVersion() + " (update check; modrinth.com/mod/aetheriuscore)")
                .GET().build();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** "2.10.0" &gt; "2.9.1": compares the numbers in the versions one by one. */
    static boolean isNewer(String candidate, String current) {
        String[] a = candidate.replaceAll("[^0-9.]", "").split("\\.");
        String[] b = current.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length && !a[i].isEmpty() ? Integer.parseInt(a[i]) : 0;
            int y = i < b.length && !b[i].isEmpty() ? Integer.parseInt(b[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    // ---------- telling ops ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (latest != null) tell(e.getPlayer());
    }

    private void tell(Player p) {
        String version = latest;
        if (version == null || !p.hasPermission("aetherius.reload")) return;
        String page = latestPage;
        boolean ready = version.equals(downloaded);
        p.sendMessage(Component.text("[Aetherius Core] ", NamedTextColor.GOLD)
                .append(Component.text("Version " + version + " is out. ", NamedTextColor.YELLOW))
                .append(ready
                        ? Component.text("It's downloaded and installs on the next restart.", NamedTextColor.GREEN)
                        : Component.text("[Open on Modrinth]", NamedTextColor.AQUA)
                                .clickEvent(ClickEvent.openUrl(page))
                                .hoverEvent(HoverEvent.showText(Component.text(page)))));
    }
}
