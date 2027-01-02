package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.recipe.multiblock.Multiblock4DRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockRecipe;
import dev.dubhe.anvilcraft.recipe.sync.RecipesRecord;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Optional;

public final class RecipeData {
    private RecipeData() {}

    public static ResourceKey<Recipe<?>> key(Identifier id) {
        return ResourceKey.create(Registries.RECIPE, id);
    }

    public static Identifier processType(Level level, Identifier id) {
        var map = RecipesRecord.getRecipes(level);
        var holder = map == null ? null : map.byKey(key(id));
        if (holder == null) return id;
        var type = BuiltInRegistries.RECIPE_TYPE.getKey(holder.value().getType());
        return type == null ? id : type;
    }

    public static Component processName(Level level, Identifier id) {
        var type = processType(level, id);
        return switch (type.toString()) {
            case "minecraft:smelting" -> Component.translatable("block.minecraft.furnace");
            case "minecraft:blasting" -> Component.translatable("block.minecraft.blast_furnace");
            case "minecraft:smoking" -> Component.translatable("block.minecraft.smoker");
            case "minecraft:campfire_cooking" -> Component.translatable("block.minecraft.campfire");
            default -> Component.translatableWithFallback("gui." + type.getNamespace() + ".category." + type.getPath(),
                type.toString());
        };
    }

    public static List<Optional<Ingredient>> ingredients(Recipe<?> recipe) {
        if (recipe instanceof ShapedRecipe shaped) return shaped.getIngredients();
        return recipe.placementInfo().ingredients().stream().map(Optional::of).toList();
    }

    public static List<ItemStack> options(Ingredient ingredient, Level level) {
        return ingredient.display().resolveForStacks(SlotDisplayContext.fromLevel(level));
    }

    public static ItemStack result(Recipe<?> recipe, Level level) {
        return switch (recipe) {
            case dev.dubhe.anvilcraft.recipe.multiple.BaseMultipleToOneSmithingRecipe smith -> smith.getResult().result().create();
            case MultiblockRecipe multiblock -> multiblock.getResultItem();
            case Multiblock4DRecipe phased -> phased.getResultItem();
            default -> recipe.display().isEmpty() ? ItemStack.EMPTY
                : recipe.display().getFirst().result().resolveForFirstStack(SlotDisplayContext.fromLevel(level));
        };
    }
}
