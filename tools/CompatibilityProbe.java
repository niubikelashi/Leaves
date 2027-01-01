import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.*;
import net.minecraft.locale.Language;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.game.ServerboundDebugSubscriptionRequestPacket;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import org.leavesmc.leaves.protocol.core.ProtocolUtils;

public final class CompatibilityProbe extends JavaPlugin {
    private boolean failed;
    private void check(boolean ok, String what) {
        if (!ok) failed = true;
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + what);
    }
    private static final class Link extends BotConnection {
        ClientboundKeepAlivePacket sent;
        Link(EmbeddedChannel pipe) {
            channel = pipe;
            address = new java.net.InetSocketAddress("127.0.0.1", 12345);
        }
        @Override public <T extends net.minecraft.network.PacketListener> void setupInboundProtocol(net.minecraft.network.ProtocolInfo<T> info, T listener) {}
        @Override public void setupOutboundProtocol(net.minecraft.network.ProtocolInfo<?> protocol) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundKeepAlivePacket ping) sent = ping;
        }
    }
    private void online() throws Exception {
        var level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        var profile = new GameProfile(UUID.randomUUID(), "CompatProbe");
        var board = level.getServer().getScoreboard();
        var team = board.addPlayerTeam("compat");
        team.setPlayerPrefix(net.minecraft.network.chat.Component.literal("[A]"));
        board.addPlayerToTeam(profile.name(), team);
        var pipe = new EmbeddedChannel();
        try {
            var player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
            var link = new Link(pipe);
            var cookie = CommonListenerCookie.createInitial(profile, false);
            player.setPos(4, 125, 4);
            level.getServer().getPlayerList().placeNewPlayer(link, player, cookie);
            var api = player.getBukkitEntity();
            var plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
            check(plain.serialize(api.displayName()).equals("[A]CompatProbe"), "initial team");
            board.removePlayerFromTeam(profile.name(), team);
            check(plain.serialize(api.displayName()).equals(profile.name()), "leave team");
            board.addPlayerToTeam(profile.name(), team);
            check(plain.serialize(api.displayName()).equals("[A]CompatProbe"), "join team");
            api.displayName(net.kyori.adventure.text.Component.text("Override"));
            team.setPlayerPrefix(net.minecraft.network.chat.Component.literal("[B]"));
            check(plain.serialize(api.displayName()).equals("Override"), "plugin override");
            api.displayName(null);
            check(plain.serialize(api.displayName()).equals("[B]CompatProbe"), "adventure reset");
            api.setDisplayName("Legacy");
            check(plain.serialize(api.displayName()).equals("Legacy"), "legacy override");
            api.setDisplayName(null);
            check(plain.serialize(api.displayName()).equals("[B]CompatProbe"), "legacy reset");
            board.removePlayersFromTeam(List.of(profile.name()), team);
            check(plain.serialize(api.displayName()).equals(profile.name()), "bulk leave");
            board.addPlayersToTeam(List.of(profile.name()), team);
            check(api.getDisplayName().contains("[B]"), "bulk join legacy");
            team.setPlayerPrefix(net.minecraft.network.chat.Component.literal("[C]"));
            check(plain.serialize(api.displayName()).equals("[C]CompatProbe"), "prefix refresh");
            LeavesConfig.fix.vanillaDisplayName = false;
            api.displayName(null);
            check(plain.serialize(api.displayName()).equals(profile.name()), "disabled");
            var listener = player.connection;
            cookie.keepAlive().lastKeepAliveTx = System.nanoTime() - 2_000_000_000L;
            var ping = ServerCommonPacketListenerImpl.class.getDeclaredMethod("keepConnectionAlive");
            ping.setAccessible(true);
            ping.invoke(listener);
            check(link.sent != null && cookie.keepAlive().pendingKeepAlives.peek() != null, "Paper ping issued");
            if (link.sent != null) {
                listener.handleKeepAlive(new ServerboundKeepAlivePacket(link.sent.getId()));
                check(cookie.keepAlive().pendingKeepAlives.peek() == null, "Paper reply consumed");
            }
            var buf = ProtocolUtils.decorate(Unpooled.buffer());
            try {
                var registry = level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.DEBUG_SUBSCRIPTION);
                var subscriptions = new ServerboundDebugSubscriptionRequestPacket(new HashSet<>(registry.stream().toList()));
                var codec = ServerboundDebugSubscriptionRequestPacket.STREAM_CODEC;
                codec.encode(buf, subscriptions);
                check(registry.size() > 0 && codec.decode(buf).equals(subscriptions) && !buf.isReadable(), "subscription roundtrip " + registry.size());
            } finally { buf.release(); }
        } finally {
            LeavesConfig.fix.vanillaDisplayName = true;
            board.removePlayerTeam(team);
            var players = level.getServer().getPlayerList();
            var online = players.getPlayer(profile.id());
            if (online != null) players.remove(online);
            pipe.finishAndReleaseAll();
        }
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            var lang = Language.getInstance();
            check(lang.has("block.minecraft.stone"), "English fallback " + args[0]);
            check(lang.getOrDefault("probe.test").equals(args[0].equals("local") ? "local" : "probe.test"), "local cache " + args[0]);
            if (args[0].equals("local")) online();
        } catch (Throwable t) { failed = true; t.printStackTrace(); }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
        return true;
    }
}
