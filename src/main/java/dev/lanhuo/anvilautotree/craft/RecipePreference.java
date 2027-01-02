package dev.lanhuo.anvilautotree.craft;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class RecipePreference {
    public static final int MAX_ENTRIES = 256;

    /** Per-order opt-out, carried in the same output preference as a manual recipe. */
    public static final ResourceLocation CANCELLED = ResourceLocation.fromNamespaceAndPath("anvilautotree", "stock_only");

    public static boolean cancelled(Map<String, ResourceLocation> choices, ItemStack output) {
        return !choices.isEmpty() && CANCELLED.equals(choices.get(recipe(output)));
    }

    private RecipePreference() {}

    public static String recipe(ItemStack output) {
        return recipe(item(output));
    }

    public static String recipe(ResourceLocation item) {
        return "recipe/" + item;
    }

    /** A remembered route is a first choice. Only recipe/ entries restrict the search. */
    public static String defaultRecipe(ResourceLocation item) {
        return "default/" + item;
    }

    public static String ingredient(ResourceLocation recipe, int slot) {
        return "ingredient/" + recipe + "/" + slot;
    }

    // All occurrences of the same ingredient share one preference, including legacy per-slot settings.
    public static List<Integer> group(Recipe<?> recipe, int slot) {
        var inputs = RecipeData.ingredients(recipe);
        var selected = inputs.get(slot);
        var slots = new ArrayList<Integer>();
        for (int i = 0; i < inputs.size(); i++) {
            if (inputs.get(i).equals(selected)) slots.add(i);
        }
        return slots;
    }

    public static ResourceLocation preferred(Map<String, ResourceLocation> preferences, ResourceLocation id,
                                       List<Integer> group) {
        for (var slot : group) {
            var chosen = preferences.get(ingredient(id, slot));
            if (chosen != null) return chosen;
        }
        return null;
    }

    public static boolean supports(Recipe<?> recipe) {
        return !recipe.isSpecial() && (recipe instanceof ShapedRecipe || recipe instanceof ShapelessRecipe
            || recipe instanceof StonecutterRecipe);
    }

    static boolean supportsDirectCraft(Recipe<?> recipe) {
        if (recipe.isSpecial()) return false;
        if (recipe.getClass() == ShapedRecipe.class || recipe.getClass() == ShapelessRecipe.class
            || recipe.getClass() == StonecutterRecipe.class) return true;

        String type = recipe.getClass().getName();
        if (!type.equals("dev.latvian.mods.kubejs.recipe.special.ShapedKubeJSRecipe")
            && !type.equals("dev.latvian.mods.kubejs.recipe.special.ShapelessKubeJSRecipe")) return false;
        try {
            var actions = recipe.getClass().getMethod("kjs$getIngredientActions").invoke(recipe);
            var modifier = recipe.getClass().getMethod("kjs$getModifyResult").invoke(recipe);
            return actions instanceof List<?> list && list.isEmpty()
                && (modifier == null || "".equals(modifier));
        } catch (ReflectiveOperationException | LinkageError exception) {
            return false;
        }
    }

    /** Pick an existing ingredient, preserving its count and components. */
    public static ItemStack representative(List<ItemStack> options) {
        if (options.isEmpty()) return ItemStack.EMPTY;
        var first = options.getFirst();
        if (options.size() == 1) return first;
        // Respect the recipe's own order for arbitrary alternatives. Color tags
        // may be flattened in registry or ID order by the processing provider.
        for (var stack : options) {
            var id = item(stack);
            if (!id.getPath().startsWith("white_")) continue;
            var base = id.getPath().substring("white_".length());
            boolean colored = false;
            for (var candidate : options) {
                var other = item(candidate);
                if (!other.getNamespace().equals(id.getNamespace())) continue;
                var name = other.getPath();
                if (name.equals(base)) return candidate;
                if (candidate != stack && name.endsWith("_" + base)) {
                    var prefix = name.substring(0, name.length() - base.length() - 1);
                    if (net.minecraft.world.item.DyeColor.byName(prefix, null) != null) colored = true;
                }
            }
            if (colored) return stack;
        }
        return first;
    }

    public static ResourceLocation item(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem());
    }
}
