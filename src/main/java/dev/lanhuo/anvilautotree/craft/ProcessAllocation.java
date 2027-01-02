package dev.lanhuo.anvilautotree.craft;

import dev.lanhuo.anvilautotree.api.ProcessingIntegration;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;

/** Assign stocked alternatives to complete process runs without consuming a sibling's mandatory ingredients. */
record ProcessAllocation(Map<StackKey, Integer> fixed, Map<StackKey, Long> stocked, List<Lot> lots) {
    record Lot(Map<StackKey, Integer> inputs, long runs) {}

    private static final class Pool {
        final StackKey key;
        final int units;
        final long[] assigned;
        long free;
        int visited;

        Pool(StackKey key, int units, int slots, long available) {
            this.key = key;
            this.units = units;
            this.assigned = new long[slots];
            this.free = available / units;
        }
    }

    static ProcessAllocation split(ProcessingIntegration.Choice recipe, long runs, Map<String, ResourceLocation> preferences,
                                   Collection<StackKey> path, ToLongFunction<StackKey> available, int limit) {
        if (runs < 2 || recipe.slots().size() > 27 || recipe.slots().stream().noneMatch(s -> s.size() > 1)) return null;
        var fixed = new LinkedHashMap<StackKey, Integer>();
        var flexible = new ArrayList<List<ItemStack>>();
        for (int i = 0; i < recipe.slots().size(); i++) {
            var options = recipe.slots().get(i);
            if (options.isEmpty()) return null;
            var pin = preferences.get(RecipePreference.ingredient(recipe.id(), i));
            if (options.size() > 1 && pin == null) {
                flexible.add(options);
                continue;
            }
            var item = pin == null ? options.getFirst() : options.stream()
                .filter(s -> RecipePreference.item(s).equals(pin)).findFirst().orElse(null);
            if (item == null || path.contains(StackKey.of(item))) return null;
            fixed.merge(StackKey.of(item), item.getCount(), Math::addExact);
        }
        if (flexible.isEmpty()) return null;
        var pools = new LinkedHashMap<StackKey, Pool>();
        var slots = new ArrayList<List<Pool>>();
        for (var options : flexible) {
            var choices = new ArrayList<Pool>();
            for (var item : options) {
                var key = StackKey.of(item);
                if (path.contains(key) || item.isEmpty()) continue;
                long left = available.applyAsLong(key) - fixed.getOrDefault(key, 0) * runs;
                if (left < item.getCount()) continue;
                var pool = pools.computeIfAbsent(key, k -> new Pool(k, item.getCount(), flexible.size(), left));
                // Different costs for the same stack need the ordinary per-recipe search, not interchangeable lots.
                if (pool.units != item.getCount()) return null;
                if (flexible.size() == 1 && pool.free >= runs) return null;
                choices.add(pool);
            }
            if (choices.isEmpty()) return null;
            slots.add(choices);
        }
        int attempt = 0;
        for (int i = 0; i < slots.size(); i++) {
            long left = runs;
            while (left > 0) {
                long n = allocate(slots, i, left, ++attempt, 0);
                if (n == 0) return null;
                left -= n;
            }
        }

        // Align the runs at the next change of any slot. Memory depends on distinct lots, not requested quantity.
        var stocked = new LinkedHashMap<StackKey, Long>();
        var lots = new ArrayList<Lot>();
        var cursor = new int[slots.size()];
        for (long left = runs; left > 0;) {
            if (lots.size() >= limit) return null;
            long n = left;
            var inputs = new LinkedHashMap<>(fixed);
            for (int i = 0; i < slots.size(); i++) {
                var choices = slots.get(i);
                while (choices.get(cursor[i]).assigned[i] == 0) cursor[i]++;
                var pool = choices.get(cursor[i]);
                n = Math.min(n, pool.assigned[i]);
                inputs.merge(pool.key, pool.units, Math::addExact);
            }
            for (int i = 0; i < slots.size(); i++) {
                var pool = slots.get(i).get(cursor[i]);
                pool.assigned[i] -= n;
                stocked.merge(pool.key, n * pool.units, Math::addExact);
            }
            lots.add(new Lot(inputs, n));
            left -= n;
        }
        return lots.size() > 1 ? new ProcessAllocation(fixed, stocked, lots) : null;
    }

    // Each augmenting path moves whole runs. A constrained slot can displace an earlier flexible slot,
    // but no pool is visited twice along a search. Recursion is bounded by the number of ingredient slots.
    private static long allocate(List<List<Pool>> slots, int slot, long wanted, int attempt, int chain) {
        if ((chain & (1 << slot)) != 0) return 0;
        chain |= 1 << slot;
        for (var pool : slots.get(slot)) {
            if (pool.visited == attempt || pool.free == 0) continue;
            long n = Math.min(pool.free, wanted);
            pool.free -= n;
            pool.assigned[slot] += n;
            return n;
        }
        for (var pool : slots.get(slot)) {
            if (pool.visited == attempt) continue;
            pool.visited = attempt;
            for (int other = 0; other < slots.size(); other++) {
                if (other == slot || pool.assigned[other] == 0) continue;
                long n = allocate(slots, other, Math.min(wanted, pool.assigned[other]), attempt, chain);
                if (n > 0) {
                    pool.assigned[other] -= n;
                    pool.assigned[slot] += n;
                    return n;
                }
            }
        }
        return 0;
    }
}
