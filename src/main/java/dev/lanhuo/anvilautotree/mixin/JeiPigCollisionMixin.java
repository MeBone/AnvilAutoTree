package dev.lanhuo.anvilautotree.mixin;

import dev.anvilcraft.lib.v2.util.predicate.BlockStatePredicate;
import dev.dubhe.anvilcraft.integration.jei.util.JeiBlockIngredientUtil;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.compat.AutoCraftJeiPlugin;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.IRecipeSlotBuilder;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.util.List;

/** The native preview normally creates a bare block stack and loses the captured mob. */
@Pseudo
@Mixin(targets = "dev.dubhe.anvilcraft.integration.jei.category.AnvilCollisionCraftCategory", remap = false)
abstract class JeiPigCollisionMixin {
    @Redirect(
        method = "setRecipe(Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Lnet/minecraft/world/item/crafting/RecipeHolder;"
            + "Lmezz/jei/api/recipe/IFocusGroup;)V",
        at = @At(
            value = "INVOKE",
            target = "Ldev/dubhe/anvilcraft/integration/jei/util/JeiBlockIngredientUtil;addInputSlot("
                + "Lmezz/jei/api/gui/builder/IRecipeLayoutBuilder;Ljava/lang/String;IIII"
                + "Ldev/anvilcraft/lib/v2/util/predicate/BlockStatePredicate;)Lmezz/jei/api/gui/builder/IRecipeSlotBuilder;"
        ),
        require = 0
    )
    private IRecipeSlotBuilder anvilautotree$showCapturedPig(
        IRecipeLayoutBuilder builder, String name, int x, int y, int width, int height, BlockStatePredicate input,
        IRecipeLayoutBuilder layout, RecipeHolder<?> holder, IFocusGroup focus
    ) {
        if (AnvilAutoTree.PIG_RECIPE.equals(holder.id().identifier())) {
            var amber = AutoCraftJeiPlugin.focusedPigAmber(focus);
            if (amber.isPresent()) {
                return JeiBlockIngredientUtil.addSlot(builder, RecipeIngredientRole.INPUT, name, x, y, width, height,
                    List.of(amber.get().copyWithCount(1)));
            }
        }
        return JeiBlockIngredientUtil.addInputSlot(builder, name, x, y, width, height, input);
    }
}
