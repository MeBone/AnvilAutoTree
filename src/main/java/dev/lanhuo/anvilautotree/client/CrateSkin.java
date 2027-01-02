package dev.lanhuo.anvilautotree.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.EnumMap;
import java.util.Map;

/** Optional GUI sprites. All dimensions and slicing are controlled by the resource pack. */
final class CrateSkin {
    enum Part { FRAME, HEADER, VIEW, SLOT, BUTTON, HOVER, PRESSED, DISABLED }
    private record Layers(ResourceLocation base, ResourceLocation mask) {}
    private final Map<Part, Layers> parts = new EnumMap<>(Part.class);
    private final int tint;

    static CrateSkin find(ItemStack icon, ResourceLocation variant, int color) {
        if (variant == null && icon.isEmpty()) return null;
        var key = variant != null ? variant : BuiltInRegistries.ITEM.getKey(icon.getItem());
        var root = ResourceLocation.fromNamespaceAndPath("anvilautotree", "crate/" + key.getNamespace() + "/" + key.getPath() + "/");
        if (!available(root.withSuffix("frame"))) return null;
        var skin = new CrateSkin(root, color);
        return skin.parts.size() == Part.values().length ? skin : null;
    }

    private static boolean available(ResourceLocation sprite) {
        return Minecraft.getInstance().getResourceManager().getResource(
            sprite.withPath(path -> "textures/gui/sprites/" + path + ".png")).isPresent();
    }

    private CrateSkin(ResourceLocation root, int color) {
        tint = color | 0xFF000000;
        for (Part part : Part.values()) {
            ResourceLocation base = root.withSuffix(part.name().toLowerCase(java.util.Locale.ROOT));
            if (!available(base)) return;
            ResourceLocation mask = base.withSuffix("_tint");
            parts.put(part, new Layers(base, available(mask) ? mask : null));
        }
    }

    void draw(GuiGraphics graphics, Part part, int x, int y, int width, int height) {
        var layers = parts.get(part);
        graphics.blitSprite(layers.base(), x, y, width, height);
        if (layers.mask() != null) {
            graphics.setColor(((tint >>> 16) & 255) / 255.0F, ((tint >>> 8) & 255) / 255.0F,
                (tint & 255) / 255.0F, ((tint >>> 24) & 255) / 255.0F);
            graphics.blitSprite(layers.mask(), x, y, width, height);
            graphics.setColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    void button(GuiGraphics graphics, Rect2i bounds, boolean enabled, boolean hovered, boolean selected) {
        var part = !enabled ? Part.DISABLED : hovered ? Part.HOVER : selected ? Part.PRESSED : Part.BUTTON;
        draw(graphics, part, bounds.getX(), bounds.getY(), bounds.getWidth(), bounds.getHeight());
    }
}
