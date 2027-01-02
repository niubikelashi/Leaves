import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import org.leavesmc.leaves.event.bytebuf.*;
import org.leavesmc.leaves.protocol.CarpetServerProtocol.CarpetPayload;
import org.leavesmc.leaves.protocol.core.*;

public final class ProtocolProbe extends JavaPlugin implements Listener {
    private final EmbeddedChannel pipe = new EmbeddedChannel();
    private final List<ClientboundCustomPayloadPacket> sent = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();
    private ServerPlayer player;
    private volatile boolean failed;
    private ProbeConnection connection;
    private boolean configuring;
    private int events;
    private String mode;
    private final class ProbeConnection extends BotConnection {
        ProbeConnection() {
            channel = pipe;
            address = new java.net.InetSocketAddress("127.0.0.1", 12345);
        }
        @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {}
        @Override public void setupOutboundProtocol(ProtocolInfo<?> protocol) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundCustomPayloadPacket payload) sent.add(payload);
        }
    }
    private void check(boolean ok, String what) {
        if (!ok) failed = true;
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + what);
    }
    private void finish(Throwable error) {
        if (error != null) { failed = true; error.printStackTrace(); }
        pipe.finishAndReleaseAll();
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
    }
    private void receive(String id, byte[] bytes) {
        var buf = ProtocolUtils.decorate(Unpooled.buffer());
        try {
            buf.writeIdentifier(Identifier.parse(id));
            buf.writeBytes(bytes);
            ServerboundCustomPayloadPacket.STREAM_CODEC.decode(buf).handle(player.connection);
        } finally { buf.release(); }
    }
    private boolean sent(String id) {
        return sent.stream().anyMatch(p -> p.payload() instanceof DiscardedPayload d && d.id().toString().equals(id));
    }
    private void gameplay() {
        LeavesConfig.protocol.appleskin.enable = true;
        LeavesConfig.protocol.appleskin.syncTickInterval = 1;
        LeavesConfig.protocol.leavesCarpetSupport = true;
        var level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        var profile = new GameProfile(UUID.randomUUID(), "ProtocolProbe");
        player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        player.setPos(4, 125, 4);
        pipe.pipeline().addLast("packet_handler", new ChannelDuplexHandler());
        ChannelInitializeListenerHolder.callListeners(pipe);
        var list = level.getServer().getPlayerList();
        connection = new ProbeConnection();
        list.placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
        check(sent("minecraft:register") && sent.stream().anyMatch(p -> p.payload() instanceof CarpetPayload c && c.nbt().contains("69")), "join registration and hello");
        for (String channel : List.of("probe:plugin", "carpet:hello")) {
            Bukkit.getMessenger().registerIncomingPluginChannel(this, channel, (id, who, data) -> messages.add(id + ":" + Arrays.toString(data)));
        }
        receive("probe:plugin", new byte[]{0, 1, -1});
        check(messages.equals(List.of("probe:plugin:[0, 1, -1]")), "ordinary plugin fallback " + messages);
        var nbt = new CompoundTag();
        nbt.putString("420", "probe");
        var buf = ProtocolUtils.decorate(Unpooled.buffer());
        try {
            buf.writeNbt(nbt);
            byte[] hello = io.netty.buffer.ByteBufUtil.getBytes(buf);
            LeavesConfig.protocol.leavesCarpetSupport = false;
            receive("carpet:hello", hello);
            check(messages.contains("carpet:hello:" + Arrays.toString(hello)), "disabled protocol fallback");
            LeavesConfig.protocol.leavesCarpetSupport = true;
            sent.clear();
            receive("carpet:hello", hello);
            check(messages.size() == 2 && sent.stream().anyMatch(p -> p.payload() instanceof CarpetPayload c && c.nbt().contains("Rules")), "typed handler and response");
            buf.clear();
            try {
                ClientboundCustomPayloadPacket.GAMEPLAY_STREAM_CODEC.encode(buf, new ClientboundCustomPayloadPacket(new CarpetPayload(nbt)));
                check(buf.readIdentifier().toString().equals("carpet:hello") && Arrays.equals(hello, io.netty.buffer.ByteBufUtil.getBytes(buf)), "wire output");
            } catch (RuntimeException e) { check(false, "wire output " + e); }
        } finally { buf.release(); }
        for (boolean consume : List.of(true, false)) {
            var input = ProtocolUtils.decorate(Unpooled.buffer());
            var type = Identifier.parse("probe:body");
            input.writeIdentifier(type).writeByte(22);
            var decoded = (org.leavesmc.leaves.protocol.syncmatica.SyncmaticaPayload) LeavesProtocolManager.decode(Identifier.parse("syncmatica:main"), input);
            try {
                if (consume) check(decoded.data().readByte() == 22, "decoded Syncmatica body");
            } finally { input.release(); }
            check(decoded.data().refCnt() == 0, "borrowed payload released consume=" + consume);
            if (decoded.data().refCnt() > 0) decoded.data().release();
        }
        long session = UUID.randomUUID().getMostSignificantBits();
        var first = new FriendlyByteBuf(Unpooled.wrappedBuffer(new byte[]{3, 5}));
        var last = new FriendlyByteBuf(Unpooled.wrappedBuffer(new byte[]{6, 7}));
        try {
            check(org.leavesmc.leaves.protocol.servux.PacketSplitter.receive(session, first) == null, "split body incomplete");
        } finally { first.release(); }
        FriendlyByteBuf assembled;
        try { assembled = org.leavesmc.leaves.protocol.servux.PacketSplitter.receive(session, last); }
        finally { last.release(); }
        try {
            check(Arrays.equals(io.netty.buffer.ByteBufUtil.getBytes(assembled), new byte[]{5, 6, 7}), "session survives release of borrowed parts");
        } finally { assembled.release(); }
        LeavesConfig.protocol.bborProtocol = true;
        receive("bbor:subscribe", new byte[0]);
        sent.clear();
        list.reloadResources();
        check(sent("bbor:structure_list_sync_v1"), "raw receiver and datapack reload");
        receive("minecraft:register", "appleskin:saturation".getBytes(StandardCharsets.US_ASCII));
        check(player.getBukkitEntity().getListeningPluginChannels().contains("appleskin:saturation"), "Paper register");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                check(sent("appleskin:saturation"), "channel registered and ticked");
                Bukkit.getPluginManager().registerEvents(this, this);
                Bukkit.getScheduler().runTaskAsynchronously(this, this::channel);
            } catch (Throwable t) { finish(t); }
        }, 3);
    }
    @EventHandler public void incoming(PacketInEvent e) { event(e); }
    @EventHandler public void outgoing(PacketOutEvent e) { event(e); }
    private void event(PacketEvent e) {
        events++;
        check(e.getAudience().getPlayer() == (configuring ? null : player.getBukkitEntity()) && !Bukkit.isPrimaryThread(), "audience/thread " + e.getPacketType());
        var data = e.getBytebuf();
        data.skipBytes(1);
        if (mode.equals("cancel")) e.setCancelled(true);
        if (mode.equals("edit")) data.writerIndex(data.writerIndex() - 1).writeByte((byte) 9);
    }
    private void channel() {
        try {
            for (String phase : List.of("off", "observe", "edit", "cancel", "off")) {
                mode = phase;
                events = 0;
                LeavesConfig.mics.leavesPacketEvent = !mode.equals("off");
                var data = new DiscardedPayload(Identifier.parse("probe:plugin"), new byte[]{1, 2});
                pipe.writeInbound(new ServerboundCustomPayloadPacket(data));
                var future = pipe.writeAndFlush(new ClientboundCustomPayloadPacket(data));
                // EmbeddedChannel reports the caller as an event-loop thread, so Future.await can
                // reject a blocking wait. Observe completion on this async probe worker only.
                boolean pending = !future.isDone();
                long start = System.nanoTime();
                while (!future.isDone() && System.nanoTime() - start < 1_000_000_000L) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    pipe.runPendingTasks();
                    if (!future.isDone()) java.util.concurrent.locks.LockSupport.parkNanos(100_000L);
                }
                if (!future.isSuccess()) {
                    throw new IllegalStateException("duplex " + mode + " write=" + future + " queues="
                        + pipe.inboundMessages().size() + "/" + pipe.outboundMessages().size(), future.cause());
                }
                if (pending) getLogger().info("duplex completion " + mode + " ns=" + (System.nanoTime() - start) + " result=" + future);
                ServerboundCustomPayloadPacket in = pipe.readInbound();
                ClientboundCustomPayloadPacket out = pipe.readOutbound();
                byte[] expected = new byte[]{1, (byte)(mode.equals("edit") ? 9 : 2)};
                boolean ok = mode.equals("cancel") ? in == null && out == null : in != null && out != null &&
                    Arrays.equals(((DiscardedPayload) in.payload()).data(), expected) && Arrays.equals(((DiscardedPayload) out.payload()).data(), expected);
                check(ok && future.isSuccess() && events == (mode.equals("off") ? 0 : 2), "duplex " + mode + " events=" + events
                    + " in=" + (in == null ? "null" : Arrays.toString(((DiscardedPayload) in.payload()).data()))
                    + " out=" + (out == null ? "null" : Arrays.toString(((DiscardedPayload) out.payload()).data()))
                    + " future=" + future + " queues=" + pipe.inboundMessages().size() + "/" + pipe.outboundMessages().size());
            }
            mode = "observe";
            LeavesConfig.mics.leavesPacketEvent = true;
            var body = new FriendlyByteBuf(Unpooled.wrappedBuffer(new byte[]{11, 12}));
            var wire = ProtocolUtils.decorate(Unpooled.buffer());
            try {
                var id = Identifier.parse("probe:body");
                var payload = new org.leavesmc.leaves.protocol.syncmatica.SyncmaticaPayload(id, body);
                pipe.writeOutbound(new ClientboundCustomPayloadPacket(payload));
                ClientboundCustomPayloadPacket forwarded = pipe.readOutbound();
                ClientboundCustomPayloadPacket.GAMEPLAY_STREAM_CODEC.encode(wire, forwarded);
                check(wire.readIdentifier().getPath().equals("main") && wire.readIdentifier().equals(id)
                    && Arrays.equals(io.netty.buffer.ByteBufUtil.getBytes(wire), new byte[]{11, 12}) && body.readerIndex() == 0,
                    "observing typed payload preserves subsequent wire data");
            } finally {
                body.release();
                wire.release();
                LeavesConfig.mics.leavesPacketEvent = false;
            }
            Bukkit.getScheduler().runTask(this, () -> {
                try {
                    var list = player.level().getServer().getPlayerList();
                    LeavesConfig.protocol.bborProtocol = false;
                    player.connection.switchToConfig();
                    LeavesConfig.protocol.bborProtocol = true;
                    sent.clear();
                    list.reloadResources();
                    check(!sent("bbor:structure_list_sync_v1"), "leave clears raw subscription");
                    configuring = true;
                    Bukkit.getScheduler().runTaskAsynchronously(this, this::stage);
                } catch (Throwable t) { finish(t); }
            });
        } catch (Throwable t) { Bukkit.getScheduler().runTask(this, () -> finish(t)); }
    }
    private void stage() {
        try {
            mode = "edit";
            events = 0;
            LeavesConfig.mics.leavesPacketEvent = true;
            var data = new DiscardedPayload(Identifier.parse("probe:plugin"), new byte[]{1, 2});
            pipe.writeInbound(new ServerboundCustomPayloadPacket(data));
            pipe.writeOutbound(new ClientboundCustomPayloadPacket(data));
            ServerboundCustomPayloadPacket in = pipe.readInbound();
            ClientboundCustomPayloadPacket out = pipe.readOutbound();
            check(events == 2 && ((DiscardedPayload)in.payload()).data()[1] == 9 && ((DiscardedPayload)out.payload()).data()[1] == 9, "duplex reconfiguration=" + configuring);
        } catch (Throwable t) { Bukkit.getScheduler().runTask(this, () -> finish(t)); return; }
        finally { LeavesConfig.mics.leavesPacketEvent = false; }
        Bukkit.getScheduler().runTask(this, () -> {
            try {
                var level = player.level();
                var list = level.getServer().getPlayerList();
                if (!configuring) { list.remove(player); finish(null); return; }
                configuring = false;
                var profile = player.getGameProfile();
                player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
                list.placeNewPlayer(connection, player, CommonListenerCookie.createInitial(profile, false));
                Bukkit.getScheduler().runTaskAsynchronously(this, this::stage);
            } catch (Throwable t) { finish(t); }
        });
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try { gameplay(); } catch (Throwable t) { finish(t); }
        return true;
    }
}
