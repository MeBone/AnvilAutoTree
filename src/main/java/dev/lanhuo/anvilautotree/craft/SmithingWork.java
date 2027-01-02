package dev.lanhuo.anvilautotree.craft;

import dev.anvilcraft.lib.v2.util.predicate.ItemIngredientPredicate;
import dev.dubhe.anvilcraft.recipe.frost.CustomFrostMaterialPredicate;
import dev.dubhe.anvilcraft.recipe.frost.DeformationRecipe;
import dev.dubhe.anvilcraft.recipe.frost.FrostSmithingRecipeInput;
import dev.dubhe.anvilcraft.recipe.frost.IFrostSmithingRecipe;
import dev.dubhe.anvilcraft.recipe.frost.PermutationRecipe;
import dev.dubhe.anvilcraft.recipe.multiple.BaseMultipleToOneSmithingRecipe;
import dev.dubhe.anvilcraft.recipe.multiple.MultipleToOneSmithingRecipeInput;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.item.crafting.SmithingRecipeInput;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

import static dev.lanhuo.anvilautotree.craft.SmithingStations.Kind;

/** Server-only recipe assembly. Client hints select variants, never costs, capabilities or outputs. */
public final class SmithingWork {
    public static final String INPUT = "smithing/input";
    public static final String OUTPUT = "smithing/output";
    public static final String ADDITION = "smithing/addition";

    public static boolean supports(Recipe<?> recipe) {
        return recipe instanceof SmithingRecipe || recipe instanceof BaseMultipleToOneSmithingRecipe
            || recipe instanceof IFrostSmithingRecipe;
    }

    record Guard(ServerLevel level, UUID id, Kind kind, ItemStack template, boolean builtIn) {
        Component validate(StorageAccess storage) {
            var current = SmithingStations.find(level, id, kind);
            if (current == null) return stationError(kind);
            if (!current.builtIn() && !template.isEmpty() && storage.count(template) < 1)
                return Component.translatable("anvilautotree.error.template", template.getHoverName());
            return null;
        }
    }

    record Operation(List<IngredientChoice> inputs, ItemStack output, Guard guard) {}
    private final ServerLevel level;
    private final StorageAccess storage;
    private final Map<String, Identifier> hints;
    private final EnumMap<Kind, Optional<SmithingStations.Table>> tables = new EnumMap<>(Kind.class);
    private List<ItemStack> stocked;
    private Component error;

    SmithingWork(ServerLevel level, StorageAccess storage, Map<String, Identifier> hints) {
        this.level = level;
        this.storage = storage;
        this.hints = hints;
    }

    private static Component stationError(Kind kind) {
        return Component.translatable("anvilautotree.error.smithing_" + kind.name().toLowerCase(Locale.ROOT));
    }

    Component error() {
        return error != null ? error : Component.translatable("anvilautotree.error.smithing_inputs");
    }

    private List<ItemStack> stocked() {
        if (stocked == null) stocked = storage.stockedItems().filter(s -> !s.isEmpty()).map(s -> s.copyWithCount(1)).toList();
        return stocked;
    }

    private ItemStack choose(List<ItemStack> options, Predicate<ItemStack> test, Identifier preferred) {
        var viable = options.stream().filter(s -> !s.isEmpty() && test.test(s))
            .filter(s -> preferred == null || RecipePreference.item(s).equals(preferred)).toList();
        if (viable.isEmpty()) return ItemStack.EMPTY;
        for (var stack : viable) if (storage.count(stack) > 0) return stack.copyWithCount(1);
        // Keep the real base stack (durability, enchantments, name, etc.) when upgrading equipment.
        for (var stack : stocked()) {
            if (test.test(stack) && (preferred == null || RecipePreference.item(stack).equals(preferred))) return stack.copy();
        }
        return viable.getFirst().copyWithCount(1);
    }

    private ItemStack choose(Ingredient ingredient, Identifier preferred) {
        return choose(RecipeData.options(ingredient, level), ingredient::test, preferred);
    }

    private ItemStack choose(ItemIngredientPredicate ingredient) {
        int count = Math.max(1, ingredient.count());
        return choose(Arrays.stream(ingredient.getItems()).map(ItemStackTemplate::create).toList(),
            s -> ingredient.test(s.copyWithCount(count)), null).copyWithCount(count);
    }

    private static void add(List<IngredientChoice> inputs, ItemStack stack) {
        if (!stack.isEmpty()) inputs.add(new IngredientChoice(StackKey.of(stack), stack.getCount()));
    }

    Operation prepare(Recipe<?> recipe, boolean root) {
        error = null;
        var kind = recipe instanceof SmithingRecipe ? Kind.ROYAL
            : recipe instanceof BaseMultipleToOneSmithingRecipe ? Kind.EMBER : Kind.FROST;
        var id = storage.fluidStorageId();
        var table = tables.computeIfAbsent(kind, k -> Optional.ofNullable(SmithingStations.find(level, id, k))).orElse(null);
        if (table == null) {
            error = stationError(kind);
            return null;
        }
        var inputs = new ArrayList<IngredientChoice>();
        ItemStack template;
        ItemStack output;
        if (recipe instanceof SmithingRecipe smith) {
            template = smith.templateIngredient().map(i -> choose(i, null)).orElse(ItemStack.EMPTY);
            var base = choose(smith.baseIngredient(), root ? hints.get(INPUT) : null);
            var addition = smith.additionIngredient().map(i -> choose(i, root ? hints.get(ADDITION) : null)).orElse(ItemStack.EMPTY);
            var input = new SmithingRecipeInput(template, base, addition);
            if (base.isEmpty() || !smith.matches(input, level)) return null;
            output = smith.assemble(input);
            add(inputs, base);
            add(inputs, addition);
        } else if (recipe instanceof BaseMultipleToOneSmithingRecipe ember) {
            template = choose(ember.getTemplate());
            var material = choose(ember.getMaterial());
            var bases = ember.getInputs().stream().map(this::choose).toList();
            var input = new MultipleToOneSmithingRecipeInput(template, material, bases);
            if (template.isEmpty() || !ember.matches(input, level)) return null;
            output = ember.assemble(input, level);
            bases.forEach(s -> add(inputs, s));
            add(inputs, material);
        } else if (recipe instanceof IFrostSmithingRecipe frost) {
            if (recipe instanceof DeformationRecipe d) template = choose(d.template());
            else if (recipe instanceof PermutationRecipe p) template = choose(p.template());
            else return null;
            var base = choose(frost.possibleInputs(), frost::isInput, root ? hints.get(INPUT) : null);
            if (base.isEmpty() || template.isEmpty()) return null;
            var result = frost(frost, template, base, root ? hints.get(OUTPUT) : null, inputs);
            if (result.isEmpty()) return null;
            output = result;
        } else return null;
        if (output.isEmpty() || inputs.isEmpty()) return null;
        var guard = new Guard(level, id, kind, template, table.builtIn());
        return new Operation(List.copyOf(inputs), output, guard);
    }

    private ItemStack frost(IFrostSmithingRecipe recipe, ItemStack template, ItemStack base,
                            Identifier target, List<IngredientChoice> inputs) {
        var materials = new LinkedHashSet<StackKey>();
        materials.add(StackKey.of(ItemStack.EMPTY));
        var repairable = base.get(DataComponents.REPAIRABLE);
        if (repairable != null) repairable.items().forEach(i -> materials.add(StackKey.of(new ItemStack(i))));
        for (var option : recipe.options(base)) {
            if (option.material() instanceof CustomFrostMaterialPredicate custom)
                custom.items().forEach(s -> materials.add(StackKey.of(s)));
        }
        var sorted = new ArrayList<>(materials);
        sorted.sort(Comparator.comparingLong((StackKey k) -> k.proto().isEmpty() ? 0 : storage.count(k.proto())).reversed());
        for (var key : sorted) {
            var material = key.proto();
            var sample = new FrostSmithingRecipeInput(template, base, material.copyWithCount(material.getMaxStackSize()));
            var options = recipe.options(sample);
            for (int i = 0; i < options.size(); i++) {
                var option = options.get(i);
                if (target != null && !RecipePreference.item(option.result().result().create()).equals(target)) continue;
                int cost = recipe.materialCost(sample, i);
                if (cost < 0 || cost > material.getMaxStackSize() || (cost > 0 && material.isEmpty())) continue;
                var actual = new FrostSmithingRecipeInput(template, base, material.copyWithCount(cost));
                int index = recipe.options(actual).indexOf(option);
                if (index < 0 || !recipe.matches(actual, level) || recipe.materialCost(actual, index) != cost) continue;
                var output = recipe.assemble(index, actual, level);
                if (output.isEmpty()) continue;
                add(inputs, base);
                add(inputs, actual.material());
                return output;
            }
        }
        return ItemStack.EMPTY;
    }
}
