package dev.lanhuo.anvilautotree.command;

import dev.lanhuo.anvilautotree.craft.CraftJobManager;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** Player-owned queue controls, with no access to other players' jobs. */
public final class AutoTreeCommands {
    private AutoTreeCommands() {}

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("autotree")
            .then(Commands.literal("status").executes(context -> {
                var player = context.getSource().getPlayerOrException();
                int count = CraftJobManager.size(player);
                context.getSource().sendSuccess(() -> Component.translatable("anvilautotree.command.status", count), false);
                return count;
            }))
            .then(Commands.literal("cancel").executes(context -> {
                var player = context.getSource().getPlayerOrException();
                int count = CraftJobManager.cancel(player);
                context.getSource().sendSuccess(() -> Component.translatable("anvilautotree.command.cancel", count), false);
                return count;
            })));
    }
}
