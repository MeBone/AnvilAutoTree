package dev.lanhuo.anvilautotree.storage;

import com.mojang.datafixers.util.Either;
import dev.dubhe.anvilcraft.block.entity.storage.StorageBlockEntity;
import dev.dubhe.anvilcraft.item.HyperdimensionTerminalItem;
import dev.dubhe.anvilcraft.item.TerminalItem;
import dev.dubhe.anvilcraft.rpc.StorageServerStub;
import dev.dubhe.anvilcraft.saved.storage.BaseStorage;
import dev.dubhe.anvilcraft.saved.storage.CrateStorage;
import dev.dubhe.anvilcraft.saved.storage.HyperdimensionStorage;
import dev.dubhe.anvilcraft.saved.storage.LargeCrateStorage;
import dev.dubhe.anvilcraft.saved.storage.ShulkerContainerStorage;
import dev.dubhe.anvilcraft.saved.storage.Storages;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.api.CrateSources;
import dev.lanhuo.anvilautotree.net.StorageKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class StorageLookup {
    private StorageLookup() {
    }

    public static Optional<BaseStorage<?>> resolve(ServerPlayer player, BlockPos sourcePos) {
        RemoteStorage remote = RemoteStorage.ACCESS;
        if (remote != null) {
            try {
                var playerId = player.getGameProfile().getId();
                long position = sourcePos.asLong();
                if (remote.sessions.get(null) instanceof Map<?, ?> sessions
                    && sessions.get(playerId) instanceof Map<?, ?> byPosition && byPosition.containsKey(position)) {
                    // Read the current view. A shulker terminal can change targets after opening.
                    Object view = remote.view.invoke(null, player.registryAccess(), playerId, position);
                    if (remote.primary.invoke(view) instanceof BaseStorage<?> storage
                        && kindOf(storage).isPresent()) {
                        return Optional.of(storage);
                    }
                    return Optional.empty();
                }
            } catch (InvocationTargetException exception) {
                AnvilAutoTree.LOGGER.warn("Unable to read the current AnvilCraft storage", exception.getCause());
                return Optional.empty();
            } catch (ReflectiveOperationException | RuntimeException exception) {
                AnvilAutoTree.LOGGER.warn("Unable to read AnvilCraft's remote storage session", exception);
                return Optional.empty();
            }
        }

        var provider = CrateSources.provider(sourcePos);
        if (provider != null) {
            if (player.isSpectator() || !player.isAlive()) return Optional.empty();
            var crate = provider.resolve(player, sourcePos.asLong());
            if (crate == null || !CrateSources.isCrate(crate) || crate.getId() == null) return Optional.empty();
            return Storages.get().get(crate.getId()).filter(storage -> kindOf(storage).map(StorageKind::isCrate).orElse(false));
        }
        if (player.level().hasChunkAt(sourcePos) && player.canInteractWithBlock(sourcePos, 4.0)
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
                && id.equals(StorageServerStub.terminalTargetId(player, stack)));
        return bound ? Storages.get().get(id).filter(HyperdimensionStorage.class::isInstance) : Optional.empty();
    }

    public static StorageKind kindOf(ServerPlayer player, BlockPos pos, BaseStorage<?> storage) {
        var kind = kindOf(storage).orElseThrow();
        if (!kind.isCrate() || pos == null || kind == StorageKind.ADDON_CRATE) return kind;
        if (CrateSources.provider(pos) != null) return StorageKind.ADDON_CRATE;
        if (player.level().hasChunkAt(pos)) {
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
            // Any third-party BaseStorage registered through AnvilCraft's IStorageType
            // API can use the generic addon-crate workflow and its single-store fallback.
            default -> storage.getClass().getName().startsWith("dev.dubhe.anvilcraft.saved.storage.")
                ? Optional.empty() : Optional.of(StorageKind.ADDON_CRATE);
        };
    }

    private record RemoteStorage(Field sessions, Method view, Method primary) {
        private static final RemoteStorage ACCESS = discover();

        private static RemoteStorage discover() {
            try {
                Class<?> stub = StorageServerStub.class;
                Field sessions = namedOrUnique(Arrays.stream(stub.getDeclaredFields())
                    .filter(field -> Modifier.isStatic(field.getModifiers()) && isRemoteSessionMap(field.getGenericType()))
                    .toArray(Field[]::new), "REMOTE_STORAGES").orElseThrow();
                Method view = namedOrUnique(Arrays.stream(stub.getDeclaredMethods())
                    .filter(method -> Modifier.isStatic(method.getModifiers()))
                    .filter(method -> Arrays.equals(method.getParameterTypes(),
                        new Class<?>[]{HolderLookup.Provider.class, UUID.class, long.class}))
                    .filter(method -> primaryAccessor(method.getReturnType()).isPresent())
                    .toArray(Method[]::new), "getView").orElseThrow();
                Method primary = primaryAccessor(view.getReturnType()).orElseThrow();
                sessions.setAccessible(true);
                view.setAccessible(true);
                primary.setAccessible(true);
                return new RemoteStorage(sessions, view, primary);
            } catch (RuntimeException | LinkageError exception) {
                AnvilAutoTree.LOGGER.warn("AnvilCraft's remote storage interface is unavailable", exception);
                return null;
            }
        }

        private static Optional<Method> primaryAccessor(Class<?> viewType) {
            Method[] candidates = Arrays.stream(viewType.getDeclaredMethods())
                .filter(method -> !Modifier.isStatic(method.getModifiers()) && !method.isSynthetic()
                    && method.getParameterCount() == 0 && BaseStorage.class.isAssignableFrom(method.getReturnType()))
                .toArray(Method[]::new);
            return namedOrUnique(candidates, "primary");
        }

        private static boolean isRemoteSessionMap(Type type) {
            return type instanceof ParameterizedType players && players.getRawType() == Map.class
                && players.getActualTypeArguments()[0] == UUID.class
                && players.getActualTypeArguments()[1] instanceof ParameterizedType positions
                && positions.getRawType() == Map.class && positions.getActualTypeArguments()[0] == Long.class
                && positions.getActualTypeArguments()[1] instanceof Class<?> target && target.isRecord()
                && Arrays.stream(target.getRecordComponents())
                    .anyMatch(component -> component.getName().equals("storageId") && component.getType() == UUID.class);
        }

        private static <T extends Member> Optional<T> namedOrUnique(T[] candidates, String name) {
            for (T candidate : candidates) {
                if (candidate.getName().equals(name)) {
                    return Optional.of(candidate);
                }
            }
            return candidates.length == 1 ? Optional.of(candidates[0]) : Optional.empty();
        }
    }
}
