package dev.lanhuo.anvilautotree.mixin;

import dev.dubhe.anvilcraft.building.BuildingRodService;
import dev.dubhe.anvilcraft.util.StructureLoadUtil;
import dev.lanhuo.anvilautotree.craft.RodBlueprint;
import dev.lanhuo.anvilautotree.craft.RodRestock;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Map;

@Mixin(value = BuildingRodService.class, remap = false)
abstract class BuildingRodMixin {

    // Entity support validation happens before commit in 1.21.1. A restock
    // only needs the blocks, while normal placement must validate the full file.
    @Redirect(method = "blueprints", at = @At(value = "INVOKE",
        target = "Ldev/dubhe/anvilcraft/util/StructureLoadUtil;"
            + "readStructureFileOnServer(Lnet/minecraft/server/level/ServerLevel;Ljava/lang/String;"
            + ")Lnet/minecraft/nbt/CompoundTag;"))
    private static CompoundTag autotree$readPlacements(ServerLevel level, String file,
            ServerPlayer player, BlockPos first, BlockPos last, Rotation rotation, Mirror mirror, boolean partial) {
        var tag = StructureLoadUtil.readStructureFileOnServer(level, file);
        return RodRestock.isBlueprintPreview(player) ? RodBlueprint.blocksOnly(tag) : tag;
    }

    // The real blueprint reader has already validated the file, bounds and groups.
    @Inject(method = "commit(Lnet/minecraft/server/level/ServerPlayer;Ljava/util/List;ZZLjava/util/Map;"
        + "Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;J)Z",
        at = @At("HEAD"), cancellable = true)
    private static void autotree$blueprintRestock(ServerPlayer player, List<?> groups,
            boolean partial, boolean blueprint, Map<?, ?> states, List<?> ticks,
            BoundingBox bounds, long seed, CallbackInfoReturnable<Boolean> result) {
        if (!blueprint || !RodRestock.isBlueprintPreview(player)) return;
        RodRestock.offerBlueprint(player, groups);
        result.setReturnValue(false);
    }

    @Redirect(method = "commit(Lnet/minecraft/server/level/ServerPlayer;Ljava/util/List;ZZLjava/util/Map;"
        + "Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;J)Z",
        at = @At(value = "INVOKE", target = "Ldev/dubhe/anvilcraft/building/BuildingRodService;"
            + "message(Lnet/minecraft/server/level/ServerPlayer;Ljava/lang/String;)V"))
    private static void autotree$offer(ServerPlayer recipient, String key, ServerPlayer player,
            List<?> groups, boolean partial, boolean blueprint, Map<?, ?> states, List<?> ticks,
            BoundingBox bounds, long seed) {
        BuildingRodService.message(recipient, key);
        // Blueprint controls already show the live binding. Keep upstream's own missing-material message.
        if (!blueprint && !partial && "missing_blocks".equals(key)) RodRestock.offer(player, groups);
    }
}
