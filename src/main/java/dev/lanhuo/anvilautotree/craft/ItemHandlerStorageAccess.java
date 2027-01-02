package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.api.itemhandler.unlimited.OverflowDisposalItemStacksResourceHandler;
import dev.dubhe.anvilcraft.api.itemhandler.unlimited.UnlimitedItemStacksResourceHandler;
import net.minecraft.world.item.ItemStack;

/**
 * 直接读写超维存储和潜影集装箱共用的物品处理器。
 *
 * <p>处理器在修改后会触发 {@code onContentsChanged}，进而保存存档并同步终端界面，
 * 因此这里不需要额外发同步包。</p>
 */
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
            .mapToObj(i -> handler.getStackInSlot(i));
    }

    @Override
    public long count(ItemStack proto) {
        long total = 0L;
        int slots = this.handler.getSlots();
        for (int slot = 0; slot < slots; slot++) {
            ItemStack stack = this.handler.getStackInSlot(slot);
            if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, proto)) {
                continue;
            }
            total += Math.max(0L, this.handler.getAmountAsLong(slot));
        }
        return total;
    }

    @Override
    public int extract(ItemStack proto, int amount, boolean simulate) {
        if (simulate) {
            return (int) Math.min(amount, this.count(proto));
        }
        int remaining = amount;
        int slots = this.handler.getSlots();
        for (int slot = 0; slot < slots && remaining > 0; slot++) {
            ItemStack stack = this.handler.getStackInSlot(slot);
            if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, proto)) {
                continue;
            }
            remaining -= this.handler.extractUnlimited(slot, remaining, false).getCount();
        }
        return amount - remaining;
    }

    @Override
    public ItemStack insert(ItemStack stack) {
        if (handler instanceof OverflowDisposalItemStacksResourceHandler crate
            && crate.isDispose() && !stack.isEmpty()) {
            // The disposal upgrade reports discarded items as inserted. Return the actual overflow.
            long before = count(stack);
            handler.insertItem(stack.copy(), false);
            int inserted = Math.clamp(count(stack) - before, 0, stack.getCount());
            return stack.copyWithCount(stack.getCount() - inserted);
        }
        return handler.insertItem(stack, false);
    }
}
