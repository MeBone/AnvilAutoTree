package dev.lanhuo.anvilautotree.compat;

import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.runtime.IJeiRuntime;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/** Client-side extension point loaded only by the optional JEI integration. */
public final class RecipeButtonExtensions {
    public interface Provider {
        IIconButtonController create(IRecipeLayoutDrawable<?> layout, Supplier<IJeiRuntime> runtime);
        default void runtime(IJeiRuntime runtime) {}
    }
    private static final CopyOnWriteArrayList<Provider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static IJeiRuntime runtime;
    private RecipeButtonExtensions() {}
    public static void register(Provider provider) {
        if (PROVIDERS.addIfAbsent(Objects.requireNonNull(provider)) && runtime != null) provider.runtime(runtime);
    }
    public static IIconButtonController create(IRecipeLayoutDrawable<?> layout, Supplier<IJeiRuntime> runtime) {
        for (var provider : PROVIDERS) {
            var controller = provider.create(layout, runtime);
            if (controller != null) return controller;
        }
        return null;
    }
    public static void runtime(IJeiRuntime next) {
        runtime = next;
        for (var provider : PROVIDERS) provider.runtime(next);
    }
}
