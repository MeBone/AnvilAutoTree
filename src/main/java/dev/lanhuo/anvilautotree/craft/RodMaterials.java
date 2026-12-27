package dev.lanhuo.anvilautotree.craft;

import net.minecraft.world.item.ItemStack;

/** Only called on a fresh planning instance. It never consumes the reservations. */
public interface RodMaterials {
    int autotree$remaining(ItemStack need);
}
