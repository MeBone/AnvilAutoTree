package dev.lanhuo.anvilautotree.client;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;

/** Client-only entry point for key mappings. */
@Mod(value = AnvilAutoTree.MOD_ID, dist = Dist.CLIENT)
public final class AnvilAutoTreeClient {
    public AnvilAutoTreeClient(IEventBus modBus, ModContainer container) {
        modBus.addListener(BlueprintRestockKey::register);
    }
}
