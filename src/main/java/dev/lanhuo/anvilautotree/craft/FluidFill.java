package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.api.StoragePortManager;
import dev.dubhe.anvilcraft.api.fluid.FluidHandlerWrapper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

record FluidFill(UUID storage, FluidStack fluid, ItemStack container, ItemStack result, int available) {
    private static final int BUCKET_MB = 1000;

    static ItemStack remainder(ItemStack stack) {
        var template = stack.getItem().getCraftingRemainder(stack);
        return template == null ? ItemStack.EMPTY : template.create();
    }

    static List<FluidFill> options(UUID storage) {
        if (storage == null) return List.of();
        var options = new ArrayList<FluidFill>();
        for (var entry : StoragePortManager.collect(storage)) {
            var bucket = entry.icon().copyWithAmount(BUCKET_MB);
            var filled = FluidHandlerWrapper.determineFilledContainer(bucket, Items.BUCKET.getDefaultInstance());
            if (!filled.isEmpty() && remainder(filled).is(Items.BUCKET)) {
                options.add(new FluidFill(storage, bucket, Items.BUCKET.getDefaultInstance(), filled, entry.amount()));
            }
            var bottle = Items.GLASS_BOTTLE.getDefaultInstance();
            var dose = bucket.copyWithAmount(BUCKET_MB / 4);
            var bottled = FluidHandlerWrapper.determineFilledContainer(dose, bottle);
            if (!bottled.isEmpty()) options.add(new FluidFill(storage, dose, bottle, bottled, entry.amount()));
        }
        return options;
    }

    boolean drain(int crafts) {
        int amount = Math.multiplyExact(fluid.getAmount(), crafts);
        return StoragePortManager.drain(storage, fluid, amount, true) == amount
            && StoragePortManager.drain(storage, fluid, amount) == amount;
    }
}
