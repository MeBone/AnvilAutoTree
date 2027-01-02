package dev.lanhuo.anvilautotree.client;

import dev.dubhe.anvilcraft.recipe.anvil.wrap.AbstractProcessRecipe;
import dev.dubhe.anvilcraft.recipe.anvil.wrap.ItemCompressRecipe;
import dev.dubhe.anvilcraft.recipe.anvil.wrap.ItemCrushRecipe;
import dev.dubhe.anvilcraft.recipe.sync.RecipesRecord;
import dev.lanhuo.anvilautotree.craft.RecipeData;
import dev.lanhuo.anvilautotree.craft.StackKey;
import dev.lanhuo.anvilautotree.craft.StandaloneProcessingProvider;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.loot.providers.number.ints.BinomialDistributionGenerator;
import net.minecraft.world.level.storage.loot.providers.number.ints.ConstantValue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Lossless, single-material conversions, rebuilt only when synced recipes change. */
final class ReversibleRecipes {
    record Edge(Identifier recipe, StackKey output, StackKey input) {}
    private record Conversion(Edge edge, int consumed, int produced) {}
    private static final Map<RecipeMap, Set<Edge>> CACHE = Collections.synchronizedMap(new WeakHashMap<>());

    private ReversibleRecipes() {}

    static Set<Edge> at(Level level) {
        var recipes = level == null ? null : RecipesRecord.getRecipes(level);
        return recipes == null ? Set.of() : CACHE.computeIfAbsent(recipes, map -> index(level, map));
    }

    private static Set<Edge> index(Level level, RecipeMap recipes) {
        var conversions = new ArrayList<Conversion>();
        for (var holder : recipes.values()) {
            var recipe = holder.value();
            if (recipe.getClass() != ShapedRecipe.class && recipe.getClass() != ShapelessRecipe.class
                && recipe.getClass() != StonecutterRecipe.class) continue;
            try {
                var slots = new ArrayList<List<ItemStack>>();
                for (var ingredient : RecipeData.ingredients(recipe)) {
                    if (ingredient.isEmpty()) continue;
                    slots.add(RecipeData.options(ingredient.get(), level).stream().filter(stack -> {
                        var remainder = stack.getItem().getCraftingRemainder(stack);
                        return remainder == null || remainder.create().isEmpty();
                    }).map(stack -> stack.copyWithCount(1)).toList());
                }
                add(conversions, holder.id().identifier(), RecipeData.result(recipe, level), slots);
            } catch (RuntimeException | LinkageError ignored) {
                // Custom or incomplete recipe displays do not prove a reversible conversion.
            }
        }
        for (var choice : StandaloneProcessingProvider.INSTANCE.choices(level)) {
            var holder = recipes.byKey(RecipeData.key(choice.id()));
            if (holder == null || !(holder.value() instanceof AbstractProcessRecipe<?> process)
                || process.getClass() != ItemCompressRecipe.class && process.getClass() != ItemCrushRecipe.class
                || process.getProperty().isConsumeInputBlocks()
                || process.getCatalysts() != null && !process.getCatalysts().isEmpty()
                || process.getResultItems().size() != 1) continue;
            var count = process.getResultItems().getFirst().count();
            boolean deterministic = count instanceof ConstantValue
                || count instanceof BinomialDistributionGenerator binomial
                    && binomial.n().value() instanceof ConstantValue
                    && binomial.p().value() instanceof net.minecraft.world.level.storage.loot.providers.number.floats.ConstantValue chance
                    && chance.value() == 1.0F;
            if (deterministic) {
                try {
                    add(conversions, choice.id(), choice.output(), choice.slots());
                } catch (RuntimeException ignored) {
                    // Oversized or ambiguous custom counts cannot establish a safe round trip.
                }
            }
        }
        var byOutput = new HashMap<StackKey, List<Conversion>>();
        for (var conversion : conversions) {
            byOutput.computeIfAbsent(conversion.edge().output(), ignored -> new ArrayList<>()).add(conversion);
        }
        var reversible = new HashSet<Edge>();
        for (var forward : conversions) {
            for (var reverse : byOutput.getOrDefault(forward.edge().input(), List.of())) {
                if (reverse.edge().input().equals(forward.edge().output())
                    && (long) forward.produced() * reverse.produced() == (long) forward.consumed() * reverse.consumed()) {
                    reversible.add(forward.edge());
                    break;
                }
            }
        }
        return Set.copyOf(reversible);
    }

    private static void add(List<Conversion> conversions, Identifier recipe, ItemStack output,
                            List<List<ItemStack>> slots) {
        if (output.isEmpty() || slots.isEmpty()) return;
        Map<StackKey, Integer> common = null;
        for (var slot : slots) {
            var options = new HashMap<StackKey, Integer>();
            for (var stack : slot) {
                if (!stack.isEmpty()) options.putIfAbsent(StackKey.of(stack), stack.getCount());
            }
            if (common == null) common = new HashMap<>(options);
            else {
                common.keySet().retainAll(options.keySet());
                common.replaceAll((key, count) -> Math.addExact(count, options.get(key)));
            }
            if (common.isEmpty()) return;
        }
        var outputKey = StackKey.of(output);
        for (var entry : common.entrySet()) {
            if (!entry.getKey().equals(outputKey)) {
                conversions.add(new Conversion(new Edge(recipe, outputKey, entry.getKey()), entry.getValue(), output.getCount()));
            }
        }
    }
}
