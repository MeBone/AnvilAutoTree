package dev.lanhuo.anvilautotree.mixin;

import dev.emi.emi.api.recipe.EmiRecipe;
import dev.emi.emi.api.stack.EmiStack;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.compat.PigAmber;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/** Apply the same discovery rule to collision recipes exposed through EMI bridges. */
@Pseudo
@Mixin(targets = "dev.emi.emi.registry.EmiRecipes$Manager", remap = false)
abstract class EmiPigVisibilityMixin {
    @Inject(method = "getRecipes()Ljava/util/List;", at = @At("RETURN"), cancellable = true, require = 0)
    private void anvilautotree$catalog(CallbackInfoReturnable<List<EmiRecipe>> result) {
        anvilautotree$hidePig(result);
    }

    @Inject(method = "getRecipes(Ldev/emi/emi/api/recipe/EmiRecipeCategory;)Ljava/util/List;",
        at = @At("RETURN"), cancellable = true, require = 0)
    private void anvilautotree$category(dev.emi.emi.api.recipe.EmiRecipeCategory category,
                                         CallbackInfoReturnable<List<EmiRecipe>> result) {
        anvilautotree$hidePig(result);
    }

    @Inject(method = "getRecipesByInput", at = @At("RETURN"), cancellable = true, require = 0)
    private void anvilautotree$usages(EmiStack input, CallbackInfoReturnable<List<EmiRecipe>> result) {
        if (!PigAmber.matches(input.getItemStack())) anvilautotree$hidePig(result);
    }

    @Inject(method = "getRecipesByOutput", at = @At("RETURN"), cancellable = true, require = 0)
    private void anvilautotree$recipes(EmiStack output, CallbackInfoReturnable<List<EmiRecipe>> result) {
        if (output.getItemStack().is(AnvilAutoTree.PIG.get())) anvilautotree$hidePig(result);
    }

    @Unique
    private static void anvilautotree$hidePig(CallbackInfoReturnable<List<EmiRecipe>> result) {
        var recipes = result.getReturnValue();
        for (var recipe : recipes) {
            if (AnvilAutoTree.PIG_RECIPE.equals(recipe.getId())) {
                var visible = new ArrayList<>(recipes);
                visible.removeIf(r -> AnvilAutoTree.PIG_RECIPE.equals(r.getId()));
                result.setReturnValue(visible);
                return;
            }
        }
    }
}
