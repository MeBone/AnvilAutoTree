package dev.lanhuo.anvilautotree.block;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Render anchor only. No ticker, custom save data or animation packets. */
public final class TranscendentPigBlockEntity extends BlockEntity {
    public TranscendentPigBlockEntity(BlockPos pos, BlockState state) {
        super(AnvilAutoTree.PIG_ENTITY.get(), pos, state);
    }
}
