package dev.lanhuo.anvilautotree.block;

import com.mojang.serialization.MapCodec;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A stationary decoration. The block entity animates nearby pigs. */
public final class TranscendentPigBlock extends BaseEntityBlock {
    private static final MapCodec<TranscendentPigBlock> CODEC = simpleCodec(TranscendentPigBlock::new);
    // Picking the pig should not depend on which animation frame the client sees.
    private static final VoxelShape OUTLINE = box(1, 0, 1, 15, 11, 15);

    public TranscendentPigBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected MapCodec<TranscendentPigBlock> codec() {
        return CODEC;
    }

    @Override
    public String getDescriptionId() {
        return "item.anvilautotree.transcendent_pig";
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return OUTLINE;
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.INVISIBLE;
    }

    @Override
    public TranscendentPigBlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TranscendentPigBlockEntity(pos, state);
    }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
        Level level, BlockState state, BlockEntityType<T> type) {
        return createTickerHelper(type, AnvilAutoTree.PIG_ENTITY.get(),
            TranscendentPigBlockEntity::serverTick);
    }
}
