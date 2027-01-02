package dev.lanhuo.anvilautotree.client;

import dev.dubhe.anvilcraft.recipe.anvil.wrap.AbstractProcessRecipe;
import dev.lanhuo.anvilautotree.api.ProcessingIntegration;
import dev.lanhuo.anvilautotree.craft.RecipeData;
import dev.lanhuo.anvilautotree.craft.RecipePreference;
import dev.lanhuo.anvilautotree.craft.StackKey;
import dev.lanhuo.anvilautotree.net.CraftNodePayload;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.fluids.FluidStack;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One tab per editable output or ingredient group on the clicked edge. */
final class RecipeChoices {
    enum Kind { CRAFTING, CUTTING, PROCESSING, INGREDIENT, AUTOMATIC, CANCEL }

    record Choice(String key, ResourceLocation id, Kind kind, Component label, List<List<ItemStack>> inputs,
                  ItemStack output, Component fluid, boolean current, boolean selected) {
        static Choice control(String key, ResourceLocation id, String label) {
            return new Choice(key, id, id == null ? Kind.AUTOMATIC : Kind.CANCEL,
                text(label), List.of(), ItemStack.EMPTY, null, false, false);
        }
    }

    record Page(ItemStack icon, Component title, List<String> keys, List<Choice> choices, int entries) {}

    // Only cache recipe definitions. A data reload replaces the synced map.
    private static final Map<java.util.Collection<RecipeHolder<?>>, Map<StackKey, List<RecipeHolder<?>>>> BY_OUTPUT =
        new java.util.WeakHashMap<>();

    private Map<StackKey, List<RecipeHolder<?>>> index(java.util.Collection<RecipeHolder<?>> source) {
        var result = new java.util.HashMap<StackKey, List<RecipeHolder<?>>>();
        for (var holder : source) {
            if (!RecipePreference.supports(holder.value())) continue;
            var output = RecipeData.result(holder.value(), level);
            if (!output.isEmpty()) result.computeIfAbsent(StackKey.of(output), ignored -> new ArrayList<>()).add(holder);
        }
        return result;
    }

    private final Level level;
    private final RecipeManager recipes;
    private final Map<String, ResourceLocation> preferences = AutoCraftClient.RECIPES.choices();
    private final List<Page> pages = new ArrayList<>();

    private RecipeChoices(Level level) {
        this.level = level;
        this.recipes = level.getRecipeManager();
    }

    static Component text(String name, Object... args) {
        return Component.translatable("anvilautotree.alternatives." + name, args);
    }

    static List<Page> collect(Level level, CraftNodePayload parent, CraftNodePayload child) {
        var menu = new RecipeChoices(level);
        if (menu.recipes == null) return List.of();
        if (child == null) {
            menu.output(parent, true);
        } else if (RecipePreference.cancelled(menu.preferences, child.stack())) {
            menu.output(child, true);
        } else {
            // The rod's synthetic root is a heading and is never a recipe.
            boolean operation = parent.recipeId().isPresent() || parent.parent() >= 0 && parent.crafts() > 0;
            if (operation) menu.output(parent, true);
            if (!operation || !parent.stack().is(child.stack().getItem())) menu.output(child, !operation);
            parent.recipeId().ifPresent(id -> menu.materials(id, parent, child));
        }
        return menu.pages;
    }

    private void output(CraftNodePayload node, boolean primary) {
        var target = node.stack();
        String key = RecipePreference.recipe(target);
        var selected = preferences.get(key);
        var active = node.recipeId().orElse(null);
        var matches = new LinkedHashMap<ResourceLocation, Choice>();
        // Always offer all supported routes, even when the active edge is a process.
        var index = BY_OUTPUT.computeIfAbsent(recipes.getRecipes(), this::index);
        for (var holder : index.getOrDefault(StackKey.of(target), List.of())) {
            var recipe = holder.value();
            var result = RecipeData.result(recipe, level);
            var id = holder.id();
            var inputs = RecipeData.ingredients(recipe).stream()
                .map(slot -> slot.map(ingredient -> RecipeData.options(ingredient, level)).orElse(List.of())).toList();
            boolean cut = recipe instanceof StonecutterRecipe;
            matches.put(id, new Choice(key, id, cut ? Kind.CUTTING : Kind.CRAFTING,
                text(cut ? "cutting" : "crafting"), displaySlots(id, inputs), result, null, id.equals(active), id.equals(selected)));
        }
        for (var route : ProcessingIntegration.alternatives(level, target)) {
            if (!ItemStack.isSameItemSameComponents(route.output(), target)) continue;
            var id = route.id();
            matches.putIfAbsent(id, new Choice(key, id, Kind.PROCESSING, RecipeData.processName(level, id),
                displaySlots(id, route.slots()), route.output(), fluid(id), id.equals(active), id.equals(selected)));
        }
        boolean cancellable = active != null || node.crafts() > 0;
        if (selected == null && matches.size() < 2 && !(primary && cancellable)) return;
        var entries = new ArrayList<>(matches.values());
        entries.sort(Comparator.comparing(Choice::kind)
            .thenComparing(c -> c.label().getString()).thenComparingInt(c -> c.output().getCount())
            .thenComparing(Choice::id));
        int size = entries.size();
        if (size > 0 || selected != null) entries.add(Choice.control(key, null,
            RecipePreference.CANCELLED.equals(selected) ? "resume" : "automatic"));
        if (cancellable && !RecipePreference.CANCELLED.equals(selected))
            entries.add(Choice.control(key, RecipePreference.CANCELLED, "cancel"));
        pages.add(new Page(target, text("output", target.getHoverName()), List.of(key), entries, size));
    }

    private void materials(ResourceLocation id, CraftNodePayload parent, CraftNodePayload child) {
        var holder = recipes.byKey(id).orElse(null);
        if (holder != null && RecipePreference.supports(holder.value())) {
            var ingredients = RecipeData.ingredients(holder.value());
            for (int i = 0; i < ingredients.size(); i++) {
                var slots = RecipePreference.group(holder.value(), i);
                if (slots.getFirst() != i || ingredients.get(i).isEmpty()) continue;
                material(id, slots, RecipeData.options(ingredients.get(i).get(), level), parent, child);
            }
        } else {
            ProcessingIntegration.choice(level, id).ifPresent(process -> {
                for (int i = 0; i < process.slots().size(); ++i)
                    material(id, List.of(i), process.slots().get(i), parent, child);
            });
        }
    }

    private void material(ResourceLocation id, List<Integer> slots, List<ItemStack> inputs,
                          CraftNodePayload parent, CraftNodePayload child) {
        var options = new LinkedHashMap<ResourceLocation, ItemStack>();
        for (var item : inputs) if (!item.isEmpty()) options.putIfAbsent(RecipePreference.item(item), item);
        var active = RecipePreference.item(child.stack());
        if (options.size() < 2 || !options.containsKey(active)) return;
        var keys = slots.stream().map(i -> RecipePreference.ingredient(id, i)).toList();
        String key = keys.getFirst();
        var selected = RecipePreference.preferred(preferences, id, slots);
        var entries = new ArrayList<Choice>();
        options.forEach((item, stack) -> entries.add(new Choice(key, item, Kind.INGREDIENT, stack.getHoverName(),
            List.of(List.of(stack)), ItemStack.EMPTY, null, item.equals(active), item.equals(selected))));
        entries.add(Choice.control(key, null, "automatic"));
        var title = slots.size() == 1 ? text("slot", parent.stack().getHoverName(), slots.getFirst() + 1)
            : text("group", parent.stack().getHoverName(), slots.size());
        pages.add(new Page(child.stack(), title, keys, entries, options.size()));
    }

    // Merge repeated slots only when they accept the same alternatives. A fixed diamond and
    // a tag containing diamonds are separate requirements even if their first icons coincide.
    private List<List<ItemStack>> displaySlots(ResourceLocation id, List<List<ItemStack>> slots) {
        var groups = new LinkedHashMap<List<StackKey>, List<ItemStack>>();
        for (int i = 0; i < slots.size(); i++) {
            var pin = preferences.get(RecipePreference.ingredient(id, i));
            var options = new LinkedHashMap<StackKey, ItemStack>();
            for (var stack : slots.get(i)) {
                if (stack.isEmpty()) continue;
                options.putIfAbsent(StackKey.of(stack), stack);
                if (pin != null && pin.equals(RecipePreference.item(stack))) {
                    options.clear();
                    options.put(StackKey.of(stack), stack);
                    break;
                }
            }
            if (options.isEmpty()) continue;
            var key = List.copyOf(options.keySet());
            var displayed = groups.get(key);
            if (displayed == null) groups.put(key, options.values().stream().map(ItemStack::copy).toList());
            else for (int index = 0; index < key.size(); index++)
                displayed.get(index).grow(options.get(key.get(index)).getCount());
        }
        return List.copyOf(groups.values());
    }

    private Component fluid(ResourceLocation id) {
        var holder = recipes.byKey(id).orElse(null);
        if (holder == null || !(holder.value() instanceof AbstractProcessRecipe<?> recipe)) return null;
        var cauldron = recipe.getProperty().getHasCauldron();
        if (cauldron == null || !cauldron.hasFluid() || cauldron.fluid().isNegate()) return null;
        var fluids = cauldron.fluid().fluids().orElseThrow();
        var names = fluids.stream().map(f -> new FluidStack(f, 1)).filter(s -> !s.isEmpty())
            .map(s -> s.getHoverName().getString()).distinct().toList();
        if (names.isEmpty()) return null;
        String name = String.join(" / ", names);
        return cauldron.consume() > 0 ? text("fluid", name, cauldron.consume()) : text("requires", name);
    }
}
