package org.leavesmc.leaves.command.leaves.subcommands;

import net.minecraft.server.MinecraftServer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.jetbrains.annotations.NotNull;
import org.leavesmc.leaves.command.CommandContext;
import org.leavesmc.leaves.command.LiteralNode;
import org.leavesmc.leaves.command.leaves.LeavesSubcommand;
import org.leavesmc.leaves.util.LeavesUpdateHelper;

import static net.kyori.adventure.text.Component.text;

public class UpdateCommand extends LeavesSubcommand {
    public UpdateCommand() {
        super("update");
        children(CheckNode::new);
    }

    @Override
    protected boolean hasPermission(CommandSender sender) {
        return sender instanceof ConsoleCommandSender || super.hasPermission(sender);
    }

    private boolean request(CommandSender sender, boolean checkOnly) {
        if (!hasPermission(sender)) return false;
        var server = MinecraftServer.getServer();
        LeavesUpdateHelper.request(checkOnly, message -> server.execute(() -> sender.sendMessage(text(message))));
        return true;
    }

    @Override
    protected boolean execute(@NotNull CommandContext context) {
        return request(context.getSender(), false);
    }

    private class CheckNode extends LiteralNode {
        private CheckNode() {
            super("check");
        }

        @Override
        protected boolean execute(@NotNull CommandContext context) {
            return request(context.getSender(), true);
        }
    }
}
