package dev.lanhuo.anvilautotree.mixin;

import dev.dubhe.anvilcraft.building.BlueprintNormalizer;
import dev.dubhe.anvilcraft.building.BlueprintPlacement;
import dev.dubhe.anvilcraft.building.ConstructionBlueprintException;
import dev.dubhe.anvilcraft.building.StructureSnapshot;
import dev.dubhe.anvilcraft.client.building.BuildingRodClient;
import dev.dubhe.anvilcraft.item.property.component.StructureDiskData;
import dev.lanhuo.anvilautotree.client.BlueprintRestockKey;
import dev.lanhuo.anvilautotree.craft.RodBlueprint;
import dev.lanhuo.anvilautotree.net.BlueprintRestockPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.neoforge.client.event.InputEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = BuildingRodClient.class, remap = false)
abstract class BuildingRodHintMixin {
    // An invalid entity attachment on an older disk can otherwise disable the
    // rod before a material request can even be sent. Keep valid previews intact.
    @Redirect(method = "lambda$tick$0", at = @At(value = "INVOKE",
        target = "Ldev/dubhe/anvilcraft/building/BlueprintNormalizer;load(Lnet/minecraft/nbt/CompoundTag;"
            + "Lnet/minecraft/core/HolderLookup$Provider;Lnet/minecraft/core/Direction;"
            + "Z)Ldev/dubhe/anvilcraft/building/StructureSnapshot;"))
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

    @Shadow private static StructureDiskData disk;
    @Shadow private static StructureSnapshot snapshot;
    @Shadow private static BlueprintPlacement placement;
    @Shadow private static BlockPos blueprintOffset;
    @Shadow private static BlockPos target;
    @Shadow private static boolean locked;
    @Shadow private static boolean useHeld;

    @Shadow
    private static boolean hasMatchingDisk() {
        throw new AssertionError();
    }

    @Inject(method = "interaction", at = @At("HEAD"), cancellable = true)
    private static void autotree$avoidDoubleUse(InputEvent.InteractionKeyMappingTriggered event, CallbackInfo ci) {
        // If a player deliberately binds the bare use button, the vanilla interaction fires before the rod tick.
        if (event.isUseItem() && snapshot != null && hasMatchingDisk()
            && BlueprintRestockKey.RESTOCK.isActiveAndMatches(event.getKeyMapping().getKey())) {
            event.setSwingHand(false);
            event.setCanceled(true);
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("HEAD"))
    private static void autotree$restock(CallbackInfo ci) {
        if (!BlueprintRestockKey.consume() || snapshot == null || !hasMatchingDisk() || (!locked && target == null)) return;
        // A mapping may also be bound to the unmodified use key. Never confirm the blueprint in the same click.
        var use = Minecraft.getInstance().options.keyUse;
        if (use.isDown() && use.getKey().equals(BlueprintRestockKey.RESTOCK.getKey())) useHeld = true;
        var anchor = placement.anchor();
        BlueprintRestockKey.send(new BlueprintRestockPayload(disk.uuid(), anchor, anchor.offset(blueprintOffset),
            placement.rotation(), placement.mirror()));
    }

    @Redirect(method = {"overlay(Lnet/neoforged/neoforge/client/event/RenderGuiEvent$Post;)V",
        "traditionalHint()Lnet/minecraft/network/chat/Component;"},
        at = @At(value = "INVOKE", target = "Lnet/minecraft/network/chat/Component;translatable(Ljava/lang/String;[Ljava/lang/Object;"
            + ")Lnet/minecraft/network/chat/MutableComponent;"))
    private static MutableComponent autotree$controls(String key, Object[] args) {
        var hint = Component.translatable(key, args);
        if (snapshot == null || !hasMatchingDisk() || !BlueprintRestockKey.supported()
            || BlueprintRestockKey.RESTOCK.isUnbound()) return hint;
        if ("screen.anvilcraft.building_rod.optimized".equals(key) || "screen.anvilcraft.building_rod.distance".equals(key)
            || "screen.anvilcraft.building_rod.traditional.hint".equals(key)) {
            hint.append("\n").append(Component.translatable("anvilautotree.rod.blueprint_hint",
                BlueprintRestockKey.displayName()).withStyle(ChatFormatting.GOLD));
        }
        return hint;
    }
}
