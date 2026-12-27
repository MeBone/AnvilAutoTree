package dev.lanhuo.anvilautotree.client;

import com.mojang.datafixers.util.Either;
import dev.dubhe.anvilcraft.recipe.multiblock.IMultiblockRecipe;
import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.net.CraftRequestPayload;
import dev.lanhuo.anvilautotree.net.CraftResponsePayload;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * 客户端侧的自动合成交互状态机。
 *
 * <p>流程：JEI 的「+」被点击 → 拦截原转移并发规划请求 → 服务端回预览 → 弹出确认界面 →
 * 确认后请求执行 → 服务端完成后延迟重放原转移，把材料填进终端合成格。</p>
 *
 * <p>原转移必须重放而不是自己填格：终端合成格的真实填充语义（含桶装液体、请求份数）
 * 由 AnvilCraft 自己的 {@code craftingTransfer} 处理，重放可以完全复用。</p>
 */
public final class AutoCraftClient {
    private static final int REPLAY_INITIAL_DELAY = 20;
    private static final int REPLAY_RETRY_DELAY = 2;
    private static final int REPLAY_MAX_ATTEMPTS = 80;
    private static final int PLAN_TIMEOUT = 200;
    private static final int JOB_TIMEOUT = 600;
    private static final int QUANTITY_PREVIEW_DELAY = 4;

    private static Pending pending;
    private static net.minecraft.world.item.ItemStack sourceIcon = net.minecraft.world.item.ItemStack.EMPTY;
    private static Optional<UUID> plannedStorage = Optional.empty();
    private static boolean planFailed;
    private static boolean confirmed;
    private static boolean toGrid;
    private static boolean processing;
    private static boolean plannedStonecutter;
    /** Processing recipes can either be delegated to a configured golem or packed for manual work. */
    private static boolean golemDelegation = true;
    private static boolean golemProviderAvailable;
    private static boolean crate;
    private static int quantity = 1;
    private static int requestSequence;
    private static int requestId;
    private static int previewDelay;
    private static int refreshTicks;
    private static int replayDelay = -1;
    private static int replayAttempts;
    private static int waitTicks = -1;
    private static boolean initialPlan;
    private static long planStarted;

    private AutoCraftClient() {
    }

    public static void plan(
        AbstractContainerMenu container,
        BlockPos sourcePos,
        RecipeHolder<?> recipe,
        Player player,
        Predicate<Player> transfer
    ) {
        plan(container, Either.left(sourcePos), recipe, player, transfer, java.util.Map.of());
    }

    public static void planSmithing(AbstractContainerMenu container, BlockPos sourcePos, RecipeHolder<?> recipe,
                                    Player player, java.util.Map<String, net.minecraft.resources.ResourceLocation> variants) {
        plan(container, Either.left(sourcePos), recipe, player, null, java.util.Map.copyOf(variants));
    }

    public static void openRod(dev.lanhuo.anvilautotree.net.RodOffer offer) {
        var mc = Minecraft.getInstance();
        var player = mc.player;
        if (player == null || mc.screen != null || !canStartPickBlock()
            || !dev.dubhe.anvilcraft.item.BuildingRodItem.isHeld(player)) return;
        begin(new Pending(player.inventoryMenu,null,offer.type().id(),null,
            Either.right(offer.token()),java.util.Map.of()),player);
        mc.setScreen(new CraftTreePickScreen());
        CraftTreeOverlay.LIVE.show(java.util.List.of(new dev.lanhuo.anvilautotree.net.CraftNodePayload(
            -1, dev.dubhe.anvilcraft.item.BuildingRodItem.heldRod(player), 1, 0, 0, false)),
            Component.translatable("anvilautotree.status.planning"), false,
            dev.lanhuo.anvilautotree.net.StorageKind.HYPERDIMENSION, 1,
            AutoCraftClient::changeQuantity, AutoCraftClient::confirm, AutoCraftClient::cancel);
        CraftTreeOverlay.LIVE.setSourceIcon(sourceIcon, player.inventoryMenu, true);
        CraftTreeOverlay.LIVE.setRodOrder(java.util.List.of());
        CraftTreeOverlay.LIVE.markPlanning(1);
    }

    static void planPickBlock(UUID storageId, RecipeHolder<?> recipe, Player player) {
        plan(player.inventoryMenu, Either.right(storageId), recipe, player, null, java.util.Map.of());
        Minecraft.getInstance().setScreen(new CraftTreePickScreen());
    }

    static void onPickScreenClosed() {
        if (pending != null && pending.pickBlock()) clear();
    }

    /** Do not intercept JEI or pick-block on servers without AutoTree. */
    /** Other add-on screens may expose only a source position. The server always checks the grid. */
    public static boolean craftingLocked(net.minecraft.client.gui.screens.Screen screen) {
        return screen instanceof dev.dubhe.anvilcraft.client.gui.screen.StorageScreen storage
            && !storage.isCraftingAvailable();
    }

    public static boolean serverSupportsCrafting() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && (Minecraft.getInstance().hasSingleplayerServer()
            || (connection.hasChannel(CraftRequestPayload.TYPE) && connection.hasChannel(CraftResponsePayload.TYPE)));
    }

    static boolean canStartPickBlock() {
        return pending == null && serverSupportsCrafting();
    }

    private static void plan(
        AbstractContainerMenu container,
        Either<BlockPos, UUID> source,
        RecipeHolder<?> recipe,
        Player player,
        Predicate<Player> transfer,
        java.util.Map<String, net.minecraft.resources.ResourceLocation> variants
    ) {
        begin(new Pending(container, transfer, recipe.id(), recipe.value(), source, variants), player);
    }

    public static void planExternal(AbstractContainerMenu menu, BlockPos pos, ResourceLocation id, Player player) {
        begin(new Pending(menu, null, id, null, Either.left(pos), java.util.Map.of()), player);
    }

    private static void begin(Pending next, Player player) {
        if (pending != null) {
            if (confirmed || (pending.container() == next.container() && pending.id().equals(next.id()) && !planFailed)) {
                return;
            }
            clear();
        }
        pending = next;
        initialPlan = true;
        processing = next.recipe() != null && dev.lanhuo.anvilautotree.api.ProcessingIntegration.supports(
            next.recipe(), Minecraft.getInstance().level);
        golemProviderAvailable = dev.lanhuo.anvilautotree.api.ProcessingIntegration.hasDelegationProvider();
        golemDelegation = golemProviderAvailable;
        sourceIcon = CraftTreeIcons.resolve(next.container(),next.source(),player,next.rod());
        requestId = ++requestSequence;
        sendPlan();
        player.displayClientMessage(Component.translatable("anvilautotree.status.planning"), true);
    }

    private static void sendPlan() {
        planStarted = System.nanoTime();
        waitTicks = pending != null && pending.rod() ? PLAN_TIMEOUT * 3 : PLAN_TIMEOUT;
        sendRequest(Optional.empty());
    }

    private static void changeQuantity(int selected) {
        if (pending == null || confirmed || selected == quantity) {
            return;
        }
        quantity = selected;
        replan();
    }

    static void selectRecipePreference(java.util.List<String> keys, ResourceLocation selection) {
        if (pending == null || confirmed) return;
        AutoCraftClientConfig.saveRecipePreference(keys, selection);
        replan();
    }

    static void toggleInventoryIngredients() {
        if (pending == null || confirmed) return;
        AutoCraftClientConfig.toggleInventory();
        replan();
    }

    static void refreshPlan() {
        if (pending != null && !confirmed) replan();
    }

    private static void replan() {
        requestId = ++requestSequence;
        plannedStorage = Optional.empty();
        planFailed = false;
        waitTicks = -1;
        previewDelay = QUANTITY_PREVIEW_DELAY;
        CraftTreeOverlay.LIVE.markPlanning(quantity);
    }

    private static void sendRequest(Optional<UUID> storageId) {
        if (!serverSupportsCrafting()) {
            cancel();
            return;
        }
        var choices = AutoCraftClientConfig.recipePreferences();
        choices.remove("golem:delivery");
        choices.remove(GOLEM_DELEGATION_KEY);
        boolean lockDelivery = storageId.isPresent() && pending.recipe() instanceof IMultiblockRecipe;
        int reserved = pending.variants().size() + (lockDelivery ? 1 : 0);
        while (choices.size() + reserved + 1 > dev.lanhuo.anvilautotree.craft.RecipePreference.MAX_ENTRIES)
            choices.pollFirstEntry();
        choices.putAll(pending.variants());
        choices.remove(dev.lanhuo.anvilautotree.storage.CraftingOptions.INVENTORY_KEY);
        if (AutoCraftClientConfig.useInventory()) choices.put(
            dev.lanhuo.anvilautotree.storage.CraftingOptions.INVENTORY_KEY,
            ResourceLocation.parse(dev.lanhuo.anvilautotree.storage.CraftingOptions.ENABLED));
        if (lockDelivery) {
            choices.put("golem:delivery", ResourceLocation.parse(processing ? "anvilgolem:process" : "anvilgolem:pack"));
        }
        if (processing && golemProviderAvailable) choices.put(GOLEM_DELEGATION_KEY,
            ResourceLocation.parse(golemDelegation ? GOLEM_DELEGATION_ENABLED : GOLEM_DELEGATION_DISABLED));
        PacketDistributor.sendToServer(new CraftRequestPayload(
            pending.source(), pending.id(), pending.recipe() instanceof StonecutterRecipe,
            storageId, quantity, requestId, toGrid, choices
        ));
    }

    public static void onResponse(CraftResponsePayload payload) {
        if (pending == null || payload.requestId() != requestId) {
            return;
        }
        if (!confirmed && (payload.phase() == CraftResponsePayload.PHASE_PLAN
            || payload.phase() == CraftResponsePayload.PHASE_PROCESS_PLAN)) {
            processing = processing || payload.phase() == CraftResponsePayload.PHASE_PROCESS_PLAN;
            handlePlan(payload);
        } else if (payload.phase() == CraftResponsePayload.PHASE_ACCEPTED && confirmed) {
            waitTicks = -1;
        } else if ((payload.phase() == CraftResponsePayload.PHASE_DONE
            || payload.phase() == CraftResponsePayload.PHASE_GRID_FILLED) && confirmed) {
            handleDone(payload);
        }
    }

    /**
     * 界面切换时放弃本次请求，避免侧边栏在别的界面里继续悬着。
     *
     * <p>保留请求的两种情况：新界面仍是这次请求所属的容器界面（点击「+」后 JEI 会关掉自己的配方界面
     * 并回到终端界面），以及新界面是 JEI 自己的界面（侧边栏会自动隐藏，回到终端时再显示）。</p>
     */
    public static void onScreenOpening(Screen newScreen) {
        CraftTreeIcons.capture(newScreen);
        if (pending == null) {
            return;
        }
        if (pending.pickBlock()) {
            if (!(newScreen instanceof CraftTreePickScreen)) clear();
            return;
        }
        if (newScreen instanceof AbstractContainerScreen<?> containerScreen && containerScreen.getMenu() == pending.container()) {
            return;
        }
        if (newScreen != null && (newScreen.getClass().getName().startsWith("mezz.jei.")
            || newScreen.getClass().getName().startsWith("dev.emi.emi.screen."))) {
            return;
        }
        clear();
    }

    /**
     * 客户端 tick：把延迟重放推进到下一步。
     */
    public static void tick() {
        if (pending == null) {
            return;
        }
        if (!confirmed && previewDelay == 0 && waitTicks < 0 && CraftTreeOverlay.LIVE.canRefresh()
            && --refreshTicks <= 0) {
            requestId = ++requestSequence;
            sendPlan();
        }
        if (previewDelay > 0 && --previewDelay == 0) {
            sendPlan();
        }
        if (waitTicks > 0 && --waitTicks == 0) {
            CraftTreeOverlay.LIVE.hide();
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.player != null) {
                minecraft.player.displayClientMessage(Component.translatable("anvilautotree.status.timeout"), false);
            }
            cancel();
            return;
        }
        if (replayDelay < 0) {
            return;
        }
        if (--replayDelay > 0) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Player player = minecraft.player;
        if (player == null || !pending.container().stillValid(player)) {
            clear();
            return;
        }
        boolean transferred;
        try {
            transferred = pending.transfer().test(player);
        } catch (RuntimeException exception) {
            AnvilAutoTree.LOGGER.warn("Unable to replay the registered JEI recipe transfer", exception);
            player.displayClientMessage(Component.translatable("anvilautotree.status.replay_timeout"), false);
            clear();
            return;
        }
        if (transferred) {
            player.displayClientMessage(Component.translatable("anvilautotree.status.done"), false);
            clear();
            return;
        }
        if (++replayAttempts >= REPLAY_MAX_ATTEMPTS) {
            player.displayClientMessage(Component.translatable("anvilautotree.status.replay_timeout"), false);
            clear();
            return;
        }
        replayDelay = REPLAY_RETRY_DELAY;
    }

    private static void handlePlan(CraftResponsePayload payload) {
        if (pending == null) {
            return;
        }
        waitTicks = -1;
        plannedStorage = payload.storage().id();
        var level = Minecraft.getInstance().level;
        plannedStonecutter = level != null && !payload.tree().isEmpty()
            && payload.tree().getFirst().recipeId().flatMap(level.getRecipeManager()::byKey)
                .map(holder -> holder.value() instanceof StonecutterRecipe).orElse(false);
        crate = payload.storage().kind().isCrate();
        // 规划失败时也把树显示出来：缺失的物品会以红框节点出现，原因写在面板底部，
        // 不再只靠聊天栏文字提示。
        Component message = payload.message().getString().isEmpty() ? null : payload.message();
        long elapsedTicks = Math.max(0, (System.nanoTime() - planStarted) / 50_000_000L);
        refreshTicks = (int) Math.max(30, Math.min(200, Math.max(payload.tree().size() / 4, elapsedTicks * 4)));
        boolean canConfirm = payload.success() && plannedStorage.isPresent();
        if (CraftTreeOverlay.LIVE.isVisible()) {
            CraftTreeOverlay.LIVE.updatePlan(payload.tree(), message, canConfirm, payload.storage().kind(), quantity);
        } else {
            CraftTreeOverlay.LIVE.show(payload.tree(), message, canConfirm, payload.storage().kind(), quantity,
                AutoCraftClient::changeQuantity, AutoCraftClient::confirm, AutoCraftClient::cancel);
        }
        if (sourceIcon.isEmpty() && Minecraft.getInstance().player != null)
            sourceIcon = CraftTreeIcons.terminal(Minecraft.getInstance().player,payload.storage().id().orElse(null));
        CraftTreeOverlay.LIVE.setSourceIcon(sourceIcon, pending.container(), pending.rod());
        CraftTreeOverlay.LIVE.setDelivery(!processing && pending.recipe() instanceof IMultiblockRecipe, pending.pickBlock(), processing,
            dev.lanhuo.anvilautotree.craft.SmithingWork.supports(pending.recipe()));
        CraftTreeOverlay.LIVE.setGolemDelegation(golemDelegation, golemProviderAvailable);
        // A worker can only take materials from its bound network.
        CraftTreeOverlay.LIVE.setOptions(payload.storage().toStorage(), !processing);
        if (pending.rod()) CraftTreeOverlay.LIVE.setRodOrder(payload.tree());
        if (initialPlan) {
            CraftTreeOverlay.LIVE.focusRoot();
            initialPlan = false;
        }
        planFailed = !payload.success();
    }

    private static void handleDone(CraftResponsePayload payload) {
        if (pending == null) {
            return;
        }
        waitTicks = -1;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null) {
            if (pending.rod() && payload.success()) minecraft.player.displayClientMessage(Component.translatable(
                payload.storage().toStorage() ? "anvilautotree.rod.done.storage" : "anvilautotree.rod.done.inventory"), true);
            else if (payload.success()) minecraft.player.displayClientMessage(payload.message(), false);
            else minecraft.player.displayClientMessage(payload.message(), true);
        }
        if (pending.pickBlock()) {
            cancel();
            return;
        }
        boolean gridFilled = payload.phase() == CraftResponsePayload.PHASE_GRID_FILLED;
        if (payload.success() && (gridFilled || toGrid) && minecraft.screen instanceof
            dev.dubhe.anvilcraft.client.gui.screen.StorageScreen screen && screen.getMenu() == pending.container()) {
            screen.showCraftingAfterTransfer(gridFilled && plannedStonecutter);
        }
        // The server either delivered the output or filled the native grid.
        // Replaying the recipe transfer would consume ingredients for a second order.
        clear();
    }

    private static void confirm(boolean sendToGrid) {
        Minecraft minecraft = Minecraft.getInstance();
        if (pending == null || confirmed || minecraft.player == null || plannedStorage.isEmpty()) {
            return;
        }
        if (!serverSupportsCrafting()) {
            cancel();
            return;
        }
        confirmed = true;
        requestId = ++requestSequence;
        toGrid = sendToGrid && !processing;
        sendRequest(plannedStorage);
        waitTicks = JOB_TIMEOUT;
        minecraft.player.displayClientMessage(Component.translatable("anvilautotree.status.crafting"), true);
    }

    private static void cancel() {
        clear();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof CraftTreePickScreen) {
            minecraft.setScreen(null);
        }
    }

    private static void clear() {
        CraftTreeOverlay.LIVE.hide();
        pending = null;
        sourceIcon = net.minecraft.world.item.ItemStack.EMPTY;
        AutoCraftClientConfig.clearRecipePreferences();
        plannedStorage = Optional.empty();
        planFailed = false;
        confirmed = false;
        toGrid = false;
        crate = false;
        processing = false;
        plannedStonecutter = false;
        golemDelegation = true;
        golemProviderAvailable = false;
        quantity = 1;
        previewDelay = 0;
        replayDelay = -1;
        replayAttempts = 0;
        waitTicks = -1;
    }

    public static final String GOLEM_DELEGATION_KEY = "golem:delegate";
    public static final String GOLEM_DELEGATION_ENABLED = "anvilgolem:enabled";
    public static final String GOLEM_DELEGATION_DISABLED = "anvilgolem:disabled";

    static void toggleGolemDelegation() {
        if (pending == null || confirmed || !processing || !golemProviderAvailable) return;
        golemDelegation = !golemDelegation;
        replan();
    }

    private record Pending(
        AbstractContainerMenu container,
        Predicate<Player> transfer,
        ResourceLocation id,
        Recipe<?> recipe,
        Either<BlockPos, UUID> source,
        java.util.Map<String, net.minecraft.resources.ResourceLocation> variants
    ) {
        boolean rod() { return dev.lanhuo.anvilautotree.net.RodOffer.ID.equals(id); }
        boolean pickBlock() {
            return source.right().isPresent();
        }
    }
}
