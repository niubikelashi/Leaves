package org.leavesmc.leaves.bot;

import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.util.Util;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.util.StringUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.leavesmc.leaves.command.LeavesSuggestionBuilder;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.subcommands.BotActionCommand;
import org.leavesmc.leaves.bot.subcommands.BotConfigCommand;
import org.leavesmc.leaves.bot.subcommands.BotCreateCommand;
import org.leavesmc.leaves.bot.subcommands.BotListCommand;
import org.leavesmc.leaves.bot.subcommands.BotLoadCommand;
import org.leavesmc.leaves.bot.subcommands.BotRemoveCommand;
import org.leavesmc.leaves.bot.subcommands.BotSaveCommand;
import org.leavesmc.leaves.command.LeavesRootCommand;
import org.leavesmc.leaves.command.LeavesSubcommand;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class BotCommand extends LeavesRootCommand {

    // subcommand label -> subcommand
    private static final Map<String, LeavesSubcommand> SUBCOMMANDS = Util.make(() -> {
        final Map<Set<String>, LeavesSubcommand> commands = new HashMap<>();
        commands.put(Set.of("create"), new BotCreateCommand());
        commands.put(Set.of("remove"), new BotRemoveCommand());
        commands.put(Set.of("action"), new BotActionCommand());
        commands.put(Set.of("config"), new BotConfigCommand());
        commands.put(Set.of("save"), new BotSaveCommand());
        commands.put(Set.of("load"), new BotLoadCommand());
        commands.put(Set.of("list"), new BotListCommand());

        return commands.entrySet().stream()
            .flatMap(entry -> entry.getKey().stream().map(s -> Map.entry(s, entry.getValue())))
            .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    });

    public BotCommand() {
        super("bot", "FakePlayer Command", "bukkit.command.bot", SUBCOMMANDS);
    }

    @Override
    public @NotNull List<String> tabComplete(@NotNull CommandSender sender, @NotNull String alias, String @NotNull [] args) {
        return tabComplete(sender, alias, args, null);
    }

    @Override
    public @NotNull List<String> tabComplete(@NotNull CommandSender sender, @NotNull String alias, String @NotNull [] args, @Nullable Location location) {
        List<String> matches = new ArrayList<>();
        if (!testPermissionSilent(sender)) {
            return matches;
        }
        // Paper's Bukkit wrapper replaces the last argument, not the entire command line.
        String[] tokens = args.length == 0 ? new String[]{""} : args;
        String prefix = tokens[tokens.length - 1];
        LeavesSuggestionBuilder builder = new LeavesSuggestionBuilder(new SuggestionsBuilder(prefix, 0));
        suggest(sender, alias, tokens, location, builder);
        for (Suggestion suggestion : builder.build().join().getList()) {
            if (StringUtil.startsWithIgnoreCase(suggestion.getText(), prefix)) {
                matches.add(suggestion.getText());
            }
        }
        return matches;
    }

    @Override
    public boolean testPermissionSilent(@NotNull CommandSender sender) {
        return isEnabled() && super.testPermissionSilent(sender);
    }

    @Override
    public boolean isEnabled() {
        return LeavesConfig.modify.fakeplayer.enable;
    }
}