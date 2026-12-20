package me.tony.aetherius;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * The item list the Aetherius Core plugin sends on the "aetherius:custom_items" channel (see its TabSync
 * class): VarInt sections, then per section a String label, VarInt items, and per item VarInt length +
 * the bytes of Paper's ItemStack#serializeAsBytes (gzipped NBT). The items stay raw bytes here and are
 * turned into ItemStacks on the client thread, where the registries are available.
 */
public record ItemListPayload(List<Section> sections) implements CustomPacketPayload {

    public record Section(String label, List<byte[]> items) { }

    /** Way above what a menu needs; protects against a broken packet asking for a huge array. */
    private static final int MAX_ITEM_BYTES = 262_144;

    public static final Type<ItemListPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath("aetherius", "custom_items"));

    public static final StreamCodec<FriendlyByteBuf, ItemListPayload> CODEC =
            StreamCodec.of(ItemListPayload::write, ItemListPayload::read);

    private static ItemListPayload read(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        List<Section> sections = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String label = buf.readUtf();
            int n = buf.readVarInt();
            List<byte[]> items = new ArrayList<>();
            for (int j = 0; j < n; j++) items.add(buf.readByteArray(MAX_ITEM_BYTES));
            sections.add(new Section(label, items));
        }
        return new ItemListPayload(sections);
    }

    private static void write(FriendlyByteBuf buf, ItemListPayload payload) {
        buf.writeVarInt(payload.sections.size());
        for (Section s : payload.sections) {
            buf.writeUtf(s.label());
            buf.writeVarInt(s.items().size());
            for (byte[] item : s.items()) buf.writeByteArray(item);
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
