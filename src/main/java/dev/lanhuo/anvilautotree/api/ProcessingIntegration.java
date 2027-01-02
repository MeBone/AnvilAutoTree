package dev.lanhuo.anvilautotree.api;

import dev.dubhe.anvilcraft.saved.storage.HyperdimensionStorage;
import dev.lanhuo.anvilautotree.craft.RecipePreference;
import dev.lanhuo.anvilautotree.net.CraftRequestPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** Optional server-authoritative processing providers. AutoTree runs with none installed. */
public final class ProcessingIntegration {
    public record Choice(ResourceLocation id, ItemStack output, List<List<ItemStack>> slots) {
        public Choice(ResourceLocation id, ItemStack output, java.util.Collection<ItemStack> inputs) {
            this(id, output, inputs.stream().map(List::of).toList());
        }
        public Choice {
            output = output.copy();
            slots = slots.stream().map(options -> options.stream().filter(stack -> !stack.isEmpty())
                .map(ItemStack::copy).toList()).toList();
        }
        /** Stable representative items for compact client-side recipe-choice rows. */
        public List<ItemStack> inputs() {
            return slots.stream().filter(options -> !options.isEmpty())
                .map(options -> RecipePreference.representative(options).copy()).toList();
        }
    }
    public interface Provider {
        default boolean handlesId(ResourceLocation id) { return false; }
        default boolean supports(Recipe<?> recipe, Level level) { return false; }
        /** Whether this provider can actually dispatch a process to an external worker. */
        default boolean supportsDelegation() { return false; }
        default boolean handle(ServerPlayer player, CraftRequestPayload request,
                               HyperdimensionStorage storage, RecipeHolder<?> recipe) { return false; }
        default List<Choice> choices(Level level) { return List.of(); }
        default List<Choice> choicesFor(Level level, ItemStack output) {
            return choices(level).stream().filter(c -> ItemStack.isSameItemSameComponents(c.output(), output)).toList();
        }
        default Optional<Choice> byId(Level level, ResourceLocation id) {
            return choices(level).stream().filter(c -> c.id().equals(id)).findFirst();
        }
        default List<Choice> alternatives(Level level, ItemStack output) { return List.of(); }
    }

    private static final List<Provider> PROVIDERS = new CopyOnWriteArrayList<>();
    private ProcessingIntegration() {}

    public static void register(Provider provider) { PROVIDERS.add(Objects.requireNonNull(provider)); }
    public static boolean handlesId(ResourceLocation id) {
        return PROVIDERS.stream().anyMatch(p -> p.handlesId(id));
    }
    public static boolean hasDelegationProvider() {
        return PROVIDERS.stream().anyMatch(Provider::supportsDelegation);
    }
    public static boolean supports(Recipe<?> recipe, Level level) {
        return level != null && PROVIDERS.stream().anyMatch(p -> p.supports(recipe, level));
    }
    public static boolean handle(ServerPlayer player, CraftRequestPayload request,
                                 HyperdimensionStorage storage, RecipeHolder<?> recipe) {
        for (var provider : PROVIDERS) if (provider.handle(player, request, storage, recipe)) return true;
        return false;
    }
    public static List<Choice> alternatives(Level level, ItemStack output) {
        var choices = new java.util.LinkedHashMap<ResourceLocation, Choice>();
        for (var provider : orderedProviders()) {
            provider.choicesFor(level, output).forEach(choice -> choices.putIfAbsent(choice.id(), choice));
            provider.alternatives(level, output).forEach(choice -> choices.putIfAbsent(choice.id(), choice));
        }
        return List.copyOf(choices.values());
    }
    public static Optional<Choice> choice(Level level, ResourceLocation id) {
        for (var provider : orderedProviders()) {
            var found = provider.byId(level, id);
            if (found.isPresent()) return found;
        }
        return Optional.empty();
    }

    private static List<Provider> orderedProviders() {
        return PROVIDERS.stream().sorted(Comparator.comparing(Provider::supportsDelegation).reversed()).toList();
    }
}
