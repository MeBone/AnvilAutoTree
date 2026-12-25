package dev.lanhuo.anvilautotree.client;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;

/** Reads Plasticraft's live screen material and dye without a hard dependency. */
final class PlasticCrateThemes {
    private static final Map<AbstractContainerMenu, CrateSkin> SKINS = new WeakHashMap<>();
    private PlasticCrateThemes() {}

    static void capture(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> container)) return;
        boolean plasticScreen = false;
        for (Class<?> type = screen.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals("dev.anvilcraft.plasticraft.client.gui.screen.PlasticCrateScreen")) {
                plasticScreen = true;
                break;
            }
        }
        if (!plasticScreen) return;
        try {
            Object material = field(screen.getClass(), "material").get(screen);
            var dyeField = field(screen.getClass(), "dye");
            Object dye = dyeField.get(screen);
            if (!(material instanceof Enum<?> materialType)) return;
            int tint = -1;
            try {
                Class<?> palette = Class.forName("dev.anvilcraft.plasticraft.client.renderer.PlasticPaletteTintManager");
                tint = (Integer) palette.getMethod("tint", material.getClass(), dyeField.getType())
                    .invoke(palette.getField("INSTANCE").get(null), material, dye);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                // The base molded material still has its own model tint.
            }
            SKINS.put(container.getMenu(), CrateSkin.find(materialType.name().toLowerCase(java.util.Locale.ROOT), tint));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // Keep the generic add-on crate theme when a Plasticraft build changes its fields.
        }
    }

    static CrateSkin forMenu(AbstractContainerMenu menu) {
        return SKINS.get(menu);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                var result = current.getDeclaredField(name);
                result.setAccessible(true);
                return result;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }
}
