package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.block.container.storage.HyperdimensionStorageStationBlock;
import dev.dubhe.anvilcraft.block.entity.storage.HyperdimensionStorageStationBlockEntity;
import dev.dubhe.anvilcraft.block.entity.storage.StorageBlockEntity;
import dev.dubhe.anvilcraft.block.state.Cube3x3PartHalf;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

public final class SmithingStations {
    enum Kind { ROYAL, EMBER, FROST }
    record Table(Kind kind, boolean builtIn) {}
    private static final Map<ServerLevel, Set<BlockPos>> LOADED = new WeakHashMap<>();

    private SmithingStations() {}

    public static synchronized void track(StorageBlockEntity block, boolean add) {
        if (!(block instanceof HyperdimensionStorageStationBlockEntity)
                || !(block.getLevel() instanceof ServerLevel level)) return;
        var positions = LOADED.computeIfAbsent(level, unused -> new HashSet<>());
        if (add && block.getId() != null && !block.isRemoved()) positions.add(block.getBlockPos().immutable());
        else positions.remove(block.getBlockPos());
    }

    private static synchronized List<BlockPos> loaded(ServerLevel level) {
        return List.copyOf(LOADED.getOrDefault(level, Set.of()));
    }

    private static Table table(Block block, Kind kind) {
        return switch (BuiltInRegistries.BLOCK.getKey(block).toString()) {
            case "anvilcraft:transcendence_smithing_table" -> new Table(kind, true);
            case "anvilcraft_pigsplus:chain_smithing_table", "anvilcraft_pigsplus:auto_royal_smithing_table"
                -> kind == Kind.ROYAL ? new Table(kind, true) : null;
            case "anvilcraft:royal_smithing_table" -> kind == Kind.ROYAL ? new Table(kind, false) : null;
            case "anvilcraft:ember_smithing_table" -> kind == Kind.EMBER ? new Table(kind, false) : null;
            case "anvilcraft:frost_smithing_table" -> kind == Kind.FROST ? new Table(kind, false) : null;
            default -> null;
        };
    }

    // Match any exposed face of the 3x3x3 station, never a diagonal or an unloaded chunk.
    static Table find(ServerLevel level, UUID id, Kind kind) {
        if (id == null) return null;
        Table found = null;
        for (var world : level.getServer().getAllLevels()) {
            for (var origin : loaded(world)) {
                if (!world.hasChunkAt(origin) || !(world.getBlockEntity(origin) instanceof HyperdimensionStorageStationBlockEntity station)
                        || !id.equals(station.getId()) || station.isRemoved()) continue;
                for (var part : Cube3x3PartHalf.values()) {
                    var pos = origin.offset(part.getOffsetX(), part.getOffsetY(), part.getOffsetZ());
                    if (!world.hasChunkAt(pos)) continue;
                    var state = world.getBlockState(pos);
                    if (!(state.getBlock() instanceof HyperdimensionStorageStationBlock block)
                            || !block.getMainPartPos(pos, state).equals(origin)) continue;
                    for (var dir : Direction.values()) {
                        int x = part.getOffsetX() + dir.getStepX();
                        int y = part.getOffsetY() + dir.getStepY();
                        int z = part.getOffsetZ() + dir.getStepZ();
                        if (Math.abs(x) <= 1 && y >= 0 && y <= 2 && Math.abs(z) <= 1) continue;
                        var next = pos.relative(dir);
                        if (!world.hasChunkAt(next)) continue;
                        var match = table(world.getBlockState(next).getBlock(), kind);
                        if (match == null) continue;
                        if (match.builtIn()) return match;
                        found = match;
                    }
                }
            }
        }
        return found;
    }
}
