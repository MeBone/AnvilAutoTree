package dev.lanhuo.anvilautotree.mixin;

import dev.dubhe.anvilcraft.client.building.BuildingRodClient;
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
    @Redirect(method="overlay(Lnet/neoforged/neoforge/client/event/RenderHudEvent$Post;)V",
        at=@At(value="INVOKE", target="Lnet/minecraft/network/chat/Component;translatable(Ljava/lang/String;[Ljava/lang/Object;)Lnet/minecraft/network/chat/MutableComponent;"))
    private static MutableComponent autotree$controls(String key, Object[] args) {
        if (!"screen.anvilcraft.building_rod.optimized".equals(key)) return Component.translatable(key, args);
        Object[] controls = Arrays.copyOf(args, args.length + 1);
        System.arraycopy(controls, 2, controls, 3, args.length - 2);
        controls[2] = Component.translatable("anvilautotree.rod.blueprint_shortcut").withStyle(ChatFormatting.GOLD);
        return Component.translatable("anvilautotree.rod.blueprint_controls", controls);
    }
}
