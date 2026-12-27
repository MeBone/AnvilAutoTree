package dev.lanhuo.anvilautotree.storage;

import dev.dubhe.anvilcraft.saved.storage.BaseStorage;
import dev.dubhe.anvilcraft.saved.storage.CrateStorage;
import dev.dubhe.anvilcraft.saved.storage.LargeCrateStorage;
import dev.lanhuo.anvilautotree.net.StorageKind;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.net.CraftRequestPayload;
import net.minecraft.server.level.ServerPlayer;

/** Authoritative per-order options, resolved after storage access checks. */
public record CraftingOptions(boolean toStorage) {
    public static final String INVENTORY_KEY = "option/use_player_inventory";
    public static final String ENABLED = "anvilautotree:enabled";

    public static boolean useInventory(CraftRequestPayload request) {
        var selected = request.preferences().get(INVENTORY_KEY);
        return selected != null && ENABLED.equals(selected.toString());
    }

    public static CraftingOptions resolve(ServerPlayer player, CraftRequestPayload request, BaseStorage<?> storage) {
        boolean toStorage = storage.getCrafting().toStorage();
        var pos = request.source().left().orElse(null);
        // The native crate grid casts its source to CrateStorage. Standalone add-ons
        // store crafting options directly and do not participate in that grid.
        boolean standalone = !(storage instanceof CrateStorage || storage instanceof LargeCrateStorage)
            && StorageLookup.kindOf(storage).orElse(null) == StorageKind.ADDON_CRATE;
        if (pos != null && !standalone) {
            var target = StorageCraftingGrid.resolve(player, pos);
            if (target.isPresent()) {
                try {
                    toStorage = target.get().read().toStorage();
                } catch (ReflectiveOperationException | RuntimeException exception) {
                    AnvilAutoTree.LOGGER.debug("Unable to read terminal crafting options, using storage options", exception);
                }
            }
        }
        return new CraftingOptions(toStorage);
    }
}
