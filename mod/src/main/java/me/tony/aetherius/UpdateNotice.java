package me.tony.aetherius;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

/**
 * Tells the player in chat when a newer Aetherius Core is on Modrinth (modrinth.com/mod/aetheriuscore), once per
 * game session, the first time they join a world or server. It only checks; updating is done in the launcher
 * (Prism, the Modrinth App...) or by downloading the new jar from the link.
 * <p>
 * Turn it off with update-check=false in config/aetherius.properties.
 */
public final class UpdateNotice implements ClientModInitializer {

    private static final String PROJECT = "aetheriuscore";
    private static final String API = "https://api.modrinth.com/v2/project/%s/version?loaders=%s&game_versions=%s";

    private boolean checked;

    @Override
    public void onInitializeClient() {
        if (!enabled()) return;
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (checked) return;
            checked = true;
            check(client);
        });
    }

    /** config/aetherius.properties (made on first start): update-check=true|false. */
    private static boolean enabled() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("aetherius.properties");
        Properties props = new Properties();
        try {
            if (Files.exists(file)) {
                try (Reader r = Files.newBufferedReader(file)) {
                    props.load(r);
                }
            }
            if (!props.containsKey("update-check")) {
                props.setProperty("update-check", "true");
                try (Writer w = Files.newBufferedWriter(file)) {
                    props.store(w, "Aetherius: update-check = tell me in chat when a newer version is on Modrinth");
                }
            }
        } catch (IOException ignored) {
            // can't read or write the file: keep the default
        }
        return !"false".equalsIgnoreCase(props.getProperty("update-check", "true").trim());
    }

    private static void check(Minecraft client) {
        String current = version(AetheriusClient.MOD_ID);
        String mc = version("minecraft");
        URI uri = URI.create(API.formatted(PROJECT, enc("[\"fabric\"]"), enc("[\"" + mc + "\"]")));
        HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(20))
                .header("User-Agent", "AetheriusCore/" + current + " (update check; modrinth.com/mod/" + PROJECT + ")")
                .GET().build();
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()
                .sendAsync(req, HttpResponse.BodyHandlers.ofString())
                .thenAccept(res -> {
                    if (res.statusCode() != 200) return;
                    String newest = newestRelease(JsonParser.parseString(res.body()).getAsJsonArray());
                    if (newest != null && isNewer(newest, current)) client.execute(() -> tell(client, newest));
                })
                .exceptionally(e -> null); // offline: say nothing
    }

    private static String newestRelease(JsonArray versions) {
        JsonObject best = null;
        for (JsonElement el : versions) {
            JsonObject v = el.getAsJsonObject();
            if (!"release".equals(v.get("version_type").getAsString())) continue;
            if (best == null || v.get("date_published").getAsString().compareTo(best.get("date_published").getAsString()) > 0) best = v;
        }
        return best == null ? null : best.get("version_number").getAsString();
    }

    private static void tell(Minecraft client, String version) {
        if (client.player == null) return;
        String page = "https://modrinth.com/mod/" + PROJECT + "/version/" + version;
        Component link = Component.literal("[Download]").withStyle(Style.EMPTY
                .withColor(ChatFormatting.AQUA)
                .withUnderlined(true)
                .withClickEvent(new ClickEvent.OpenUrl(URI.create(page)))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal(page))));
        client.player.sendSystemMessage(Component.literal("[Aetherius Core] ").withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Version " + version + " is out - update it in your launcher or ").withStyle(ChatFormatting.YELLOW))
                .append(link));
    }

    private static String version(String modId) {
        return FabricLoader.getInstance().getModContainer(modId)
                .map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("0");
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
}
