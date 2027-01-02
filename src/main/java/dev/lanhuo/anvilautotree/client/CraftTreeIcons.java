package dev.lanhuo.anvilautotree.client;

import com.mojang.datafixers.util.Either;
import dev.dubhe.anvilcraft.api.TerminalSessions;
import dev.dubhe.anvilcraft.init.item.ModComponents;
import dev.dubhe.anvilcraft.item.BuildingRodItem;
import dev.dubhe.anvilcraft.item.TerminalItem;
import dev.lanhuo.anvilautotree.api.CrateSources;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;

/** Client-only. Keep the opener with its menu while the user visits a recipe viewer. */
public final class CraftTreeIcons {
    private record Opener(ItemStack icon, Identifier variant, int tint) {}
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
                var opener = plasticCrate(screen, type);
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
        if (CrateSources.provider(pos) != null || !level.isInWorldBounds(pos) || !level.isLoaded(pos))
            return ItemStack.EMPTY;
        var state = level.getBlockState(pos);
        if (state.isAir()) return ItemStack.EMPTY;
        var picked = state.getCloneItemStack(level, pos, false);
        return picked.isEmpty() ? state.getBlock().asItem().getDefaultInstance() : picked.copyWithCount(1);
    }

    static ItemStack terminal(Player player, UUID id) {
        if (id == null) return ItemStack.EMPTY;
        for (var stack : TerminalItem.getAll(player)) {
            var binding = stack.get(ModComponents.TERMINAL_BINDING);
            if (binding != null && binding.id().filter(id::equals).isPresent()) return stack.copyWithCount(1);
            if (stack.getItem() instanceof dev.dubhe.anvilcraft.item.LocalTerminalItem
                    && id.equals(TerminalSessions.localTerminalId(player.getUUID()))) return stack.copyWithCount(1);
            if (stack.getItem() instanceof dev.dubhe.anvilcraft.item.ShulkerTerminalItem
                    && id.equals(TerminalSessions.shulkerTerminalId(player.getUUID()))) return stack.copyWithCount(1);
        }
        return ItemStack.EMPTY;
    }

    // Plasticraft uses opaque session keys even for placed crates. Its client already
    // knows the material and dye. Let its own factory supply the molded model.
    private static Opener plasticCrate(Screen screen, Class<?> type) {
        try {
            var material = type.getDeclaredField("material");
            var dye = type.getDeclaredField("dye");
            material.setAccessible(true);
            dye.setAccessible(true);
            var products = Class.forName("dev.anvilcraft.plasticraft.molding.type.MoldingProductTypes");
            var id = products.getField("CRATE_ID");
            var factory = Class.forName("dev.anvilcraft.plasticraft.item.MoldedPlasticDemoItemStacks");
            Object result = dye.get(screen) == null
                ? factory.getMethod("product", material.getType(), id.getType()).invoke(null, material.get(screen), id.get(null))
                : factory.getMethod("product", material.getType(), id.getType(), dye.getType())
                    .invoke(null, material.get(screen), id.get(null), dye.get(screen));
            ItemStack stack = result instanceof Optional<?> value && value.orElse(null) instanceof ItemStack icon
                ? icon : ItemStack.EMPTY;
            try {
                Class<?> palette = Class.forName("dev.anvilcraft.plasticraft.client.renderer.PlasticPaletteTintManager");
                int tint = (Integer) palette.getMethod("tint", material.getType(), dye.getType())
                    .invoke(palette.getField("INSTANCE").get(null), material.get(screen), dye.get(screen));
                String key = ((Enum<?>) material.get(screen)).name().toLowerCase(java.util.Locale.ROOT);
                return new Opener(stack, Identifier.fromNamespaceAndPath("anvilcraftplasticraft", key), tint);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
                return new Opener(stack, null, -1);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // Older builds can still use the normal crate icon.
        }
        return null;
    }
}
