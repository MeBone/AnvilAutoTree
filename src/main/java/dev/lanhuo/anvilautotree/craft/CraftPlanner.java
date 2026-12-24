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
    private static final int MAX_SPLIT_TRIALS = 192;
    private static final int MAX_CRAFTS_PER_STEP = 100_000;

    private final List<FluidFill> fills;
    private final Map<FluidFill, Long> fluidUsed = new HashMap<>();
    private final SmithingWork smithing;
    private final ServerLevel level;
    private final StorageAccess storage;
    private final Map<String, Identifier> preferences;
    private final Map<StackKey, Long> storedCounts = new HashMap<>();
    private final Map<StackKey, Long> produced = new HashMap<>();
    private final Map<StackKey, Long> reserved = new HashMap<>();
    // A dry run may itself encounter a tag. Bound speculative search independently of real steps.
    private int splitTrials;
    private int rootTrials;
    private int nestedTrials;
    private int trialDepth;
    private final List<CraftStep> steps = new ArrayList<>();
    private final Deque<StackKey> path = new ArrayDeque<>();

    private CraftPlanner(ServerLevel level, StorageAccess storage, Map<String, Identifier> preferences) {
        this.level = level;
        this.storage = storage;
        this.fills = FluidFill.options(storage.fluidStorageId());
        this.preferences = preferences;
        this.smithing = new SmithingWork(level, storage, preferences);
    }

    public static CraftPlan plan(ServerLevel level, StorageAccess storage, RecipeHolder<?> target, boolean stonecutter, int requestedItems, boolean produceTarget) {
        return plan(level, storage, target, stonecutter, requestedItems, produceTarget, Map.of());
    }

    public static CraftPlan plan(ServerLevel level, StorageAccess storage, RecipeHolder<?> target, boolean stonecutter,
                                 int requestedItems, boolean produceTarget, Map<String, Identifier> preferences) {
        return select(level, storage, target, requestedItems, produceTarget, preferences).plan();
    }

    public record SelectionResult(RecipeHolder<?> recipe, CraftPlan plan) {}

    public static SelectionResult select(ServerLevel level, StorageAccess storage, RecipeHolder<?> original,
                                         int count, boolean batch, Map<String, Identifier> preferences) {
        var planner = new CraftPlanner(level, storage, preferences);
        var result = planner.selectTarget(original, count, batch);
        if (!result.plan().isSuccess() && preferences.keySet().stream().anyMatch(k -> k.startsWith("ingredient/"))) {
            var automatic = new HashMap<>(preferences);
            automatic.keySet().removeIf(k -> k.startsWith("ingredient/"));
            return new CraftPlanner(level, storage, automatic).selectTarget(original, count, batch);
        }
        return result;
    }

    private SelectionResult selectTarget(RecipeHolder<?> original, int count, boolean batch) {
        if (!RecipePreference.supports(original.value())) return single(original, count, batch);
        var output = RecipeData.result(original.value(), level);
        if (output.isEmpty()) return single(original, count, batch);
        var preferred = preferences.get(RecipePreference.recipe(output));
        if (batch) {
            var key = protectTarget(output);
            try {
                var node = routes(key, count, count, initialCount(key), original.id().identifier());
                var tree = new CraftTreeNode(output, finalQuantity(),
                    initialCount(key), node.crafts(), false, node.children(), node.recipeId());
                return new SelectionResult(original, new CraftPlan(steps, List.of(), List.of(), true, tree));
            } catch (MissingRecipeException | TooComplexException ignored) {
                // Rebuild the original preview with individual shortages when no route completed.
                return new CraftPlanner(level, storage, preferences).single(original, count, true);
            } finally {
                path.removeLast();
            }
        }

        // One grid has room for one recipe. Try exact output matches, keeping the JEI choice on ties.
        var options = new ArrayList<RecipeHolder<?>>();
        options.add(original);
        for (var entry : outputs(output.getItem())) {
            var other = entry.holder();
            if (!other.id().equals(original.id()) && RecipePreference.supportsDirectCraft(other.value())
                && ItemStack.isSameItemSameComponents(entry.output(), output)) options.add(other);
        }
        options.sort(Comparator.comparing(h -> !h.id().identifier().equals(preferred)));
        SelectionResult best = null;
        for (var holder : options) {
            var candidate = new CraftPlanner(level, storage, preferences).single(holder, count, false);
            var plan = candidate.plan();
            if (plan.isSuccess() && (plan.steps().isEmpty() || holder.id().identifier().equals(preferred))) return candidate;
            if (best == null || plan.isSuccess() && (!best.plan().isSuccess() || plan.totalCrafts() < best.plan().totalCrafts()))
                best = candidate;
        }
        return best;
    }

    // An order must increase the amount of its output. Apply the same rule to
    // route search, the shortage preview and grid-only plans. Otherwise a failed
    // search can fall back to packing existing ingots and unpacking them again.
    private StackKey protectTarget(ItemStack output) {
        var key = StackKey.of(output);
        reserved.put(key, initialCount(key));
        path.addLast(key);
        return key;
    }

    private int finalQuantity() {
        return steps.stream().filter(CraftStep::finalOutput).mapToInt(s -> s.output().getCount() * s.crafts()).sum();
    }

    private SelectionResult single(RecipeHolder<?> target, int count, boolean batch) {
        return new SelectionResult(target, planSingle(target, target.value() instanceof StonecutterRecipe, count, batch));
    }

    private CraftPlan planSingle(RecipeHolder<?> target, boolean stonecutter, int requestedItems, boolean produceTarget) {
        if (SmithingWork.supports(target.value())) {
            var operation = this.smithing.prepare(target.value(), true);
            if (operation == null) return new CraftPlan(List.of(), List.of(), List.of(this.smithing.error()), false, null);
            var result = operation.output();
            return this.planMaterials(target, false, Math.ceilDiv(requestedItems, result.getCount()), result,
                operation.inputs(), List.of(), true, List.of(), operation.guard(), 0);
        }
        ItemStack output = RecipeData.result(target.value(), level);
        // Each single-plan attempt owns its planner, including the fallback above.
        if (!output.isEmpty() && RecipePreference.supports(target.value())) protectTarget(output);
        List<Component> preview = new ArrayList<>();
        preview.add(Component.translatable("anvilautotree.preview.target", output.getHoverName()));
        int demand = produceTarget && !output.isEmpty() ? Math.ceilDiv(requestedItems, output.getCount()) : 1;
        List<IngredientChoice> root = this.ingredientsOf(target, stonecutter, false, demand, output);
        if (root.isEmpty() || output.isEmpty()) {
            return CraftPlan.unsupported(preview);
        }
        if (produceTarget) {
            output = this.batchOutput(target.value(), root);
            if (output.isEmpty()) {
                return new CraftPlan(List.of(), preview,
                    List.of(Component.translatable("anvilautotree.error.unsupported_batch")), false, null);
            }
        }
        var production = netProduction(output, root);
        if (production.output().isEmpty()) return CraftPlan.unsupported(preview);
        int runs = produceTarget ? Math.ceilDiv(requestedItems, production.output().getCount()) : 1;
        return this.planMaterials(target, stonecutter, runs, production.output(), production.consumed(), preview, produceTarget,
            produceTarget ? List.of() : gridInputs(target.value(), root, stonecutter), null, production.retained());
    }

    static CraftPlan planStructure(ServerLevel level, StorageAccess storage, RecipeHolder<?> recipe, ItemStack icon, int quantity,
                                   List<IngredientChoice> materials, Map<String, Identifier> preferences) {
        return new CraftPlanner(level, storage, preferences).planMaterials(recipe, false, quantity, icon, materials, List.of(), false, List.of(), null, 0);
    }

    private CraftPlan planMaterials(RecipeHolder<?> target, boolean stonecutter, int quantity, ItemStack output,
                                    List<IngredientChoice> root, List<Component> initialPreview, boolean produceTarget, List<ItemStack> gridInputs, SmithingWork.Guard guard, int retained) {
        var preview = new ArrayList<>(initialPreview);
        List<Component> errors = new ArrayList<>();
        List<CraftTreeNode> rootChildren = new ArrayList<>();
        if (retained > 0) {
            long stock = initialCount(StackKey.of(output));
            if (stock < retained) {
                errors.add(Component.translatable("anvilautotree.preview.missing", output.getHoverName(), retained - stock));
                rootChildren.add(CraftTreeNode.missing(output, retained, stock, List.of()));
            } else {
                rootChildren.add(CraftTreeNode.leaf(output, retained, stock));
            }
        }
        if (guard != null && !guard.builtIn() && !guard.template().isEmpty()) {
            var template = StackKey.of(guard.template());
            long count = available(template);
            if (count < 1) {
                errors.add(Component.translatable("anvilautotree.error.template", template.proto().getHoverName()));
                rootChildren.add(CraftTreeNode.missing(template.proto(), 1, 0, List.of()));
            } else {
                rootChildren.add(CraftTreeNode.leaf(template.proto(), 1, count));
                reserved.merge(template, 1L, Long::sum);
            }
        }
        var refills = new ArrayList<CraftStep.Refill>();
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
                rootChildren.add(ensureInput(key, entry.getValue(), quantity,
                    produceTarget && guard == null && !stonecutter ? refills : null));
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
                appendStep(new CraftStep(root, output, quantity, stonecutter, target.id().identifier(), null, guard, true, refills, retained));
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
                if (!canFill(fill, missing)) continue;
                Snapshot before = snapshot();
                try {
                    var container = StackKey.of(fill.container());
                    reserveFluid(fill, missing);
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
            try {
                return routes(key, required, missing, stored, null);
            } catch (MissingRecipeException failure) {
                if (fillFailure != null && failure.node.children().isEmpty()) throw fillFailure;
                throw failure;
            }
        } finally {
            this.path.removeLast();
        }
    }

    private boolean canFill(FluidFill fill, long units) {
        long left = fill.available();
        for (var entry : fluidUsed.entrySet()) {
            if (net.neoforged.neoforge.fluids.FluidStack.isSameFluidSameComponents(
                entry.getKey().fluid(), fill.fluid())) left -= entry.getValue();
        }
        return units * fill.fluid().getAmount() <= left;
    }

    private void reserveFluid(FluidFill fill, long units) {
        fluidUsed.merge(fill, units * fill.fluid().getAmount(), Long::sum);
    }

    // Only use a loop when the validated crafting grid gives back the exact empty
    // container. Stored full containers go first. Their empties join the next round.
    private CraftTreeNode ensureInput(StackKey key, int perCraft, long runs, List<CraftStep.Refill> refills) {
        long total = perCraft * runs;
        if (refills == null || runs < 2 || fills.isEmpty()) return ensure(key, total);
        long stock = available(key);
        if (stock >= total) return ensure(key, total);
        for (var fill : fills) {
            if (!ItemStack.isSameItemSameComponents(key.proto(), fill.result())
                || !ItemStack.matches(FluidFill.remainder(key.proto()), fill.container())
                || !canFill(fill, total - stock)) continue;
            var before = snapshot();
            try {
                var loop = new CraftStep.Refill(fill, perCraft, Math.toIntExact(stock));
                reserved.merge(key, stock, Long::sum);
                reserveFluid(fill, total - stock);
                var children = loop.empties(0) == 0 ? List.<CraftTreeNode>of()
                    : List.of(ensure(StackKey.of(fill.container()), loop.empties(0)));
                refills.add(loop);
                return new CraftTreeNode(key.proto(), total, stock, Math.toIntExact(total - stock),
                    false, children, Optional.empty());
            } catch (MissingRecipeException | TooComplexException e) {
                restore(before);
                if (outputs(key.proto().getItem()).isEmpty()) throw e;
                break; // Other recipes may produce a filled container directly.
            }
        }
        return ensure(key, total);
    }

    // Credit the reusable containers only after all inputs for this step are reserved.
    private void appendStep(CraftStep step) {
        steps.add(step);
        if (step.smithing() != null || step.stonecutter()) return;
        for (var entry : aggregate(step.ingredients()).entrySet()) {
            var empty = FluidFill.remainder(entry.getKey().proto());
            if (empty.isEmpty()) continue;
            long returned = (long) entry.getValue() * step.crafts() * empty.getCount();
            for (var loop : step.refills()) {
                if (ItemStack.isSameItemSameComponents(loop.fill().result(), entry.getKey().proto()))
                    returned = loop.stocked() + loop.empties(0);
            }
            produced.merge(StackKey.of(empty), returned, Long::sum);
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

    // Cache recipe definitions only. Reload replaces the recipe map. Stock and choices stay per request.
    private record OutputRecipe(RecipeHolder<?> holder, ItemStack output, boolean stonecutter) {}

    private static final Map<Object, Map<Item, List<OutputRecipe>>> INDICES = new java.util.WeakHashMap<>();

    private List<OutputRecipe> outputs(Item item) {
        synchronized (INDICES) {
            return INDICES.computeIfAbsent(level.recipeAccess().recipeMap(), ignored -> indexOutputs())
                .getOrDefault(item, List.of());
        }
    }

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
        for (var holder : level.recipeAccess().recipeMap().byType(RecipeType.SMITHING)) {
            if (!(holder.value() instanceof net.minecraft.world.item.crafting.SmithingTransformRecipe)) continue;
            var output = RecipeData.result(holder.value(), level);
            if (!output.isEmpty()) index.computeIfAbsent(output.getItem(), k -> new ArrayList<>())
                .add(new OutputRecipe(holder, output, false));
        }
        var type = dev.dubhe.anvilcraft.init.recipe.ModRecipeTypes.MULTIPLE_TO_ONE_SMITHING.get();
        for (var holder : level.recipeAccess().recipeMap().byType(type)) {
            var output = holder.value().getResult().result().create();
            if (!output.isEmpty()) index.computeIfAbsent(output.getItem(), k -> new ArrayList<>())
                .add(new OutputRecipe(holder, output, false));
        }
        return index;
    }

    // One template plus seven diamonds and netherrack makes two templates.
    // Validate the full recipe first, then count only the net increase per run.
    // This is local to one recipe and cannot legitimize a multi-step cycle.
    private record Production(ItemStack output, List<IngredientChoice> consumed, int retained) {}

    private static Production netProduction(ItemStack output, List<IngredientChoice> inputs) {
        if (output.getCount() <= 1) return new Production(output, inputs, 0);
        var key = StackKey.of(output);
        int retained = 0;
        for (var input : inputs) if (input.key().equals(key)) retained += input.perCraft();
        if (retained == 0) return new Production(output, inputs, 0);
        if (retained >= output.getCount() || !FluidFill.remainder(output).isEmpty())
            return new Production(ItemStack.EMPTY, List.of(), 0);
        return new Production(output.copyWithCount(output.getCount() - retained),
            inputs.stream().filter(i -> !i.key().equals(key)).toList(), retained);
    }

    private List<Candidate> findCandidates(StackKey key, long missing, boolean target) {
        List<Candidate> found = new ArrayList<>();
        for (OutputRecipe recipe : outputs(key.proto().getItem())) {
            if (!ItemStack.isSameItemSameComponents(recipe.output(), key.proto())) continue;
            var holder = recipe.holder();
            if (SmithingWork.supports(holder.value())) {
                if (target || storage.fluidStorageId() == null) continue;
                var operation = smithing.prepare(holder.value(), false);
                if (operation != null && ItemStack.isSameItemSameComponents(operation.output(), key.proto()))
                    found.add(new Candidate(holder, operation.inputs(), operation.output(), false, operation.guard(), 0));
                continue;
            }
            if (!RecipePreference.supportsDirectCraft(holder.value())) continue;
            List<IngredientChoice> ingredients = this.ingredientsOf(holder, recipe.stonecutter(), true,
                Math.ceilDiv(missing, recipe.output().getCount()), target ? recipe.output() : ItemStack.EMPTY);
            if (ingredients.isEmpty()) continue;
            ItemStack assembled = this.batchOutput(holder.value(), ingredients);
            if (ItemStack.isSameItemSameComponents(assembled, recipe.output())) {
                var production = netProduction(assembled, ingredients);
                if (production.output().isEmpty() || production.retained() > initialCount(key)) continue;
                found.add(new Candidate(holder, production.consumed(), production.output(), recipe.stonecutter(), null, production.retained()));
            }
        }
        return found;
    }

    private long stockRuns(Candidate route) {
        long limit = MAX_CRAFTS_PER_STEP;
        for (var entry : aggregate(route.ingredients()).entrySet())
            limit = Math.min(limit, available(entry.getKey()) / entry.getValue());
        return Math.max(0, limit);
    }

    private static long runs(Candidate route, long amount) {
        return Math.ceilDiv(amount, route.output().getCount());
    }

    private CraftTreeNode routes(StackKey key, long required, long missing, long stored, Identifier original) {
        boolean target = original != null;
        var candidates = findCandidates(key, missing, target);
        var preferred = preferences.get(RecipePreference.recipe(key.proto()));
        candidates.sort(Comparator
            .comparing((Candidate c) -> !c.holder().id().identifier().equals(preferred))
            .thenComparing(c -> stockRuns(c) < runs(c, missing))
            .thenComparingLong(c -> runs(c, missing) * c.output().getCount() - missing)
            .thenComparing(c -> !c.holder().id().identifier().equals(original))
            .thenComparingLong(c -> -Math.min(missing, stockRuns(c) * c.output().getCount()))
            .thenComparingInt(c -> c.ingredients().size())
            .thenComparing(c -> c.holder().id().identifier()));

        MissingRecipeException failure = null;
        boolean complex = false;
        boolean triedExact = false;
        // Try on-hand materials first, including combinations. Only then expand dependencies.
        for (int pass = 0; pass < 2; pass++) {
            for (var candidate : candidates) {
                boolean manual = candidate.holder().id().identifier().equals(preferred);
                long amount = runs(candidate, missing);
                if ((manual || stockRuns(candidate) >= amount) != (pass == 0)) continue;
                if (pass == 0 && !manual && !triedExact && amount * candidate.output().getCount() > missing
                    && candidates.size() > 1 && missing > 1 && trialDepth == 0) {
                    triedExact = true;
                    var exact = exactStock(key, candidates, required, missing, stored, target);
                    if (exact != null) return exact;
                }
                var before = snapshot();
                try {
                    return runRoute(key, candidate, amount, required, stored, target);
                } catch (MissingRecipeException ex) {
                    restore(before);
                    if (failure == null) failure = ex.under(key, required, stored, candidate.holder().id().identifier());
                } catch (TooComplexException ex) {
                    restore(before);
                    complex = true;
                }
            }
            if (pass == 0 && !triedExact && missing > 1 && candidates.size() > 1 && trialDepth == 0
                && candidates.stream().anyMatch(c -> c.output().getCount() > 1)) {
                var exact = exactStock(key, candidates, required, missing, stored, target);
                if (exact != null) return exact;
            }
            if (missing > 1 && !candidates.isEmpty() && trialDepth < 2 && splitTrials < MAX_SPLIT_TRIALS) {
                var split = splitRoutes(key, candidates, required, missing, stored, target, pass == 1);
                if (split != null) return split;
            }
        }
        if (failure != null) throw failure;
        if (complex) throw new TooComplexException();
        throw MissingRecipeException.leaf(key, false, required, stored);
    }

    private CraftTreeNode runRoute(StackKey key, Candidate route, long amount, long required, long stored, boolean target) {
        if (amount < 1 || amount > MAX_CRAFTS_PER_STEP) throw new TooComplexException();
        var children = new ArrayList<CraftTreeNode>();
        if (route.retained() > 0) children.add(CraftTreeNode.leaf(key.proto(), route.retained(), initialCount(key)));
        var guard = route.guard();
        if (guard != null && !guard.builtIn() && !guard.template().isEmpty()) {
            var template = StackKey.of(guard.template());
            long count = available(template);
            if (count < 1) throw MissingRecipeException.leaf(template, false, 1, 0);
            children.add(CraftTreeNode.leaf(template.proto(), 1, count));
        }
        var refills = new ArrayList<CraftStep.Refill>();
        for (var entry : aggregate(route.ingredients()).entrySet())
            children.add(ensureInput(entry.getKey(), entry.getValue(), amount,
                guard == null && !route.stonecutter() ? refills : null));
        if (steps.size() >= AutoCraftConfig.MAX_STEPS.get()) throw new TooComplexException();
        // Final outputs may go straight to the grid. Never spend them on another branch.
        if (!target) produced.merge(key, route.output().getCount() * amount, Long::sum);
        var id = route.holder().id().identifier();
        appendStep(new CraftStep(route.ingredients(), route.output(), (int) amount,
            route.stonecutter(), id, null, guard, target, refills, route.retained()));
        return new CraftTreeNode(key.proto(), required, stored, (int) amount, false, children, Optional.of(id));
    }

    // A large-yield route can cover the order but overshoot it. Try full lots plus a smaller
    // finishing recipe before accepting surplus. Reserve each lot so shared inputs count once.
    private CraftTreeNode exactStock(StackKey key, List<Candidate> options, long required, long missing,
                                     long stored, boolean target) {
        var ordered = options.stream().filter(c -> c.guard() == null && stockRuns(c) > 0)
            .sorted(Comparator.comparingInt((Candidate c) -> c.output().getCount()).reversed()).toList();
        if (ordered.size() < 2) return null;
        var parts = new ArrayList<CraftTreeNode>();
        int limit = Math.min(splitTrials + 24, MAX_SPLIT_TRIALS);
        if (!fitStock(key, ordered, 0, missing, target, parts, limit)) return null;
        return new CraftTreeNode(key.proto(), required, stored, parts.stream().mapToInt(CraftTreeNode::crafts).sum(),
            false, parts, Optional.empty());
    }

    private boolean fitStock(StackKey key, List<Candidate> options, int start, long left, boolean target,
                             List<CraftTreeNode> parts, int limit) {
        if (left == 0) return true;
        for (int i = start; i < options.size() && splitTrials < limit; i++) {
            var route = options.get(i);
            int yield = route.output().getCount();
            long max = Math.min(stockRuns(route), left / yield);
            for (long n = max; n > 0 && n > max - 4 && splitTrials < limit; n--) {
                if (i == options.size() - 1 && n * yield != left) break;
                var before = snapshot();
                splitTrials++;
                try {
                    parts.add(runRoute(key, route, n, yield * n, 0, target));
                    if (fitStock(key, options, i + 1, left - n * yield, target, parts, limit)) return true;
                    parts.removeLast();
                } catch (MissingRecipeException | TooComplexException ignored) {
                    // Fall through to the next allocation.
                }
                restore(before);
            }
        }
        return false;
    }

    private CraftTreeNode splitRoutes(StackKey key, List<Candidate> options, long required, long missing,
                                      long stored, boolean target, boolean expand) {
        // Re-select tag inputs after every reservation, including recipes with just one flexible slot.
        boolean flexible = options.stream().anyMatch(c -> c.guard() == null && RecipeData.ingredients(c.holder().value())
            .stream().anyMatch(i -> i.isPresent() && RecipeData.options(i.get(), level).size() > 1));
        if (options.size() == 1 && !flexible) return null;
        var start = snapshot();
        for (int first = 0; first < options.size() && splitTrials < MAX_SPLIT_TRIALS; first++) {
            var branches = new ArrayList<CraftTreeNode>();
            long left = missing;
            int crafts = 0;
            var current = options;
            while (left > 0 && splitTrials < MAX_SPLIT_TRIALS) {
                boolean progress = false;
                for (int i = 0; i < current.size(); i++) {
                    var c = current.get((i + first) % current.size());
                    if (c.guard() != null) continue;
                    long limit = Math.min(stockRuns(c), runs(c, left));
                    if (expand && limit == 0) limit = feasibleRuns(key, c, left, target);
                    if (limit < 1) continue;
                    long made = limit * c.output().getCount();
                    splitTrials++;
                    try {
                        branches.add(runRoute(key, c, limit, made, 0, target));
                    } catch (MissingRecipeException | TooComplexException ex) {
                        break;
                    }
                    crafts += (int) limit;
                    left -= made;
                    progress = true;
                    break;
                }
                if (!progress) break;
                if (left > 0 && flexible) current = findCandidates(key, left, target);
            }
            if (left <= 0) return new CraftTreeNode(key.proto(), required, stored, crafts, false, branches, Optional.empty());
            restore(start);
        }
        return null;
    }

    private long feasibleRuns(StackKey key, Candidate c, long left, boolean target) {
        long low = 0, high = Math.min(MAX_CRAFTS_PER_STEP, runs(c, left));
        var before = snapshot();
        while (low < high && ++splitTrials <= MAX_SPLIT_TRIALS) {
            long mid = (low + high + 1) / 2;
            try {
                runRoute(key, c, mid, left, 0, target);
                low = mid;
            } catch (MissingRecipeException | TooComplexException ex) {
                high = mid - 1;
            } finally {
                restore(before);
            }
        }
        return low;
    }

    /**
     * 解析配方原料；返回空列表表示该配方不在支持范围内。
     *
     * @param requireNoRemainder 仅允许已验证可回收的流体容器作为合成余物
     */
    private List<IngredientChoice> ingredientsOf(RecipeHolder<?> holder, boolean stonecutter, boolean requireNoRemainder, long runs, ItemStack target) {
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
        Map<Integer, ItemStack> selected = new HashMap<>();
        Map<StackKey, Long> allocated = new HashMap<>();
        for (int slot = 0; slot < ingredients.size(); slot++) {
            var ingredient = ingredients.get(slot);
            if (ingredient.isEmpty()) {
                continue;
            }
            var group = RecipePreference.group(recipe, slot);
            var options = RecipeData.options(ingredient.orElseThrow(), level).toArray(ItemStack[]::new);
            if (options.length == 0) {
                return List.of();
            }
            var preferred = RecipePreference.preferred(preferences, holder.id().identifier(), group);
            var chosen = selected.get(group.getFirst());
            if (chosen == null) {
                int remaining = group.size() - group.indexOf(slot);
                // A mandatory copy source can be retained only in the direct
                // target recipe. Never use it for a subrecipe or a tag choice.
                var choice = target.getCount() > 1 && options.length == 1
                    && ItemStack.isSameItemSameComponents(options[0], target)
                    ? new Selection(options[0], true)
                    : chooseOption(options, requireNoRemainder, preferred, runs, remaining, allocated);
                chosen = choice.stack();
                if (choice.wholeGroup()) selected.put(group.getFirst(), chosen);
            }
            if (chosen.isEmpty()) {
                return List.of();
            }
            allocated.merge(StackKey.of(chosen), runs, Long::sum);
            result.add(new IngredientChoice(StackKey.of(chosen), 1));
        }
        return result;
    }

    private record Selection(ItemStack stack, boolean wholeGroup) {}

    private Selection chooseOption(ItemStack[] options, boolean requireNoRemainder, Identifier preferredItem,
                                   long runs, int slots, Map<StackKey, Long> allocated) {
        long required = runs * slots;
        ItemStack best = ItemStack.EMPTY;
        long bestAmount = Long.MIN_VALUE;
        var viable = new ArrayList<ItemStack>();
        for (ItemStack option : options) {
            var remainder = FluidFill.remainder(option);
            if (requireNoRemainder && !remainder.isEmpty() && !isFluidContainerRemainder(remainder)) {
                continue;
            }
            var key = StackKey.of(option);
            // Do not expand a conversion back to any ancestor, even if pinned.
            // A tag may still offer other ingredients that can actually make progress.
            if (path.contains(key)) continue;
            if (RecipePreference.item(option).equals(preferredItem)) return new Selection(option, true);
            long amount = available(key) - allocated.getOrDefault(key, 0L);
            viable.add(option);
            if (amount > bestAmount) {
                best = option;
                bestAmount = amount;
            }
        }
        if (bestAmount >= required || viable.size() < 2 || trialDepth >= 4) return new Selection(best, true);
        // Use stocked slots first, then choose a craftable material for the remaining slots.
        if (bestAmount >= runs && slots > 1) return new Selection(best, false);
        // Prefer a complete alternative. Probe with a snapshot so testing one choice cannot consume
        // the stock required by another. Keep nested scans from exhausting the top-level budget.
        viable.sort(Comparator.comparingLong((ItemStack s) -> available(StackKey.of(s))).reversed());
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1 && (slots == 1 || trialDepth >= 2)) break;
            for (var option : viable) {
                var key = StackKey.of(option);
                if (trialDepth == 0 ? ++rootTrials > 384 : ++nestedTrials > 160)
                    return new Selection(best, bestAmount < runs);
                var before = snapshot();
                trialDepth++;
                try {
                    ensure(key, (pass == 0 ? required : runs) + allocated.getOrDefault(key, 0L));
                    return new Selection(option, pass == 0);
                } catch (MissingRecipeException | TooComplexException ignored) {
                    // Try the next compatible material.
                } finally {
                    trialDepth--;
                    restore(before);
                }
            }
        }
        return new Selection(best, bestAmount < runs);
    }

    private Snapshot snapshot() {
        return new Snapshot(new HashMap<>(this.produced), new HashMap<>(this.reserved), fluidUsed.isEmpty() ? Map.of() : new HashMap<>(fluidUsed), this.steps.size());
    }

    private void restore(Snapshot snapshot) {
        this.produced.clear();
        this.produced.putAll(snapshot.produced());
        this.reserved.clear();
        this.reserved.putAll(snapshot.reserved());
        fluidUsed.clear();
        fluidUsed.putAll(snapshot.fluidUsed());
        while (this.steps.size() > snapshot.steps()) {
            this.steps.remove(this.steps.size() - 1);
        }
    }

    private record Snapshot(Map<StackKey, Long> produced, Map<StackKey, Long> reserved, Map<FluidFill, Long> fluidUsed, int steps) {
    }

    private record Candidate(RecipeHolder<?> holder, List<IngredientChoice> ingredients, ItemStack output, boolean stonecutter, SmithingWork.Guard guard, int retained) {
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
