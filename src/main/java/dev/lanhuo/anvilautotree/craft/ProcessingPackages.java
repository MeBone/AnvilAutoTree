package dev.lanhuo.anvilautotree.craft;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.item.ProcessBoxItem;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Delivery of manual processing materials, independent of recipe planning and worker delegation. */
final class ProcessingPackages {
    // ItemContainerContents.MAX_SIZE is private on 26.1.2.
    static final int MAX_SLOTS = 256;
    private static final String PROCESS_TYPE = "anvilautotree:process_type";

    private ProcessingPackages() {}

    static ItemStack create(Level level, Identifier recipe, ItemStack result, long quantity,
                            List<ItemStack> contents, List<IngredientChoice> inputs) {
        var box = ProcessBoxItem.create(RecipeData.processName(level, recipe), contents);
        CustomData.update(DataComponents.CUSTOM_DATA, box,
            tag -> tag.putString(PROCESS_TYPE, RecipeData.processType(level, recipe).toString()));
        var manifest = new ArrayList<Component>();
        manifest.add(Component.translatable("anvilautotree.item.process_box.result", result.getHoverName(), quantity)
            .withStyle(style -> style.withColor(ChatFormatting.LIGHT_PURPLE).withItalic(false)));
        for (var input : inputs) {
            manifest.add(Component.translatable("anvilautotree.item.process_box.input",
                input.key().proto().getHoverName(), input.perCraft())
                .withStyle(style -> style.withColor(ChatFormatting.GRAY).withItalic(false)));
        }
        box.set(DataComponents.LORE, new ItemLore(manifest));
        return box;
    }

    /** Merge only marked manual boxes within this job, after their prerequisites have run. */
    static List<CraftStep> group(List<CraftStep> steps) {
        var result = new ArrayList<>(steps);
        var groups = new LinkedHashMap<String, Batch>();
        for (int i = 0; i < steps.size(); i++) {
            var step = steps.get(i);
            String type = processingType(step);
            if (type.isEmpty()) continue;
            var batch = groups.get(type);
            if (batch == null || !batch.append(step, i)) {
                if (batch != null) result.set(batch.lastIndex, batch.step());
                groups.put(type, new Batch(step, i));
            }
            result.set(i, null);
        }
        for (var batch : groups.values()) result.set(batch.lastIndex, batch.step());
        result.removeIf(java.util.Objects::isNull);
        return List.copyOf(result);
    }

    private static String processingType(CraftStep step) {
        if (!step.output().is(AnvilAutoTree.PROCESS_BOX.get()) || step.output().getCount() != 1
            || step.crafts() != 1 || !step.finalOutput() || step.fill() != null || step.smithing() != null
            || step.stonecutter() || !step.refills().isEmpty() || step.retained() != 0) return "";
        return step.output().getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY)
            .copyTag().getStringOr(PROCESS_TYPE, "");
    }

    private static final class Batch {
        private final CraftStep first;
        private final Map<StackKey, Integer> inputs = new LinkedHashMap<>();
        private Map<StackKey, Integer> contents = new LinkedHashMap<>();
        private final List<Component> manifest = new ArrayList<>();
        private int lastIndex;

        private Batch(CraftStep step, int index) {
            first = step;
            if (!append(step, index)) throw new IllegalArgumentException("Invalid processing package");
        }

        private boolean append(CraftStep step, int index) {
            var lines = step.output().getOrDefault(DataComponents.LORE, ItemLore.EMPTY).lines();
            if (manifest.size() + lines.size() > ItemLore.MAX_LINES) return false;
            var combined = new LinkedHashMap<>(contents);
            var combinedInputs = new LinkedHashMap<>(inputs);
            try {
                step.output().getOrDefault(DataComponents.CONTAINER, ItemContainerContents.EMPTY)
                    .nonEmptyItemCopyStream().forEach(stack ->
                        combined.merge(StackKey.of(stack), stack.getCount(), Math::addExact));
                for (var input : step.ingredients())
                    combinedInputs.merge(input.key(), input.perCraft(), Math::addExact);
            } catch (ArithmeticException overflow) {
                return false;
            }
            long slots = 0;
            for (var entry : combined.entrySet()) {
                slots += Math.ceilDiv((long) entry.getValue(), Math.max(1, entry.getKey().proto().getMaxStackSize()));
            }
            if (slots > MAX_SLOTS) return false;
            contents = combined;
            inputs.clear();
            inputs.putAll(combinedInputs);
            manifest.addAll(lines);
            lastIndex = index;
            return true;
        }

        private CraftStep step() {
            var stacks = new ArrayList<ItemStack>();
            for (var entry : contents.entrySet()) {
                var stack = entry.getKey().proto();
                int remaining = entry.getValue();
                while (remaining > 0) {
                    int count = Math.min(remaining, Math.max(1, stack.getMaxStackSize()));
                    stacks.add(stack.copyWithCount(count));
                    remaining -= count;
                }
            }
            var box = first.output().copy();
            box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(stacks));
            box.set(DataComponents.LORE, new ItemLore(manifest));
            var ingredients = inputs.entrySet().stream()
                .map(entry -> new IngredientChoice(entry.getKey(), entry.getValue())).toList();
            return new CraftStep(ingredients, box, 1, false, first.recipeId(), null, null, true);
        }
    }
}
