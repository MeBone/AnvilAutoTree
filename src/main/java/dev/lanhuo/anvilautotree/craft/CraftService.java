package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.recipe.multiblock.IMultiblockRecipe;
import dev.dubhe.anvilcraft.saved.storage.HyperdimensionStorage;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.api.CrateSources;
import dev.lanhuo.anvilautotree.api.ProcessingIntegration;
import dev.lanhuo.anvilautotree.net.CraftNodePayload;
import dev.lanhuo.anvilautotree.net.CraftRequestPayload;
import dev.lanhuo.anvilautotree.net.CraftResponsePayload;
import dev.lanhuo.anvilautotree.net.StorageKind;
import dev.lanhuo.anvilautotree.storage.CraftingOptions;
import dev.lanhuo.anvilautotree.storage.CrateAccess;
import dev.lanhuo.anvilautotree.storage.StorageCraftingGrid;
import dev.lanhuo.anvilautotree.storage.StorageLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;

/**
 * 自动合成请求的服务端入口。
 */
public final class CraftService {
    // Client requests are sequenced for each connection. Previews never claim an order number.
    private static final Map<ServerPlayer, Integer> LAST_CONFIRMATION = new WeakHashMap<>();

    private CraftService() {
    }

    public static void handle(ServerPlayer player, CraftRequestPayload payload) {
        if (player.isRemoved() || !player.isAlive() || player.isSpectator()) return;
        if (payload.execute()) {
            var previous = LAST_CONFIRMATION.get(player);
            // Subtract before comparison so the next ID after Integer.MAX_VALUE is accepted.
            if (previous != null && payload.requestId() - previous <= 0) return;
            LAST_CONFIRMATION.put(player, payload.requestId());
        }
        if (dev.lanhuo.anvilautotree.net.RodOffer.ID.equals(payload.recipeId())) {
            RodRestock.handle(player, payload);
            return;
        }
        ServerLevel level = (ServerLevel) player.level();
        var sourcePos = payload.source().left().orElse(null);
        if (payload.pickBlock() && player.hasInfiniteMaterials()) {
            return;
        }
        var resolved = StorageLookup.resolve(player, payload.source());
        if (resolved.isEmpty()) {
            fail(player, payload, "anvilautotree.error.no_storage", StorageKind.HYPERDIMENSION);
            return;
        }
        var storage = resolved.get();
        StorageKind kind = StorageLookup.kindOf(player, sourcePos, storage);
        if (payload.execute() && !payload.storageId().orElseThrow().equals(storage.getId())) {
            fail(player, payload, "anvilautotree.error.storage_changed", kind);
            return;
        }
        var crates = kind.isCrate() ? CrateAccess.open(player, sourcePos, storage) : null;
        java.util.function.BooleanSupplier craftingAvailable = () -> crates != null
            ? crates.unlocked() : storage.isCraftingUnlocked();
        if (!craftingAvailable.getAsBoolean()) {
            fail(player, payload, "anvilautotree.error.not_unlocked", kind);
            return;
        }
        Optional<? extends RecipeHolder<?>> found = level.recipeAccess().byKey(RecipeData.key(payload.recipeId()));
        if (found.isEmpty() && !ProcessingIntegration.handlesId(payload.recipeId())) {
            fail(player, payload, "anvilautotree.error.unknown_recipe", kind);
            return;
        }
        RecipeHolder<?> recipe = found.orElse(null);
        boolean structureRecipe = recipe != null && recipe.value() instanceof IMultiblockRecipe;
        if (payload.quantity() < 1 || payload.quantity() > kind.maxOrderQuantity()) {
            String key = structureRecipe ? "anvilautotree.error.invalid_structure_quantity" : "anvilautotree.error.invalid_quantity";
            fail(player, payload, Component.translatable(key, kind.maxOrderQuantity()), kind);
            return;
        }
        if (payload.toGrid() && (kind != StorageKind.HYPERDIMENSION || payload.pickBlock()
            || structureRecipe || payload.quantity() <= 1)) {
            fail(player, payload, "anvilautotree.error.batch_grid_unsupported", kind);
            return;
        }
        StorageAccess stock = crates != null ? crates : new ItemHandlerStorageAccess(storage.getItems(),
            kind == StorageKind.HYPERDIMENSION ? storage.getId() : null);
        boolean smithing = recipe != null && SmithingWork.supports(recipe.value());
        if (smithing && kind != StorageKind.HYPERDIMENSION) {
            fail(player, payload, "anvilautotree.error.smithing_storage", kind);
            return;
        }
        ItemStack result = ItemStack.EMPTY;
        if (recipe != null && (payload.pickBlock() || structureRecipe)
            && !(recipe.value() instanceof dev.dubhe.anvilcraft.recipe.frost.IFrostSmithingRecipe)) {
            result = RecipeData.result(recipe.value(), level);
        }
        if (payload.pickBlock() && !result.isEmpty() && stock.count(result) > 0) {
            fail(player, payload, "anvilautotree.error.pick_stock", kind);
            return;
        }
        if (storage instanceof HyperdimensionStorage network && ProcessingIntegration.handle(player, payload, network, recipe)) return;
        if (recipe == null || kind != StorageKind.HYPERDIMENSION && !structureRecipe
            && ProcessingIntegration.supports(recipe.value(), level)) {
            fail(player, payload, "anvilautotree.error.processing_storage", kind);
            return;
        }
        var options = CraftingOptions.resolve(player, payload, storage);
        boolean useInventory = CraftingOptions.useInventory(payload);
        var provider = CrateSources.provider(sourcePos);
        StorageAccess access = useInventory ? new InventoryAwareStorageAccess(stock, player,
            slot -> provider == null || provider.mayUse(player.getInventory(), slot)) : stock;
        StructurePacking packing = null;
        CraftPlan plan;
        if (structureRecipe) {
            if (!StructurePacking.supports(recipe.value())) {
                fail(player, payload, "anvilautotree.error.unsupported_recipe", kind);
                return;
            }
            try {
                packing = StructurePacking.prepare(recipe.value(), recipe.id().identifier(), result,
                    player, access, payload.quantity(), !options.toStorage());
                Component problem = packing.check(player, sourcePos, access);
                if (problem != null) {
                    fail(player, payload, problem, kind);
                    return;
                }
            } catch (StructurePacking.UnpackableMaterial exception) {
                fail(player, payload, "anvilautotree.error.structure_unpackable", kind);
                return;
            } catch (StructurePacking.TooManyMaterials exception) {
                fail(player, payload, !options.toStorage()
                    ? "anvilautotree.error.structure_inventory_size" : "anvilautotree.error.structure_size", kind);
                return;
            } catch (ReflectiveOperationException | RuntimeException exception) {
                fail(player, payload, "anvilautotree.error.structure_grid", kind);
                return;
            }
            var icon = result.isEmpty() ? AnvilAutoTree.PROCESS_BOX.get().getDefaultInstance() : result;
            plan = CraftPlanner.planStructure(level, access, recipe, icon, payload.quantity(), packing.materials(), payload.preferences());
        } else if (recipe != null && ProcessingIntegration.supports(recipe.value(), level)) {
            plan = CraftPlanner.manualProcessing(level, access, recipe.id().identifier(), payload.quantity(), payload.preferences());
        } else {
            var selection = CraftPlanner.selectForPlayer(level, access, recipe, payload.quantity(),
                payload.pickBlock() || payload.quantity() > 1
                    || RecipePreference.supportsDirectCraft(recipe.value()), payload.preferences());
            plan = selection.plan();
            recipe = selection.recipe();
        }
        var gridRecipe = recipe;
        if (!payload.execute()) {
            PacketDistributor.sendToPlayer(
                player,
                new CraftResponsePayload(
                    plan.isSuccess(),
                    CraftResponsePayload.PHASE_PLAN,
                    plan.isSuccess() ? Component.empty() : describeFailure(plan),
                    CraftNodePayload.flatten(plan.tree()),
                    new CraftResponsePayload.Storage(kind, Optional.of(storage.getId()), options.toStorage(), true),
                    payload.requestId()
                )
            );
            return;
        }
        if (!plan.isSuccess()) {
            PacketDistributor.sendToPlayer(
                player,
                CraftResponsePayload.done(false, describe(plan), payload.requestId())
            );
            return;
        }
        boolean processBoxes = plan.steps().stream()
            .anyMatch(step -> step.output().is(AnvilAutoTree.PROCESS_BOX.get()));
        if (payload.toGrid() && processBoxes) {
            fail(player, payload, "anvilautotree.error.process_box_grid", kind);
            return;
        }
        // A manual-work package is already the delivered output for this order.
        // Its inputs must stay out of the native crafting grid.
        boolean fillIngredients = !processBoxes && !plan.gridInputs().isEmpty();
        if (plan.steps().isEmpty() && packing == null && !fillIngredients) {
            PacketDistributor.sendToPlayer(
                player,
                CraftResponsePayload.done(
                    true,
                    Component.translatable("anvilautotree.preview.no_craft_needed"),
                    payload.requestId()
                )
            );
            return;
        }
        if (payload.toGrid()) {
            CraftStep output = plan.steps().getLast();
            if (!placeInGrid(player, payload, output.output(), Math.toIntExact(plan.tree().required()), true)) {
                fail(player, payload, "anvilautotree.error.batch_grid_space", kind);
                return;
            }
        }
        StructurePacking structure = processBoxes ? null : packing;
        CraftPlan finalizedPlan = plan;
        var job = new CraftJob(player, access, plan.steps(), kind, payload.requestId(), payload.quantity(), payload.pickBlock(),
            structure == null && !fillIngredients ? null : () -> {
                if (StorageLookup.resolve(player, payload.source()).filter(current -> current == storage).isEmpty()) {
                    return Component.translatable("anvilautotree.error.storage_changed");
                }
                return fillIngredients
                    ? fillGridIngredients(player, sourcePos, finalizedPlan, gridRecipe, access,
                        gridRecipe.value() instanceof StonecutterRecipe)
                    : structure.finish(player, sourcePos, access);
            }, payload.toGrid() ? (output, count) -> placeInGrid(player, payload, output, count, false) : null,
                fillIngredients, !options.toStorage());
        job.guardSource(() -> player.isAlive() && !player.isSpectator()
            && craftingAvailable.getAsBoolean() && (crates == null || crates.current())
            && StorageLookup.resolve(player, payload.source()).filter(current -> current == storage).isPresent());
        CraftJobManager.submit(job);
        PacketDistributor.sendToPlayer(player, CraftResponsePayload.accepted(payload.requestId()));
    }

    private static Component fillGridIngredients(ServerPlayer player, net.minecraft.core.BlockPos pos,
                                                 CraftPlan plan, RecipeHolder<?> recipe, StorageAccess access, boolean stonecutter) {
        var grid = StorageCraftingGrid.resolve(player, pos);
        if (grid.isEmpty()) return Component.translatable("anvilautotree.error.ingredients_grid");
        try {
            return grid.get().fillIngredients(player, recipe, plan.gridInputs(), access, stonecutter)
                ? null : Component.translatable("anvilautotree.error.ingredients_grid");
        } catch (ReflectiveOperationException | RuntimeException exception) {
            AnvilAutoTree.LOGGER.warn("Unable to fill AnvilCraft's grid from storage", exception);
            return Component.translatable("anvilautotree.error.ingredients_grid");
        }
    }

    private static boolean placeInGrid(ServerPlayer player, CraftRequestPayload payload, net.minecraft.world.item.ItemStack output,
                                       int count, boolean simulate) {
        var pos = payload.source().left().orElseThrow();
        if (StorageLookup.resolve(player, pos).filter(storage -> payload.storageId().orElseThrow().equals(storage.getId())).isEmpty()) {
            return false;
        }
        var grid = StorageCraftingGrid.resolve(player, pos);
        if (grid.isEmpty()) return false;
        try {
            return grid.get().insertOutput(output, count, simulate);
        } catch (ReflectiveOperationException | RuntimeException exception) {
            AnvilAutoTree.LOGGER.warn("Unable to send crafting output to AnvilCraft's grid", exception);
            return false;
        }
    }

    /**
     * 规划失败时面板下方只需要写「为什么失败」，缺失哪些物品已经由合成树里的红框节点表达，
     * 不再堆一长串文字。
     */
    static Component describeFailure(CraftPlan plan) {
        if (plan.errors().isEmpty()) {
            return Component.translatable("anvilautotree.error.unsupported_recipe");
        }
        // The red missing nodes already identify these shortages in the tree.
        // Suppress the duplicate per-item "no recipe" list beneath the panel.
        var visibleErrors = plan.errors().stream().filter(error ->
            !(error.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents translatable
                  && (translatable.getKey().equals("anvilautotree.error.no_recipe")
                      || translatable.getKey().equals("anvilautotree.error.cycle")))).distinct().toList();
        if (visibleErrors.isEmpty()) return Component.empty();
        MutableComponent text = Component.empty();
        for (Component error : visibleErrors) {
            if (!text.getString().isEmpty()) {
                text.append("\n");
            }
            text.append(error);
        }
        return text;
    }

    private static Component describe(CraftPlan plan) {
        MutableComponent text = Component.empty();
        for (Component line : plan.preview()) {
            text.append(line).append("\n");
        }
        for (Component error : plan.errors()) {
            text.append(error).append("\n");
        }
        if (plan.isSuccess() && plan.steps().isEmpty()) {
            text.append(Component.translatable("anvilautotree.preview.no_craft_needed"));
        }
        return text;
    }

    static void fail(ServerPlayer player, CraftRequestPayload payload, String translationKey, StorageKind kind) {
        fail(player, payload, Component.translatable(translationKey), kind);
    }

    private static void fail(ServerPlayer player, CraftRequestPayload payload, Component message, StorageKind kind) {
        int phase = payload.execute() ? CraftResponsePayload.PHASE_DONE : CraftResponsePayload.PHASE_PLAN;
        PacketDistributor.sendToPlayer(
            player,
            new CraftResponsePayload(false, phase, message, List.of(),
                new CraftResponsePayload.Storage(kind, Optional.empty()), payload.requestId())
        );
    }
}
