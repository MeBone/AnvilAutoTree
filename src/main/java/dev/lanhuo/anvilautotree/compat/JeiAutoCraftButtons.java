package dev.lanhuo.anvilautotree.compat;

import dev.dubhe.anvilcraft.client.gui.screen.StorageMenu;
import dev.dubhe.anvilcraft.integration.jei.category.FrostSmithingCategory;
import dev.dubhe.anvilcraft.recipe.multiblock.Multiblock4DRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockConversionRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockRecipe;
import dev.dubhe.anvilcraft.recipe.sync.RecipesRecord;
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
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferManager;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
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
        public void draw(GuiGraphicsExtractor graphics, int x, int y) {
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
                    var recipes = level == null ? null : RecipesRecord.getRecipes(level);
                    if (recipes == null) return null;
                    var matched = recipes.values().stream().filter(h -> h.value().equals(frost.recipe())).findFirst();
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
            Target target = target();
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
            Target target = target();
            var player = Minecraft.getInstance().player;
            if (target == null || player == null || !canPlan(target, player)) {
                return false;
            }
            if (!input.isSimulate()) {
                if (!(layout.getRecipe() instanceof RecipeHolder<?> holder)) return false;
                boolean max = Minecraft.getInstance().hasShiftDown();
                AutoCraftClient.plan(target.screen().getMenu(), target.source(), holder, player,
                    target.transfers() == null ? null : who -> target.transfers()
                        .transferRecipe(target.screen(), layout, who, max, true).isEmpty());
                if (runtime.get().getGuiRuntime().getRecipesGui() instanceof Screen recipes
                    && Minecraft.getInstance().gui.screen() == recipes) {
                    recipes.onClose();
                }
            }
            return true;
        }

        private boolean canPlan(Target target, Player player) {
            if (player == null || AutoCraftJeiPlugin.craftingLocked()) return false;
            if (target.transfers() == null) return true;
            // Keep the original JEI layout, parent container and transfer context for both checks and replay.
            return target.transfers().transferRecipe(target.screen(), layout, player, false, false)
                .filter(error -> error.getType() == IRecipeTransferError.Type.INTERNAL).isEmpty();
        }

        private Target target() {
            IJeiRuntime jei = runtime.get();
            if (jei == null || !AutoCraftClient.serverSupportsCrafting() || Minecraft.getInstance().player == null
                || !(jei.getGuiRuntime().getRecipesGui().getParentScreen().orElse(null) instanceof AbstractContainerScreen<?> screen)) {
                return null;
            }
            var menu = screen.getMenu();
            var source = StorageRecipeTransfer.sourcePosition(menu).orElse(null);
            if (source == null) return null;
            if (CrateSources.isCrate(Minecraft.getInstance().level, source)) return new Target(screen, null, source);
            var transfers = jei.getRecipeTransferManager();
            if (transfers.getRecipeTransferHandler(menu, layout.getRecipeCategory()).isEmpty()) return null;
            return new Target(screen, transfers, source);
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
                    var variants = new HashMap<String, Identifier>();
                    if (layout.getRecipe() instanceof FrostSmithingCategory.Display frost) {
                        variants.put(SmithingWork.INPUT, RecipePreference.item(frost.input()));
                        layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.OUTPUT).stream()
                            .flatMap(slot -> slot.getDisplayedItemStack().stream()).findFirst()
                            .ifPresent(s -> variants.put(SmithingWork.OUTPUT, RecipePreference.item(s)));
                    } else if (recipe.value() instanceof SmithingTrimRecipe trim) {
                        for (var slot : layout.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.INPUT)) {
                            slot.getDisplayedItemStack().ifPresent(s -> {
                                if (trim.baseIngredient().test(s)) variants.put(SmithingWork.INPUT, RecipePreference.item(s));
                                if (trim.additionIngredient().filter(i -> i.test(s)).isPresent())
                                    variants.put(SmithingWork.ADDITION, RecipePreference.item(s));
                            });
                        }
                    }
                    AutoCraftClient.planSmithing(menu, pos, recipe, minecraft.player, variants);
                } else {
                    AutoCraftClient.plan(menu, pos, recipe, minecraft.player, null);
                }
                if (runtime.get().getGuiRuntime().getRecipesGui() instanceof Screen recipes
                    && minecraft.gui.screen() == recipes) recipes.onClose();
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

    private record Target(AbstractContainerScreen<?> screen, IRecipeTransferManager transfers, BlockPos source) {
    }
}
