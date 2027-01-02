package dev.lanhuo.anvilautotree.client;

import dev.lanhuo.anvilautotree.client.CraftTreeIcons.Opener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Optional;

/** Plasticraft provides material and dye on its screen, including for inventory crates. */
final class PlasticCrateThemes {
    private PlasticCrateThemes() {}

    static Opener read(Screen screen, Class<?> type) {
        try {
            var material = type.getDeclaredField("material");
            var dye = type.getDeclaredField("dye");
            material.setAccessible(true);
            dye.setAccessible(true);
            var value = material.get(screen);
            if (!(value instanceof Enum<?> variant)) return null;
            Object color = dye.get(screen);
            ItemStack stack = ItemStack.EMPTY;
            try {
                var products = Class.forName("dev.anvilcraft.plasticraft.molding.type.MoldingProductTypes");
                var id = products.getField("CRATE_ID");
                var factory = Class.forName("dev.anvilcraft.plasticraft.item.MoldedPlasticDemoItemStacks");
                Object result = color == null
                    ? factory.getMethod("product", material.getType(), id.getType()).invoke(null, value, id.get(null))
                    : factory.getMethod("product", material.getType(), id.getType(), dye.getType())
                        .invoke(null, value, id.get(null), color);
                if (result instanceof Optional<?> item && item.orElse(null) instanceof ItemStack icon)
                    stack = icon.copyWithCount(1);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // Older builds can still use the material theme without a molded icon.
            }
            int tint = -1;
            try {
                var palette = Class.forName("dev.anvilcraft.plasticraft.client.renderer.PlasticPaletteTintManager");
                tint = (Integer) palette.getMethod("tint", material.getType(), dye.getType())
                    .invoke(palette.getField("INSTANCE").get(null), value, color);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // A missing palette still allows the base material texture.
            }
            return new Opener(stack, ResourceLocation.fromNamespaceAndPath("anvilcraftplasticraft",
                variant.name().toLowerCase(java.util.Locale.ROOT)), tint);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return null;
        }
    }
}
