package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.api.itemhandler.unlimited.OverflowDisposalItemStacksResourceHandler;
import dev.dubhe.anvilcraft.api.itemhandler.unlimited.UnlimitedItemStacksResourceHandler;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.transfer.item.ItemResource;
import net.neoforged.neoforge.transfer.transaction.Transaction;

public final class ItemHandlerStorageAccess implements StorageAccess {
    private final UnlimitedItemStacksResourceHandler handler;

    public ItemHandlerStorageAccess(UnlimitedItemStacksResourceHandler handler) {
        this(handler, null);
    }

    private final java.util.UUID fluidStorageId;

    public ItemHandlerStorageAccess(UnlimitedItemStacksResourceHandler handler, java.util.UUID fluidStorageId) {
        this.fluidStorageId = fluidStorageId;
        this.handler = handler;
    }

    @Override
    public java.util.UUID fluidStorageId() { return fluidStorageId; }

    @Override
    public java.util.stream.Stream<ItemStack> stockedItems() {
        return java.util.stream.IntStream.range(0, handler.size()).filter(i -> handler.getAmountAsLong(i) > 0)
            .mapToObj(i -> handler.getResource(i).toStack());
    }

    @Override
    public long count(ItemStack proto) {
        return handler.count(ItemResource.of(proto));
    }

    @Override
    public int extract(ItemStack proto, int amount, boolean simulate) {
        try (var transaction = Transaction.openRoot()) {
            int extracted = handler.extract(ItemResource.of(proto), amount, transaction);
            if (!simulate) transaction.commit();
            return extracted;
        }
    }

    @Override
    public ItemStack insert(ItemStack stack) {
        try (var transaction = Transaction.openRoot()) {
            var resource = ItemResource.of(stack);
            // Overflow disposal reports discarded items as inserted. Only credit the actual increase.
            boolean disposal = handler instanceof OverflowDisposalItemStacksResourceHandler crate
                && crate.isDispose();
            long before = disposal ? handler.count(resource) : 0;
            int inserted = handler.insert(resource, stack.getCount(), transaction);
            if (disposal) inserted = Math.clamp(handler.count(resource) - before, 0, inserted);
            transaction.commit();
            return stack.copyWithCount(stack.getCount() - inserted);
        }
    }
}
