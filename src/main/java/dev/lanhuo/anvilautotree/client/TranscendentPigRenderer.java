package dev.lanhuo.anvilautotree.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.block.TranscendentPigBlockEntity;
import net.minecraft.client.core.registries.ClientRegistries;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.registries.RegisterEvent;

/** The placed pig uses the same 3D body and inverted shell as the held item. */
@EventBusSubscriber(modid = AnvilAutoTree.MOD_ID, value = Dist.CLIENT)
public final class TranscendentPigRenderer
    implements BlockEntityRenderer<TranscendentPigBlockEntity, TranscendentPigRenderer.State> {
    // Median side heights sampled from the 23 frames of art/pig_reference.gif.
    // Using the side instead of the whole silhouette removes camera foreshortening.
    private static final int[] HEIGHT = {
        100, 81, 67, 72, 83, 92, 102, 109, 91, 73, 68, 80, 91, 102, 113, 104, 83, 65, 75, 83, 92, 101, 111
    };
    private static final float SCALE = .91f; // Keep the corners inside one block for all angles.
    private static final float SOLE = (8f - (3f - .32f)) / 16f;
    private final ItemModelResolver resolver;
    private final ItemStackRenderState body = new ItemStackRenderState();

    @SubscribeEvent
    public static void register(RegisterEvent event) {
        if (event.getRegistryKey().equals(ClientRegistries.BLOCK_ENTITY_RENDERER)) {
            BlockEntityRendererProvider<TranscendentPigBlockEntity, State> provider = TranscendentPigRenderer::new;
            event.register(ClientRegistries.BLOCK_ENTITY_RENDERER, AnvilAutoTree.PIG_ENTITY.getId(), () -> provider);
        }
    }

    private TranscendentPigRenderer(BlockEntityRendererProvider.Context context) {
        resolver = context.itemModelResolver();
    }

    static final class State extends BlockEntityRenderState {
        float yaw;
        float height;
    }

    @Override
    public State createRenderState() {
        return new State();
    }

    @Override
    public void extractRenderState(TranscendentPigBlockEntity pig, State state, float partialTick,
                                   Vec3 cameraPosition, ModelFeatureRenderer.CrumblingOverlay breaking) {
        BlockEntityRenderer.super.extractRenderState(pig, state, partialTick, cameraPosition, breaking);
        var level = pig.getLevel();
        // This renderer is recreated on resource reload. Resolve the static item layers
        // just once for all placed pigs, including the animated outline material.
        if (body.isEmpty()) {
            resolver.updateForTopItem(body, AnvilAutoTree.PIG.get().getDefaultInstance(),
                ItemDisplayContext.NONE, level, null, 0);
        }
        int i = level == null ? 0 : Math.floorMod(level.getGameTime(), HEIGHT.length);
        state.yaw = (i + partialTick - 2f) * (360f / HEIGHT.length);
        state.height = Mth.lerp(partialTick, HEIGHT[i], HEIGHT[(i + 1) % HEIGHT.length]) / 110f;
    }

    @Override
    public void submit(State state, PoseStack pose, SubmitNodeCollector nodes, CameraRenderState camera) {
        pose.pushPose();
        pose.translate(.5f, 0f, .5f);
        pose.rotateDegrees(Axis.YP, state.yaw);
        pose.scale(SCALE, SCALE * state.height, SCALE);
        // The pose scales around the bottom of the feet, including their outer shell.
        pose.translate(0f, SOLE, 0f);
        body.submit(pose, nodes, state.lightCoords, OverlayTexture.NO_OVERLAY, 0);
        pose.popPose();
    }
}
