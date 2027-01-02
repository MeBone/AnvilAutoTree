package dev.lanhuo.anvilautotree.net;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;

import java.util.UUID;

/** The server looks up the held disk and derives the entire material list. Never carry a placement action. */
public record BlueprintRestockPayload(UUID disk, BlockPos anchor, BlockPos end, Rotation rotation, Mirror mirror)
    implements CustomPacketPayload {
    public static final Type<BlueprintRestockPayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(AnvilAutoTree.MOD_ID, "blueprint_preview")
    );
    public static final StreamCodec<RegistryFriendlyByteBuf, BlueprintRestockPayload> STREAM_CODEC = StreamCodec.composite(
        UUIDUtil.STREAM_CODEC, BlueprintRestockPayload::disk,
        BlockPos.STREAM_CODEC, BlueprintRestockPayload::anchor,
        BlockPos.STREAM_CODEC, BlueprintRestockPayload::end,
        ByteBufCodecs.idMapper(i -> Rotation.values()[i], Rotation::ordinal), BlueprintRestockPayload::rotation,
        ByteBufCodecs.idMapper(i -> Mirror.values()[i], Mirror::ordinal), BlueprintRestockPayload::mirror,
        BlueprintRestockPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
