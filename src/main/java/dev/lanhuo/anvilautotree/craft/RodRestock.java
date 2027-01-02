package dev.lanhuo.anvilautotree.craft;

import dev.dubhe.anvilcraft.building.BuildingMaterials;
import dev.dubhe.anvilcraft.building.BuildingRodService;
import dev.dubhe.anvilcraft.init.item.ModComponents;
import dev.dubhe.anvilcraft.item.BuildingRodItem;
import dev.dubhe.anvilcraft.rpc.StorageServerStub;
import dev.dubhe.anvilcraft.saved.storage.BaseStorage;
import dev.dubhe.anvilcraft.saved.storage.Storages;
import dev.lanhuo.anvilautotree.net.BlueprintRestockPayload;
import dev.lanhuo.anvilautotree.net.CraftNodePayload;
import dev.lanhuo.anvilautotree.net.CraftRequestPayload;
import dev.lanhuo.anvilautotree.net.CraftResponsePayload;
import dev.lanhuo.anvilautotree.net.RodOffer;
import dev.lanhuo.anvilautotree.net.StorageKind;
import dev.lanhuo.anvilautotree.storage.CraftingOptions;
import dev.lanhuo.anvilautotree.storage.StorageLookup;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;

/** A failed rod placement can offer one server-owned order, never a placement replay. */
public final class RodRestock {
    private RodRestock() {}
    private static final Map<ServerPlayer, Offer> OFFERS = new WeakHashMap<>();
    private static final ThreadLocal<ServerPlayer> PREVIEW = new ThreadLocal<>();
    private record Offer(UUID token, long expiry, ItemStack sample, ItemStack target, Map<StackKey, Integer> needed,
                         Set<UUID> sources) {}
    private record Route(BaseStorage<?> store, StorageKind kind, StorageAccess access,
                         CraftPlan plan, CraftingOptions options) {}

    private static boolean valid(ServerPlayer player) {
        return player.isAlive() && !player.isSpectator()
            && BuildingRodItem.isHeld(player) && player.containerMenu == player.inventoryMenu;
    }

    private static Map<UUID, BaseStorage<?>> terminals(ServerPlayer player) {
        Map<UUID, BaseStorage<?>> result = new LinkedHashMap<>();
        // On 1.21.1 this public API returns actual storage IDs for all
        // reachable rod sources, including virtual local/shulker terminals.
        for (UUID id : StorageServerStub.buildingFluidSources(player)) {
            var store = Storages.get().get(id).orElse(null);
            if (store != null && store.getRecipeBases() != null && StorageLookup.kindOf(store).isPresent())
                result.putIfAbsent(id, store);
        }
        return result;
    }

    private static RodMaterials reader(ServerPlayer player) {
        return (RodMaterials)(Object)new BuildingMaterials(player);
    }

    private static Map<StackKey, Integer> missing(ServerPlayer player, Map<StackKey, Integer> needs) {
        var reader = reader(player);
        var result = new LinkedHashMap<StackKey, Integer>();
        needs.forEach((key, amount) -> {
            int gap = reader.autotree$remaining(key.proto().copyWithCount(amount));
            if (gap > 0) result.put(key, gap);
        });
        return result;
    }

    public static void offer(ServerPlayer player, List<?> groups) {
        offer(player, groups, false);
    }

    public static void offerBlueprint(ServerPlayer player, List<?> groups) {
        offer(player, groups, true);
    }

    public static void previewBlueprint(ServerPlayer player, BlueprintRestockPayload request) {
        if (!valid(player) || !player.connection.hasChannel(RodOffer.TYPE)) return;
        var disk = BuildingRodItem.material(player).get(ModComponents.STRUCTURE_DISK_DATA);
        if (disk == null || !request.disk().equals(disk.uuid()) || PREVIEW.get() != null) return;
        OFFERS.remove(player);
        // AnvilCraft reads the file and checks reach, bounds, rotations and tiling.
        // Partial planning retains only valid placements. The commit hook consumes this call synchronously.
        PREVIEW.set(player);
        try {
            BuildingRodService.blueprints(player, request.anchor(), request.end(), request.rotation(), request.mirror(), true);
        } finally {
            PREVIEW.remove();
        }
    }

    public static boolean isBlueprintPreview(ServerPlayer player) {
        return PREVIEW.get() == player;
    }

    private static void offer(ServerPlayer player, List<?> groups, boolean feedback) {
        if (!valid(player) || groups.isEmpty() || !player.connection.hasChannel(RodOffer.TYPE)) return;
        if (CraftJobManager.busy(player)) {
            if (feedback) player.displayClientMessage(Component.translatable("anvilautotree.status.crafting"), true);
            return;
        }
        OFFERS.remove(player);
        var sources = terminals(player);
        if (sources.isEmpty()) {
            if (feedback) player.displayClientMessage(Component.translatable("anvilautotree.rod.no_terminal"), true);
            return;
        }
        var placements = RodPlacements.read(groups);
        var target = placements.target();
        var needs = placements.requirements();
        if (needs.isEmpty() || missing(player, needs).isEmpty()) {
            if (feedback) player.displayClientMessage(Component.translatable("anvilautotree.gui.no_missing"), true);
            return;
        }
        var token = UUID.randomUUID();
        OFFERS.put(player, new Offer(token, player.level().getGameTime()+2400,
            BuildingRodItem.material(player).copyWithCount(1), target, needs, Set.copyOf(sources.keySet())));
        PacketDistributor.sendToPlayer(player, new RodOffer(token));
    }

    private static Route route(ServerPlayer player, CraftRequestPayload request, Offer offer,
                               Map<StackKey, Integer> gap) {
        // Preview and confirmation both plan against live stock. A retained plan
        // would miss newly available routes and can capture player inventory access.
        Route fallback = null;
        for (var store : terminals(player).values()) {
            if (!offer.sources.contains(store.getId()) ||
                (request.execute() && !request.storageId().orElseThrow().equals(store.getId()))) continue;
            var kind = StorageLookup.kindOf(store).orElseThrow();
            StorageAccess access = new ItemHandlerStorageAccess(store.getItems(),
                kind == StorageKind.HYPERDIMENSION ? store.getId() : null);
            if (CraftingOptions.useInventory(request)) {
                int selected = player.getInventory().selected;
                access = new InventoryAwareStorageAccess(access, player, slot -> slot != selected);
            }
            var plan = CraftPlanner.restock(player.serverLevel(), access, offer.needed, gap,
                BuildingRodItem.heldRod(player), offer.target, request.preferences());
            var route = new Route(store, kind, access, plan,
                CraftingOptions.resolve(player, request, store));
            if (plan.isSuccess()) return route;
            if (fallback == null) fallback = route;
        }
        return fallback;
    }

    static void handle(ServerPlayer player, CraftRequestPayload request) {
        var offer = OFFERS.get(player);
        if (offer == null || !valid(player) || !request.source().right().filter(offer.token::equals).isPresent()
            || request.quantity() != 1 || request.toGrid() || request.stonecutter()
            || player.level().getGameTime() > offer.expiry
            || !ItemStack.isSameItemSameComponents(offer.sample, BuildingRodItem.material(player))) {
            CraftService.fail(player, request, "anvilautotree.rod.expired", StorageKind.HYPERDIMENSION);
            return;
        }
        if (request.execute()) OFFERS.remove(player);
        var gap = missing(player, offer.needed);
        if (gap.isEmpty()) {
            CraftService.fail(player, request, "anvilautotree.gui.no_missing", StorageKind.HYPERDIMENSION);
            return;
        }
        var route = route(player, request, offer, gap);
        if (route == null || CraftJobManager.busy(player)) {
            CraftService.fail(player, request, "anvilautotree.rod.expired", StorageKind.HYPERDIMENSION);
            return;
        }
        var plan = route.plan;
        boolean ready = plan.isSuccess() && !plan.steps().isEmpty();
        var message = ready ? Component.empty() : CraftService.describeFailure(plan);
        if (!request.execute()) {
            PacketDistributor.sendToPlayer(player, new CraftResponsePayload(ready, CraftResponsePayload.PHASE_PLAN,
                message, CraftNodePayload.flatten(plan.tree()), new CraftResponsePayload.Storage(
                    route.kind, Optional.of(route.store.getId()), route.options.toStorage(), true), request.requestId()));
            return;
        }
        if (!ready) {
            PacketDistributor.sendToPlayer(player, CraftResponsePayload.done(false, message, request.requestId()));
            return;
        }
        var job = new CraftJob(player, route.access, plan.steps(), route.kind, request.requestId(), 1,
            false, null, null, false, !route.options.toStorage());
        job.guardSource(() -> player.isAlive() && !player.isSpectator()
            && terminals(player).get(route.store.getId()) == route.store);
        CraftJobManager.submit(job);
        PacketDistributor.sendToPlayer(player, CraftResponsePayload.accepted(request.requestId()));
    }
}
