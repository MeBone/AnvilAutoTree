package dev.lanhuo.anvilautotree.item;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import java.util.List;

/** A recipe-path-labelled container produced only by AutoTree packaging. */
public final class ProcessBoxItem extends Item {
    public ProcessBoxItem(Properties properties) {
        super(properties);
    }

    public static ItemStack create(Component path, List<ItemStack> contents) {
        ItemStack box = AnvilAutoTree.PROCESS_BOX.get().getDefaultInstance();
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(contents));
        box.set(DataComponents.CUSTOM_NAME,
            Component.translatable("anvilautotree.item.process_box.named", path));
        return box;
    }

    public static ItemStack create(String path, List<ItemStack> contents) {
        return create(Component.literal(path), contents);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        return unpack(level, player, hand);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        Player player = context.getPlayer();
        return player == null ? InteractionResult.PASS : unpack(context.getLevel(), player, context.getHand());
    }

    private InteractionResult unpack(Level level, Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        if (!held.is(this)) return InteractionResult.PASS;
        var contents = held.get(DataComponents.CONTAINER);
        if (contents == null || contents.nonEmptyItemCopyStream().findAny().isEmpty()) return InteractionResult.PASS;
        if (level.isClientSide()) return InteractionResult.SUCCESS;

        var items = contents.nonEmptyItemCopyStream().toList();
        // Work with a replacement stack. ItemStack.use/useOn snapshots the
        // held stack before invoking the item. Returning the transformed stack
        // prevents that snapshot from restoring the consumed box after a
        // client-predicted right click, including Shift+right click on a block.
        var replacement = held.copy();
        replacement.shrink(1);
        for (ItemStack stored : items) {
            if (stored.isEmpty()) continue;
            // The generic add() path may delete the remainder for a creative
            // player. Use the same slot-by-slot return path as a crafting menu.
            player.getInventory().placeItemBackInInventory(stored, false, net.minecraft.util.Prediction.SERVER_ONLY);
        }
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        return InteractionResult.SUCCESS.heldItemTransformedTo(replacement);
    }
}
