package dev.lanhuo.anvilautotree.mixin;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Keep the real crafting holder for transfer. Only a spawn egg usage query reveals it. */
@Pseudo
@Mixin(targets = "mezz.jei.library.recipes.RecipeManagerInternal", remap = false)
abstract class JeiPigVisibilityMixin {
    @Inject(method = "isRecipeVisible(Lmezz/jei/library/recipes/collect/RecipeTypeData;Ljava/lang/Object;Lmezz/jei/api/recipe/IFocusGroup;)Z",
        at = @At("HEAD"), cancellable = true, require = 0)
    private void anvilautotree$showPig(@Coerce Object category, Object recipe, IFocusGroup focus,
                                       CallbackInfoReturnable<Boolean> result) {
        if (recipe instanceof RecipeHolder<?> holder && AnvilAutoTree.PIG_RECIPE.equals(holder.id().identifier())) {
            result.setReturnValue(focus.getItemStackFocuses(RecipeIngredientRole.INPUT)
                .anyMatch(f -> f.getTypedValue().getIngredient().is(Items.PIG_SPAWN_EGG)));
        }
    }
}
