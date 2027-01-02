package dev.lanhuo.anvilautotree.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.EnumMap;
import java.util.Map;

/** Optional GUI sprites. All dimensions and slicing are controlled by the resource pack. */
final class CrateSkin {
    enum Part { FRAME, HEADER, VIEW, SLOT, BUTTON, HOVER, PRESSED, DISABLED }
    private record Layers(Identifier base, Identifier mask) {}
    private final Map<Part, Layers> parts = new EnumMap<>(Part.class);
    private final int tint;

    static CrateSkin find(ItemStack icon, Identifier variant, int color) {
        if (variant == null && icon.isEmpty()) return null;
        var key = variant != null ? variant : BuiltInRegistries.ITEM.getKey(icon.getItem());
        var root = Identifier.fromNamespaceAndPath("anvilautotree", "crate/" + key.getNamespace() + "/" + key.getPath() + "/");
        if (!available(root.withSuffix("frame"))) return null;
        var skin = new CrateSkin(root, color);
        return skin.parts.size() == Part.values().length ? skin : null;
    }

    private static boolean available(Identifier sprite) {
        return Minecraft.getInstance().getResourceManager().getResource(
            sprite.withPath(path -> "textures/gui/sprites/" + path + ".png")).isPresent();
    }

    private CrateSkin(Identifier root, int color) {
        tint = color | 0xFF000000;
        for (Part part : Part.values()) {
            Identifier base = root.withSuffix(part.name().toLowerCase(java.util.Locale.ROOT));
            if (!available(base)) return;
            Identifier mask = base.withSuffix("_tint");
            parts.put(part, new Layers(base, available(mask) ? mask : null));
        }
    }

    void draw(GuiGraphicsExtractor g, Part part, int x, int y, int w, int h) {
        var layers = parts.get(part);
        g.blitSprite(RenderPipelines.GUI_TEXTURED, layers.base(), x, y, w, h);
        if (layers.mask() != null) g.blitSprite(RenderPipelines.GUI_TEXTURED, layers.mask(), x, y, w, h, tint);
    }

    void button(GuiGraphicsExtractor g, Rect2i bounds, boolean enabled, boolean hovered, boolean pressed) {
        draw(g, !enabled ? Part.DISABLED : hovered ? Part.HOVER : pressed ? Part.PRESSED : Part.BUTTON,
            bounds.getX(), bounds.getY(), bounds.getWidth(), bounds.getHeight());
    }
}
