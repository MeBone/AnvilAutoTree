package dev.lanhuo.anvilautotree.block;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

import java.util.Map;
import java.util.WeakHashMap;

/** Render and server animation anchor for nearby pigs. */
public final class TranscendentPigBlockEntity extends BlockEntity {
    // Per world, keep only primitive IDs for the current pulse. Overlapping anchors must not multiply motion.
    private static final Map<ServerLevel, Pulse> PULSES = new WeakHashMap<>();

    private static final class Pulse {
        long tick = Long.MIN_VALUE;
        final LongOpenHashSet centers = new LongOpenHashSet();
        final IntOpenHashSet animated = new IntOpenHashSet();
    }

    public TranscendentPigBlockEntity(BlockPos pos, BlockState state) {
        super(AnvilAutoTree.PIG_ENTITY.get(), pos, state);
    }

    public static void serverTick(Level level, BlockPos pos, BlockState state, TranscendentPigBlockEntity blockEntity) {
        if (level instanceof ServerLevel serverLevel) animate(serverLevel, pos, level.getGameTime());
    }

    private static void animate(ServerLevel level, BlockPos pos, long tick) {
        if (tick % 5 != 0) return;
        var pulse = PULSES.computeIfAbsent(level, ignored -> new Pulse());
        if (pulse.tick != tick) {
            pulse.tick = tick;
            pulse.centers.clear();
            pulse.animated.clear();
        }
        int chunkX = pos.getX() >> 4;
        int chunkZ = pos.getZ() >> 4;
        if (!pulse.centers.add(ChunkPos.asLong(chunkX, chunkZ))) return;
        var area = new AABB((chunkX - 1) * 16.0, level.getMinBuildHeight(), (chunkZ - 1) * 16.0,
            (chunkX + 2) * 16.0, level.getMaxBuildHeight(), (chunkZ + 2) * 16.0);
        for (var pig : level.getEntitiesOfClass(Pig.class, area)) {
            // A bounding box can overlap the edge although the pig is standing in the next chunk.
            var chunk = pig.chunkPosition();
            if (Math.abs(chunk.x - chunkX) > 1 || Math.abs(chunk.z - chunkZ) > 1 || !pulse.animated.add(pig.getId())) continue;
            pig.setYRot(pig.getYRot() + 18.0F);
            if (tick % 20 == 0 && pig.onGround()) {
                var velocity = pig.getDeltaMovement();
                pig.setDeltaMovement(velocity.x, 0.55, velocity.z);
            }
        }
    }
}
