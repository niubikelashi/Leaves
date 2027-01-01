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
        if (input.equals("/bot ")) {
            var tree = MinecraftServer.getServer().getCommands().suggestionBox().buildUsableCommandRoot(player);
            check((tree.getChild("bot") != null) == (wanted.length != 0), "root visible=" + (tree.getChild("bot") != null) + " expected=" + (wanted.length != 0));
        }
        reader.skip();
        var dispatcher = MinecraftServer.getServer().getCommands().upstreamDispatcher;
        var parse = dispatcher.parse(reader, player.createCommandSourceStack());
        var suggestions = dispatcher.getCompletionSuggestions(parse).join().getList().stream().map(s -> s.getText()).toList();
        var bukkit = Bukkit.getCommandMap().tabComplete(sender, input.substring(1));
        if (bukkit == null) bukkit = List.of();
        if (input.equals(LOOK)) {
            var other = Bukkit.getPlayerExact("ReloadViewer");
            check(other != null && suggestions.contains("ReloadViewer") == sender.canSee(other)
                && bukkit.contains("ReloadViewer") == sender.canSee(other), "look visibility dispatcher=" + suggestions + " bukkit=" + bukkit);
        }
        String context = "enabled=" + LeavesConfig.modify.fakeplayer.enable + " grant=" + sender.hasPermission("bukkit.command.bot") + " '" + input + "' ";
        check(wanted.length == 0 ? suggestions.isEmpty() : suggestions.containsAll(List.of(wanted)), context + "dispatcher=" + suggestions);
        check(wanted.length == 0 ? bukkit.isEmpty() : bukkit.containsAll(List.of(wanted)), context + "bukkit=" + bukkit);
    }
    private volatile ClientboundCommandsPacket tree;
    private final Map<Integer, ClientboundCommandSuggestionsPacket> responses = new ConcurrentHashMap<>();
    private static final String[] ACTIONS = {"attack", "break", "drop", "fish", "jump", "look", "rotation", "sneak", "swim", "use_auto", "use", "use_offhand", "use_on", "use_on_offhand", "use_to", "use_to_offhand"};
    private boolean advertised(ClientboundCommandsPacket commands) {
        var root = commands.getRoot(new ClientboundCommandsPacket.NodeBuilder<Object>() {
            public ArgumentBuilder<Object, ?> createLiteral(String id) { return LiteralArgumentBuilder.literal(id); }
            public ArgumentBuilder<Object, ?> createArgument(String id, ArgumentType<?> type, CustomSuggestion custom) {
                var arg = RequiredArgumentBuilder.<Object, Object>argument(id, (ArgumentType<Object>) type);
                if (custom != null) arg.suggests((context, builder) -> builder.buildFuture());
                return arg;
            }
            public ArgumentBuilder<Object, ?> configure(ArgumentBuilder<Object, ?> arg, boolean executable, boolean restricted) { return arg; }
        });
        var bot = root.getChild("bot");
        if (bot != null) check(bot.getChildren().stream().anyMatch(n -> n instanceof com.mojang.brigadier.tree.ArgumentCommandNode<?,?> a && a.getCustomSuggestions() != null), "client tree bot has suggestion provider");
        return bot != null;
    }
    private volatile ClientboundCommandsPacket viewerTree;
    private static final String LOOK = "/bot action Probe start look ";
    private void packets(ServerPlayer player, ServerPlayer target, Runnable next) throws Exception {
        var field = ServerGamePacketListenerImpl.class.getDeclaredField("commandSuggestionsProvider");
        field.setAccessible(true);
        var provider = (ServerCommandSuggestionsProvider)field.get(player.connection);
        var requests = List.of("/bot ", "/bot action Probe start ", "/bot action Probe start br", LOOK, LOOK);
        viewerTree = null;
        MinecraftServer.getServer().getCommands().sendCommands(player);
        new org.bukkit.scheduler.BukkitRunnable() {
            int remaining = 80, index;
            boolean sent;
            @Override public void run() {
                try {
                    if (--remaining == 0) throw new AssertionError("no tree or suggestion response at " + index);
                    if (viewerTree == null) return;
                    if (!sent && index == 0) {
                        check(advertised(viewerTree), "authorized bot tree");
                    }
                    // The synthetic connection is not ticked by the network manager.
                    provider.tick();
                    var input = requests.get(index);
                    if (!sent) {
                        if (index >= 3) {
                            var viewer = player.getBukkitEntity();
                            var other = target.getBukkitEntity();
                            if (index == 3) viewer.hidePlayer(BotTabProbe.this, other);
                            else viewer.showPlayer(BotTabProbe.this, other);
                            check(!viewer.isOp() && viewer.hasPermission("bukkit.command.bot") && viewer.canSee(other) == (index == 4), "look visibility phase=" + index);
                            suggest(player, LOOK, "Probe", new java.text.DecimalFormat("0.0").format(viewer.getX()));
                        }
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
                            case 2 -> returned.equals(List.of("break"));
                            default -> returned.contains("Probe") && returned.contains("ReloadViewer") == (index == 4)
                                && returned.contains(new java.text.DecimalFormat("0.0").format(player.getX()));
                        }, "packet '" + input + "'=" + returned + " range=" + response.start() + ":" + response.length());
                    sent = false;
                    if (++index < requests.size()) return;
                    cancel();
                    next.run();
                    return;
                } catch (Throwable e) {
                    e.printStackTrace();
                    failed = true;
                }
                cancel();
                getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
            }
        }.runTaskTimer(this, 1L, 1L);
    }
    private void joinTarget(ServerPlayer viewer) throws Exception {
        var server = MinecraftServer.getServer();
        var profile = new GameProfile(UUID.randomUUID(), "ReloadViewer");
        var player = new ServerPlayer(server, server.overworld(), profile, ClientInformation.createDefault());
        var pipe = new io.netty.channel.embedded.EmbeddedChannel();
        var link = new BotConnection() {
            { channel = pipe; address = new java.net.InetSocketAddress("127.0.0.1", 12345); }
            @Override public <T extends net.minecraft.network.PacketListener> void setupInboundProtocol(net.minecraft.network.ProtocolInfo<T> info, T listener) {}
            @Override public void setupOutboundProtocol(net.minecraft.network.ProtocolInfo<?> protocol) {}
            @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
                if (packet instanceof ClientboundCommandsPacket commands) tree = commands;
            }
        };
        tree = null;
        player.getBukkitEntity().addAttachment(this, "bukkit.command.bot", true);
        server.getPlayerList().placeNewPlayer(link, player, CommonListenerCookie.createInitial(profile, false));
        packets(viewer, player, () -> onlineReload(player, pipe));
    }
    private void onlineReload(ServerPlayer player, io.netty.channel.embedded.EmbeddedChannel pipe) {
        var server = MinecraftServer.getServer();
        new org.bukkit.scheduler.BukkitRunnable() {
            int phase, remaining = 40;
            boolean rapid;
            @Override public void run() {
                try {
                    if (tree == null && --remaining > 0) return;
                    if (!rapid) {
                        check(tree != null && advertised(tree), "initial authorized join");
                        rapid = true;
                        var setting = org.leavesmc.leaves.config.GlobalConfigManager.getVerifiedConfig("modify.fakeplayer.enable");
                        tree = null;
                        setting.set("false");
                        setting.set("true");
                        try {
                            setting.set("bad-value");
                            check(false, "invalid setting accepted");
                        } catch (IllegalArgumentException expected) {
                            check(LeavesConfig.modify.fakeplayer.enable, "invalid setting kept enabled");
                        }
                        remaining = 45;
                        return;
                    }
                    if (phase == 0 && remaining > 40) { remaining--; return; }
                    if (phase == 1 && remaining > 30) { remaining--; return; }
                    if (phase == 1) {
                        check(Bukkit.getBotManager().getBot("Probe") == null, "set(false) removed existing bot");
                        check(Bukkit.getWorlds().getFirst().getBlockAt(512,71,514).getType() == org.bukkit.Material.SLIME_BLOCK, "disabled bot action stopped");
                    }
                    check(tree != null && advertised(tree) == (phase % 2 == 0), "online tree phase=" + phase + " received=" + (tree != null));
                    if (phase < 4) {
                        tree = null;
                        remaining = 40;
                        if (phase == 0) {
                            Bukkit.getWorlds().getFirst().getBlockAt(512,71,514).setType(org.bukkit.Material.SLIME_BLOCK);
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bot action Probe start break 5 1 1");
                            var live = Bukkit.getBotManager().getBot("Probe");
                            check(live != null && live.getActionSize() == 1, "quick toggle retained active bot");
                        }
                        boolean enable = ++phase % 2 == 0;
                        if (phase > 2) {
                            var file = new java.io.File("leaves.yml");
                            var config = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
                            config.set("settings.modify.fakeplayer.enable", enable);
                            config.save(file);
                            LeavesConfig.reload();
                        } else {
                            org.leavesmc.leaves.config.GlobalConfigManager.getVerifiedConfig("modify.fakeplayer.enable").set(String.valueOf(enable));
                        }
                        check(LeavesConfig.modify.fakeplayer.enable == enable, "reload phase=" + phase);
                        return;
                    }
                    suggest(player, "/bot ", "create", "remove", "action", "list");
                } catch (Throwable e) {
                    e.printStackTrace();
                    failed = true;
                }
                cancel();
                server.getPlayerList().remove(player);
                pipe.finishAndReleaseAll();
                getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
            }
        }.runTaskTimer(this, 1L, 1L);
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Bukkit.getWorlds().getFirst().getBlockAt(512,69,512).setType(org.bukkit.Material.STONE);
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
                        if (packet instanceof ClientboundCommandsPacket commands) viewerTree = commands;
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
                joinTarget(player);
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
