package dev.lanhuo.anvilautotree.storage;

import com.mojang.datafixers.util.Either;
import dev.dubhe.anvilcraft.api.TerminalSessions;
import dev.dubhe.anvilcraft.block.entity.storage.StorageBlockEntity;
import dev.dubhe.anvilcraft.item.HyperdimensionTerminalItem;
import dev.dubhe.anvilcraft.item.TerminalItem;
import dev.dubhe.anvilcraft.saved.storage.BaseStorage;
import dev.dubhe.anvilcraft.saved.storage.CrateStorage;
import dev.dubhe.anvilcraft.saved.storage.HyperdimensionStorage;
import dev.dubhe.anvilcraft.saved.storage.LargeCrateStorage;
import dev.dubhe.anvilcraft.saved.storage.ShulkerContainerStorage;
import dev.dubhe.anvilcraft.saved.storage.Storages;
import dev.lanhuo.anvilautotree.api.CrateSources;
import dev.lanhuo.anvilautotree.net.StorageKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;
import java.util.UUID;

public final class StorageLookup {
    private StorageLookup() {
    }

    public static Optional<BaseStorage<?>> resolve(ServerPlayer player, BlockPos sourcePos) {
        long position = sourcePos.asLong();
        if (TerminalSessions.contains(player.getUUID(), position)) {
            return Optional.<BaseStorage<?>>ofNullable(TerminalSessions.storage(player, position))
                .filter(storage -> kindOf(storage).isPresent());
        }

        var provider = CrateSources.provider(sourcePos);
        if (provider != null) {
            if (player.isSpectator() || !player.isAlive()) return Optional.empty();
            var crate = provider.resolve(player, position);
            if (crate == null || !CrateSources.isCrate(crate) || crate.getId() == null) return Optional.empty();
            return Storages.get().get(crate.getId()).filter(storage -> kindOf(storage).map(StorageKind::isCrate).orElse(false));
        }
        if (player.level().isLoaded(sourcePos) && player.isWithinBlockInteractionRange(sourcePos, 4.0)
            && player.level().getBlockEntity(sourcePos) instanceof StorageBlockEntity container
            && container.getId() != null) {
            return Storages.get().get(container.getId()).filter(storage -> kindOf(storage).isPresent());
        }
        return Optional.empty();
    }

    public static Optional<BaseStorage<?>> resolve(ServerPlayer player, Either<BlockPos, UUID> source) {
        return source.map(pos -> resolve(player, pos), id -> resolveBoundHyperdimension(player, id));
    }

    private static Optional<BaseStorage<?>> resolveBoundHyperdimension(ServerPlayer player, UUID id) {
        boolean bound = TerminalItem.getAll(player).stream()
            .anyMatch(stack -> stack.getItem() instanceof HyperdimensionTerminalItem
                && id.equals(((TerminalItem) stack.getItem()).targetId(player, stack)));
        return bound ? Storages.get().get(id).filter(HyperdimensionStorage.class::isInstance) : Optional.empty();
    }

    public static StorageKind kindOf(ServerPlayer player, BlockPos pos, BaseStorage<?> storage) {
        var kind = kindOf(storage).orElseThrow();
        if (!kind.isCrate() || pos == null || kind == StorageKind.ADDON_CRATE) return kind;
        if (CrateSources.provider(pos) != null) return StorageKind.ADDON_CRATE;
        if (player.level().isLoaded(pos)) {
            var block = player.level().getBlockState(pos).getBlock();
            if (!BuiltInRegistries.BLOCK.getKey(block).getNamespace().equals("anvilcraft")) return StorageKind.ADDON_CRATE;
        }
        return kind;
    }

    public static Optional<StorageKind> kindOf(BaseStorage<?> storage) {
        return switch (storage) {
            case HyperdimensionStorage ignored -> Optional.of(StorageKind.HYPERDIMENSION);
            case ShulkerContainerStorage ignored -> Optional.of(StorageKind.SHULKER);
            case LargeCrateStorage crate -> Optional.of(crate.getClass() == LargeCrateStorage.class
                ? StorageKind.LARGE_CRATE : StorageKind.ADDON_CRATE);
            case CrateStorage crate -> Optional.of(crate.getClass() == CrateStorage.class
                ? StorageKind.CRATE : StorageKind.ADDON_CRATE);
            default -> Optional.empty();
        };
    }
}
