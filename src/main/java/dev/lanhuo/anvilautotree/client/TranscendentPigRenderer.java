package dev.lanhuo.anvilautotree.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.block.TranscendentPigBlockEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

/** The placed pig uses the same 3D body and inverted shell as the held item. */
@EventBusSubscriber(modid = AnvilAutoTree.MOD_ID, value = Dist.CLIENT)
public final class TranscendentPigRenderer implements BlockEntityRenderer<TranscendentPigBlockEntity> {
    // Median side heights sampled from the 23 frames of art/pig_reference.gif.
    // Using the side instead of the whole silhouette removes camera foreshortening.
    private static final int[] HEIGHT = {
        100, 81, 67, 72, 83, 92, 102, 109, 91, 73, 68, 80, 91, 102, 113, 104, 83, 65, 75, 83, 92, 101, 111
    };
    private static final float SCALE = .91f; // Keep the corners inside one block for all angles.
    private static final float SOLE = (8f - (3f - .32f)) / 16f;
    private final ItemRenderer renderer;
    private final ItemStack body = AnvilAutoTree.PIG.get().getDefaultInstance();

    @SubscribeEvent
    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(AnvilAutoTree.PIG_ENTITY.get(), TranscendentPigRenderer::new);
    }

    private TranscendentPigRenderer(BlockEntityRendererProvider.Context context) {
        renderer = context.getItemRenderer();
    }

    @Override
    public void render(TranscendentPigBlockEntity pig, float partialTick, PoseStack pose, MultiBufferSource buffers,
                       int light, int overlay) {
        var level = pig.getLevel();
        int i = level == null ? 0 : Math.floorMod(level.getGameTime(), HEIGHT.length);
        float yaw = (i + partialTick - 2f) * (360f / HEIGHT.length);
        float height = Mth.lerp(partialTick, HEIGHT[i], HEIGHT[(i + 1) % HEIGHT.length]) / 110f;
        pose.pushPose();
        pose.translate(.5f, 0f, .5f);
        pose.mulPose(Axis.YP.rotationDegrees(yaw));
        pose.scale(SCALE, SCALE * height, SCALE);
        pose.translate(0f, SOLE, 0f);
        renderer.renderStatic(body, ItemDisplayContext.NONE, light, overlay, pose, buffers, level, 0);
        pose.popPose();
    }
}
