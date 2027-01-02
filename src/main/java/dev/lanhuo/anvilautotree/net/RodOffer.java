package dev.lanhuo.anvilautotree.net;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** Server issues an opaque handle. The client never supplies materials or counts. */
public record RodOffer(UUID token) implements CustomPacketPayload {
    public static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(AnvilAutoTree.MOD_ID, "building_rod/restock");
    public static final Type<RodOffer> TYPE = new Type<>(ID);
    public static final StreamCodec<RegistryFriendlyByteBuf, RodOffer> CODEC =
        UUIDUtil.STREAM_CODEC.map(RodOffer::new, RodOffer::token).cast();
    @Override public Type<RodOffer> type() { return TYPE; }
}
