package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.recipe.multiblock.Multiblock4DRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockConversionRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockRecipe;
import dev.dubhe.anvilcraft.recipe.multiblock.MultiblockUtil;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.item.ProcessBoxItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;

/** Packs a multiblock recipe's materials into AutoTree process boxes. */
final class StructurePacking {
    private static final int BOX_SLOTS = 27;
    private static final int MAX_BOXES = Inventory.INVENTORY_SIZE;

    private final List<IngredientChoice> materials;
    private final List<ItemStack> stacks;
    private final int quantity;
    private final boolean toInventory;
    private final Component label;

    private StructurePacking(List<IngredientChoice> materials, List<ItemStack> stacks, int quantity,
                             boolean toInventory, Component label) {
        this.materials = List.copyOf(materials);
        this.stacks = List.copyOf(stacks);
        this.quantity = quantity;
        this.toInventory = toInventory;
        this.label = label;
    }

    static boolean supports(Recipe<?> recipe) {
        return recipe instanceof MultiblockRecipe || recipe instanceof MultiblockConversionRecipe
            || recipe instanceof Multiblock4DRecipe;
    }

    static StructurePacking prepare(Recipe<?> recipe, Identifier recipeId, ItemStack target,
                                    ServerPlayer player, StorageAccess access, int quantity, boolean toInventory) {
        var patterns = switch (recipe) {
            case MultiblockRecipe crafting -> List.of(crafting.getPattern());
            case MultiblockConversionRecipe conversion -> List.of(conversion.getInputPattern());
            case Multiblock4DRecipe phased -> phased.getDefinitions();
            default -> throw new IllegalArgumentException("Unsupported structure recipe");
        };
        var totals = new LinkedHashMap<StackKey, Long>();
        var tags = new LinkedHashMap<TagKey<net.minecraft.world.level.block.Block>, Long>();
        for (var pattern : patterns) {
            for (ItemStack stack : MultiblockUtil.ingredientList(pattern, player.registryAccess())) {
                if (!stack.isEmpty()) totals.merge(StackKey.of(stack), (long) stack.getCount(), Long::sum);
            }
            MultiblockUtil.tagIngredientCounts(pattern)
                .forEach((tag, count) -> tags.merge(tag, (long) count, Long::sum));
        }
        for (var entry : tags.entrySet()) {
            var options = player.registryAccess().lookupOrThrow(Registries.BLOCK)
                .get(entry.getKey()).orElseThrow(UnpackableMaterial::new);
            var choice = options.stream().map(block -> new ItemStack(block.value().asItem()))
                .filter(StructurePacking::canPack)
                .max(Comparator.comparingLong(stack ->
                    access.count(stack) - totals.getOrDefault(StackKey.of(stack), 0L) * quantity))
                .orElseThrow(UnpackableMaterial::new);
            totals.merge(StackKey.of(choice), entry.getValue(), Long::sum);
        }
        var materials = new ArrayList<IngredientChoice>();
        var stacks = new ArrayList<ItemStack>();
        totals.forEach((key, count) -> {
            ItemStack stack = key.proto();
            if (!canPack(stack)) throw new UnpackableMaterial();
            long total = count * quantity;
            long neededSlots = Math.ceilDiv(total, stack.getMaxStackSize());
            if (neededSlots > BOX_SLOTS * MAX_BOXES - stacks.size()) throw new TooManyMaterials();
            materials.add(new IngredientChoice(key, Math.toIntExact(count)));
            for (long remaining = total; remaining > 0;) {
                int amount = (int) Math.min(remaining, stack.getMaxStackSize());
                stacks.add(stack.copyWithCount(amount));
                remaining -= amount;
            }
        });
        Component label = Component.translatable("anvilautotree.item.process_box.structure_path",
            target.isEmpty() ? recipeId.toString() : target.getHoverName(), Component.literal(recipeId.toString()));
        return new StructurePacking(materials, stacks, quantity, toInventory, label);
    }

    private static boolean canPack(ItemStack stack) {
        return !stack.isEmpty() && stack.canFitInsideContainerItems();
    }

    static final class UnpackableMaterial extends RuntimeException {}
    static final class TooManyMaterials extends RuntimeException {}

    List<IngredientChoice> materials() {
        return materials;
    }

    int boxes() {
        return Math.ceilDiv(stacks.size(), BOX_SLOTS);
    }

    Component check(ServerPlayer player, BlockPos pos, StorageAccess access) throws ReflectiveOperationException {
        if (!stacks.stream().allMatch(StructurePacking::canPack)) {
            return Component.translatable("anvilautotree.error.structure_unpackable");
        }
        int boxCount = boxes();
        if (boxCount == 0) return Component.translatable("anvilautotree.error.structure_size");
        if (toInventory) {
            long empty = 0;
            for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
                if (player.getInventory().getItem(slot).isEmpty()) empty++;
            }
            return empty < boxCount
                ? Component.translatable("anvilautotree.error.structure_inventory_slots", boxCount - empty) : null;
        }
        return null;
    }

    Component finish(ServerPlayer player, BlockPos pos, StorageAccess access) {
        var removed = new ArrayList<ItemStack>();
        boolean committed = false;
        try {
            Component error = check(player, pos, access);
            if (error != null) return error;
            for (var material : materials) {
                var stack = material.key().proto();
                int required = material.perCraft() * quantity;
                int taken = access.extract(stack, required, false);
                if (taken > 0) removed.add(stack.copyWithCount(taken));
                if (taken != required) return Component.translatable("anvilautotree.status.failed");
            }

            var boxes = new ArrayList<ItemStack>();
            for (int start = 0; start < stacks.size(); start += BOX_SLOTS) {
                boxes.add(ProcessBoxItem.create(label,
                    stacks.subList(start, Math.min(stacks.size(), start + BOX_SLOTS))));
            }
            if (toInventory) {
                var inventory = player.getInventory();
                var slots = new ArrayList<Integer>();
                for (int slot = 0; slot < Inventory.INVENTORY_SIZE && slots.size() < boxes.size(); slot++) {
                    if (inventory.getItem(slot).isEmpty()) slots.add(slot);
                }
                if (slots.size() < boxes.size()) {
                    return Component.translatable("anvilautotree.error.structure_inventory_slots", boxes.size() - slots.size());
                }
                for (int index = 0; index < boxes.size(); index++) inventory.setItem(slots.get(index), boxes.get(index));
                inventory.setChanged();
                player.containerMenu.broadcastChanges();
            } else {
                // Once delivery starts, refunding all loose materials would
                // duplicate the contents of boxes already accepted by storage.
                committed = true;
                for (var box : boxes) {
                    ItemStack remainder;
                    try {
                        remainder = access.insert(box.copy());
                    } catch (RuntimeException exception) {
                        AnvilAutoTree.LOGGER.warn("Unable to store packed structure materials, returning the box to its owner", exception);
                        remainder = box;
                    }
                    if (!remainder.isEmpty()) player.getInventory().add(remainder);
                    if (!remainder.isEmpty()) player.drop(remainder, false, net.minecraft.util.Prediction.SERVER_ONLY);
                }
                player.getInventory().setChanged();
                player.containerMenu.broadcastChanges();
            }
            committed = true;
            return null;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            AnvilAutoTree.LOGGER.warn("Unable to pack structure materials", exception);
            return Component.translatable("anvilautotree.status.failed");
        } finally {
            if (!committed) {
                for (var stack : removed) {
                    ItemStack remainder = access.insert(stack);
                    if (!remainder.isEmpty()) player.getInventory().add(remainder);
                    if (!remainder.isEmpty()) player.drop(remainder, false, net.minecraft.util.Prediction.SERVER_ONLY);
                }
            }
        }
    }
}
