package dev.lanhuo.anvilautotree.client;

import com.mojang.datafixers.util.Either;
import dev.dubhe.anvilcraft.init.item.ModComponents;
import dev.dubhe.anvilcraft.item.BuildingRodItem;
import dev.dubhe.anvilcraft.item.TerminalItem;
import dev.lanhuo.anvilautotree.api.CrateSources;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

/** Client-only. Keep the opener with its menu while the user visits a recipe viewer. */
public final class CraftTreeIcons {
    record Opener(ItemStack icon, ResourceLocation variant, int tint) {}
    private static final Map<AbstractContainerMenu, Opener> OPENERS = new WeakHashMap<>();
    private CraftTreeIcons() {}

    /** Virtual menus can supply their own display stack, including model and color components. */
    public static void bind(AbstractContainerMenu menu, ItemStack stack) {
        if (stack.isEmpty()) OPENERS.remove(menu);
        else OPENERS.put(menu, new Opener(stack.copyWithCount(1), null, -1));
    }

    static CrateSkin skin(AbstractContainerMenu menu, ItemStack icon) {
        var opener = OPENERS.get(menu);
        return opener == null ? CrateSkin.find(icon, null, -1)
            : CrateSkin.find(icon, opener.variant(), opener.tint());
    }

    static void capture(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> container)
                || OPENERS.containsKey(container.getMenu())) return;
        for (Class<?> type = screen.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals("dev.anvilcraft.plasticraft.client.gui.screen.PlasticCrateScreen")) {
                var opener = PlasticCrateThemes.read(screen, type);
                if (opener != null) OPENERS.put(container.getMenu(), opener);
                return;
            }
        }
    }

    static ItemStack resolve(AbstractContainerMenu menu, Either<BlockPos, UUID> source, Player player, boolean rod) {
        if (rod) return BuildingRodItem.heldRod(player).copyWithCount(1);
        if (source.right().isPresent()) return terminal(player, source.right().get());
        var supplied = OPENERS.get(menu);
        if (supplied != null && !supplied.icon().isEmpty()) return supplied.icon();
        var pos = source.left().orElseThrow();
        var level = player.level();
        if (CrateSources.provider(pos) != null || !level.isInWorldBounds(pos) || !level.hasChunkAt(pos))
            return ItemStack.EMPTY;
        var state = level.getBlockState(pos);
        if (state.isAir()) return ItemStack.EMPTY;
        var hit = new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(pos),
            net.minecraft.core.Direction.UP, pos, false);
        var picked = state.getCloneItemStack(hit, level, pos, player);
        return picked.isEmpty() ? state.getBlock().asItem().getDefaultInstance() : picked.copyWithCount(1);
    }

    static ItemStack terminal(Player player, UUID id) {
        if (id == null) return ItemStack.EMPTY;
        for (var stack : TerminalItem.getAll(player)) {
            var binding = stack.get(ModComponents.TERMINAL_BINDING);
            if (binding != null && binding.id().filter(id::equals).isPresent()) return stack.copyWithCount(1);
            if (stack.getItem() instanceof dev.dubhe.anvilcraft.item.LocalTerminalItem
                    && id.equals(terminalId("local_terminal", player))) return stack.copyWithCount(1);
            if (stack.getItem() instanceof dev.dubhe.anvilcraft.item.ShulkerTerminalItem
                    && id.equals(terminalId("shulker_terminal", player))) return stack.copyWithCount(1);
        }
        return ItemStack.EMPTY;
    }

    // 1.21.1 StorageServerStub identifies personal terminals by their kind and owner.
    private static UUID terminalId(String kind, Player player) {
        return UUID.nameUUIDFromBytes(("anvilcraft:" + kind + ":" + player.getUUID())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
