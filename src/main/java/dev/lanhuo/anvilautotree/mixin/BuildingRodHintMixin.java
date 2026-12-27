package dev.lanhuo.anvilautotree.mixin;

import dev.dubhe.anvilcraft.client.building.BuildingRodClient;
import dev.dubhe.anvilcraft.building.BlueprintNormalizer;
import dev.dubhe.anvilcraft.building.ConstructionBlueprintException;
import dev.dubhe.anvilcraft.building.StructureSnapshot;
import dev.lanhuo.anvilautotree.craft.RodBlueprint;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import java.util.Arrays;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Extend the existing blueprint controls without adding a separate HUD panel. */
@Mixin(value=BuildingRodClient.class, remap=false)
abstract class BuildingRodHintMixin {
    // An invalid entity attachment on an older disk can otherwise disable the
    // rod before a material request can even be sent. Keep valid previews intact.
    @Redirect(method="lambda$tick$0", at=@At(value="INVOKE",
        target="Ldev/dubhe/anvilcraft/building/BlueprintNormalizer;load(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/core/HolderLookup$Provider;Lnet/minecraft/core/Direction;Z)Ldev/dubhe/anvilcraft/building/StructureSnapshot;"))
    private static StructureSnapshot autotree$preview(CompoundTag tag, HolderLookup.Provider registries,
            Direction direction, boolean upsideDown) throws ConstructionBlueprintException {
        try {
            return BlueprintNormalizer.load(tag, registries, direction, upsideDown);
        } catch (IllegalArgumentException | ConstructionBlueprintException error) {
            var blocks = RodBlueprint.blocksOnly(tag);
            if (blocks == tag) throw error;
            return BlueprintNormalizer.load(blocks, registries, direction, upsideDown);
        }
    }

    @Redirect(method="overlay(Lnet/neoforged/neoforge/client/event/RenderGuiEvent$Post;)V",
        at=@At(value="INVOKE", target="Lnet/minecraft/network/chat/Component;translatable(Ljava/lang/String;[Ljava/lang/Object;)Lnet/minecraft/network/chat/MutableComponent;"))
    private static MutableComponent autotree$controls(String key, Object[] args) {
        if (!"screen.anvilcraft.building_rod.optimized".equals(key)) return Component.translatable(key, args);
        Object[] controls = Arrays.copyOf(args, args.length + 1);
        System.arraycopy(controls, 2, controls, 3, args.length - 2);
        controls[2] = Component.translatable("anvilautotree.rod.blueprint_shortcut").withStyle(ChatFormatting.GOLD);
        return Component.translatable("anvilautotree.rod.blueprint_controls", controls);
    }
}
