package dev.lanhuo.anvilautotree.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.dubhe.anvilcraft.init.item.ModComponents;
import dev.dubhe.anvilcraft.item.BuildingRodItem;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.net.BlueprintRestockPayload;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.client.settings.IKeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;

/** Only claim the modified input while holding a blueprint. Leave the normal use key and JEI screens alone. */
public final class BlueprintRestockKey {
    private static final IKeyConflictContext BLUEPRINT = new IKeyConflictContext() {
        @Override
        public boolean isActive() {
            var mc = Minecraft.getInstance();
            var player = mc.player;
            return player != null && mc.level != null && mc.gui.screen() == null && mc.gui.overlay() == null
                && player.isAlive() && !player.isSpectator() && BuildingRodItem.isHeld(player)
                && BuildingRodItem.material(player).has(ModComponents.STRUCTURE_DISK_DATA) && supported();
        }

        @Override
        public boolean conflicts(IKeyConflictContext other) {
            return other == this || other == KeyConflictContext.IN_GAME || other == KeyConflictContext.UNIVERSAL;
        }
    };
    public static final KeyMapping RESTOCK = new KeyMapping(
        "key.anvilautotree.blueprint_restock", BLUEPRINT, KeyModifier.ALT,
        InputConstants.Type.MOUSE, InputConstants.MOUSE_BUTTON_RIGHT,
        new KeyMapping.Category(Identifier.fromNamespaceAndPath(AnvilAutoTree.MOD_ID, "controls"))
    );

    private BlueprintRestockKey() {
    }

    public static void register(RegisterKeyMappingsEvent event) {
        event.registerCategory(RESTOCK.getCategory());
        event.register(RESTOCK);
    }

    static void migrateBetaDefault() {
        // The first beta saved SDL button 1 (left) as the default. Preserve all other bindings, including unbound.
        if (RESTOCK.getKeyModifier() == KeyModifier.ALT
            && RESTOCK.getKey().equals(InputConstants.Type.MOUSE.getOrCreate(InputConstants.MOUSE_BUTTON_LEFT))) {
            RESTOCK.setKeyModifierAndCode(KeyModifier.ALT, RESTOCK.getDefaultKey());
            KeyMapping.resetMapping();
            Minecraft.getInstance().options.save();
        }
    }

    public static boolean supported() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(BlueprintRestockPayload.TYPE) && AutoCraftClient.serverSupportsCrafting();
    }

    public static Component displayName() {
        return RESTOCK.getTranslatedKeyMessage();
    }

    public static boolean consume() {
        if (!RESTOCK.consumeClick()) return false;
        while (RESTOCK.consumeClick()) {
            // Coalesce clicks in a tick and discard stale inputs even when the screen or item changed.
        }
        return !RESTOCK.isUnbound() && BLUEPRINT.isActive() && AutoCraftClient.canStartPickBlock();
    }

    public static void send(BlueprintRestockPayload request) {
        ClientPacketDistributor.sendToServer(request);
    }
}
