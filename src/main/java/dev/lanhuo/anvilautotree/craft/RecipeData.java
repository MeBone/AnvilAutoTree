package dev.lanhuo.anvilautotree.craft;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Optional;

public final class RecipeData {
    private RecipeData() {}

    public static ResourceLocation processType(Level level, ResourceLocation id) {
        var map = level.getRecipeManager();
        var holder = map == null ? null : map.byKey(id).orElse(null);
        if (holder == null) return id;
        var type = BuiltInRegistries.RECIPE_TYPE.getKey(holder.value().getType());
        return type == null ? id : type;
    }

    public static Component processName(Level level, ResourceLocation id) {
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
        return recipe.getIngredients().stream().map(i -> i.isEmpty() ? Optional.<Ingredient>empty() : Optional.of(i)).toList();
    }

    public static List<ItemStack> options(Ingredient ingredient, Level level) {
        return List.of(ingredient.getItems());
    }

    public static ItemStack result(Recipe<?> recipe, Level level) {
        return recipe.getResultItem(level.registryAccess());
    }
}
