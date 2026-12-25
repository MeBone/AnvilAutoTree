package dev.lanhuo.anvilautotree.client;

import java.util.EnumMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;

/** Dye-aware optional sprites for Plasticraft crate windows. */
final class CrateSkin {
    enum Part { FRAME, HEADER, VIEW, SLOT, BUTTON, HOVER, PRESSED, DISABLED }
    private record Layers(ResourceLocation base, ResourceLocation mask) {}
    private final Map<Part, Layers> parts = new EnumMap<>(Part.class);
    private final int tint;

    static CrateSkin find(String material, int color) {
        if (material == null || material.isBlank()) return null;
        var root = ResourceLocation.fromNamespaceAndPath("anvilautotree", "crate/anvilcraftplasticraft/" + material + "/");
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
            var base = root.withSuffix(part.name().toLowerCase(java.util.Locale.ROOT));
            if (!available(base)) return;
            var mask = base.withSuffix("_tint");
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
