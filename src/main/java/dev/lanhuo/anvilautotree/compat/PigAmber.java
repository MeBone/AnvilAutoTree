package dev.lanhuo.anvilautotree.compat;

import dev.dubhe.anvilcraft.init.block.ModBlocks;
import dev.dubhe.anvilcraft.init.item.ModComponents;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.item.ItemStack;

/** Match the captured species only. Resentment and all other entity data may vary. */
public final class PigAmber {
    private PigAmber() {}

    public static boolean matches(ItemStack stack) {
        if (!stack.is(ModBlocks.RESENTFUL_AMBER_BLOCK.get().asItem())) return false;
        var saved = stack.get(ModComponents.SAVED_ENTITY);
        return saved != null && EntityType.getKey(EntityType.PIG).toString().equals(saved.tag().getString("id"));
    }
}
