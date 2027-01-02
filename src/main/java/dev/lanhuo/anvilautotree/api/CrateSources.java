package dev.lanhuo.anvilautotree.api;

import dev.dubhe.anvilcraft.block.entity.storage.StorageBlockEntity;
import dev.dubhe.anvilcraft.saved.storage.CrateStorage;
import dev.dubhe.anvilcraft.saved.storage.LargeCrateStorage;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Ordinary crate blocks need no registration. For a menu with a virtual source,
 * the owning mod validates the player's live session and identifies its crate.
 */
public final class CrateSources {
    public interface Provider {
        boolean handles(long source);
        StorageBlockEntity resolve(ServerPlayer player, long source);
        default boolean mayUse(Inventory inventory, int slot) { return true; }
    }

    private static final List<Provider> PROVIDERS = new CopyOnWriteArrayList<>();
    private CrateSources() {}

    public static void register(Provider provider) { PROVIDERS.add(java.util.Objects.requireNonNull(provider)); }

    static {
        if (ModList.get().isLoaded("anvilcraftplasticraft")) {
            try {
                String prefix = "dev.anvilcraft.plasticraft.molding.product.storage.";
                var access = Class.forName(prefix+"MoldedPlasticCrateAccess", false, CrateSources.class.getClassLoader());
                var inventory = Class.forName(prefix+"InventoryCrateAccess", false, CrateSources.class.getClassLoader());
                register(new PlasticCrates(access.getMethod("isSource", long.class),
                    access.getMethod("resolve", ServerPlayer.class, long.class),
                    inventory.getMethod("mayTransfer", Inventory.class, int.class)));
            } catch (ReflectiveOperationException | LinkageError e) {
                AnvilAutoTree.LOGGER.warn("Plasticraft crate sessions unavailable", e);
            }
        }
    }

    public static Provider provider(BlockPos pos) {
        if (pos != null) for (var provider : PROVIDERS) if (provider.handles(pos.asLong())) return provider;
        return null;
    }

    public static boolean isCrate(StorageBlockEntity block) {
        var type = block.getStorageType();
        if (type == null) return false;
        var storageClass = type.clazz();
        return CrateStorage.class.isAssignableFrom(storageClass)
            || LargeCrateStorage.class.isAssignableFrom(storageClass)
            // AnvilCraft's addon IStorageType registry lets other mods provide their own
            // StorageBlockEntity-backed stores. Treat those as generic addon crates.
            || !storageClass.getName().startsWith("dev.dubhe.anvilcraft.saved.storage.");
    }

    public static boolean isCrate(Level level, BlockPos pos) {
        return provider(pos) != null || level != null && level.hasChunkAt(pos)
            && level.getBlockEntity(pos) instanceof StorageBlockEntity block && isCrate(block);
    }

    // Plasticraft's position is an opaque session key, including for placed plastic entities.
    private record PlasticCrates(Method source, Method lookup, Method transferable) implements Provider {
        public boolean handles(long key) {
            try { return Boolean.TRUE.equals(source.invoke(null, key)); }
            catch (ReflectiveOperationException | LinkageError e) { return false; }
        }
        public StorageBlockEntity resolve(ServerPlayer player, long key) {
            try { return (StorageBlockEntity)lookup.invoke(null, player, key); }
            catch (ReflectiveOperationException | LinkageError e) { return null; }
        }
        public boolean mayUse(Inventory inventory, int slot) {
            try { return Boolean.TRUE.equals(transferable.invoke(null, inventory, slot)); }
            catch (ReflectiveOperationException | LinkageError e) { return false; }
        }
    }
}
