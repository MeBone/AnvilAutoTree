package dev.lanhuo.anvilautotree.mixin;

import dev.dubhe.anvilcraft.building.BuildingRodService;
import dev.lanhuo.anvilautotree.craft.RodRestock;
import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;


@Mixin(value=BuildingRodService.class, remap=false)
abstract class BuildingRodMixin {

    // Shift requests materials before AnvilCraft can treat it as partial placement.
    // The real blueprint reader has already validated the file, bounds and groups.
    @Inject(method="commit(Lnet/minecraft/server/level/ServerPlayer;Ljava/util/List;ZZLjava/util/Map;Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;J)Z",
        at=@At("HEAD"), cancellable=true)
    private static void autotree$blueprintRestock(ServerPlayer player, List<?> groups,
            boolean partial, boolean blueprint, Map<?,?> states, List<?> ticks,
            BoundingBox bounds, long seed, CallbackInfoReturnable<Boolean> result) {
        if (!blueprint || !(partial || player.isShiftKeyDown())) return;
        RodRestock.offerBlueprint(player, groups);
        result.setReturnValue(false);
    }

    @Redirect(method="commit(Lnet/minecraft/server/level/ServerPlayer;Ljava/util/List;ZZLjava/util/Map;Ljava/util/List;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;J)Z",
        at=@At(value="INVOKE",target="Ldev/dubhe/anvilcraft/building/BuildingRodService;message(Lnet/minecraft/server/level/ServerPlayer;Ljava/lang/String;)V"))
    private static void autotree$offer(ServerPlayer recipient, String key, ServerPlayer player,
            List<?> groups, boolean partial, boolean blueprint, Map<?,?> states, List<?> ticks,
            BoundingBox bounds, long seed) {
        BuildingRodService.message(recipient,key);
        if (!partial && "missing_blocks".equals(key)) {
            if (!blueprint || player.isShiftKeyDown()) {
                RodRestock.offer(player,groups);
            } else {
                player.sendOverlayMessage(net.minecraft.network.chat.Component.translatable(
                    "anvilautotree.rod.blueprint_hint"));
            }
        }
    }
}
