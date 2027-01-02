package dev.lanhuo.anvilautotree.craft;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import dev.lanhuo.anvilautotree.net.CraftResponsePayload;
import dev.lanhuo.anvilautotree.net.StorageKind;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/**
 * 一个正在执行的后台合成作业。
 *
 * <p>按 tick 预算推进：每个 tick 最多执行 {@code budget} 次合成，扣料与产物入存储都在
 * 同一 tick 内完成，避免出现「料已扣、产物未入」的中间态暴露给其他逻辑。</p>
 */
public final class CraftJob {
    private final ServerPlayer player;
    private final StorageAccess storage;
    private final List<CraftStep> steps;
    private final StorageKind kind;
    private final int requestId;
    private final int quantity;
    private final boolean pickBlock;
    private final Supplier<Component> packing;
    private final boolean fillIngredients;
    private final boolean toInventory;
    private final BiPredicate<ItemStack, Integer> gridDelivery;
    private int pendingOutput;
    private boolean deliveredToHand;
    private int stepIndex;
    private int craftsInStep;
    private boolean failed;
    private boolean completed;
    private Component failure;
    private final List<SmithingWork.Guard> smithingGuards;

    public CraftJob(ServerPlayer player, StorageAccess storage, List<CraftStep> steps, StorageKind kind,
                    int requestId, int quantity, boolean pickBlock, Supplier<Component> packing,
                    BiPredicate<ItemStack, Integer> gridDelivery, boolean fillIngredients) {
        this(player, storage, steps, kind, requestId, quantity, pickBlock, packing, gridDelivery, fillIngredients, false);
    }

    public CraftJob(ServerPlayer player, StorageAccess storage, List<CraftStep> steps, StorageKind kind,
                    int requestId, int quantity, boolean pickBlock, Supplier<Component> packing,
                    BiPredicate<ItemStack, Integer> gridDelivery, boolean fillIngredients, boolean toInventory) {
        this.toInventory = toInventory;
        this.player = player;
        this.storage = storage;
        this.steps = ProcessingPackages.group(steps);
        this.smithingGuards = steps.stream().map(CraftStep::smithing).filter(java.util.Objects::nonNull).toList();
        this.kind = kind;
        this.requestId = requestId;
        this.quantity = quantity;
        this.pickBlock = pickBlock;
        this.packing = packing;
        this.gridDelivery = gridDelivery;
        this.fillIngredients = fillIngredients;
    }

    private java.util.function.BooleanSupplier validateSource;

    CraftJob guardSource(java.util.function.BooleanSupplier check) {
        validateSource = check;
        return this;
    }

    public long tick(long budget) {
        if (validateSource != null && !validateSource.getAsBoolean()) {
            failure = Component.translatable("anvilautotree.error.storage_changed");
            abort();
            return 0;
        }
        if (stepIndex == 0 && craftsInStep == 0) {
            for (var guard : smithingGuards) {
                if ((failure = guard.validate(storage)) != null) {
                    failed = true;
                    return 0;
                }
            }
        }
        long used = 0;
        while (this.stepIndex < this.steps.size() && used < budget) {
            CraftStep step = this.steps.get(this.stepIndex);
            int remaining = step.crafts() - this.craftsInStep;
            int crafts = (int) Math.min(remaining, budget - used);
            // With multiple fluid types, keep every drained dose recoverable as a real
            // filled container if another port changes while the operation is running.
            if (step.refills().size() > 1) crafts = 1;
            if (crafts <= 0) {
                break;
            }
            if (!this.execute(step, crafts)) {
                this.failed = true;
                return used;
            }
            this.craftsInStep += crafts;
            used += crafts;
            if (this.craftsInStep >= step.crafts()) {
                this.stepIndex++;
                this.craftsInStep = 0;
            }
        }
        return used;
    }

    public boolean isFinished() {
        return this.failed || this.stepIndex >= this.steps.size();
    }

    /** True only when every planned step completed without an extraction or station failure. */
    public boolean succeeded() {
        return !this.failed && this.stepIndex >= this.steps.size();
    }

    /**
     * 异常中止：标记失败并直接跳到结束，让 {@link CraftJobManager} 正常回收并发失败回执。
     */
    public void abort() {
        this.failed = true;
        this.stepIndex = this.steps.size();
        this.craftsInStep = 0;
    }

    public ServerPlayer player() {
        return this.player;
    }

    public int craftsPerTick(int hyperdimensionParallelism) {
        return this.kind.craftsPerTick(hyperdimensionParallelism);
    }

    public void complete() {
        if (this.completed) return;
        this.completed = true;
        Component message = this.failed
            ? Component.translatable("anvilautotree.status.failed")
            : Component.translatable(this.quantity > 1 ? "anvilautotree.status.batch_done" : "anvilautotree.status.done");
        if (failure != null) message = failure;
        if (!failed && !steps.isEmpty() && steps.getLast().smithing() != null) {
            message = Component.translatable("anvilautotree.status.batch_done");
        }
        if (!this.failed && packing != null) {
            Component error;
            try {
                error = packing.get();
            } catch (RuntimeException exception) {
                AnvilAutoTree.LOGGER.error("Unable to finish crafting delivery", exception);
                error = Component.translatable("anvilautotree.status.failed");
            }
            this.failed = error != null;
            if (this.failed) {
                message = error;
            } else if (!this.fillIngredients) {
                message = Component.translatable(this.toInventory
                    ? "anvilautotree.status.structure_inventory_packed" : "anvilautotree.status.structure_packed");
            }
        } else if (!this.failed && steps.stream().anyMatch(step -> step.output().is(AnvilAutoTree.PROCESS_BOX.get()))) {
            message = Component.translatable(this.toInventory
                ? "anvilautotree.status.structure_inventory_packed" : "anvilautotree.status.structure_packed");
        } else if (!this.failed && this.pickBlock) {
            message = Component.translatable(this.deliveredToHand
                ? "anvilautotree.status.pick_done" : "anvilautotree.status.pick_stored");
        }
        if (this.pendingOutput > 0) {
            ItemStack output = this.steps.getLast().output();
            boolean delivered = false;
            if (!this.failed) {
                try {
                    delivered = this.gridDelivery.test(output, this.pendingOutput);
                } catch (RuntimeException exception) {
                    AnvilAutoTree.LOGGER.warn("Unable to deliver crafting output to the grid, returning it to storage", exception);
                }
            }
            if (delivered) {
                this.pendingOutput = 0;
                message = Component.translatable("anvilautotree.status.batch_grid_done");
            } else {
                storePendingOutput();
                if (!this.failed) {
                    message = Component.translatable("anvilautotree.status.batch_grid_fallback");
                }
            }
        }
        // Worker-side jobs use a FakePlayer while the owner is offline.  Those
        // jobs still need to finish and write to storage, but there is no client
        // connection to receive an AutoTree response packet.
        if (!(this.player instanceof FakePlayer)) {
            PacketDistributor.sendToPlayer(this.player, CraftResponsePayload.finished(!this.failed, message,
                this.requestId, this.fillIngredients && !this.failed, !this.toInventory));
        }
    }

    void storePendingOutput() {
        if (this.pendingOutput > 0) {
            int count = this.pendingOutput;
            this.pendingOutput = 0;
            this.deliverOutput(this.steps.getLast().output(), count, false);
        }
    }

    private boolean execute(CraftStep step, int crafts) {
        // Recheck the original before each batch. Never debit the other
        // ingredients if another order removed it after the preview.
        if (step.retained() > 0 && storage.count(step.output()) < step.retained()) return false;
        if (step.smithing() != null && (failure = step.smithing().validate(storage)) != null) return false;
        var consumed = new ArrayList<ItemStack>(step.ingredients().size());
        try {
            for (var ingredient : step.ingredients()) {
                if (isRefilled(step, ingredient)) continue;
                if (!take(consumed, ingredient.key().proto(), Math.multiplyExact(ingredient.perCraft(), crafts))) {
                    return refund(consumed);
                }
            }
        } catch (RuntimeException exception) {
            // Earlier extractions have already committed. Preserve those items
            // before the manager aborts the rest of this order.
            refund(consumed);
            throw exception;
        }
        if (step.fill() != null && !step.fill().drain(crafts)) return refund(consumed);
        if (!step.refills().isEmpty() && !refill(step, crafts, consumed)) return refund(consumed);
        if (step.fill() == null && step.smithing() == null
            && !step.output().is(AnvilAutoTree.PROCESS_BOX.get())) {
            for (var ingredient : step.ingredients()) {
                if (isRefilled(step, ingredient)) continue;
                var remainder = FluidFill.remainder(ingredient.key().proto());
                if (!remainder.isEmpty()) deliverOutput(remainder, remainder.getCount() * ingredient.perCraft() * crafts, false);
            }
        }
        this.insertOutput(step, crafts);
        return true;
    }

    private static boolean isRefilled(CraftStep step, IngredientChoice ingredient) {
        for (var loop : step.refills()) {
            if (ItemStack.isSameItemSameComponents(ingredient.key().proto(), loop.fill().result())) return true;
        }
        return false;
    }

    private boolean take(List<ItemStack> consumed, ItemStack stack, int needed) {
        if (needed == 0) return true;
        int extracted = storage.extract(stack, needed, false);
        if (extracted > 0) consumed.add(stack.copyWithCount(extracted));
        return extracted == needed;
    }

    private boolean refund(List<ItemStack> consumed) {
        for (var stack : consumed) deliverOutput(stack, stack.getCount(), false);
        return false;
    }

    // Net a tick's consecutive rounds together. A bucket already filled at the start
    // of this tick supplies both one dose and the empty bucket for subsequent rounds.
    private boolean refill(CraftStep step, int crafts, List<ItemStack> consumed) {
        for (var loop : step.refills()) {
            int stocked = loop.fromStock(craftsInStep, crafts);
            int empty = loop.empties(craftsInStep);
            if (!take(consumed, loop.fill().result(), stocked) || !take(consumed, loop.fill().container(), empty))
                return false;
            int doses = loop.perCraft() * crafts - stocked;
            if (doses > 0 && !loop.fill().drain(doses)) return false;
            if (empty > 0 && step.refills().size() > 1) {
                // A later failure must refund the fluid too, as a filled item.
                consumed.set(consumed.size() - 1, loop.fill().result().copyWithCount(empty));
            }
        }
        for (var loop : step.refills()) {
            int returned = loop.fromStock(craftsInStep, crafts) + loop.empties(craftsInStep);
            deliverOutput(loop.fill().container(), returned, false);
        }
        return true;
    }

    /**
     * 产物入存储：按堆叠上限分块插入，避免一次性构造出超过堆叠上限的 {@link ItemStack}。
     */
    private void insertOutput(CraftStep step, int crafts) {
        int count = step.output().getCount() * crafts;
        boolean finalStep = step.finalOutput();
        boolean processBox = step.output().is(AnvilAutoTree.PROCESS_BOX.get());
        if (this.gridDelivery != null && finalStep && !processBox) {
            this.pendingOutput += count;
            return;
        }
        if (this.toInventory && finalStep && (!this.pickBlock || processBox)) {
            this.deliverToInventory(step.output(), count);
        } else {
            this.deliverOutput(step.output(), count, this.pickBlock && this.packing == null && finalStep && !processBox);
        }
    }

    private void deliverToInventory(ItemStack stack, int remaining) {
        while (remaining > 0) {
            int count = Math.min(remaining, Math.max(1, stack.getMaxStackSize()));
            ItemStack output = stack.copyWithCount(count);
            this.player.getInventory().add(output);
            if (!output.isEmpty()) this.deliverOutput(output, output.getCount(), false);
            remaining -= count;
        }
        this.player.getInventory().setChanged();
        this.player.containerMenu.broadcastChanges();
    }

    private void deliverOutput(ItemStack stack, int remaining, boolean toHand) {
        int chunkSize = Math.max(1, stack.getMaxStackSize());
        while (remaining > 0) {
            int count = Math.min(remaining, chunkSize);
            ItemStack output = stack.copyWithCount(count);
            if (toHand) {
                this.deliverToHand(output);
            }
            ItemStack leftover = ItemStack.EMPTY;
            if (!output.isEmpty()) {
                try {
                    leftover = this.storage.insert(output.copy());
                } catch (RuntimeException exception) {
                    AnvilAutoTree.LOGGER.warn("Unable to store crafting output, returning it to its owner", exception);
                    leftover = output;
                }
            }
            if (!leftover.isEmpty()) {
                this.giveBack(leftover);
            }
            remaining -= count;
        }
    }

    private void deliverToHand(ItemStack output) {
        Inventory inventory = this.player.getInventory();
        if (!this.deliveredToHand) {
            int slot = inventory.findSlotMatchingItem(output);
            if (slot < 0) {
                slot = inventory.getFreeSlot();
                if (slot < 0) return;
                inventory.setItem(slot, output.split(output.getMaxStackSize()));
            }
            if (Inventory.isHotbarSlot(slot)) {
                inventory.setSelectedSlot(slot);
            } else {
                inventory.pickSlot(slot);
                this.player.connection.send(new ClientboundContainerSetSlotPacket(-2, 0, slot, inventory.getItem(slot)));
            }
            this.player.connection.send(new ClientboundSetHeldSlotPacket(inventory.getSelectedSlot()));
            this.deliveredToHand = true;
        }
        ItemStack held = inventory.getSelectedItem();
        if (ItemStack.isSameItemSameComponents(held, output)) {
            held.grow(output.split(held.getMaxStackSize() - held.getCount()).getCount());
        }
        inventory.setChanged();
        this.player.connection.send(new ClientboundContainerSetSlotPacket(-2, 0, inventory.getSelectedSlot(), held));
    }

    private void giveBack(ItemStack stack) {
        this.player.getInventory().add(stack);
        if (!stack.isEmpty()) {
            this.player.drop(stack, false, net.minecraft.util.Prediction.SERVER_ONLY);
        }
    }
}
