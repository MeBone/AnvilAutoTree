package dev.lanhuo.anvilautotree.client;

import dev.lanhuo.anvilautotree.craft.RecipePreference;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** A snapshot of the client's defaults, plus overrides that expire with the order. */
final class RecipeSelections {
    private final LinkedHashMap<ResourceLocation, ResourceLocation> defaults = new LinkedHashMap<>();
    private final LinkedHashMap<String, ResourceLocation> choices = new LinkedHashMap<>();
    private final Set<String> automatic = new HashSet<>();
    private ResourceLocation target;

    void begin(List<? extends String> saved, ItemStack output, ResourceLocation clickedRecipe) {
        this.clear();
        for (String entry : saved) {
            int split = entry.indexOf('=');
            if (split <= 0 || split == entry.length() - 1 || entry.length() > 768) continue;
            var item = ResourceLocation.tryParse(entry.substring(0, split));
            var id = ResourceLocation.tryParse(entry.substring(split + 1));
            if (item == null || id == null || item.getPath().isEmpty() || id.getPath().isEmpty()
                || RecipePreference.defaultRecipe(item).length() > 512 || RecipePreference.CANCELLED.equals(id)) continue;
            this.defaults.putLast(item, id);
        }
        if (!output.isEmpty()) {
            this.target = RecipePreference.item(output);
            if (clickedRecipe != null) this.choices.put(RecipePreference.recipe(this.target), clickedRecipe);
        }
    }

    void clear() {
        this.defaults.clear();
        this.choices.clear();
        this.automatic.clear();
        this.target = null;
    }

    Map<String, ResourceLocation> choices() {
        return Map.copyOf(this.choices);
    }

    boolean cancelled(ItemStack output) {
        return RecipePreference.cancelled(this.choices, output);
    }

    void select(List<String> keys, ResourceLocation id) {
        keys.forEach(this.choices::remove);
        this.automatic.removeAll(keys);
        String key = keys.getFirst();
        if (id != null) {
            this.choices.put(key, id);
        } else if (key.startsWith("recipe/")) {
            // "Automatic" bypasses both the viewer and the star for this order only.
            this.automatic.add(key);
        }
    }

    boolean isDefault(ItemStack output, ResourceLocation recipe) {
        return recipe.equals(this.defaults.get(RecipePreference.item(output)));
    }

    List<String> toggleDefault(ItemStack output, ResourceLocation recipe) {
        var item = RecipePreference.item(output);
        if (!this.defaults.remove(item, recipe)) {
            this.defaults.putLast(item, recipe);
            this.select(List.of(RecipePreference.recipe(output)), recipe);
        }
        return this.defaults.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList();
    }

    /** Explicit choices precede defaults. Keep the target, then the most recently selected entries. */
    Map<String, ResourceLocation> request(int reserved) {
        var ordered = new LinkedHashMap<String, ResourceLocation>();
        if (this.target != null) {
            String key = RecipePreference.recipe(this.target);
            if (this.choices.containsKey(key)) ordered.put(key, this.choices.get(key));
        }
        ordered.putAll(this.choices.reversed());
        if (this.target != null && this.defaults.containsKey(this.target)) {
            this.addDefault(ordered, this.target, this.defaults.get(this.target));
        }
        this.defaults.reversed().forEach((item, recipe) -> this.addDefault(ordered, item, recipe));

        // Serverbound payloads allow 32767 bytes. Reserve space for the request header and delivery/variant keys.
        int remaining = 30 * 1024;
        var result = new LinkedHashMap<String, ResourceLocation>();
        for (var entry : ordered.entrySet()) {
            if (result.size() + reserved >= RecipePreference.MAX_ENTRIES) break;
            // Identifiers are ASCII. Allow two bytes for each string length here.
            int bytes = entry.getKey().length() + entry.getValue().toString().length() + 4;
            if (bytes > remaining) continue;
            result.put(entry.getKey(), entry.getValue());
            remaining -= bytes;
        }
        return result;
    }

    private void addDefault(Map<String, ResourceLocation> ordered, ResourceLocation item, ResourceLocation recipe) {
        String key = RecipePreference.recipe(item);
        if (!this.choices.containsKey(key) && !this.automatic.contains(key)) {
            ordered.put(RecipePreference.defaultRecipe(item), recipe);
        }
    }
}
