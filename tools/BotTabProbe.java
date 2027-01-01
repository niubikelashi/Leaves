import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.StringReader;
import io.netty.channel.ChannelFutureListener;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.*;
import net.minecraft.commands.suggestions.CustomSuggestion;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.network.ServerCommandSuggestionsProvider;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

public class BotTabProbe extends JavaPlugin {
    private boolean failed;
    private void check(boolean ok, String description) {
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + description);
        failed |= !ok;
    }
    private void suggest(ServerPlayer player, String input, String... wanted) {
        var sender = player.getBukkitEntity();
        var reader = new StringReader(input);
        reader.skip();
        var dispatcher = MinecraftServer.getServer().getCommands().upstreamDispatcher;
        var parse = dispatcher.parse(reader, player.createCommandSourceStack());
        var suggestions = dispatcher.getCompletionSuggestions(parse).join().getList().stream().map(s -> s.getText()).toList();
        var bukkit = Bukkit.getCommandMap().tabComplete(sender, input.substring(1));
        if (bukkit == null) bukkit = List.of();
        String context = "enabled=" + LeavesConfig.modify.fakeplayer.enable + " grant=" + sender.hasPermission("bukkit.command.bot") + " '" + input + "' ";
        check(wanted.length == 0 ? suggestions.isEmpty() : suggestions.containsAll(List.of(wanted)), context + "dispatcher=" + suggestions);
        check(wanted.length == 0 ? bukkit.isEmpty() : bukkit.containsAll(List.of(wanted)), context + "bukkit=" + bukkit);
    }
    private volatile ClientboundCommandsPacket tree;
    private final Map<Integer, ClientboundCommandSuggestionsPacket> responses = new ConcurrentHashMap<>();
    private static final String[] ACTIONS = {"attack", "break", "drop", "fish", "jump", "look", "rotation", "sneak", "swim", "use_auto", "use", "use_offhand", "use_on", "use_on_offhand", "use_to", "use_to_offhand"};
    private void packets(ServerPlayer player) throws Exception {
        var field = ServerGamePacketListenerImpl.class.getDeclaredField("commandSuggestionsProvider");
        field.setAccessible(true);
        var provider = (ServerCommandSuggestionsProvider)field.get(player.connection);
        var requests = List.of("/bot ", "/bot action Probe start ", "/bot action Probe start br");
        tree = null;
        MinecraftServer.getServer().getCommands().sendCommands(player);
        new org.bukkit.scheduler.BukkitRunnable() {
            int remaining = 80, index;
            boolean sent;
            @Override public void run() {
                try {
                    if (--remaining == 0) throw new AssertionError("no tree or suggestion response at " + index);
                    if (tree == null) return;
                    if (!sent && index == 0) {
                        var root = tree.getRoot(new ClientboundCommandsPacket.NodeBuilder<Object>() {
                            public ArgumentBuilder<Object, ?> createLiteral(String id) { return LiteralArgumentBuilder.literal(id); }
                            public ArgumentBuilder<Object, ?> createArgument(String id, ArgumentType<?> type, CustomSuggestion custom) {
                                var arg = RequiredArgumentBuilder.<Object, Object>argument(id, (ArgumentType<Object>) type);
                                if (custom != null) arg.suggests((context, builder) -> builder.buildFuture());
                                return arg;
                            }
                            public ArgumentBuilder<Object, ?> configure(ArgumentBuilder<Object, ?> arg, boolean executable, boolean restricted) { return arg; }
                        });
                        var bot = root.getChild("bot");
                        check(bot != null && bot.getChildren().stream().anyMatch(n -> n instanceof com.mojang.brigadier.tree.ArgumentCommandNode<?,?> a && a.getCustomSuggestions() != null), "client tree bot has suggestion provider");
                    }
                    // The synthetic connection is not ticked by the network manager.
                    provider.tick();
                    var input = requests.get(index);
                    if (!sent) {
                        sent = true;
                        player.connection.handleCustomCommandSuggestions(new ServerboundCommandSuggestionPacket(index, input));
                        return;
                    }
                    var response = responses.remove(index);
                    if (response == null) return;
                    var returned = response.suggestions().stream().map(e -> e.text()).toList();
                    check(response.start() == input.lastIndexOf(' ') + 1 && response.length() == input.length() - response.start()
                        && switch (index) {
                            case 0 -> returned.containsAll(List.of("create", "remove", "action", "list"));
                            case 1 -> returned.containsAll(List.of(ACTIONS));
                            default -> returned.equals(List.of("break"));
                        }, "packet '" + input + "'=" + returned + " range=" + response.start() + ":" + response.length());
                    sent = false;
                    if (++index < requests.size()) return;
                } catch (Throwable e) {
                    e.printStackTrace();
                    failed = true;
                }
                cancel();
                getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
            }
        }.runTaskTimer(this, 1L, 1L);
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Bukkit.dispatchCommand(sender, "bot create Probe Probe world 512.5 70 512.5");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            var config = LeavesConfig.modify.fakeplayer;
            boolean enabled = config.enable;
            try {
                check(Bukkit.getBotManager().getBot("Probe") != null, "live bot");
                var server = MinecraftServer.getServer();
                var profile = new GameProfile(UUID.randomUUID(), "TabViewer");
                var player = new ServerPlayer(server, server.overworld(), profile, ClientInformation.createDefault());
                player.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), player, CommonListenerCookie.createInitial(profile, false)) {
                    @Override public void send(Packet<?> packet, ChannelFutureListener listener) {
                        if (packet instanceof ClientboundCommandsPacket commands) tree = commands;
                        if (packet instanceof ClientboundCommandSuggestionsPacket result) responses.put(result.id(), result);
                    }
                };
                var viewer = player.getBukkitEntity();
                check(!viewer.isOp() && !viewer.hasPermission("bukkit.command.bot"), "non-op");
                suggest(player, "/bot ");
                suggest(player, "/bot action ");
                viewer.addAttachment(this, "bukkit.command.bot", true);
                suggest(player, "/bot ", "create", "remove", "action", "list");
                suggest(player, "/bot cr", "create");
                suggest(player, "/bot remove Pr", "Probe");
                suggest(player, "/bot action ", "Probe");
                suggest(player, "/bot action Probe ", "start", "list", "stop");
                suggest(player, "/bot action Probe start ", ACTIONS);
                suggest(player, "/bot action Probe stop ", "all");
                suggest(player, "/bot action Probe start break ", "0");
                suggest(player, "/bot action Probe start break 0 ", "20");
                suggest(player, "/bot action Probe start break 0 20 ", "1", "-1");
                suggest(player, "/bot action Probe start br", "break");
                suggest(player, "/leaves:bot cr", "create");
                config.enable = false;
                suggest(player, "/bot ");
                suggest(player, "/bot action ");
                config.enable = enabled;
                packets(player);
            } catch (Throwable e) {
                e.printStackTrace();
                getLogger().info("PROBE_FINISH FAIL");
            } finally {
                config.enable = enabled;
            }
        }, 100L);
        return true;
    }
}
