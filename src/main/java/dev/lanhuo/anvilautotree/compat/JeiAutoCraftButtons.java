package dev.lanhuo.anvilautotree.compat;

import dev.dubhe.anvilcraft.client.gui.screen.StorageMenu;
import dev.dubhe.anvilcraft.integration.jei.category.FrostSmithingCategory;
import dev.dubhe.anvilcraft.recipe.multiblock.Multiblock4DRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockConversionRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockRecipe;
import dev.lanhuo.anvilautotree.api.CrateSources;
import dev.lanhuo.anvilautotree.api.ProcessingIntegration;
import dev.lanhuo.anvilautotree.client.AutoCraftClient;
import dev.lanhuo.anvilautotree.craft.RecipePreference;
import dev.lanhuo.anvilautotree.craft.SmithingWork;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.buttons.IButtonState;
import mezz.jei.api.gui.buttons.IIconButtonController;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.inputs.IJeiUserInput;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.advanced.IRecipeButtonControllerFactory;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.SmithingTrimRecipe;

import java.util.HashMap;
import java.util.Optional;
import java.util.function.Supplier;

final class JeiAutoCraftButtons {
    private static final IDrawable PURPLE_PLUS = new IDrawable() {
        @Override
        public int getWidth() {
            return 10;
        }

        @Override
        public int getHeight() {
            return 10;
        }

        @Override
        public void draw(GuiGraphics graphics, int x, int y) {
            graphics.fill(x + 3, y, x + 7, y + 10, 0xFF422967);
            graphics.fill(x, y + 3, x + 10, y + 7, 0xFF422967);
            graphics.fill(x + 4, y + 1, x + 6, y + 9, 0xFFCB92FF);
            graphics.fill(x + 1, y + 4, x + 9, y + 6, 0xFFCB92FF);
        }
    };

    private JeiAutoCraftButtons() {
    }

    static void register(IAdvancedRegistration registration, Supplier<IJeiRuntime> runtime) {
        registration.addRecipeButtonFactory(new IRecipeButtonControllerFactory() {
            @Override
            public <R> IIconButtonController createButtonController(IRecipeLayoutDrawable<R> layout) {
                var extension = RecipeButtonExtensions.create(layout, runtime);
                if (extension != null) return extension;
                var type = layout.getRecipeCategory().getRecipeType();
                if (layout.getRecipe() instanceof FrostSmithingCategory.Display frost) {
                    var level = Minecraft.getInstance().level;
                    var recipes = level == null ? null : level.getRecipeManager().getRecipes();
                    if (recipes == null) return null;
                    var matched = recipes.stream().filter(h -> h.value().equals(frost.recipe())).findFirst();
                    return matched.isPresent() ? new DirectButton(matched.get(), runtime, layout) : null;
                }
                if (!(layout.getRecipe() instanceof RecipeHolder<?> holder)) {
                    return null;
                }
                if (holder.value() instanceof MultiblockRecipe || holder.value() instanceof MultiblockConversionRecipe
                    || holder.value() instanceof Multiblock4DRecipe) {
                    return new DirectButton(holder, runtime, layout);
                }
                if (SmithingWork.supports(holder.value())
                    || ProcessingIntegration.supports(holder.value(), Minecraft.getInstance().level)) {
                    return new DirectButton(holder, runtime, layout);
                }
                if (!type.equals(RecipeTypes.CRAFTING) && !type.equals(RecipeTypes.STONECUTTING)) {
                    return null;
                }
                return new AutoCraftButton<>(layout, runtime);
            }
        });
    }

    private record AutoCraftButton<R>(IRecipeLayoutDrawable<R> layout, Supplier<IJeiRuntime> runtime)
        implements IIconButtonController {
        @Override
        public void initState(IButtonState state) {
            state.setIcon(PURPLE_PLUS);
        }

        @Override
        public void updateState(IButtonState state) {
            Target<R> target = target();
            state.setVisible(target != null);
            state.setActive(target != null && canPlan(target, Minecraft.getInstance().player));
        }

        @Override
        public void getTooltips(ITooltipBuilder tooltip) {
            tooltip.add(Component.translatable(AutoCraftJeiPlugin.craftingLocked()
                ? "anvilautotree.error.not_unlocked" : "anvilautotree.jei.open_tree"));
        }

        @Override
        public boolean onPress(IJeiUserInput input) {
            Target<R> target = target();
            var player = Minecraft.getInstance().player;
            if (target == null || player == null || !canPlan(target, player)) {
                return false;
            }
            if (!input.isSimulate()) {
                if (target.crate() != null && layout.getRecipe() instanceof RecipeHolder<?> holder) {
                    AutoCraftClient.plan(target.menu(), target.crate(), holder, player, null);
                } else {
                    target.transfer().startPlan(target.menu(), layout.getRecipe(), layout.getRecipeSlotsView(),
                        player, Screen.hasShiftDown());
                }
                if (runtime.get().getGuiRuntime().getRecipesGui() instanceof Screen recipes
                    && Minecraft.getInstance().screen == recipes) {
                    recipes.onClose();
                }
            }
            return true;
        }

        private boolean canPlan(Target<R> target, Player player) {
            return player != null && !AutoCraftJeiPlugin.craftingLocked()
                && (target.crate() != null || target.transfer().canPlan(target.menu(), layout.getRecipe(),
                    layout.getRecipeSlotsView(), player));
        }

        private Target<R> target() {
            IJeiRuntime jei = runtime.get();
            if (jei == null || !AutoCraftClient.serverSupportsCrafting() || Minecraft.getInstance().player == null
                || !(jei.getGuiRuntime().getRecipesGui().getParentScreen().orElse(null) instanceof AbstractContainerScreen<?> screen)) {
                return null;
            }
            AbstractContainerMenu menu = screen.getMenu();
            return target(menu, jei);
        }

        private Target<R> target(AbstractContainerMenu menu, IJeiRuntime jei) {
            var source = StorageRecipeTransfer.sourcePosition(menu);
            if (source.isEmpty()) return null;
            if (CrateSources.isCrate(Minecraft.getInstance().level, source.get())) {
                return new Target<>(menu, null, source.get());
            }
            var handler = jei.getRecipeTransferManager().getRecipeTransferHandler(menu, layout.getRecipeCategory()).orElse(null);
            if (handler == null) return null;
            var wrapped = StorageRecipeTransfer.wrap(menu, layout.getRecipeCategory().getRecipeType(), handler);
            return wrapped instanceof StorageRecipeTransfer<AbstractContainerMenu, R> transfer ? new Target<>(menu, transfer, null) : null;
        }
    }

    private record DirectButton(RecipeHolder<?> recipe, Supplier<IJeiRuntime> runtime, IRecipeLayoutDrawable<?> layout)
        implements IIconButtonController {
        @Override
        public void initState(IButtonState state) {
            state.setIcon(PURPLE_PLUS);
        }

        @Override
        public void updateState(IButtonState state) {
            var menu = menu();
            boolean available = menu != null && position(menu).isPresent();
            state.setVisible(available);
            state.setActive(available && !AutoCraftJeiPlugin.craftingLocked());
        }

        @Override
        public boolean onPress(IJeiUserInput input) {
            var menu = menu();
            var minecraft = Minecraft.getInstance();
            if (menu == null || minecraft.player == null || AutoCraftJeiPlugin.craftingLocked()) return false;
            var pos = position(menu).orElse(null);
            if (pos == null) return false;
            if (!input.isSimulate()) {
                if (SmithingWork.supports(recipe.value())) {
                    var variants = new HashMap<String, ResourceLocation>();
                    if (layout.getRecipe() instanceof FrostSmithingCategory.Display frost) {
                        variants.put(SmithingWork.INPUT, RecipePreference.item(frost.input()));
                        layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.OUTPUT).stream()
                            .flatMap(slot -> slot.getDisplayedItemStack().stream()).findFirst()
                            .ifPresent(s -> variants.put(SmithingWork.OUTPUT, RecipePreference.item(s)));
                    } else if (recipe.value() instanceof SmithingTrimRecipe trim) {
                        for (var slot : layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.INPUT)) {
                            slot.getDisplayedItemStack().ifPresent(s -> {
                                if (trim.isBaseIngredient(s)) variants.put(SmithingWork.INPUT, RecipePreference.item(s));
                                if (trim.isAdditionIngredient(s))
                                    variants.put(SmithingWork.ADDITION, RecipePreference.item(s));
                            });
                        }
                    }
                    AutoCraftClient.planSmithing(menu, pos, recipe, minecraft.player, variants);
                } else {
                    AutoCraftClient.plan(menu, pos, recipe, minecraft.player, null);
                }
                if (runtime.get().getGuiRuntime().getRecipesGui() instanceof Screen recipes
                    && minecraft.screen == recipes) recipes.onClose();
            }
            return true;
        }

        @Override
        public void getTooltips(ITooltipBuilder tooltip) {
            tooltip.add(Component.translatable(AutoCraftJeiPlugin.craftingLocked()
                ? "anvilautotree.error.not_unlocked" : "anvilautotree.jei.open_tree"));
        }

        private AbstractContainerMenu menu() {
            var jei = runtime.get();
            return jei != null && AutoCraftClient.serverSupportsCrafting()
                && jei.getGuiRuntime().getRecipesGui().getParentScreen().orElse(null) instanceof AbstractContainerScreen<?> screen
                ? screen.getMenu() : null;
        }

        private Optional<BlockPos> position(AbstractContainerMenu menu) {
            var level = Minecraft.getInstance().level;
            if (SmithingWork.supports(recipe.value())
                && !(menu instanceof StorageMenu)) return Optional.empty();
            return StorageRecipeTransfer.sourcePosition(menu).filter(pos -> level != null
                && (recipe.value() instanceof dev.dubhe.anvilcraft.recipe.multiblock.IMultiblockRecipe
                    || !CrateSources.isCrate(level, pos)));
        }
    }

    private record Target<R>(
        AbstractContainerMenu menu,
        StorageRecipeTransfer<AbstractContainerMenu, R> transfer,
        BlockPos crate
    ) {
    }
}
