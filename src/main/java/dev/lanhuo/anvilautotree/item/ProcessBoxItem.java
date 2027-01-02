package dev.lanhuo.anvilautotree.item;

import dev.lanhuo.anvilautotree.AnvilAutoTree;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

import java.util.List;

/** A recipe-path-labelled container produced only by AutoTree packaging. */
public final class ProcessBoxItem extends Item {
    // ItemContainerContents.MAX_SIZE is private in 1.21.1.
    public static final int MAX_SLOTS = 256;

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
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var result = unpack(level, player, hand);
        return new InteractionResultHolder<>(result, player.getItemInHand(hand));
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
        if (contents == null || contents.nonEmptyStream().findAny().isEmpty()) return InteractionResult.PASS;
        if (level.isClientSide()) return InteractionResult.SUCCESS;

        // Replace the hand before filling the inventory. This frees the box slot
        // and keeps useOn's count restoration confined to the detached stack.
        var replacement = held.copy();
        replacement.shrink(1);
        player.setItemInHand(hand, replacement.isEmpty() ? ItemStack.EMPTY : replacement);
        for (ItemStack stored : contents.nonEmptyItemsCopy()) {
            player.getInventory().placeItemBackInInventory(stored, false);
        }
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
        return InteractionResult.CONSUME;
    }
}
