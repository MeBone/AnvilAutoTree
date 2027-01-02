package dev.lanhuo.anvilautotree.craft;

import dev.anvilcraft.lib.v2.util.predicate.ChanceItemStack;
import dev.anvilcraft.lib.v2.util.predicate.ItemIngredientPredicate;
import dev.dubhe.anvilcraft.recipe.ChargerChargingRecipe;
import dev.dubhe.anvilcraft.recipe.anvil.collision.AnvilCollisionCraftRecipe;
import dev.dubhe.anvilcraft.recipe.anvil.predicate.block.HasAnvil;
import dev.dubhe.anvilcraft.recipe.anvil.wrap.AbstractProcessRecipe;
import dev.dubhe.anvilcraft.recipe.anvil.wrap.BlockCrushRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.IMultiblockRecipe;
import dev.dubhe.anvilcraft.recipe.sync.RecipesRecord;
import dev.lanhuo.anvilautotree.api.ProcessingIntegration;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.loot.providers.number.ints.BinomialDistributionGenerator;
import net.minecraft.world.level.storage.loot.providers.number.ints.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.ints.ContextIntProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Reads processing recipes that can be represented by a package of items without a golem. */
public final class StandaloneProcessingProvider implements ProcessingIntegration.Provider {
    public static final StandaloneProcessingProvider INSTANCE = new StandaloneProcessingProvider();

    private record Parts(ItemStack output, List<List<ItemStack>> slots) {}

    private record Index(Map<Identifier, ProcessingIntegration.Choice> recipes,
                         Map<StackKey, List<ProcessingIntegration.Choice>> outputs) {}
    private static final Index EMPTY = new Index(Map.of(), Map.of());
    private static final Map<RecipeMap, Index> CACHE =
        Collections.synchronizedMap(new WeakHashMap<>());

    private StandaloneProcessingProvider() {}

    @Override
    public boolean supports(Recipe<?> recipe, Level level) {
        return level != null && describe(recipe, level) != null;
    }

    @Override
    public List<ProcessingIntegration.Choice> choices(Level level) {
        return List.copyOf(index(level).recipes().values());
    }

    @Override
    public List<ProcessingIntegration.Choice> choicesFor(Level level, ItemStack output) {
        return index(level).outputs().getOrDefault(StackKey.of(output), List.of());
    }

    @Override
    public java.util.Optional<ProcessingIntegration.Choice> byId(Level level, Identifier id) {
        return java.util.Optional.ofNullable(index(level).recipes().get(id));
    }

    // The client has a synced RecipeMap, not the server's RecipeManager.
    // Key the index by the map so a datapack reload also replaces the choices.
    private static Index index(Level level) {
        var recipes = level == null ? null : RecipesRecord.getRecipes(level);
        if (recipes == null) return EMPTY;
        return CACHE.computeIfAbsent(recipes, map -> {
            var byId = new HashMap<Identifier, ProcessingIntegration.Choice>();
            var outputs = new HashMap<StackKey, List<ProcessingIntegration.Choice>>();
            for (var holder : map.values()) {
                var entry = choice(holder, level);
                if (entry == null) continue;
                byId.put(entry.id(), entry);
                outputs.computeIfAbsent(StackKey.of(entry.output()), ignored -> new ArrayList<>()).add(entry);
            }
            outputs.replaceAll((key, entries) -> List.copyOf(entries));
            return new Index(byId, outputs);
        });
    }

    private static ProcessingIntegration.Choice choice(RecipeHolder<?> holder, Level level) {
        Parts parts = describe(holder.value(), level);
        if (parts == null) return null;
        return new ProcessingIntegration.Choice(holder.id().identifier(), parts.output(), parts.slots());
    }

    private static Parts describe(Recipe<?> recipe, Level level) {
        if (recipe == null || level == null || recipe instanceof CraftingRecipe
            || recipe instanceof StonecutterRecipe || recipe instanceof IMultiblockRecipe
            || SmithingWork.supports(recipe)) return null;
        try {
            if (recipe instanceof ChargerChargingRecipe charging) {
                var inputs = RecipeData.options(charging.ingredient(), level);
                var output = charging.result().create();
                return inputs.isEmpty() || output.isEmpty() ? null : new Parts(output, List.of(inputs));
            }
            if (recipe instanceof AbstractCookingRecipe cooking) {
                var inputs = RecipeData.options(cooking.input(), level);
                if (inputs.isEmpty()) return null;
                var output = cooking.assemble(new SingleRecipeInput(inputs.getFirst()));
                return output.isEmpty() ? null : new Parts(output, List.of(inputs));
            }
            if (recipe instanceof BlockCrushRecipe crush) return blockCrush(crush);
            if (recipe instanceof AbstractProcessRecipe<?> process) return process(process);
            if (recipe instanceof AnvilCollisionCraftRecipe collision) return collision(collision);
            return generic(recipe, level);
        } catch (RuntimeException | LinkageError exception) {
            return null;
        }
    }

    // Crushing replaces the placed block. Only the source block goes in the manual package.
    private static Parts blockCrush(BlockCrushRecipe recipe) {
        var property = recipe.getProperty();
        if (!property.isConsumeInputBlocks() || property.isCopyBlockProperties()
            || recipe.getInputBlocks().size() != 1 || recipe.getResultBlocks().size() != 1
            || !recipe.getInputItems().isEmpty() || !recipe.getDiffInputItems().isEmpty()
            || !recipe.getCatalysts().isEmpty() || !recipe.getResultItems().isEmpty()
            || !HasAnvil.DEFAULT.equals(recipe.getHasAnvil()) || recipe.getHasCauldron() != null
            || recipe.getProduceHeat() != null || !property.getExtraOutcomes().isEmpty()) return null;
        var input = recipe.getFirstInputBlock();
        var result = recipe.getFirstResultBlock();
        if (input.requiresBlockEntity() || !input.getProperties().isEmpty()
            || !(result.chance() instanceof net.minecraft.world.level.storage.loot.providers.number.floats.ConstantValue chance)
            || chance.value() != 1.0F || result.nbt() != null && !result.nbt().isEmpty()) return null;
        var output = new ItemStack(result.state().getBlock());
        if (output.isEmpty()) return null;
        var options = blockOptions(input).stream().filter(stack -> stack.canFitInsideContainerItems()
            && !ItemStack.isSameItemSameComponents(stack, output)).toList();
        return options.isEmpty() ? null : new Parts(output, List.of(options));
    }

    private static Parts process(AbstractProcessRecipe<?> recipe) {
        if (recipe.getInputItems().isEmpty() || recipe.getInputBlocks().size() > 1
            || recipe.getResultItems().isEmpty()
            || recipe.getCatalysts() != null && !recipe.getCatalysts().isEmpty()
            || recipe.getProperty().isConsumeInputBlocks()
            || recipe.getHasCauldron() == null && recipe.getInputBlocks().isEmpty()) return null;
        var slots = new ArrayList<List<ItemStack>>();
        for (var ingredient : recipe.getInputItems()) {
            var options = options(ingredient);
            if (options.isEmpty()) return null;
            slots.add(options);
        }
        if (recipe.getDiffInputItems() != null) {
            for (var ingredient : recipe.getDiffInputItems()) {
                var options = options(ingredient).stream().map(stack -> stack.copyWithCount(1)).toList();
                if (options.isEmpty()) return null;
                for (int index = 0; index < ingredient.count(); index++) slots.add(options);
            }
        }
        ItemStack output = guaranteedOutput(recipe.getResultItems());
        return valid(output, slots) ? new Parts(output, slots) : null;
    }

    private static Parts collision(AnvilCollisionCraftRecipe recipe) {
        // A plain block stack cannot represent a captured mob. Leave these collisions to the native recipe.
        if (recipe.hitBlock().requiresBlockEntity()) return null;
        var slots = new ArrayList<List<ItemStack>>();
        slots.add(blockOptions(recipe.anvil()));
        slots.add(blockOptions(recipe.hitBlock()));
        if (slots.stream().anyMatch(List::isEmpty)) return null;
        ItemStack output;
        if (recipe.transformBlocks().isEmpty()) {
            output = guaranteedOutput(recipe.outputItems());
        } else {
            if (recipe.transformBlocks().size() != 1 || !recipe.outputItems().isEmpty()) return null;
            var transform = recipe.transformBlocks().getFirst();
            var result = transform.outputBlock();
            if (transform.maxCount() < 1
                || !(result.chance() instanceof net.minecraft.world.level.storage.loot.providers.number.floats.ConstantValue chance)
                || chance.value() < 1 || result.nbt() != null && !result.nbt().isEmpty()) return null;
            slots.add(blockOptions(transform.inputBlock()));
            output = new ItemStack(result.state().getBlock());
        }
        return valid(output, slots) ? new Parts(output, slots) : null;
    }

    private static List<ItemStack> blockOptions(dev.anvilcraft.lib.v2.util.predicate.BlockStatePredicate predicate) {
        return predicate.getBlocks().stream().map(holder -> new ItemStack(holder.value()))
            .filter(stack -> !stack.isEmpty()).toList();
    }

    private static List<ItemStack> options(ItemIngredientPredicate ingredient) {
        return Arrays.stream(ingredient.getItems()).map(item -> item.create().copyWithCount(ingredient.count()))
            .filter(stack -> !stack.isEmpty() && ingredient.test(stack)).toList();
    }

    private static ItemStack guaranteedOutput(List<ChanceItemStack> results) {
        ItemStack primary = ItemStack.EMPTY;
        for (var result : results) {
            int count = guaranteed(result.count());
            if (count <= 0) continue;
            ItemStack stack = result.stack().create();
            if (stack.isEmpty()) continue;
            stack.setCount(count);
            if (primary.isEmpty()) primary = stack;
            else if (ItemStack.isSameItemSameComponents(primary, stack)) primary.grow(stack.getCount());
        }
        return primary;
    }

    private static int guaranteed(ContextIntProvider count) {
        if (count instanceof ConstantValue value) return Math.max(0, value.value());
        if (count instanceof BinomialDistributionGenerator binomial
            && binomial.n().value() instanceof ConstantValue n
            && binomial.p().value() instanceof net.minecraft.world.level.storage.loot.providers.number.floats.ConstantValue p
            && p.value() >= 1) return Math.max(0, n.value());
        return 0;
    }

    private static Parts generic(Recipe<?> recipe, Level level) {
        ItemStack output = RecipeData.result(recipe, level);
        if (output.isEmpty()) return null;
        var slots = new ArrayList<List<ItemStack>>();
        for (var optional : RecipeData.ingredients(recipe)) {
            if (optional.isEmpty()) continue;
            var ingredient = optional.get();
            var options = RecipeData.options(ingredient, level).stream()
                .filter(stack -> !stack.isEmpty() && ingredient.test(stack)).toList();
            if (options.isEmpty()) return null;
            slots.add(options);
        }
        return valid(output, slots) ? new Parts(output, slots) : null;
    }

    private static boolean valid(ItemStack output, List<List<ItemStack>> slots) {
        return output != null && !output.isEmpty() && slots != null && !slots.isEmpty()
            && slots.stream().allMatch(options -> options != null && !options.isEmpty());
    }
}
