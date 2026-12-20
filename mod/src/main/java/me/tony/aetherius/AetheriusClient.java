package me.tony.aetherius;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.creativetab.v1.FabricCreativeModeTab;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.impl.creativetab.FabricCreativeModeTabImpl;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ItemLike;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Client-only mod: three creative tabs filled with the items the server's Aetherius Core plugin sends.
 * <ul>
 *   <li><b>Aetherius Blocks</b>: Aetherius Core's own blocks (ancient block, plating...)</li>
 *   <li><b>Aetherius Lamps</b>: Aetherius Core's lamps (block ids starting with "lamp_"), on the bottom row</li>
 *   <li><b>Aetherius Plugins</b>: the blocks and tools of Energy Force Field, the Redstone Generator,
 *       The Gate and any other plugin with a customItems hook</li>
 * </ul>
 * The items are the server's own, so taking one in creative gives exactly what /cb would. Their looks
 * come from the resource pack built into the mod.
 */
public final class AetheriusClient implements ClientModInitializer {

    public static final String MOD_ID = "aetherius";
    private static final Logger LOG = LoggerFactory.getLogger(MOD_ID);

    public static final ResourceKey<CreativeModeTab> BLOCKS_TAB_KEY =
            ResourceKey.create(Registries.CREATIVE_MODE_TAB, Identifier.fromNamespaceAndPath(MOD_ID, "blocks"));
    public static final ResourceKey<CreativeModeTab> LAMPS_TAB_KEY =
            ResourceKey.create(Registries.CREATIVE_MODE_TAB, Identifier.fromNamespaceAndPath(MOD_ID, "lamps"));
    public static final ResourceKey<CreativeModeTab> PLUGINS_TAB_KEY =
            ResourceKey.create(Registries.CREATIVE_MODE_TAB, Identifier.fromNamespaceAndPath(MOD_ID, "plugins"));

    /**
     * Aetherius Core marks its own block items with this key in their plugin data (Paper keeps it under
     * PublicBukkitValues in the custom_data component). That's how they go in the Blocks tab, whatever
     * the section is called in Core's config.
     */
    private static final String CORE_BLOCK_KEY = "aetheriuscore:block";
    /** The same key from before Aethieus Core was renamed Aetherius Core (old items still carry it). */
    private static final String LEGACY_CORE_BLOCK_KEY = "aethieuscore:block";

    /** What the server sent last; empty when not connected to a server with the plugin. */
    private static volatile List<ItemStack> blocks = List.of();
    private static volatile List<ItemStack> lamps = List.of();
    private static volatile List<ItemStack> pluginItems = List.of();
    private static CreativeModeTab blocksTab;
    private static CreativeModeTab lampsTab;
    private static CreativeModeTab pluginsTab;

    @Override
    public void onInitializeClient() {
        blocksTab = FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.aetherius.blocks"))
                .icon(() -> icon(Items.REDSTONE_LAMP, "lamp_fancy_on"))
                .displayItems((params, output) -> {
                    for (ItemStack st : blocks) output.accept(st.copy());
                })
                .build();
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, BLOCKS_TAB_KEY, blocksTab);

        lampsTab = FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.aetherius.lamps"))
                .icon(() -> icon(Items.REDSTONE_LAMP, "lamp_modern_on"))
                .displayItems((params, output) -> {
                    for (ItemStack st : lamps) output.accept(st.copy());
                })
                .build();
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, LAMPS_TAB_KEY, lampsTab);
        // Fabric lays out mod tabs by itself (5 on the top row, then 5 on the bottom): move the lamps tab
        // to the bottom row each time the creative screen opens
        ScreenEvents.BEFORE_INIT.register((client, screen, w, h) -> {
            if (screen instanceof CreativeModeInventoryScreen) placeLampsTab();
        });

        pluginsTab = FabricCreativeModeTab.builder()
                .title(Component.translatable("itemGroup.aetherius.plugins"))
                .icon(() -> icon(Items.LECTERN, "dhd"))
                .displayItems((params, output) -> {
                    for (ItemStack st : pluginItems) output.accept(st.copy());
                })
                .build();
        Registry.register(BuiltInRegistries.CREATIVE_MODE_TAB, PLUGINS_TAB_KEY, pluginsTab);

        PayloadTypeRegistry.clientboundPlay().register(ItemListPayload.TYPE, ItemListPayload.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(ItemListPayload.TYPE,
                (payload, context) -> context.client().execute(() -> receive(context.client(), payload)));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            blocks = List.of();
            lamps = List.of();
            pluginItems = List.of();
            rebuild(client);
        }));
    }

    private static void receive(Minecraft client, ItemListPayload payload) {
        if (client.level == null) return;
        RegistryAccess registries = client.level.registryAccess();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        List<ItemStack> outBlocks = new ArrayList<>();
        List<ItemStack> outLamps = new ArrayList<>();
        List<ItemStack> outPlugins = new ArrayList<>();
        for (ItemListPayload.Section section : payload.sections()) {
            for (byte[] bytes : section.items()) {
                try {
                    CompoundTag tag = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtAccounter.unlimitedHeap());
                    ItemStack.CODEC.parse(ops, tag)
                            .resultOrPartial(err -> LOG.warn("Skipped an item from {}: {}", section.label(), err))
                            .ifPresent(st -> (isLamp(st) ? outLamps : isCoreBlock(st) ? outBlocks : outPlugins).add(st));
                } catch (Exception ex) {
                    LOG.warn("Skipped an unreadable item from {}", section.label(), ex);
                }
            }
        }
        blocks = List.copyOf(outBlocks);
        lamps = List.copyOf(outLamps);
        pluginItems = List.copyOf(outPlugins);
        LOG.info("Aetherius tabs: {} block(s), {} lamp(s), {} plugin item(s) from {} section(s)",
                outBlocks.size(), outLamps.size(), outPlugins.size(), payload.sections().size());
        rebuild(client);
    }

    /** True for Aetherius Core's own custom blocks (see CORE_BLOCK_KEY). */
    private static boolean isCoreBlock(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return false;
        return data.copyTag().getCompound("PublicBukkitValues")
                .map(values -> values.contains(CORE_BLOCK_KEY) || values.contains(LEGACY_CORE_BLOCK_KEY))
                .orElse(false);
    }

    /** An Aetherius Core lamp: its block id (see CORE_BLOCK_KEY) starts with "lamp_". */
    private static boolean isLamp(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return false;
        return data.copyTag().getCompound("PublicBukkitValues")
                .flatMap(values -> values.getString(CORE_BLOCK_KEY).or(() -> values.getString(LEGACY_CORE_BLOCK_KEY)))
                .map(id -> id.startsWith("lamp_"))
                .orElse(false);
    }

    /**
     * Puts the lamps tab on the bottom row of the page Fabric gave the Aetherius tabs (first free column),
     * and closes the gap it leaves on the top row. Tabs of other mods keep their places.
     */
    private static void placeLampsTab() {
        if (!(lampsTab instanceof FabricCreativeModeTabImpl lampsImpl)
                || !(blocksTab instanceof FabricCreativeModeTabImpl blocksImpl)) return;
        try {
            int page = blocksImpl.fabric_getPage();
            List<CreativeModeTab> top = new ArrayList<>();
            Set<Integer> usedBottom = new HashSet<>();
            for (CreativeModeTab tab : BuiltInRegistries.CREATIVE_MODE_TAB) {
                if (tab == lampsTab || !(tab instanceof FabricCreativeModeTabImpl impl) || impl.fabric_getPage() != page) continue;
                if (tab.row() == CreativeModeTab.Row.TOP) top.add(tab);
                else usedBottom.add(tab.column());
            }
            if (lampsTab.row() == CreativeModeTab.Row.BOTTOM && lampsImpl.fabric_getPage() == page
                    && !usedBottom.contains(lampsTab.column())) return; // already placed
            int column = 0;
            while (usedBottom.contains(column)) column++;
            if (column > 4) return; // that page's bottom row is full: leave it where Fabric put it
            // the top row without the lamps tab: no gap
            top.sort(Comparator.comparingInt(CreativeModeTab::column));
            for (int i = 0; i < top.size(); i++) setPosition(top.get(i), CreativeModeTab.Row.TOP, i);
            lampsImpl.fabric_setPage(page);
            setPosition(lampsTab, CreativeModeTab.Row.BOTTOM, column);
        } catch (ReflectiveOperationException | RuntimeException ex) {
            LOG.warn("Couldn't move the lamps tab to the bottom row", ex);
        }
    }

    private static Field rowField;
    private static Field columnField;

    /** Sets a tab's row and column (final in vanilla; Fabric makes them writable for its own layout). */
    private static void setPosition(CreativeModeTab tab, CreativeModeTab.Row row, int column) throws ReflectiveOperationException {
        if (tab.row() == row && tab.column() == column) return;
        if (rowField == null) {
            rowField = CreativeModeTab.class.getDeclaredField("row");
            rowField.setAccessible(true);
            columnField = CreativeModeTab.class.getDeclaredField("column");
            columnField.setAccessible(true);
        }
        rowField.set(tab, row);
        columnField.setInt(tab, column);
    }

    /** A tab icon that uses a model from the resource pack built into the mod. */
    private static ItemStack icon(ItemLike item, String model) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath(MOD_ID, model));
        return stack;
    }

    /** Refills both tabs now (vanilla only rebuilds tabs when features or permissions change). */
    private static void rebuild(Minecraft client) {
        if (blocksTab == null || client.player == null || client.level == null) return;
        var params = new CreativeModeTab.ItemDisplayParameters(
                client.player.connection.enabledFeatures(), false, client.level.registryAccess());
        blocksTab.buildContents(params);
        lampsTab.buildContents(params);
        pluginsTab.buildContents(params);
    }
}
