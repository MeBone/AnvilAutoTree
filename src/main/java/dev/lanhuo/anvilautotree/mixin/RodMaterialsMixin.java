package dev.lanhuo.anvilautotree.mixin;

import dev.dubhe.anvilcraft.building.BuildingMaterials;
import dev.lanhuo.anvilautotree.craft.RodMaterials;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = BuildingMaterials.class, remap = false)
abstract class RodMaterialsMixin implements RodMaterials {
    @Invoker("reserveItem") public abstract int autotree$remaining(ItemStack stack);
}
