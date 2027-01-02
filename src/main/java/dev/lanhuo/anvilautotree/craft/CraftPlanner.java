package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.recipe.multiblock.IMultiblockRecipe;
import dev.lanhuo.anvilautotree.AutoCraftConfig;
import dev.lanhuo.anvilautotree.api.ProcessingIntegration;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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
    private static final int MAX_CRAFTS_PER_STEP = 1_000_000;

    private final List<FluidFill> fills;
    private final Map<FluidFill, Long> fluidUsed = new HashMap<>();
    private final SmithingWork smithing;
    private final boolean allowManualPackaging;
    private final int maxDepth;
    private final int maxSteps;
    private final ServerLevel level;
    private final StorageAccess storage;
    private final Map<String, ResourceLocation> preferences;
    private final Map<StackKey, Long> storedCounts = new HashMap<>();
    private final Map<StackKey, Long> produced = new HashMap<>();
    private final Map<StackKey, Long> reserved = new HashMap<>();
    // Excess from unfinished processing belongs to the preview only. It must never
    // make a downstream recipe executable until the player returns the product.
    private final Map<StackKey, Long> pending = new HashMap<>();
    private final Map<StackKey, CraftTreeNode> pendingSources = new HashMap<>();
    private final Map<StackKey, List<ProcessingIntegration.Choice>> processes = new HashMap<>();
    private final Map<StackKey, List<CostRoute>> costRoutes = new HashMap<>();
    // A dry run may itself encounter a tag. Bound speculative search independently of real steps.
    private int splitTrials;
    private int rootTrials;
    private int nestedTrials;
    private int trialDepth;
    private final RouteCosts routeCosts = new RouteCosts();
    private final List<CraftStep> steps = new ArrayList<>();
    private final Deque<StackKey> path = new ArrayDeque<>();

    private CraftPlanner(ServerLevel level, StorageAccess storage, Map<String, ResourceLocation> preferences) {
        this(level, storage, preferences, false);
    }

    private CraftPlanner(ServerLevel level, StorageAccess storage, Map<String, ResourceLocation> preferences,
                         boolean allowManualPackaging) {
        this(level, storage, preferences, allowManualPackaging,
            AutoCraftConfig.MAX_DEPTH.get(), AutoCraftConfig.MAX_STEPS.get());
    }

    private CraftPlanner(ServerLevel level, StorageAccess storage, Map<String, ResourceLocation> preferences,
                         boolean allowManualPackaging, int maxDepth, int maxSteps) {
        this.allowManualPackaging = allowManualPackaging;
        this.maxDepth = Math.max(1, maxDepth);
        this.maxSteps = Math.max(1, maxSteps);
        this.level = level;
        this.storage = storage;
        this.fills = FluidFill.options(storage.fluidStorageId());
        this.preferences = preferences;
        this.smithing = new SmithingWork(level, storage, preferences);
    }

    public static CraftPlan plan(ServerLevel level, StorageAccess storage, RecipeHolder<?> target,
        boolean stonecutter, int requestedItems, boolean produceTarget) {
        return plan(level, storage, target, stonecutter, requestedItems, produceTarget, Map.of());
    }

    public static CraftPlan plan(ServerLevel level, StorageAccess storage, RecipeHolder<?> target, boolean stonecutter,
                                 int requestedItems, boolean produceTarget, Map<String, ResourceLocation> preferences) {
        return select(level, storage, target, requestedItems, produceTarget, preferences).plan();
    }

    public record SelectionResult(RecipeHolder<?> recipe, CraftPlan plan) {}

    public static SelectionResult select(ServerLevel level, StorageAccess storage, RecipeHolder<?> original,
                                         int count, boolean batch, Map<String, ResourceLocation> preferences) {
        return select(level, storage, original, count, batch, preferences, false);
    }

    /** Player delivery may prepare manual work. Machine planners must require real outputs. */
    public static SelectionResult selectForPlayer(ServerLevel level, StorageAccess storage, RecipeHolder<?> original,
                                                   int count, boolean batch, Map<String, ResourceLocation> preferences) {
        return select(level, storage, original, count, batch, preferences, true);
    }

    private static SelectionResult select(ServerLevel level, StorageAccess storage, RecipeHolder<?> original,
                                           int count, boolean batch, Map<String, ResourceLocation> preferences,
                                           boolean allowManualPackaging) {
        var planner = new CraftPlanner(level, storage, preferences, allowManualPackaging);
        var result = planner.selectTarget(original, count, batch);
        if (!allowManualPackaging && !result.plan().isSuccess()
            && preferences.keySet().stream().anyMatch(k -> k.startsWith("ingredient/"))) {
            var automatic = new HashMap<>(preferences);
            automatic.keySet().removeIf(k -> k.startsWith("ingredient/"));
            return new CraftPlanner(level, storage, automatic, allowManualPackaging).selectTarget(original, count, batch);
        }
        return result;
    }

    private SelectionResult selectTarget(RecipeHolder<?> original, int count, boolean batch) {
        if (!RecipePreference.supports(original.value())) return single(original, count, batch);
        var output = RecipeData.result(original.value(), level);
        if (output.isEmpty()) return single(original, count, batch);
        var preferred = preferences.get(RecipePreference.recipe(output));
        if (RecipePreference.CANCELLED.equals(preferred))
            return new SelectionResult(original, cancelledPlan(output, count));
        // Keep the chosen grid recipe even if the batch search falls back to a shortage preview.
        if (preferred != null && !preferred.equals(original.id())) {
            var selected = level.getRecipeManager().byKey(preferred).orElse(null);
            if (selected != null && RecipePreference.supportsDirectCraft(selected.value())
                && ItemStack.isSameItemSameComponents(output, RecipeData.result(selected.value(), level))) {
                original = selected;
            }
        }
        if (batch) {
            var key = protectTarget(output);
            try {
                var node = routes(key, count, count, initialCount(key), original.id(), Set.of());
                var tree = new CraftTreeNode(output, finalQuantity(),
                    initialCount(key), node.crafts(), false, node.children(), node.recipeId());
                return new SelectionResult(original, new CraftPlan(steps, List.of(), List.of(), true, tree));
            } catch (ManualProcessingException manual) {
                return new SelectionResult(original, new CraftPlan(steps, List.of(), List.of(), true, manual.node()));
            } catch (MissingRecipeException failure) {
                // Preserve the chosen recipe, its processing edges and every sibling on a failed order.
                if (allowManualPackaging && failure.node.recipeId().isPresent()) {
                    return new SelectionResult(original, new CraftPlan(List.of(), List.of(),
                        List.of(failure.toComponent()), true, failure.node));
                }
                return new CraftPlanner(level, storage, preferences, allowManualPackaging).single(original, count, true);
            } catch (TooComplexException ignored) {
                return new CraftPlanner(level, storage, preferences, allowManualPackaging).single(original, count, true);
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
        var first = preferred != null ? preferred : preferences.get(RecipePreference.defaultRecipe(RecipePreference.item(output)));
        options.sort(Comparator.comparing(h -> !h.id().equals(first)));
        SelectionResult best = null;
        for (var holder : options) {
            var candidate = new CraftPlanner(level, storage, preferences, allowManualPackaging).single(holder, count, false);
            var plan = candidate.plan();
            if (holder.id().equals(preferred)) return candidate;
            if (plan.isSuccess() && (plan.steps().isEmpty() || holder.id().equals(first))) return candidate;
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

    // Explicit output orders must never become a successful zero-step craft.
    private static CraftPlan cancelledPlan(ItemStack output, long required) {
        return new CraftPlan(List.of(), List.of(),
            List.of(Component.translatable("anvilautotree.alternatives.cancelled")), true,
            CraftTreeNode.missing(output, required, 0, List.of()));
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

    static CraftPlan restock(ServerLevel level, StorageAccess storage, Map<StackKey, Integer> requirements,
                              Map<StackKey, Integer> shortages, ItemStack rod, ItemStack target,
                              Map<String, ResourceLocation> preferences) {
        // Building-rod refill uses the same AutoTree planner as a normal order.
        // Allowing manual processing here makes furnace/AnvilCraft process
        // recipes become labelled process boxes instead of being reported as
        // an ordinary missing block.  The steps remain server-authoritative
        // and use the same storage transaction path as terminal crafting.
        // Blueprint roots share dependency discovery and ranking with terminal
        // orders. Only the larger number of independent roots changes the limits.
        int blueprintDepth = Math.max(AutoCraftConfig.MAX_DEPTH.get(), 64);
        // A single shortage may still expand into a long processing chain, so
        // derive the step budget from the whole blueprint request rather than
        // the number of currently missing item types.  The hard 4096 cap keeps
        // a malformed recipe graph bounded while avoiding a false error on a
        // legitimate large structure.
        int blueprintSteps = Math.max(AutoCraftConfig.MAX_STEPS.get(), 4096);
        var planner = new CraftPlanner(level, storage, preferences, true,
            blueprintDepth, blueprintSteps);
        // The rod has already counted supplied building blocks. Protect those, including
        // other block types in a pattern, before exploring any conversion recipes.
        requirements.forEach((key, total) -> {
            long keep = total - shortages.getOrDefault(key, 0);
            planner.reserved.put(key, Math.min(keep, planner.initialCount(key)));
        });
        planner.routeCosts.prepare(new ArrayList<>(shortages.keySet()));
        var children = new ArrayList<CraftTreeNode>();
        var errors = new ArrayList<Component>();
        for (var entry : shortages.entrySet()) {
            var key = entry.getKey();
            int gap = entry.getValue();
            if (planner.steps.size() >= planner.maxSteps) {
                var limit = Component.translatable("anvilautotree.error.too_complex");
                if (!errors.contains(limit)) errors.add(limit);
                children.add(CraftTreeNode.missing(key.proto(), gap, planner.initialCount(key), List.of()));
                continue;
            }
            var before = planner.snapshot();
            try {
                children.add(planner.ensure(key, gap));
            } catch (ManualProcessingException manual) {
                children.add(manual.node());
            } catch (MissingRecipeException missing) {
                errors.add(missing.toComponent());
                children.add(missing.missingNode());
            } catch (TooComplexException limit) {
                planner.restore(before);
                var message = Component.translatable("anvilautotree.error.too_complex");
                if (!errors.contains(message)) errors.add(message);
                children.add(CraftTreeNode.missing(key.proto(), gap, planner.initialCount(key), List.of()));
            }
        }
        // Reuse the planned node when it is the blueprint target. Keep a distinct
        // machine icon for blueprints whose placement materials differ from it.
        boolean sameTarget = children.size() == 1 && (target.isEmpty()
            || ItemStack.isSameItemSameComponents(target, children.getFirst().stack()));
        ItemStack header = target.isEmpty() || shortages.containsKey(StackKey.of(target)) ? rod : target;
        var tree = sameTarget ? children.getFirst()
            : new CraftTreeNode(header, 1, 0, 1, !errors.isEmpty(), children, Optional.empty());
        return new CraftPlan(planner.steps, List.of(), errors, true, tree);
    }

    /** Prepare one registered processing recipe as a labelled manual-work package. */
    public static CraftPlan manualProcessing(ServerLevel level, StorageAccess storage, ResourceLocation recipeId,
                                              int requestedItems, Map<String, ResourceLocation> preferences) {
        var choice = ProcessingIntegration.choice(level, recipeId).orElse(null);
        if (choice == null || choice.output().isEmpty() || requestedItems < 1) {
            return CraftPlan.unsupported(List.of());
        }
        var preferred = preferences.get(RecipePreference.recipe(choice.output()));
        if (RecipePreference.CANCELLED.equals(preferred)) return cancelledPlan(choice.output(), requestedItems);
        if (preferred != null && !preferred.equals(recipeId)) {
            var alternative = ProcessingIntegration.choice(level, preferred).orElse(null);
            if (alternative != null && ItemStack.isSameItemSameComponents(choice.output(), alternative.output())) {
                choice = alternative;
            } else {
                var holder = level.getRecipeManager().byKey(preferred).orElse(null);
                if (holder != null && RecipePreference.supportsDirectCraft(holder.value())
                    && ItemStack.isSameItemSameComponents(choice.output(), RecipeData.result(holder.value(), level)))
                    return selectForPlayer(level, storage, holder, requestedItems, true, preferences).plan();
            }
        }
        var planner = new CraftPlanner(level, storage, preferences, true);
        int outputCount = choice.output().getCount();
        var key = planner.protectTarget(choice.output());
        long required = Math.ceilDiv((long) requestedItems, outputCount) * outputCount;
        long stored = planner.initialCount(key);
        try {
            var tree = planner.buildProcessingPackage(choice, key, required, required, stored);
            return new CraftPlan(planner.steps, List.of(), List.of(), true, tree);
        } catch (MissingRecipeException missing) {
            var tree = missing.missingNode();
            return new CraftPlan(planner.steps, List.of(), List.of(missing.toComponent()), true, tree);
        } catch (TooComplexException limit) {
            return new CraftPlan(planner.steps, List.of(),
                List.of(Component.translatable("anvilautotree.error.too_complex")), true,
                CraftTreeNode.missing(choice.output(), required, stored, List.of()));
        }
    }

    static CraftPlan planStructure(ServerLevel level, StorageAccess storage, RecipeHolder<?> recipe, ItemStack icon, int quantity,
                                   List<IngredientChoice> materials, Map<String, ResourceLocation> preferences) {
        // A player may need to process intermediate materials before the structure itself can be packed.
        // CraftService delivers only those work packages until the real components are available.
        return new CraftPlanner(level, storage, preferences, true)
            .planMaterials(recipe, false, quantity, icon, materials, List.of(), false, List.of(), null, 0);
    }

    // A structure can list its parts in either order. Before expanding any one part, set aside
    // the stocked, non-interchangeable inputs of the others. Never speculate about a choice of recipes.
    private Map<StackKey, Map<StackKey, Long>> holdStructureInputs(Map<StackKey, Integer> parts, int quantity) {
        var held = new HashMap<StackKey, Map<StackKey, Long>>();
        if (parts.size() < 2) return held;
        for (var entry : parts.entrySet()) {
            var key = entry.getKey();
            long needed = (long) entry.getValue() * quantity;
            long shortage = needed - Math.min(needed, available(key));
            var claim = new HashMap<StackKey, Long>();
            holdStock(claim, key, needed);
            held.put(key, claim);
            if (shortage <= 0) continue;
            var routes = costRoutes(key);
            if (routes.size() != 1) continue;
            var route = routes.getFirst();
            long runs = Math.ceilDiv(shortage, route.output());
            for (var slot : route.slots()) {
                if (slot.size() != 1) continue;
                var input = slot.getFirst();
                holdStock(claim, StackKey.of(input), input.getCount() * runs);
            }
        }
        return held;
    }

    private void holdStock(Map<StackKey, Long> held, StackKey key, long needed) {
        long amount = Math.min(available(key), needed);
        if (amount <= 0) return;
        held.merge(key, amount, Long::sum);
        reserved.merge(key, amount, Long::sum);
    }

    private void releaseStock(Map<StackKey, Long> held) {
        held.forEach((key, amount) -> reserved.merge(key, -amount, Long::sum));
    }

    private CraftPlan planMaterials(RecipeHolder<?> target, boolean stonecutter, int quantity, ItemStack output,
                                    List<IngredientChoice> root, List<Component> initialPreview,
                                    boolean produceTarget, List<ItemStack> gridInputs, SmithingWork.Guard guard, int retained) {
        if (RecipePreference.cancelled(preferences, output))
            return cancelledPlan(output, (long) quantity * output.getCount());
        var preview = new ArrayList<>(initialPreview);
        List<Component> errors = new ArrayList<>();
        List<CraftTreeNode> rootChildren = new ArrayList<>();
        boolean manualProcessing = false;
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
        var totals = aggregate(root);
        var claims = target.value() instanceof IMultiblockRecipe ? holdStructureInputs(totals, quantity) : null;
        for (Map.Entry<StackKey, Integer> entry : totals.entrySet()) {
            StackKey key = entry.getKey();
            if (claims != null) releaseStock(claims.getOrDefault(key, Map.of()));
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
                    produceTarget && guard == null && !stonecutter ? refills : null,
                    alternatives(StackKey.of(output), target.id(), key)));
            } catch (ManualProcessingException exception) {
                manualProcessing = true;
                rootChildren.add(exception.node());
            } catch (MissingRecipeException exception) {
                errors.add(exception.toComponent());
                rootChildren.add(exception.missingNode());
            } catch (TooComplexException exception) {
                errors.add(Component.translatable("anvilautotree.error.too_complex"));
                break;
            }
        }
        if (produceTarget && errors.isEmpty() && !manualProcessing) {
            if (this.steps.size() >= this.maxSteps) {
                errors.add(Component.translatable("anvilautotree.error.too_complex"));
            } else {
                appendStep(new CraftStep(root, output, quantity, stonecutter,
                    target.id(), null, guard, true, refills, retained));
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
            produceTarget && !manualProcessing ? quantity : 0,
            !errors.isEmpty(),
            rootChildren,
            Optional.of(target.id())
        );
        return new CraftPlan(this.steps, preview, errors, true, tree, manualProcessing ? List.of() : gridInputs);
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
        if (!(recipe instanceof CraftingRecipe crafting && input instanceof CraftingInput grid)) {
            return recipe.assemble(input, level.registryAccess());
        }
        var remainders = crafting.getRemainingItems(grid);
        for (int i = 0; i < input.size(); i++) {
            var expected = FluidFill.remainder(input.getItem(i));
            if (!ItemStack.matches(expected, remainders.get(i))) return ItemStack.EMPTY;
            if (!expected.isEmpty() && !isFluidContainerRemainder(expected)) return ItemStack.EMPTY;
        }
        return recipe.assemble(input, level.registryAccess());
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

    // Only the current ingredient slot determines interchangeability. A color
    // required by a different branch or pinned by the player remains exact.
    private Set<StackKey> alternatives(StackKey parent, ResourceLocation recipe, StackKey selected) {
        for (var route : costRoutes(parent)) {
            if (!route.id().equals(recipe)) continue;
            Set<StackKey> accepted = null;
            for (int i = 0; i < route.slots().size(); i++) {
                var slot = route.slots().get(i);
                if (slot.stream().noneMatch(s -> ItemStack.isSameItemSameComponents(s, selected.proto()))) continue;
                if (slot.size() < 2 || route.manual() && preferences.containsKey(RecipePreference.ingredient(recipe, i)))
                    return Set.of();
                Set<StackKey> group = substitutes(slot);
                if (accepted == null) accepted = group;
                else if (!accepted.equals(group)) return Set.of();
            }
            return accepted == null ? Set.of() : accepted;
        }
        return Set.of();
    }

    private static Set<StackKey> substitutes(List<ItemStack> options) {
        if (options.size() < 2) return Set.of();
        var group = new java.util.HashSet<StackKey>();
        int count = options.getFirst().getCount();
        for (var input : options) {
            if (input.getCount() != count) return Set.of();
            group.add(StackKey.of(input));
        }
        return group;
    }

    // A recipe that would consume an already accepted input, at no gain in
    // quantity, cannot improve the order. For example, crushing accepts wool
    // directly, so obtaining its white icon by dyeing other wool is redundant.
    private Set<ResourceLocation> redundantConversions(StackKey key, Set<StackKey> accepted) {
        if (accepted.size() < 2 || preferences.containsKey(RecipePreference.recipe(key.proto()))) return Set.of();
        var skip = new java.util.HashSet<ResourceLocation>();
        for (var route : costRoutes(key)) {
            for (var slot : route.slots()) {
                if (slot.isEmpty() || slot.stream().anyMatch(s -> s.getCount() < route.output())) continue;
                if (slot.stream().map(StackKey::of).allMatch(k -> accepted.contains(k) || path.contains(k))) {
                    skip.add(route.id());
                    break;
                }
            }
        }
        return skip;
    }

    // An unresolved path can also return to the same ingredient group through
    // an intermediate product (wool -> string -> another wool). Only fold the
    // failed path, after all supplied routes have had a chance to run.
    private boolean revisitsMissingAlternative(CraftTreeNode node, Set<StackKey> accepted) {
        for (var child : node.children()) {
            if (!child.missing()) continue;
            if (accepted.contains(StackKey.of(child.stack())) || revisitsMissingAlternative(child, accepted))
                return true;
        }
        return false;
    }

    private CraftTreeNode ensure(StackKey key, long required) {
        return ensure(key, required, Set.of());
    }

    private CraftTreeNode ensure(StackKey key, long required, Set<StackKey> accepted) {
        long available = this.available(key);
        long fromStock = Math.min(required, available);
        if (fromStock < required && RecipePreference.cancelled(preferences, key.proto()))
            throw MissingRecipeException.leaf(key, false, required, available);
        this.reserved.merge(key, fromStock, Long::sum);
        if (fromStock == required) {
            return CraftTreeNode.leaf(key.proto(), required, available);
        }

        // Keep the stock counted towards this ingredient reserved while its recipes are explored.
        // Otherwise a child can consume that same stock and return it through a conversion cycle.
        long gap = required - fromStock;
        long awaiting = Math.min(gap, pending.getOrDefault(key, 0L));
        if (awaiting > 0) {
            pending.merge(key, -awaiting, Long::sum);
            if (awaiting == gap) {
                var source = pendingSources.get(key);
                throw new ManualProcessingException(new CraftTreeNode(key.proto(), required, available,
                    1, false, List.of(), source == null ? Optional.empty() : source.recipeId()));
            }
        }
        long missing = gap - awaiting;
        try {
            CraftTreeNode node = this.craft(key, required, missing, available, accepted);
            this.reserved.merge(key, missing, Long::sum);
            if (awaiting > 0) throw new ManualProcessingException(node);
            return node;
        } catch (MissingRecipeException | TooComplexException exception) {
            this.reserved.merge(key, -fromStock, Long::sum);
            if (awaiting > 0) pending.merge(key, awaiting, Long::sum);
            if (exception instanceof MissingRecipeException failed && accepted.size() > 1
                && !preferences.containsKey(RecipePreference.recipe(key.proto()))
                && revisitsMissingAlternative(failed.node, accepted))
                throw MissingRecipeException.leaf(key, false, required, available);
            throw exception;
        }
    }

    private CraftTreeNode craft(StackKey key, long required, long missing, long stored, Set<StackKey> accepted) {
        if (this.path.contains(key)) {
            throw MissingRecipeException.leaf(key, true, required, stored);
        }
        if (this.path.size() >= this.maxDepth) {
            throw new TooComplexException();
        }
        if (this.steps.size() >= this.maxSteps) {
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
                    if (steps.size() >= maxSteps) throw new TooComplexException();
                    produced.merge(key, missing, Long::sum);
                    steps.add(new CraftStep(List.of(new IngredientChoice(container, 1)), key.proto(), (int) missing,
                        false, ResourceLocation.fromNamespaceAndPath("anvilautotree", "fluid_filling"), fill));
                    return new CraftTreeNode(key.proto(), required, stored, (int) missing, false, List.of(child), Optional.empty());
                } catch (ManualProcessingException manual) {
                    // Keep the container's work package, but do not fill a container
                    // that the player has yet to manufacture.
                    fluidUsed.merge(fill, -missing * fill.fluid().getAmount(), Long::sum);
                    throw new ManualProcessingException(new CraftTreeNode(key.proto(), required, stored,
                        (int) missing, false, List.of(manual.node()), Optional.empty()));
                } catch (MissingRecipeException exception) {
                    restore(before);
                    fillFailure = exception;
                }
            }
            try {
                return routes(key, required, missing, stored, null, redundantConversions(key, accepted));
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
    private CraftTreeNode ensureInput(StackKey key, int perCraft, long runs, List<CraftStep.Refill> refills,
                                      Set<StackKey> accepted) {
        long total = perCraft * runs;
        if (refills == null || runs < 2 || fills.isEmpty() || RecipePreference.cancelled(preferences, key.proto()))
            return ensure(key, total, accepted);
        long stock = available(key);
        if (stock >= total) return ensure(key, total, accepted);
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
        return ensure(key, total, accepted);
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
            return INDICES.computeIfAbsent(level.getRecipeManager().getRecipes(), ignored -> indexOutputs())
                .getOrDefault(item, List.of());
        }
    }

    private Map<Item, List<OutputRecipe>> indexOutputs() {
        Map<Item, List<OutputRecipe>> index = new HashMap<>();
        for (RecipeHolder<CraftingRecipe> holder : this.level.getRecipeManager().getAllRecipesFor(RecipeType.CRAFTING)) {
            ItemStack output = RecipeData.result(holder.value(), level);
            if (!output.isEmpty()) {
                index.computeIfAbsent(output.getItem(), ignored -> new ArrayList<>())
                    .add(new OutputRecipe(holder, output, false));
            }
        }
        for (RecipeHolder<StonecutterRecipe> holder : this.level.getRecipeManager().getAllRecipesFor(RecipeType.STONECUTTING)) {
            ItemStack output = RecipeData.result(holder.value(), level);
            if (!output.isEmpty()) {
                index.computeIfAbsent(output.getItem(), ignored -> new ArrayList<>())
                    .add(new OutputRecipe(holder, output, true));
            }
        }
        for (var holder : level.getRecipeManager().getAllRecipesFor(RecipeType.SMITHING)) {
            if (!(holder.value() instanceof net.minecraft.world.item.crafting.SmithingTransformRecipe)) continue;
            var output = RecipeData.result(holder.value(), level);
            if (!output.isEmpty()) index.computeIfAbsent(output.getItem(), k -> new ArrayList<>())
                .add(new OutputRecipe(holder, output, false));
        }
        var type = dev.dubhe.anvilcraft.init.recipe.ModRecipeTypes.MULTIPLE_TO_ONE_SMITHING_TYPE.get();
        for (var holder : level.getRecipeManager().getAllRecipesFor(type)) {
            var output = RecipeData.result(holder.value(), level);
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

    private List<Candidate> findCandidates(StackKey key, long missing, boolean target, Set<ResourceLocation> skip) {
        // Split batches re-enter here when a tag needs a different material.
        var pinned = preferences.get(RecipePreference.recipe(key.proto()));
        List<Candidate> found = new ArrayList<>();
        for (OutputRecipe recipe : outputs(key.proto().getItem())) {
            if (!ItemStack.isSameItemSameComponents(recipe.output(), key.proto())) continue;
            var holder = recipe.holder();
            if (skip.contains(holder.id()) || pinned != null && !pinned.equals(holder.id())) continue;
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
                found.add(new Candidate(holder, production.consumed(), production.output(),
                    recipe.stonecutter(), null, production.retained()));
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

    private record SearchRoute(Candidate craft, ProcessingIntegration.Choice process) {
        ItemStack output() { return craft == null ? process.output() : craft.output(); }
        ResourceLocation id() { return craft == null ? process.id() : craft.holder().id(); }
    }

    private CraftTreeNode routes(StackKey key, long required, long missing, long stored, ResourceLocation original,
                                 Set<ResourceLocation> skip) {
        boolean target = original != null;
        routeCosts.prepare(List.of(key));
        var candidates = findCandidates(key, missing, target, skip);
        var preferred = preferences.get(RecipePreference.recipe(key.proto()));
        var first = preferred != null ? preferred : preferences.get(RecipePreference.defaultRecipe(RecipePreference.item(key.proto())));
        boolean useProcesses = allowManualPackaging;
        var processing = useProcesses ? processingChoices(key) : List.<ProcessingIntegration.Choice>of();
        if (!skip.isEmpty()) processing = processing.stream().filter(p -> !skip.contains(p.id())).toList();
        var stockedCraftRuns = new java.util.IdentityHashMap<Candidate, Long>();
        for (var candidate : candidates) stockedCraftRuns.put(candidate, stockRuns(candidate));
        var stockedProcesses = new HashMap<ResourceLocation, Boolean>();
        for (var option : processing) {
            stockedProcesses.put(option.id(), option.id().equals(first)
                || hasProcessInputs(option, Math.ceilDiv(missing, option.output().getCount())));
        }
        candidates.sort(Comparator
            .comparing((Candidate c) -> !c.holder().id().equals(first))
            .thenComparing(c -> stockedCraftRuns.get(c) < runs(c, missing))
            .thenComparingLong(c -> runs(c, missing) * c.output().getCount() - missing)
            .thenComparing(c -> !c.holder().id().equals(original))
            .thenComparingLong(c -> -Math.min(missing, stockedCraftRuns.get(c) * c.output().getCount()))
            .thenComparingInt(c -> c.ingredients().size())
            .thenComparing(c -> c.holder().id()));

        MissingRecipeException failure = null;
        boolean complex = false;
        boolean triedExact = false;
        // After the first choice, prefer fully supplied crafting and mixed recipes. Once expansion is
        // needed, compare crafting and processing in one queue instead of accepting
        // the first depth-first process, which could walk through every dye variant.
        for (int pass = 0; pass < 3; pass++) {
            var ordered = new ArrayList<SearchRoute>();
            for (var candidate : candidates) {
                boolean ready = candidate.holder().id().equals(first)
                    || stockedCraftRuns.get(candidate) >= runs(candidate, missing);
                if (pass == 0 && ready || pass == 2 && !ready) ordered.add(new SearchRoute(candidate, null));
            }
            for (var option : processing) {
                // Try a starred process before stocked crafts. Failed trials use the same rollback as any other route.
                if (option.id().equals(first)) {
                    if (pass == 0) ordered.addFirst(new SearchRoute(null, option));
                } else {
                    boolean ready = stockedProcesses.get(option.id());
                    if (pass == 1 && ready || pass == 2 && !ready) ordered.add(new SearchRoute(null, option));
                }
            }
            if (pass == 2 && !ordered.isEmpty()) {
                var roots = new ArrayList<StackKey>();
                for (var route : ordered) {
                    if (route.craft() != null) route.craft().ingredients().forEach(i -> roots.add(i.key()));
                    else route.process().slots().forEach(slot -> slot.forEach(i -> roots.add(StackKey.of(i))));
                }
                var costs = routeCosts.prepare(roots);
                var scores = new HashMap<ResourceLocation, RouteCost>();
                for (var route : ordered) {
                    long amount = Math.ceilDiv(missing, route.output().getCount());
                    scores.put(route.id(), route.craft() != null
                        ? costs.ingredients(aggregate(route.craft().ingredients()), amount).step()
                        : costs.slots(route.process().slots(), route.id(), amount).step());
                }
                ordered.sort(Comparator.comparing((SearchRoute r) -> scores.get(r.id()))
                    .thenComparingLong(r -> Math.ceilDiv(missing, r.output().getCount()) * r.output().getCount() - missing)
                    .thenComparing(r -> r.craft() == null)
                    .thenComparing(r -> !r.id().equals(original))
                    .thenComparing(r -> !r.id().getNamespace().equals("minecraft"))
                    .thenComparing(SearchRoute::id));
            }
            for (var route : ordered) {
                long amount = Math.ceilDiv(missing, route.output().getCount());
                if (pass == 0 && !route.id().equals(first) && !triedExact
                    && amount * route.output().getCount() > missing && candidates.size() > 1
                    && missing > 1 && trialDepth == 0) {
                    triedExact = true;
                    var exact = exactStock(key, candidates, required, missing, stored, target);
                    if (exact != null) return exact;
                }
                var before = snapshot();
                try {
                    if (route.craft() != null) return runRoute(key, route.craft(), amount, required, stored, target);
                    throw new ManualProcessingException(buildProcessingPackage(route.process(), key, required, missing, stored));
                } catch (ManualProcessingException manualInput) {
                    long extra = amount * route.output().getCount() - missing;
                    if (!target && extra > 0) recordPending(key, extra, manualInput.node());
                    throw manualInput;
                } catch (MissingRecipeException ex) {
                    restore(before);
                    if (failure == null || failure.cycle && !ex.cycle || preferred != null) failure = ex;
                    // A complete, optimistic dependency graph proves that none of
                    // these routes is supplied. Keep the shortest failure tree with
                    // all its material branches instead of enumerating every
                    // conversion of every missing material.
                    if (pass == 2 && routeCosts.complete
                        && ordered.stream().allMatch(r -> routeCosts.lowerBound(r).missing() > 0))
                        throw failure;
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
            if (pass != 1 && missing > 1 && !candidates.isEmpty() && trialDepth < 2 && splitTrials < MAX_SPLIT_TRIALS) {
                var split = splitRoutes(key, candidates, required, missing, stored, target, pass == 2, skip);
                if (split != null) return split;
            }
        }
        if (failure != null) throw failure;
        if (complex) throw new TooComplexException();
        throw MissingRecipeException.leaf(key, false, required, stored);
    }

    private List<ProcessingIntegration.Choice> processingChoices(StackKey key) {
        return processes.computeIfAbsent(key, output -> {
            var preferred = preferences.get(RecipePreference.recipe(output.proto()));
            return ProcessingIntegration.alternatives(level, output.proto()).stream()
                .filter(c -> !c.output().isEmpty() && ItemStack.isSameItemSameComponents(c.output(), output.proto()))
                .filter(c -> preferred == null || preferred.equals(c.id()))
                .sorted(Comparator.comparingInt((ProcessingIntegration.Choice c) -> c.slots().size())
                    .thenComparing(c -> {
                        var holder = level.getRecipeManager().byKey(c.id()).orElse(null);
                        return holder == null || !(holder.value() instanceof dev.dubhe.anvilcraft.recipe.anvil.wrap.SuperHeatingRecipe);
                    }).thenComparing(ProcessingIntegration.Choice::id))
                .toList();
        });
    }

    // Rank dependencies without reserving stock or executing speculative plans. A
    // bounded relaxation lets a supplied short route propagate through tag choices.
    // Cycles have no initial cost and cannot make themselves appear craftable.
    private record RouteCost(int missing, int steps) implements Comparable<RouteCost> {
        private static final int LIMIT = 1_000_000;
        private static final RouteCost ZERO = new RouteCost(0, 0);
        private static final RouteCost UNKNOWN = new RouteCost(LIMIT, LIMIT);
        private static final RouteCost LEAF = new RouteCost(1, 0);

        RouteCost plus(RouteCost other) {
            return new RouteCost(Math.min(LIMIT, missing + other.missing), Math.min(LIMIT, steps + other.steps));
        }
        RouteCost step() { return plus(new RouteCost(0, 1)); }
        @Override public int compareTo(RouteCost other) {
            int byStock = Integer.compare(missing, other.missing);
            return byStock != 0 ? byStock : Integer.compare(steps, other.steps);
        }
    }

    private record CostRoute(ResourceLocation id, int output, List<List<ItemStack>> slots, boolean manual) {}

    private List<CostRoute> costRoutes(StackKey key) {
        return costRoutes.computeIfAbsent(key, output -> {
            var found = new ArrayList<CostRoute>();
            var preferred = preferences.get(RecipePreference.recipe(output.proto()));
            if (RecipePreference.CANCELLED.equals(preferred)) return List.of();
            for (var entry : outputs(output.proto().getItem())) {
                var holder = entry.holder();
                if (!ItemStack.isSameItemSameComponents(entry.output(), output.proto())
                    || preferred != null && !preferred.equals(holder.id())) continue;
                if (SmithingWork.supports(holder.value())) {
                    if (storage.fluidStorageId() == null) continue;
                    var operation = smithing.prepare(holder.value(), false);
                    if (operation == null) continue;
                    var guard = operation.guard();
                    if (guard != null && !guard.builtIn() && !guard.template().isEmpty()
                        && initialCount(StackKey.of(guard.template())) < 1) continue;
                    found.add(new CostRoute(holder.id(), operation.output().getCount(),
                        operation.inputs().stream().map(i -> List.of(i.key().proto().copyWithCount(i.perCraft()))).toList(), false));
                    continue;
                }
                if (!RecipePreference.supportsDirectCraft(holder.value())) continue;
                var slots = new ArrayList<List<ItemStack>>();
                var ingredients = RecipeData.ingredients(holder.value());
                boolean valid = true;
                int retained = 0;
                for (int slot = 0; slot < ingredients.size(); slot++) {
                    if (ingredients.get(slot).isEmpty()) continue;
                    var item = RecipePreference.preferred(preferences, holder.id(),
                        RecipePreference.group(holder.value(), slot));
                    var choices = RecipeData.options(ingredients.get(slot).get(), level).stream()
                        .filter(i -> item == null || RecipePreference.item(i).equals(item))
                        .filter(i -> {
                            var remainder = FluidFill.remainder(i);
                            return remainder.isEmpty() || isFluidContainerRemainder(remainder);
                        })
                        .toList();
                    if (choices.isEmpty()) { valid = false; break; }
                    if (choices.size() == 1 && StackKey.of(choices.getFirst()).equals(output)) retained++;
                    else slots.add(choices);
                }
                // A duplicating recipe needs a real retained seed. Other self-inputs
                // remain unavailable, matching netProduction and target protection.
                if (!valid || slots.isEmpty() || retained >= entry.output().getCount()
                    || retained > initialCount(output)) continue;
                found.add(new CostRoute(holder.id(), entry.output().getCount() - retained, slots, false));
            }
            if (allowManualPackaging) for (var process : processingChoices(output))
                if (process.output().getCount() > 0 && !process.slots().isEmpty())
                    found.add(new CostRoute(process.id(), process.output().getCount(), process.slots(), true));
            for (var fill : fills) if (ItemStack.isSameItemSameComponents(fill.result(), output.proto())
                && fill.available() >= fill.fluid().getAmount())
                found.add(new CostRoute(ResourceLocation.fromNamespaceAndPath("anvilautotree", "fluid_filling"), 1,
                    List.of(List.of(fill.container().copyWithCount(1))), false));
            return List.copyOf(found);
        });
    }

    /**
     * One optimistic dependency table per order. Recipe definitions are visited
     * once, then a reverse work queue propagates improvements to their consumers.
     * Inventory reservations and quantities are always checked by ensure().
     */
    private final class RouteCosts {
        private static final int MAX_NODES = 4096;
        private static final int MAX_OPTIONS = 131072;
        private final Map<StackKey, List<CostRoute>> graph = new java.util.LinkedHashMap<>();
        private final Map<StackKey, RouteCost> costs = new HashMap<>();
        private boolean complete = true;
        private final java.util.Set<StackKey> generatedSeeds = new java.util.HashSet<>();

        RouteCosts prepare(List<StackKey> roots) {
            var queue = new ArrayDeque<StackKey>();
            var seen = new java.util.HashSet<StackKey>();
            for (var root : roots) if (!graph.containsKey(root) && seen.add(root)) queue.addLast(root);
            boolean changed = !queue.isEmpty();
            // Returned containers can create a source absent from initial stock.
            // Seeds are monotonic within this order, including after a dry-run
            // rollback. Extra seeds only weaken pruning. ensure() still validates
            // every real reservation, so they can never authorise free output.
            for (var source : List.of(produced, pending)) for (var entry : source.entrySet())
                if (entry.getValue() > 0 && costs.getOrDefault(entry.getKey(), RouteCost.UNKNOWN).missing() > 0
                    && generatedSeeds.add(entry.getKey())) changed = true;
            int budget = MAX_OPTIONS;
            while (!queue.isEmpty() && graph.size() < MAX_NODES && budget > 0) {
                var key = queue.removeFirst();
                var definitions = costRoutes(key);
                graph.put(key, definitions);
                for (var route : definitions) for (var slot : route.slots()) for (var input : slot) {
                    if (--budget < 0) break;
                    var dependency = StackKey.of(input);
                    if (graph.containsKey(dependency)) continue;
                    if (seen.size() < MAX_NODES && seen.add(dependency)) queue.addLast(dependency);
                    else if (!seen.contains(dependency)) complete = false;
                }
            }
            if (!queue.isEmpty() || budget <= 0) complete = false;
            if (changed) relax();
            return this;
        }

        private void relax() {
            costs.clear();
            var parents = new HashMap<StackKey, java.util.Set<StackKey>>();
            for (var entry : graph.entrySet()) {
                var key = entry.getKey();
                // Initial stock is an optimistic seed, independent of temporary
                // reservations. It can never prove a feasible route impossible.
                if (initialCount(key) > 0 || generatedSeeds.contains(key)) costs.put(key, RouteCost.ZERO);
                else if (entry.getValue().isEmpty()) costs.put(key, RouteCost.LEAF);
                for (var route : entry.getValue()) for (var slot : route.slots()) for (var input : slot)
                    parents.computeIfAbsent(StackKey.of(input), ignored -> new java.util.HashSet<>()).add(key);
            }
            var queue = new ArrayDeque<>(graph.keySet());
            var queued = new java.util.HashSet<>(graph.keySet());
            int budget = MAX_OPTIONS;
            while (!queue.isEmpty() && --budget > 0) {
                var key = queue.removeFirst();
                queued.remove(key);
                var old = costs.getOrDefault(key, RouteCost.UNKNOWN);
                var best = old;
                for (var route : graph.get(key)) {
                    var score = boundSlots(route.slots(), route.manual() ? route.id() : null).step();
                    if (score.compareTo(best) < 0) best = score;
                }
                if (best.compareTo(old) >= 0) continue;
                costs.put(key, best);
                for (var parent : parents.getOrDefault(key, java.util.Set.of()))
                    if (queued.add(parent)) queue.addLast(parent);
            }
            if (!queue.isEmpty()) complete = false;
        }

        private RouteCost boundSlots(List<List<ItemStack>> slots, ResourceLocation recipe) {
            var total = RouteCost.ZERO;
            for (int slot = 0; slot < slots.size(); slot++) {
                var selected = recipe == null ? null : preferences.get(RecipePreference.ingredient(recipe, slot));
                var best = RouteCost.UNKNOWN;
                for (var input : slots.get(slot)) {
                    if (selected != null && !selected.equals(RecipePreference.item(input))) continue;
                    var cost = costs.getOrDefault(StackKey.of(input), RouteCost.UNKNOWN);
                    if (cost.compareTo(best) < 0) best = cost;
                }
                total = total.plus(best);
            }
            return total;
        }

        RouteCost lowerBound(SearchRoute route) {
            if (route.craft() == null) return boundSlots(route.process().slots(), route.id());
            var total = RouteCost.ZERO;
            for (var input : route.craft().ingredients())
                total = total.plus(costs.getOrDefault(input.key(), RouteCost.UNKNOWN));
            return total;
        }

        RouteCost input(StackKey key, long amount) {
            if (path.contains(key)) return RouteCost.UNKNOWN;
            if (available(key) + pending.getOrDefault(key, 0L) >= amount) return RouteCost.ZERO;
            // Re-evaluate the immediate quantity using live reservations. Deeper
            // dependencies use the shared lower bound, never recursive dry runs.
            var definitions = graph.get(key);
            if (definitions == null || definitions.isEmpty()) return costs.getOrDefault(key, RouteCost.LEAF);
            var best = RouteCost.UNKNOWN;
            long gap = amount - Math.max(0, available(key) + pending.getOrDefault(key, 0L));
            for (var route : definitions) {
                var score = slotCosts(route.slots(), route.manual() ? route.id() : null,
                    Math.ceilDiv(gap, route.output())).step();
                if (score.compareTo(best) < 0) best = score;
            }
            return best;
        }

        RouteCost ingredients(Map<StackKey, Integer> ingredients, long runs) {
            var total = RouteCost.ZERO;
            for (var entry : ingredients.entrySet()) total = total.plus(input(entry.getKey(), entry.getValue() * runs));
            return total;
        }

        RouteCost slots(List<List<ItemStack>> slots, ResourceLocation recipe, long runs) {
            var total = RouteCost.ZERO;
            for (int slot = 0; slot < slots.size(); slot++) {
                var preferred = preferences.get(RecipePreference.ingredient(recipe, slot));
                var best = RouteCost.UNKNOWN;
                for (var stack : slots.get(slot)) {
                    if (preferred != null && !preferred.equals(RecipePreference.item(stack))) continue;
                    var cost = input(StackKey.of(stack), stack.getCount() * runs);
                    if (cost.compareTo(best) < 0) best = cost;
                }
                total = total.plus(best);
            }
            return total;
        }

        private RouteCost slotCosts(List<List<ItemStack>> slots, ResourceLocation recipe, long runs) {
            var total = RouteCost.ZERO;
            for (int slot = 0; slot < slots.size(); slot++) {
                var selected = recipe == null ? null : preferences.get(RecipePreference.ingredient(recipe, slot));
                var best = RouteCost.UNKNOWN;
                for (var input : slots.get(slot)) {
                    if (selected != null && !selected.equals(RecipePreference.item(input))) continue;
                    var key = StackKey.of(input);
                    if (path.contains(key)) continue;
                    var cost = available(key) + pending.getOrDefault(key, 0L) >= runs * input.getCount()
                        ? RouteCost.ZERO : costs.getOrDefault(key, RouteCost.UNKNOWN);
                    if (cost.compareTo(best) < 0) best = cost;
                }
                total = total.plus(best);
            }
            return total;
        }
    }

    private void recordPending(StackKey key, long extra, CraftTreeNode source) {
        pending.merge(key, extra, Long::sum);
        pendingSources.put(key, source);
    }

    private boolean hasProcessInputs(ProcessingIntegration.Choice option, long runs) {
        if (stockedProcessInputs(option, runs, 0, new HashMap<>(), new int[]{2048}, null)) return true;
        var split = mixedStock(option, runs);
        return split != null && split.fixed().entrySet().stream()
            .allMatch(e -> available(e.getKey()) >= e.getValue() * runs);
    }

    private ProcessAllocation mixedStock(ProcessingIntegration.Choice option, long runs) {
        return ProcessAllocation.split(option, runs, preferences, path, this::available, maxSteps - steps.size());
    }

    private boolean stockedProcessInputs(ProcessingIntegration.Choice option, long runs, int slot,
                                         Map<StackKey, Long> used, int[] budget, List<ItemStack> selected) {
        if (--budget[0] < 0) return false;
        if (slot == option.slots().size()) return true;
        var preferred = preferences.get(RecipePreference.ingredient(option.id(), slot));
        for (var input : option.slots().get(slot)) {
            if (budget[0] <= 0) return false;
            if (preferred != null && !preferred.equals(RecipePreference.item(input))) continue;
            var key = StackKey.of(input);
            long previous = used.getOrDefault(key, 0L);
            long required = previous + runs * input.getCount();
            if (path.contains(key) || required > available(key) + pending.getOrDefault(key, 0L)) continue;
            used.put(key, required);
            if (selected != null) selected.add(input.copy());
            if (stockedProcessInputs(option, runs, slot + 1, used, budget, selected)) return true;
            if (selected != null) selected.removeLast();
            if (previous == 0) used.remove(key);
            else used.put(key, previous);
        }
        return false;
    }

    private CraftTreeNode buildProcessingPackage(ProcessingIntegration.Choice option, StackKey key, long required,
                                                  long missing, long stored) {
        if (option.output().isEmpty()) throw new TooComplexException();
        long runs = Math.ceilDiv(missing, option.output().getCount());
        if (runs < 1 || runs > MAX_CRAFTS_PER_STEP || option.slots().isEmpty() || option.slots().size() > 27
            || option.slots().stream().anyMatch(List::isEmpty)
            || option.slots().stream().flatMap(List::stream).anyMatch(input ->
                input.isEmpty() || !input.canFitInsideContainerItems())) throw new TooComplexException();
        var split = mixedStock(option, runs);
        if (split != null) {
            // Reserve every allocated item once, then plan any fixed ingredients that still need crafting.
            var children = new ArrayList<CraftTreeNode>();
            split.stocked().forEach((input, count) -> children.add(ensure(input, count)));
            if (!planInputs(key, required, stored, option.id(), split.fixed(), runs, children, null)) {
                for (var lot : split.lots()) packProcess(option, key, lot.inputs(), lot.runs());
            }
            return new CraftTreeNode(key.proto(), required, stored, Math.toIntExact(runs), false,
                children, Optional.of(option.id()));
        }
        var selected = chooseProcessInputs(option, runs);
        if (selected.size() != option.slots().size()) throw MissingRecipeException.leaf(key, true, required, stored);
        var totals = new java.util.LinkedHashMap<StackKey, Integer>();
        for (var input : selected) {
            var inputKey = StackKey.of(input);
            totals.merge(inputKey, input.getCount(), Math::addExact);
        }
        var children = new ArrayList<CraftTreeNode>();
        if (!planInputs(key, required, stored, option.id(), totals, runs, children, null))
            packProcess(option, key, totals, runs);
        return new CraftTreeNode(key.proto(), required, stored, Math.toIntExact(runs), false,
            children, Optional.of(option.id()));
    }

    private void packProcess(ProcessingIntegration.Choice option, StackKey key,
                             Map<StackKey, Integer> totals, long runs) {
        long low = 0, high = runs;
        while (low < high) {
            long candidate = (low + high + 1) / 2;
            long slots = 0;
            for (var entry : totals.entrySet()) slots += Math.ceilDiv(entry.getValue() * candidate,
                Math.max(1, entry.getKey().proto().getMaxStackSize()));
            if (slots <= dev.lanhuo.anvilautotree.item.ProcessBoxItem.MAX_SLOTS) low = candidate;
            else high = candidate - 1;
        }
        if (low == 0 || Math.ceilDiv(runs, low) > maxSteps - steps.size())
            throw new TooComplexException();
        for (long remaining = runs; remaining > 0;) {
            long batch = Math.min(remaining, low);
            var packedContents = new ArrayList<ItemStack>();
            var inputs = new ArrayList<IngredientChoice>();
            for (var entry : totals.entrySet()) {
                ItemStack input = entry.getKey().proto();
                long total = entry.getValue() * batch;
                inputs.add(new IngredientChoice(entry.getKey(), Math.toIntExact(total)));
                while (total > 0) {
                    int chunk = (int) Math.min(total, Math.max(1, input.getMaxStackSize()));
                    packedContents.add(input.copyWithCount(chunk));
                    total -= chunk;
                }
            }
            var box = ProcessingPackages.create(level, option.id(), key.proto(),
                batch * option.output().getCount(), packedContents, inputs);
            // Group matching types at delivery, after the complete recipe dependencies are planned.
            steps.add(new CraftStep(inputs, box, 1, false, option.id(), null, null, true));
            remaining -= batch;
        }
    }

    private List<ItemStack> chooseProcessInputs(ProcessingIntegration.Choice option, long runs) {
        if (option.slots().stream().allMatch(slot -> slot.size() == 1)) {
            for (int slot = 0; slot < option.slots().size(); slot++) {
                var stack = option.slots().get(slot).getFirst();
                var preferred = preferences.get(RecipePreference.ingredient(option.id(), slot));
                if (path.contains(StackKey.of(stack)) || preferred != null && !preferred.equals(RecipePreference.item(stack)))
                    return List.of();
            }
            return option.slots().stream().map(slot -> slot.getFirst().copy()).toList();
        }
        var selected = new ArrayList<ItemStack>();
        // Equal-count tag alternatives have the same optimal stock score. A fully
        // supplied assignment needs no dependency graph or speculative planning.
        boolean equalCounts = option.slots().stream().allMatch(slot ->
            !slot.isEmpty() && slot.stream().allMatch(input -> input.getCount() == slot.getFirst().getCount()));
        if (equalCounts && stockedProcessInputs(option, runs, 0, new HashMap<>(), new int[]{8192}, selected)) {
            return selected;
        }
        var costs = routeCosts.prepare(option.slots().stream().flatMap(List::stream).map(StackKey::of).toList());
        var choices = new ArrayList<List<ItemStack>>();
        var fallback = new ArrayList<ItemStack>();
        var allocated = new HashMap<StackKey, Long>();
        for (int slot = 0; slot < option.slots().size(); slot++) {
            var preference = preferences.get(RecipePreference.ingredient(option.id(), slot));
            var inputs = new ArrayList<>(option.slots().get(slot));
            inputs.removeIf(input -> path.contains(StackKey.of(input))
                || preference != null && !preference.equals(RecipePreference.item(input)));
            var representative = RecipePreference.representative(inputs);
            var ranks = new HashMap<StackKey, RouteCost>();
            inputs.forEach(input -> ranks.put(StackKey.of(input), costs.input(StackKey.of(input),
                (long) input.getCount() * runs + allocated.getOrDefault(StackKey.of(input), 0L))));
            inputs.sort(Comparator.comparing((ItemStack input) -> ranks.get(StackKey.of(input)))
                .thenComparingLong(input -> -Math.min((long) input.getCount() * runs,
                    available(StackKey.of(input)) + pending.getOrDefault(StackKey.of(input), 0L)
                        - allocated.getOrDefault(StackKey.of(input), 0L)))
                .thenComparing(input -> input != representative));
            if (inputs.isEmpty()) return List.of();
            var first = inputs.getFirst();
            if (ranks.get(StackKey.of(first)).missing() > 0
                && inputs.stream().noneMatch(i -> available(StackKey.of(i)) + pending.getOrDefault(StackKey.of(i), 0L) > 0))
                first = representative;
            fallback.add(first.copy());
            allocated.merge(StackKey.of(first), (long) first.getCount() * runs, Long::sum);
            choices.add(inputs);
        }
        // Reserve each selected slot before selecting the next one. This detects
        // shared scarce materials immediately, without replanning a full Cartesian
        // product for every assignment. A missing-input preview still keeps a
        // concrete fallback, rather than misreporting a recipe cycle.
        if (trialDepth >= 4) return fallback;
        var before = snapshot();
        selected.clear();
        trialDepth++;
        try {
            if (selectProcessSlots(0, choices, runs, selected, new int[]{2048}))
                return List.copyOf(selected);
        } finally {
            trialDepth--;
            restore(before);
        }
        return fallback;
    }

    private boolean selectProcessSlots(int slot, List<List<ItemStack>> choices, long runs,
                                       List<ItemStack> selected, int[] budget) {
        if (slot == choices.size()) return true;
        var costs = routeCosts.prepare(choices.get(slot).stream().map(StackKey::of).toList());
        var inputs = new ArrayList<>(choices.get(slot));
        var ranks = new HashMap<StackKey, RouteCost>();
        inputs.forEach(input -> ranks.put(StackKey.of(input), costs.input(StackKey.of(input), (long) input.getCount() * runs)));
        inputs.sort(Comparator.comparing((ItemStack input) -> ranks.get(StackKey.of(input)))
            .thenComparingLong(input -> -available(StackKey.of(input))));
        var accepted = substitutes(inputs);
        for (var input : inputs) {
            if (--budget[0] < 0) return false;
            if (costs.complete && ranks.get(StackKey.of(input)).missing() > 0) continue;
            var before = snapshot();
            try {
                try {
                    ensure(StackKey.of(input), (long) input.getCount() * runs, accepted);
                } catch (ManualProcessingException ready) {
                    // A supplied processing chain is a valid deferred input.
                }
                selected.add(input.copy());
                if (selectProcessSlots(slot + 1, choices, runs, selected, budget)) return true;
                selected.removeLast();
            } catch (MissingRecipeException | TooComplexException unavailable) {
                // Backtrack with the reservations of earlier slots intact.
            } finally {
                restore(before);
            }
        }
        return false;
    }

    private boolean planInputs(StackKey parent, long required, long stored, ResourceLocation recipe,
                               Map<StackKey, Integer> totals, long runs, List<CraftTreeNode> children,
                               List<CraftStep.Refill> refills) {
        boolean waiting = false;
        MissingRecipeException failure = null;
        // Protect exact sibling requirements while a nested recipe chooses interchangeable inputs.
        // Release each reservation at its original position to keep the tree and execution order stable.
        var held = new HashMap<StackKey, Long>();
        if (allowManualPackaging && totals.size() > 1) {
            totals.forEach((key, units) -> holdStock(held, key, units * runs));
        }
        try {
            for (var entry : totals.entrySet()) {
                var key = entry.getKey();
                var amount = held.remove(key);
                if (amount != null) reserved.merge(key, -amount, Long::sum);
                try {
                    children.add(ensureInput(key, entry.getValue(), runs, refills, alternatives(parent, recipe, key)));
                } catch (ManualProcessingException manual) {
                    waiting = true;
                    children.add(manual.node());
                } catch (MissingRecipeException missing) {
                    if (failure == null) failure = missing;
                    children.add(missing.missingNode());
                    if (!allowManualPackaging || trialDepth > 0) break;
                }
            }
        } finally {
            releaseStock(held);
        }
        if (failure != null) throw failure.under(parent, required, stored, recipe, children);
        return waiting;
    }

    private CraftTreeNode runRoute(StackKey key, Candidate route, long amount, long required, long stored, boolean target) {
        if (amount < 1 || amount > MAX_CRAFTS_PER_STEP) throw new TooComplexException();
        var children = new ArrayList<CraftTreeNode>();
        if (route.retained() > 0) children.add(CraftTreeNode.leaf(key.proto(), route.retained(), initialCount(key)));
        var guard = route.guard();
        if (guard != null && !guard.builtIn() && !guard.template().isEmpty()) {
            var template = StackKey.of(guard.template());
            long count = available(template);
            if (count < 1) {
                var missing = MissingRecipeException.leaf(template, false, 1, 0);
                throw missing.under(key, required, stored, route.holder().id(), List.of(missing.node));
            }
            children.add(CraftTreeNode.leaf(template.proto(), 1, count));
        }
        var refills = new ArrayList<CraftStep.Refill>();
        var id = route.holder().id();
        var totals = aggregate(route.ingredients());
        int fixed = children.size();
        var before = !fills.isEmpty() && amount > 1 ? snapshot() : null;
        boolean waiting = planInputs(key, required, stored, id, totals, amount, children,
            guard == null && !route.stonecutter() ? refills : null);
        if (waiting && !refills.isEmpty()) {
            // Returned containers are unavailable until the parent can actually run.
            restore(before);
            children.subList(fixed, children.size()).clear();
            refills.clear();
            waiting = planInputs(key, required, stored, id, totals, amount, children, null);
        }
        if (waiting) {
            throw new ManualProcessingException(new CraftTreeNode(key.proto(), required, stored, (int) amount,
                false, children, Optional.of(id)));
        }
        if (steps.size() >= maxSteps) throw new TooComplexException();
        // Final outputs may go straight to the grid. Never spend them on another branch.
        if (!target) produced.merge(key, route.output().getCount() * amount, Long::sum);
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
                                      long stored, boolean target, boolean expand, Set<ResourceLocation> skip) {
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
                if (left > 0 && flexible) current = findCandidates(key, left, target, skip);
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
            } catch (MissingRecipeException | TooComplexException | ManualProcessingException ex) {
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
    private List<IngredientChoice> ingredientsOf(RecipeHolder<?> holder, boolean stonecutter,
        boolean requireNoRemainder, long runs, ItemStack target) {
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
            var preferred = RecipePreference.preferred(preferences, holder.id(), group);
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

    private Selection chooseOption(ItemStack[] options, boolean requireNoRemainder, ResourceLocation preferredItem,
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
        var costs = routeCosts.prepare(viable.stream().map(StackKey::of).toList());
        var ranks = new HashMap<StackKey, RouteCost>();
        for (var option : viable) {
            var key = StackKey.of(option);
            ranks.put(key, costs.input(key, required + allocated.getOrDefault(key, 0L)));
        }
        var representative = RecipePreference.representative(viable);
        var accepted = preferredItem == null ? substitutes(viable) : Set.<StackKey>of();
        viable.sort(Comparator.comparing((ItemStack s) -> ranks.get(StackKey.of(s)))
            .thenComparingLong(s -> -available(StackKey.of(s)))
            .thenComparing(s -> s != representative));
        if (!viable.isEmpty()) {
            best = viable.getFirst();
            bestAmount = available(StackKey.of(best)) - allocated.getOrDefault(StackKey.of(best), 0L);
        }
        if (ranks.get(StackKey.of(best)).missing() > 0 && costs.complete)
            return new Selection(bestAmount <= 0 && viable.stream().noneMatch(s -> available(StackKey.of(s)) > 0)
                ? representative : best, bestAmount < runs);
        // Prefer a complete alternative. Probe with a snapshot so testing one choice cannot consume
        // the stock required by another. Keep nested scans from exhausting the top-level budget.
        for (int pass = 0; pass < 2; pass++) {
            if (pass == 1 && (slots == 1 || trialDepth >= 2)) break;
            for (var option : viable) {
                var key = StackKey.of(option);
                if (trialDepth == 0 ? ++rootTrials > 96 : ++nestedTrials > 64)
                    return new Selection(best, bestAmount < runs);
                var before = snapshot();
                trialDepth++;
                try {
                    ensure(key, (pass == 0 ? required : runs) + allocated.getOrDefault(key, 0L), accepted);
                    return new Selection(option, pass == 0);
                } catch (ManualProcessingException ready) {
                    // The complete input chain is supplied and awaits manual work.
                    // All tentative reservations and boxes are discarded below.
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
        return new Snapshot(new HashMap<>(this.produced), new HashMap<>(this.reserved),
            pending.isEmpty() ? Map.of() : new HashMap<>(pending),
            pendingSources.isEmpty() ? Map.of() : new HashMap<>(pendingSources),
            fluidUsed.isEmpty() ? Map.of() : new HashMap<>(fluidUsed), this.steps.size());
    }

    private void restore(Snapshot snapshot) {
        this.produced.clear();
        this.produced.putAll(snapshot.produced());
        this.reserved.clear();
        this.reserved.putAll(snapshot.reserved());
        pending.clear();
        pending.putAll(snapshot.pending());
        pendingSources.clear();
        pendingSources.putAll(snapshot.pendingSources());
        fluidUsed.clear();
        fluidUsed.putAll(snapshot.fluidUsed());
        while (this.steps.size() > snapshot.steps()) {
            this.steps.remove(this.steps.size() - 1);
        }
    }

    private record Snapshot(Map<StackKey, Long> produced, Map<StackKey, Long> reserved, Map<StackKey, Long> pending,
                            Map<StackKey, CraftTreeNode> pendingSources,
                            Map<FluidFill, Long> fluidUsed, int steps) {
    }

    private record Candidate(RecipeHolder<?> holder, List<IngredientChoice> ingredients, ItemStack output,
        boolean stonecutter, SmithingWork.Guard guard, int retained) {
    }

    private static final class TooComplexException extends RuntimeException {
        private TooComplexException() {
            super(null, null, false, false);
        }
    }

    /** Signals that a package for a player-operated processing step was added to the plan. */
    private static final class ManualProcessingException extends RuntimeException {
        private final CraftTreeNode node;

        private ManualProcessingException(CraftTreeNode node) {
            super(null, null, false, false);
            this.node = node;
        }

        private CraftTreeNode node() {
            return node;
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
        private MissingRecipeException under(StackKey parentKey, long parentRequired, long parentStored, ResourceLocation recipeId,
                                             List<CraftTreeNode> children) {
            return new MissingRecipeException(
                this.key,
                this.cycle,
                this.required,
                this.stored,
                CraftTreeNode.missing(parentKey.proto(), parentRequired, parentStored, children).withRecipe(recipeId)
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
