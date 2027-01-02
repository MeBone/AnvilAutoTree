package dev.lanhuo.anvilautotree.storage;

import dev.dubhe.anvilcraft.saved.storage.BaseStorage;
import dev.dubhe.anvilcraft.saved.storage.CrateStorage;
import dev.lanhuo.anvilautotree.craft.ItemHandlerStorageAccess;
import dev.lanhuo.anvilautotree.craft.StorageAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Stream;

/** A snapshot of the player's authorized AnvilCraft crafting view, not a scan of nearby inventories. */
public final class CrateAccess implements StorageAccess {
    private final ServerPlayer player;
    private final BlockPos source;
    private final BaseStorage<?> primary;
    private final StorageCraftingGrid.Crates group;
    private final List<ItemHandlerStorageAccess> inputs, outputs;

    private CrateAccess(ServerPlayer player, BlockPos source, BaseStorage<?> primary, StorageCraftingGrid.Crates group) {
        this.player = player;
        this.source = source;
        this.primary = primary;
        this.group = group;
        this.inputs = group.inputs().stream().map(s -> new ItemHandlerStorageAccess(s.getItems())).toList();
        this.outputs = group.outputs().stream().map(s -> new ItemHandlerStorageAccess(s.getItems())).toList();
    }

    private static StorageCraftingGrid.Crates members(ServerPlayer player, BlockPos pos, BaseStorage<?> primary) {
        if (primary instanceof CrateStorage && pos != null) {
            var parts = StorageCraftingGrid.resolve(player, pos).flatMap(grid -> grid.crates(primary));
            if (parts.isPresent()) return parts.get();
        }
        // Large and standalone crates have no neighbours. Never guess an add-on's inventory links.
        return new StorageCraftingGrid.Crates(List.of(primary), List.of(primary));
    }

    public static CrateAccess open(ServerPlayer player, BlockPos pos, BaseStorage<?> primary) {
        return new CrateAccess(player, pos, primary, members(player, pos, primary));
    }

    public boolean unlocked() { return group.inputs().stream().anyMatch(storage -> storage.getRecipeBases() != null); }

    public boolean current() {
        return !player.isSpectator() && player.isAlive() && source != null
            && StorageLookup.resolve(player, source).orElse(null) == primary
            && group.equals(members(player, source, primary));
    }

    @Override public Stream<ItemStack> stockedItems() {
        return inputs.stream().flatMap(ItemHandlerStorageAccess::stockedItems);
    }

    @Override public long count(ItemStack proto) {
        long result = 0;
        for (var input:inputs) result+=Math.min(input.count(proto), Long.MAX_VALUE-result);
        return result;
    }

    @Override public int extract(ItemStack proto, int amount, boolean simulate) {
        int taken = 0;
        for (var input:inputs) {
            if (taken == amount) break;
            taken+=input.extract(proto, amount-taken, simulate);
        }
        return taken;
    }

    @Override public ItemStack insert(ItemStack stack) {
        if (outputs.size() == 1) return outputs.getFirst().insert(stack);
        var order = new LinkedHashSet<ItemHandlerStorageAccess>();
        for (var output:outputs) if (output.count(stack)>0) order.add(output);
        order.add(outputs.getLast());
        order.addAll(outputs);
        for (var output:order) {
            stack = output.insert(stack);
            if (stack.isEmpty()) break;
        }
        return stack;
    }
}
