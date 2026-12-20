package me.tony.aetherius;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.fabric.api.resource.v1.pack.PackActivationType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/**
 * The Aetherius pack's changes to vanilla textures (ancient nether bricks, their cracked set...) as an
 * always-on resource pack that starts at the top of the player's pack list.
 * <p>
 * The mod's normal resources load below every resource pack the player picked, so a pack with its own
 * nether bricks (Cinderfell...) would hide the reskins. This built-in pack (resourcepacks/vanilla_reskins
 * in the jar) loads above them instead, so nobody has to add a pack by hand.
 */
public final class VanillaReskins implements ClientModInitializer {

    @Override
    public void onInitializeClient() {
        FabricLoader.getInstance().getModContainer(AetheriusClient.MOD_ID).ifPresent(mod ->
                ResourceLoader.registerBuiltinPack(Identifier.fromNamespaceAndPath(AetheriusClient.MOD_ID, "vanilla_reskins"),
                        mod, Component.literal("Aetherius Core reskins"), PackActivationType.ALWAYS_ENABLED));
    }
}
