package dev.lanhuo.anvilautotree.compat;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.client.AutoCraftClient;
import dev.lanhuo.anvilautotree.client.CraftTreeOverlay;
import dev.lanhuo.anvilautotree.client.CraftTreePickScreen;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.handlers.IGlobalGuiHandler;
import mezz.jei.api.gui.handlers.IGuiProperties;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.registration.IGuiHandlerRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.Collection;
import java.util.Optional;

/**
 * JEI 适配：把合成树侧边栏占用的区域告诉 JEI。
 *
 * <p>通过 JEI 的全局占位接口上报面板矩形。</p>
 *
 * <p>这个类只在 JEI 存在时由 JEI 的插件扫描器加载，所以 JEI 缺席时不会触发类加载错误。</p>
 */
@JeiPlugin
public final class AutoCraftJeiPlugin implements IModPlugin {
    private static final ResourceLocation UID =
        ResourceLocation.fromNamespaceAndPath(AnvilAutoTree.MOD_ID, "jei_plugin");
    private static boolean recipeButtonRegistered;
    private static IJeiRuntime runtime;

    /** Use the same captured pig for recipe visibility and the native collision preview. */
    public static Optional<ItemStack> focusedPigAmber(IFocusGroup focus) {
        return focus.getItemStackFocuses(RecipeIngredientRole.INPUT)
            .map(f -> f.getTypedValue().getIngredient())
            .filter(PigAmber::matches)
            .findFirst();
    }

    public static boolean bookmark(int key, int scanCode) {
        var jei = runtime;
        if (jei == null || !jei.getKeyMappings().getBookmark().isActiveAndMatches(
            com.mojang.blaze3d.platform.InputConstants.getKey(key, scanCode))) return false;
        var mc = net.minecraft.client.Minecraft.getInstance();
        var window = mc.getWindow();
        var stack = CraftTreeOverlay.LIVE.itemAt(
            mc.mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth(),
            mc.mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight());
        if (stack.isEmpty()) return false;
        jei.getIngredientManager().createTypedIngredient(stack, true).ifPresent(jei.getGuiRuntime().getBookmarkManager()::add);
        return true;
    }

    static boolean craftingLocked() {
        var jei = runtime;
        return jei != null && AutoCraftClient.craftingLocked(jei.getGuiRuntime().getRecipesGui().getParentScreen().orElse(null));
    }

    static boolean hasRecipeButton() {
        return recipeButtonRegistered;
    }

    @Override
    public ResourceLocation getPluginUid() {
        return UID;
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration registration) {
        try {
            JeiAutoCraftButtons.register(registration, () -> runtime);
            recipeButtonRegistered = true;
        } catch (NoClassDefFoundError | NoSuchMethodError ignored) {
            // Older JEI builds use the original transfer entry point.
        }
    }

    @Override
    public void onRuntimeAvailable(IJeiRuntime runtime) {
        AutoCraftJeiPlugin.runtime = runtime;
        RecipeButtonExtensions.runtime(runtime);
        // Also suppress the index entry when JEI is configured to list unlisted items.
        var manager = runtime.getIngredientManager();
        var stacks = mezz.jei.api.constants.VanillaTypes.ITEM_STACK;
        if (manager.getAllIngredients(stacks).stream().anyMatch(s -> s.is(AnvilAutoTree.PIG.get()))) {
            manager.removeIngredientsAtRuntime(stacks, java.util.List.of(AnvilAutoTree.PIG.get().getDefaultInstance()));
        }
    }

    @Override
    public void onRuntimeUnavailable() {
        runtime = null;
        RecipeButtonExtensions.runtime(null);
    }

    @Override
    public void registerGuiHandlers(IGuiHandlerRegistration registration) {
        registration.addGuiScreenHandler(CraftTreePickScreen.class, screen ->
            CraftTreeOverlay.LIVE.extraAreas().stream().findFirst()
                .map(area -> new PickScreenProperties(area.getX(), area.getY(), area.getWidth(), area.getHeight(),
                    screen.width, screen.height))
                .orElse(null));
        registration.addGlobalGuiHandler(new IGlobalGuiHandler() {
            @Override
            public Collection<Rect2i> getGuiExtraAreas() {
                return CraftTreeOverlay.LIVE.extraAreas();
            }
        });
    }

    private record PickScreenProperties(int guiLeft, int guiTop, int guiXSize, int guiYSize,
                                        int screenWidth, int screenHeight) implements IGuiProperties {
        @Override
        public Class<? extends Screen> screenClass() {
            return CraftTreePickScreen.class;
        }
    }
}
