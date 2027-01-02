package dev.lanhuo.anvilautotree.item;

import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Equipable;
import net.minecraft.world.level.block.Block;

/** Use the head slot while retaining BlockItem placement and the original registry entry. */
public final class TranscendentPigItem extends BlockItem implements Equipable {
    public TranscendentPigItem(Block block, Properties properties) {
        super(block, properties);
    }

    @Override
    public EquipmentSlot getEquipmentSlot() {
        return EquipmentSlot.HEAD;
    }
}
