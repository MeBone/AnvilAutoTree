package dev.lanhuo.anvilautotree.compat;

import dev.lanhuo.anvilautotree.api.CrateSources;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.inventory.AbstractContainerMenu;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Optional;

/** Storage menu lookup that remains independent of either recipe viewer's API. */
final class EmiMenuSource {
    private static final ClassValue<Optional<Method>> ACCESSORS = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            for (var name : new String[]{"getSourcePos", "sourcePos"}) {
                try {
                    var method = type.getMethod(name);
                    if (method.getReturnType() == BlockPos.class && !Modifier.isStatic(method.getModifiers()))
                        return Optional.of(method);
                } catch (NoSuchMethodException ignored) {
                }
            }
            return Optional.empty();
        }
    };

    private EmiMenuSource() {}

    static Optional<BlockPos> position(AbstractContainerMenu menu) {
        var method = ACCESSORS.get(menu.getClass());
        if (method.isEmpty()) return Optional.empty();
        try {
            if (method.get().invoke(menu) instanceof BlockPos pos
                && (menu.getClass().getPackageName().startsWith("dev.dubhe.anvilcraft.")
                || CrateSources.isCrate(Minecraft.getInstance().level, pos))) {
                return Optional.of(pos.immutable());
            }
            return Optional.empty();
        } catch (ReflectiveOperationException exception) {
            return Optional.empty();
        }
    }
}
