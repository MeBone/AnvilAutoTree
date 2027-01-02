package dev.lanhuo.anvilautotree.net;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 服务端回执。
 *
 * <p>{@link #PHASE_PLAN} 是规划预览（客户端据此弹合成树确认界面），{@link #PHASE_DONE} 是执行结束
 * （成功时客户端重放 JEI 转移把材料填进终端合成格）。</p>
 *
 * @param tree 规划预览或缺料分支的扁平节点列表
 */
public record CraftResponsePayload(
    boolean success, int phase, Component message, List<CraftNodePayload> tree, Storage storage, int requestId
)
    implements CustomPacketPayload {
    public static final int PHASE_PLAN = 0;
    public static final int PHASE_DONE = 1;
    public static final int PHASE_ACCEPTED = 2;
    public static final int PHASE_GRID_FILLED = 3;
    public static final int PHASE_PROCESS_PLAN = 4;
    public static final Type<CraftResponsePayload> TYPE = new Type<>(
        ResourceLocation.fromNamespaceAndPath(AnvilAutoTree.MOD_ID, "craft_response")
    );
    private static final StreamCodec<RegistryFriendlyByteBuf, CraftResponsePayload> WIRE_CODEC = StreamCodec.composite(
        ByteBufCodecs.BOOL,
        CraftResponsePayload::success,
        ByteBufCodecs.VAR_INT,
        CraftResponsePayload::phase,
        ComponentSerialization.STREAM_CODEC,
        CraftResponsePayload::message,
        CraftNodePayload.LIST_STREAM_CODEC,
        CraftResponsePayload::tree,
        Storage.STREAM_CODEC,
        CraftResponsePayload::storage,
        ByteBufCodecs.VAR_INT,
        CraftResponsePayload::requestId,
        CraftResponsePayload::new
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, CraftResponsePayload> STREAM_CODEC = StreamCodec.of(
        (buf, original) -> {
            var bytes = io.netty.buffer.Unpooled.buffer();
            var scratch = new RegistryFriendlyByteBuf(bytes, buf.registryAccess(), buf.getConnectionType());
            try {
                var payload = original;
                boolean folded = false;
                while (true) {
                    scratch.clear();
                    WIRE_CODEC.encode(scratch, payload);
                    // Leave room below the custom-payload limit for component-heavy item stacks.
                    if (scratch.readableBytes() <= 900_000 || payload.tree().isEmpty()) break;
                    var message = folded ? payload.message() : foldedMessage(payload.message());
                    folded = true;
                    payload = new CraftResponsePayload(payload.success(), payload.phase(), message,
                        payload.tree().subList(0, payload.tree().size() / 2), payload.storage(), payload.requestId());
                }
                buf.writeBytes(scratch);
            } finally {
                bytes.release();
            }
        }, WIRE_CODEC::decode
    );

    public CraftResponsePayload {
        if (tree.size() > CraftNodePayload.MAX_PREVIEW_NODES) {
            tree = tree.subList(0, CraftNodePayload.MAX_PREVIEW_NODES);
            message = foldedMessage(message);
        }
        tree = List.copyOf(tree);
    }

    private static Component foldedMessage(Component message) {
        if (containsFoldNotice(message)) return message;
        var notice = Component.translatable("anvilautotree.preview.folded");
        return message.getString().isEmpty() ? notice : message.copy().append("\n").append(notice);
    }

    private static boolean containsFoldNotice(Component message) {
        return message.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents text
            && text.getKey().equals("anvilautotree.preview.folded")
            || message.getSiblings().stream().anyMatch(CraftResponsePayload::containsFoldNotice);
    }

    // Keep the last flag for wire compatibility with earlier 1.1.3 builds.
    // Clients control inventory use independently on each request.
    public record Storage(StorageKind kind, Optional<UUID> id, boolean toStorage, boolean inventoryAllowed) {
        public Storage(StorageKind kind, Optional<UUID> id) {
            this(kind, id, true, false);
        }
        private static final StreamCodec<RegistryFriendlyByteBuf, Storage> STREAM_CODEC = StreamCodec.composite(
            StorageKind.STREAM_CODEC, Storage::kind, ByteBufCodecs.optional(UUIDUtil.STREAM_CODEC), Storage::id,
            ByteBufCodecs.BOOL, Storage::toStorage, ByteBufCodecs.BOOL, Storage::inventoryAllowed, Storage::new
        );
    }

    public static CraftResponsePayload done(boolean success, Component message, int requestId) {
        return finished(success, message, requestId, false);
    }

    public static CraftResponsePayload finished(boolean success, Component message, int requestId, boolean gridFilled) {
        return finished(success, message, requestId, gridFilled, true);
    }

    public static CraftResponsePayload finished(boolean success, Component message, int requestId,
                                                boolean gridFilled, boolean toStorage) {
        return new CraftResponsePayload(success, gridFilled ? PHASE_GRID_FILLED : PHASE_DONE, message, List.of(),
            new Storage(StorageKind.HYPERDIMENSION, Optional.empty(), toStorage, false), requestId);
    }

    public static CraftResponsePayload accepted(int requestId) {
        return new CraftResponsePayload(true, PHASE_ACCEPTED, Component.empty(), List.of(),
            new Storage(StorageKind.HYPERDIMENSION, Optional.empty()), requestId);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
