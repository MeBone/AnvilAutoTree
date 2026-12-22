package dev.lanhuo.anvilautotree.mixin;

import dev.dubhe.anvilcraft.block.entity.storage.StorageBlockEntity;
import dev.lanhuo.anvilautotree.craft.SmithingStations;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = StorageBlockEntity.class, remap = false)
abstract class StorageStationMixin {
    @Inject(method = {"onLoad", "updateStorageId"}, at = @At("RETURN"))
    private void autoTreeTrack(CallbackInfo ci) {
        SmithingStations.track((StorageBlockEntity) (Object) this, true);
    }

    @Inject(method = {"setRemoved", "onChunkUnloaded"}, at = @At("HEAD"))
    private void autoTreeForget(CallbackInfo ci) {
        SmithingStations.track((StorageBlockEntity) (Object) this, false);
    }
}
