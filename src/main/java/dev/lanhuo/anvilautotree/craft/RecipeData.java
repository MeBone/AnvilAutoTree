package dev.lanhuo.anvilautotree.craft;

import java.util.List;
import java.util.Optional;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

public final class RecipeData {
    private RecipeData() {}

    public static List<Optional<Ingredient>> ingredients(Recipe<?> recipe) {
        return recipe.getIngredients().stream().map(i -> i.isEmpty() ? Optional.<Ingredient>empty() : Optional.of(i)).toList();
    }

    public static List<ItemStack> options(Ingredient ingredient, Level level) {
        return List.of(ingredient.getItems());
    }

    public static ItemStack result(Recipe<?> recipe, Level level) {
        return recipe.getResultItem(level.registryAccess());
    }
}
