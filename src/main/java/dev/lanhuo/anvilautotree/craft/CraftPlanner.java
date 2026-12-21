package dev.lanhuo.anvilautotree.craft;

import dev.lanhuo.anvilautotree.AutoCraftConfig;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import java.util.Optional;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.crafting.StonecutterRecipe;

/**
 * 合成链规划器。
 *
 * <p>从「终端合成格要放入的目标配方原料」出发，递归地把缺口拆成子配方，产出按「子步骤在前」
 * 排列的批量步骤列表。规划只读存储，不改动任何状态。</p>
 *
 * <p>自循环防护由 {@link #path} 承担：某个物品一旦出现在当前递归链上，再次需要它时该候选配方
 * 立即失败并回滚，改试其他候选；全部候选都失败则上报缺口。因此「铁块拆铁锭、铁锭合成铁块」
 * 这类互为原料的配方不会形成无限递归。</p>
 */
public final class CraftPlanner {
    private static final int MAX_CRAFTS_PER_STEP = 100_000;

    private final List<FluidFill> fills;
    private final ServerLevel level;
    private final StorageAccess storage;
    private final Map<String, Identifier> preferences;
    private final Map<StackKey, Long> storedCounts = new HashMap<>();
    private final Map<StackKey, Long> produced = new HashMap<>();
    private final Map<StackKey, Long> reserved = new HashMap<>();
    private final Map<StackKey, List<Candidate>> candidateCache = new HashMap<>();
    private final List<CraftStep> steps = new ArrayList<>();
    private final Deque<StackKey> path = new ArrayDeque<>();

    private CraftPlanner(ServerLevel level, StorageAccess storage, Map<String, Identifier> preferences) {
        this.level = level;
        this.storage = storage;
        this.fills = FluidFill.options(storage.fluidStorageId());
        this.preferences = preferences;
    }

    public static CraftPlan plan(ServerLevel level, StorageAccess storage, RecipeHolder<?> target, boolean stonecutter, int requestedItems, boolean produceTarget) {
        return plan(level, storage, target, stonecutter, requestedItems, produceTarget, Map.of());
    }

    public static CraftPlan plan(ServerLevel level, StorageAccess storage, RecipeHolder<?> target, boolean stonecutter,
                                 int requestedItems, boolean produceTarget, Map<String, Identifier> preferences) {
        CraftPlanner planner = new CraftPlanner(level, storage, preferences);
        ItemStack output = RecipeData.result(target.value(), level);
        List<Component> preview = new ArrayList<>();
        preview.add(Component.translatable("anvilautotree.preview.target", output.getHoverName()));
        List<IngredientChoice> root = planner.ingredientsOf(target, stonecutter, false);
        if (root.isEmpty() || output.isEmpty()) {
            return CraftPlan.unsupported(preview);
        }
        if (produceTarget) {
            output = planner.batchOutput(target.value(), root);
            if (output.isEmpty()) {
                return new CraftPlan(List.of(), preview,
                    List.of(Component.translatable("anvilautotree.error.unsupported_batch")), false, null);
            }
        }
        int runs = produceTarget ? Math.ceilDiv(requestedItems, output.getCount()) : 1;
        return planner.planMaterials(target, stonecutter, runs, output, root, preview, produceTarget,
            produceTarget ? List.of() : gridInputs(target.value(), root, stonecutter));
    }

    static CraftPlan planStructure(ServerLevel level, StorageAccess storage, RecipeHolder<?> recipe, ItemStack icon, int quantity,
                                   List<IngredientChoice> materials, Map<String, Identifier> preferences) {
        return new CraftPlanner(level, storage, preferences).planMaterials(recipe, false, quantity, icon, materials, List.of(), false, List.of());
    }

    private CraftPlan planMaterials(RecipeHolder<?> target, boolean stonecutter, int quantity, ItemStack output,
                                    List<IngredientChoice> root, List<Component> initialPreview, boolean produceTarget, List<ItemStack> gridInputs) {
        var preview = new ArrayList<>(initialPreview);
        List<Component> errors = new ArrayList<>();
        List<CraftTreeNode> rootChildren = new ArrayList<>();
        for (Map.Entry<StackKey, Integer> entry : aggregate(root).entrySet()) {
            StackKey key = entry.getKey();
            long required = (long) entry.getValue() * quantity;
            long available = this.available(key);
            if (available < required) {
                preview.add(Component.translatable(
                    "anvilautotree.preview.missing",
                    key.proto().getHoverName(),
                    required - available
                ));
            }
            try {
                rootChildren.add(this.ensure(key, required));
            } catch (MissingRecipeException exception) {
                errors.add(exception.toComponent());
                rootChildren.add(exception.missingNode());
            } catch (TooComplexException exception) {
                errors.add(Component.translatable("anvilautotree.error.too_complex"));
                break;
            }
        }
        if (produceTarget && errors.isEmpty()) {
            if (this.steps.size() >= AutoCraftConfig.MAX_STEPS.get()) {
                errors.add(Component.translatable("anvilautotree.error.too_complex"));
            } else {
                this.steps.add(new CraftStep(root, output, quantity, stonecutter, target.id().identifier()));
            }
        }
        for (CraftStep step : this.steps) {
            preview.add(Component.translatable(
                "anvilautotree.preview.craft",
                step.output().getHoverName(),
                step.totalOutput().getCount(),
                step.crafts()
            ));
        }
        CraftTreeNode tree = new CraftTreeNode(
            output.copyWithCount(1),
            (long) output.getCount() * quantity,
            this.initialCount(StackKey.of(output)),
            produceTarget ? quantity : 0,
            !errors.isEmpty(),
            rootChildren,
            Optional.of(target.id().identifier())
        );
        return new CraftPlan(this.steps, preview, errors, true, tree, gridInputs);
    }

    private static List<ItemStack> gridInputs(Recipe<?> recipe, List<IngredientChoice> choices, boolean stonecutter) {
        if (stonecutter) return List.of(choices.getFirst().key().proto());
        int width = recipe instanceof ShapedRecipe shaped ? shaped.getWidth() : 3;
        var ingredients = RecipeData.ingredients(recipe);
        var chosen = choices.iterator();
        var slots = new ArrayList<>(java.util.Collections.nCopies(9, ItemStack.EMPTY));
        for (int slot = 0; slot < ingredients.size(); slot++) {
            if (!ingredients.get(slot).isEmpty()) {
                slots.set(slot / width * 3 + slot % width, chosen.next().key().proto());
            }
        }
        return slots;
    }

    private ItemStack batchOutput(Recipe<?> recipe, List<IngredientChoice> choices) {
        if (!RecipePreference.supportsDirectCraft(recipe)) {
            return ItemStack.EMPTY;
        }
        if (recipe instanceof StonecutterRecipe cutter && choices.size() == 1) {
            return assembleBatch(cutter, new SingleRecipeInput(choices.getFirst().key().proto().copy()));
        }
        var crafting = (CraftingRecipe) recipe;
        int width = crafting instanceof ShapedRecipe shaped ? shaped.getWidth() : Math.min(3, choices.size());
        int height = crafting instanceof ShapedRecipe shaped ? shaped.getHeight() : Math.ceilDiv(choices.size(), width);
        var ingredients = RecipeData.ingredients(crafting);
        var stacks = new ArrayList<ItemStack>(width * height);
        var chosen = choices.iterator();
        for (int slot = 0; slot < width * height; slot++) {
            stacks.add(slot < ingredients.size() && !ingredients.get(slot).isEmpty()
                ? chosen.next().key().proto().copy() : ItemStack.EMPTY);
        }
        return assembleBatch(crafting, CraftingInput.of(width, height, stacks));
    }

    private <T extends RecipeInput> ItemStack assembleBatch(Recipe<T> recipe, T input) {
        if (!recipe.matches(input, this.level)) return ItemStack.EMPTY;
        if (!(recipe instanceof CraftingRecipe crafting && input instanceof CraftingInput grid)) return recipe.assemble(input);
        var remainders = crafting.getRemainingItems(grid);
        for (int i = 0; i < input.size(); i++) {
            var expected = FluidFill.remainder(input.getItem(i));
            if (!ItemStack.matches(expected, remainders.get(i))) return ItemStack.EMPTY;
            if (!expected.isEmpty() && !isFluidContainerRemainder(expected)) return ItemStack.EMPTY;
        }
        return recipe.assemble(input);
    }

    private boolean isFluidContainerRemainder(ItemStack stack) {
        return storage.fluidStorageId() != null && (stack.is(net.minecraft.world.item.Items.BUCKET)
            || stack.is(net.minecraft.world.item.Items.GLASS_BOTTLE));
    }


    /**
     * 把「每个槽位一条原料」合并成「每种物品每轮合成需要多少」，避免同一物品占多个槽时缺口被重复计算。
     */
    private static Map<StackKey, Integer> aggregate(List<IngredientChoice> ingredients) {
        Map<StackKey, Integer> totals = new java.util.LinkedHashMap<>();
        for (IngredientChoice ingredient : ingredients) {
            totals.merge(ingredient.key(), ingredient.perCraft(), Integer::sum);
        }
        return totals;
    }

    private CraftTreeNode ensure(StackKey key, long required) {
        long available = this.available(key);
        long fromStock = Math.min(required, available);
        this.reserved.merge(key, fromStock, Long::sum);
        if (fromStock == required) {
            return CraftTreeNode.leaf(key.proto(), required, available);
        }

        // Keep the stock counted towards this ingredient reserved while its recipes are explored.
        // Otherwise a child can consume that same stock and return it through a conversion cycle.
        long missing = required - fromStock;
        try {
            CraftTreeNode node = this.craft(key, required, missing, available);
            this.reserved.merge(key, missing, Long::sum);
            return node;
        } catch (MissingRecipeException | TooComplexException exception) {
            this.reserved.merge(key, -fromStock, Long::sum);
            throw exception;
        }
    }

    private CraftTreeNode craft(StackKey key, long required, long missing, long stored) {
        if (this.path.contains(key)) {
            throw MissingRecipeException.leaf(key, true, required, stored);
        }
        if (this.path.size() >= AutoCraftConfig.MAX_DEPTH.get()) {
            throw new TooComplexException();
        }
        if (this.steps.size() >= AutoCraftConfig.MAX_STEPS.get()) {
            throw new TooComplexException();
        }
        this.path.addLast(key);
        try {
            MissingRecipeException fillFailure = null;
            for (var fill : fills) {
                if (!ItemStack.isSameItemSameComponents(fill.result(), key.proto()) || missing > MAX_CRAFTS_PER_STEP) continue;
                long used = 0;
                for (var step : steps) {
                    if (step.fill() != null && net.neoforged.neoforge.fluids.FluidStack.isSameFluidSameComponents(
                        step.fill().fluid(), fill.fluid())) used += (long) step.fill().fluid().getAmount() * step.crafts();
                }
                if (missing * fill.fluid().getAmount() > fill.available() - used) continue;
                Snapshot before = snapshot();
                try {
                    var container = StackKey.of(fill.container());
                    var child = ensure(container, missing);
                    if (steps.size() >= AutoCraftConfig.MAX_STEPS.get()) throw new TooComplexException();
                    produced.merge(key, missing, Long::sum);
                    steps.add(new CraftStep(List.of(new IngredientChoice(container, 1)), key.proto(), (int) missing,
                        false, Identifier.fromNamespaceAndPath("anvilautotree", "fluid_filling"), fill));
                    return new CraftTreeNode(key.proto(), required, stored, (int) missing, false, List.of(child), Optional.empty());
                } catch (MissingRecipeException exception) {
                    restore(before);
                    fillFailure = exception;
                }
            }
            List<Candidate> candidates = this.candidatesOf(key);
            if (candidates.isEmpty()) {
                if (fillFailure != null) throw fillFailure;
                throw MissingRecipeException.leaf(key, false, required, stored);
            }
            var preference = this.preferences.get(RecipePreference.recipe(key.proto()));
            if (preference != null && candidates.stream().anyMatch(candidate -> candidate.holder().id().identifier().equals(preference))) {
                candidates = candidates.stream().filter(candidate -> candidate.holder().id().identifier().equals(preference)).toList();
            }
            MissingRecipeException failure = null;
            for (Candidate candidate : candidates) {
                Snapshot snapshot = this.snapshot();
                try {
                    long crafts = (missing + candidate.output().getCount() - 1L) / candidate.output().getCount();
                    if (crafts <= 0 || crafts > MAX_CRAFTS_PER_STEP) {
                        throw new TooComplexException();
                    }
                    List<CraftTreeNode> children = new ArrayList<>();
                    for (Map.Entry<StackKey, Integer> entry : aggregate(candidate.ingredients()).entrySet()) {
                        long need = (long) entry.getValue() * crafts;
                        children.add(this.ensure(entry.getKey(), need));
                    }
                    this.produced.merge(key, candidate.output().getCount() * crafts, Long::sum);
                    this.steps.add(new CraftStep(
                        candidate.ingredients(),
                        candidate.output(),
                        (int) crafts,
                        candidate.stonecutter(),
                        candidate.holder().id().identifier()
                    ));
                    return new CraftTreeNode(key.proto(), required, stored, (int) crafts, false, children, Optional.of(candidate.holder().id().identifier()));
                } catch (MissingRecipeException exception) {
                    this.restore(snapshot);
                    if (failure == null) failure = exception.under(key, required, stored, candidate.holder().id().identifier());
                } catch (TooComplexException exception) {
                    this.restore(snapshot);
                    throw exception;
                }
            }
            throw failure != null ? failure : MissingRecipeException.leaf(key, false, required, stored);
        } finally {
            this.path.removeLast();
        }
    }

    private long available(StackKey key) {
        long stored = this.initialCount(key);
        long extra = this.produced.getOrDefault(key, 0L);
        long used = this.reserved.getOrDefault(key, 0L);
        return stored + extra - used;
    }

    private long initialCount(StackKey key) {
        return this.storedCounts.computeIfAbsent(key, candidate -> this.storage.count(candidate.proto()));
    }

    private List<Candidate> candidatesOf(StackKey key) {
        return this.candidateCache.computeIfAbsent(key, this::findCandidates);
    }

    // Per plan: a reload or a new inventory snapshot must never reuse old recipe choices.
    private record OutputRecipe(RecipeHolder<?> holder, ItemStack output, boolean stonecutter) {}

    private Map<Item, List<OutputRecipe>> recipesByItem;

    private Map<Item, List<OutputRecipe>> indexOutputs() {
        Map<Item, List<OutputRecipe>> index = new HashMap<>();
        for (RecipeHolder<CraftingRecipe> holder : this.level.recipeAccess().recipeMap().byType(RecipeType.CRAFTING)) {
            ItemStack output = RecipeData.result(holder.value(), level);
            if (!output.isEmpty()) {
                index.computeIfAbsent(output.getItem(), ignored -> new ArrayList<>())
                    .add(new OutputRecipe(holder, output, false));
            }
        }
        for (RecipeHolder<StonecutterRecipe> holder : this.level.recipeAccess().recipeMap().byType(RecipeType.STONECUTTING)) {
            ItemStack output = RecipeData.result(holder.value(), level);
            if (!output.isEmpty()) {
                index.computeIfAbsent(output.getItem(), ignored -> new ArrayList<>())
                    .add(new OutputRecipe(holder, output, true));
            }
        }
        return index;
    }

    private List<Candidate> findCandidates(StackKey key) {
        if (recipesByItem == null) recipesByItem = indexOutputs();
        List<Candidate> found = new ArrayList<>();
        for (OutputRecipe recipe : recipesByItem.getOrDefault(key.proto().getItem(), List.of())) {
            if (!ItemStack.isSameItemSameComponents(recipe.output(), key.proto())) continue;
            var holder = recipe.holder();
            List<IngredientChoice> ingredients = this.ingredientsOf(holder, recipe.stonecutter(), true);
            if (ingredients.isEmpty()) continue;
            ItemStack assembled = this.batchOutput(holder.value(), ingredients);
            if (ItemStack.isSameItemSameComponents(assembled, recipe.output())) {
                found.add(new Candidate(holder, ingredients, assembled, recipe.stonecutter()));
            }
        }
        found.sort(Comparator.<Candidate>comparingInt(candidate -> candidate.ingredients().size()).thenComparing(candidate -> candidate.holder().id().identifier()));
        return List.copyOf(found);
    }

    /**
     * 解析配方原料；返回空列表表示该配方不在支持范围内。
     *
     * @param requireNoRemainder 为 {@code true} 时拒绝带容器剩余物的原料（如桶装液体），
     *                           因为后台合成没有容器返还流程
     */
    private List<IngredientChoice> ingredientsOf(RecipeHolder<?> holder, boolean stonecutter, boolean requireNoRemainder) {
        var recipe = holder.value();
        List<Optional<Ingredient>> ingredients;
        if (stonecutter) {
            if (!(recipe instanceof StonecutterRecipe)) {
                return List.of();
            }
            ingredients = RecipeData.ingredients(recipe);
        } else {
            if (!(recipe instanceof CraftingRecipe crafting) || crafting.isSpecial()) {
                return List.of();
            }
            if (crafting instanceof ShapedRecipe shaped && (shaped.getWidth() > 3 || shaped.getHeight() > 3)) {
                return List.of();
            }
            if (crafting instanceof ShapelessRecipe shapeless && RecipeData.ingredients(shapeless).size() > 9) {
                return List.of();
            }
            ingredients = RecipeData.ingredients(crafting);
        }
        List<IngredientChoice> result = new ArrayList<>();
        for (int slot = 0; slot < ingredients.size(); slot++) {
            var ingredient = ingredients.get(slot);
            if (ingredient.isEmpty()) {
                continue;
            }
            ItemStack[] options = RecipeData.options(ingredient.orElseThrow(), this.level).toArray(ItemStack[]::new);
            if (options.length == 0) {
                return List.of();
            }
            ItemStack chosen = this.chooseOption(options, requireNoRemainder, this.preferences.get(RecipePreference.ingredient(holder.id().identifier(), slot)));
            if (chosen.isEmpty()) {
                return List.of();
            }
            result.add(new IngredientChoice(StackKey.of(chosen), 1));
        }
        return result;
    }

    private ItemStack chooseOption(ItemStack[] options, boolean requireNoRemainder, Identifier preferredItem) {
        ItemStack best = ItemStack.EMPTY;
        long bestAmount = -1L;
        for (ItemStack option : options) {
            var remainder = FluidFill.remainder(option);
            if (requireNoRemainder && !remainder.isEmpty() && !isFluidContainerRemainder(remainder)) {
                continue;
            }
            if (RecipePreference.item(option).equals(preferredItem)) return option;
            long amount = this.available(StackKey.of(option));
            if (amount > bestAmount) {
                best = option;
                bestAmount = amount;
            }
        }
        return best;
    }

    private Snapshot snapshot() {
        return new Snapshot(new HashMap<>(this.produced), new HashMap<>(this.reserved), this.steps.size());
    }

    private void restore(Snapshot snapshot) {
        this.produced.clear();
        this.produced.putAll(snapshot.produced());
        this.reserved.clear();
        this.reserved.putAll(snapshot.reserved());
        while (this.steps.size() > snapshot.steps()) {
            this.steps.remove(this.steps.size() - 1);
        }
    }

    private record Snapshot(Map<StackKey, Long> produced, Map<StackKey, Long> reserved, int steps) {
    }

    private record Candidate(RecipeHolder<?> holder, List<IngredientChoice> ingredients, ItemStack output, boolean stonecutter) {
    }

    private static final class TooComplexException extends RuntimeException {
        private TooComplexException() {
            super(null, null, false, false);
        }
    }

    private static final class MissingRecipeException extends RuntimeException {
        private final StackKey key;
        private final boolean cycle;
        private final long required;
        private final long stored;
        /** 从上层物品一路到缺口物品的断链，用于把整条补不齐的分支画进合成树。 */
        private final CraftTreeNode node;

        private MissingRecipeException(StackKey key, boolean cycle, long required, long stored, CraftTreeNode node) {
            super(null, null, false, false);
            this.key = key;
            this.cycle = cycle;
            this.required = required;
            this.stored = stored;
            this.node = node;
        }

        private static MissingRecipeException leaf(StackKey key, boolean cycle, long required, long stored) {
            return new MissingRecipeException(
                key,
                cycle,
                required,
                stored,
                CraftTreeNode.missing(key.proto(), required, stored, List.of())
            );
        }

        /**
         * 失败沿着递归向上传播时，把上层物品也挂进这条断链，玩家在树里能看到「哪个物品的哪条分支补不齐」。
         */
        private MissingRecipeException under(StackKey parentKey, long parentRequired, long parentStored, Identifier recipeId) {
            return new MissingRecipeException(
                this.key,
                this.cycle,
                this.required,
                this.stored,
                CraftTreeNode.missing(parentKey.proto(), parentRequired, parentStored, List.of(this.node)).withRecipe(recipeId)
            );
        }

        private Component toComponent() {
            return Component.translatable(
                this.cycle ? "anvilautotree.error.cycle" : "anvilautotree.error.no_recipe",
                this.key.proto().getHoverName()
            );
        }

        /**
         * 缺口无法补齐时，用红框节点把它画进合成树，玩家不用再看聊天栏文字。
         */
        private CraftTreeNode missingNode() {
            return this.node;
        }
    }
}
