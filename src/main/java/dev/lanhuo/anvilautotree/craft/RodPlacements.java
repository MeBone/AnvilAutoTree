package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.block.UseItemOnBlock;
import dev.dubhe.anvilcraft.block.placement.CompositeBlockPlacement;
import dev.dubhe.anvilcraft.building.BlueprintMultiblocks;
import dev.dubhe.anvilcraft.building.BuildingPlan;
import dev.dubhe.anvilcraft.building.BuildingRodService;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.AbstractCauldronBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Counts physical placements only. No block entity, inventory or entity data is replayed. */
public record RodPlacements(ItemStack target, Map<StackKey, Integer> requirements) {
    // Group and its optional multipart wrapper are package-private in AnvilCraft.
    // Resolve once, then read only the typed cells of the validated placement plan.
    private static final Field CELLS, MULTIPART, BLOCKS;
    private static final Method MATERIAL, EXTRA, UNITS;
    static {
        try {
            var group = Class.forName(BuildingPlan.class.getName() + "$Group");
            CELLS = group.getDeclaredField("cells");
            MULTIPART = group.getDeclaredField("multipart");
            BLOCKS = MULTIPART.getType().getDeclaredField("blocks");
            CELLS.setAccessible(true);
            MULTIPART.setAccessible(true);
            BLOCKS.setAccessible(true);
            var mappings = Class.forName(BuildingPlan.class.getPackageName() + ".BlueprintSpecialBlocks");
            MATERIAL = mappings.getDeclaredMethod("material", BlockState.class);
            EXTRA = mappings.getDeclaredMethod("extra", BlockState.class);
            UNITS = BuildingRodService.class.getDeclaredMethod("materialCount", BlockState.class);
            MATERIAL.setAccessible(true);
            EXTRA.setAccessible(true);
            UNITS.setAccessible(true);
        } catch (ReflectiveOperationException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    public static RodPlacements read(List<?> groups) {
        var seen = new LongOpenHashSet();
        var counts = new LinkedHashMap<BlockState, Integer>();
        try {
            for (Object group : groups) {
                collect(group, seen, counts);
                Object multipart = MULTIPART.get(group);
                if (multipart != null) collect(BLOCKS.get(multipart), seen, counts);
            }
            return resolve(counts);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Cannot resolve planned block cells", error);
        }
    }

    private static RodPlacements resolve(Map<BlockState, Integer> counts) throws ReflectiveOperationException {
        var needs = new LinkedHashMap<StackKey, Integer>();
        ItemStack target = ItemStack.EMPTY;
        boolean machine = false;
        for (var entry : counts.entrySet()) {
            BlockState state = entry.getKey();
            int copies = entry.getValue();
            // Map using placement rules before removing runtime state. This keeps
            // simple chutes, converted platforms and multi-unit blocks buildable.
            ItemStack base = (ItemStack) MATERIAL.invoke(null, state);
            if (base.isEmpty()) base = CompositeBlockPlacement.baseMaterial(state);
            if (base.isEmpty() && state.getBlock() instanceof AbstractCauldronBlock)
                base = new ItemStack(Items.CAULDRON);
            if (base.isEmpty()) continue;
            if (target.isEmpty() || (!machine && state.hasBlockEntity())) {
                target = new ItemStack(state.getBlock());
                if (target.isEmpty()) target = new ItemStack(base.getItem());
                machine = state.hasBlockEntity();
            }
            add(needs, base, Math.multiplyExact(copies, (int) UNITS.invoke(null, state)));
            add(needs, UseItemOnBlock.materialFor(state), copies);
            for (Object part : (List<?>) EXTRA.invoke(null, state)) add(needs, (ItemStack) part, copies);
        }
        return new RodPlacements(target, needs);
    }

    private static void collect(Object group, LongOpenHashSet seen, Map<BlockState, Integer> counts)
            throws IllegalAccessException {
        for (Object value : (List<?>) CELLS.get(group)) {
            var cell = (BuildingPlan.Cell) value;
            var state = cell.state();
            var pos = cell.pos();
            if (state.isAir() || !pos.equals(BlueprintMultiblocks.core(pos, state))
                    || !seen.add(pos.asLong())) continue;
            counts.merge(state, 1, Math::addExact);
        }
    }

    private static void add(Map<StackKey, Integer> needs, ItemStack item, int copies) {
        if (!item.isEmpty()) needs.merge(StackKey.of(new ItemStack(item.getItem())),
            Math.multiplyExact(copies, item.getCount()), Math::addExact);
    }
}
