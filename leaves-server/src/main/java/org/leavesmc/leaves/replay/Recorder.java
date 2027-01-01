package org.leavesmc.leaves.replay;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.Connection;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.configuration.*;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.game.*;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.tags.TagNetworkSerialization;
import net.minecraft.world.clock.ClockNetworkState;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.flag.FeatureFlags;
import org.leavesmc.leaves.LeavesLogger;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

final class Recorder extends Connection {
    private final RecorderOption options;
    private final ReplayFile file;
    private ProtocolInfo<?> protocol = LoginProtocols.CLIENTBOUND;
    private final ArrayDeque<Packet<?>> pending = new ArrayDeque<>();
    private ServerPhotographer viewer;
    private long epoch;
    private long pausedAt;
    private boolean paused;
    private boolean closed;
    private volatile boolean failed;

    Recorder(RecorderOption options) throws IOException {
        super(PacketFlow.SERVERBOUND);
        this.options = options;
        this.file = new ReplayFile();
    }

    void start(ServerPhotographer camera) {
        viewer = camera;
        MinecraftServer server = MinecraftServer.getServer();
        write(new ClientboundLoginFinishedPacket(camera.getGameProfile(), UUID.randomUUID(), (byte) 0));
        protocol = ConfigurationProtocols.CLIENTBOUND;
        write(new ClientboundUpdateEnabledFeaturesPacket(FeatureFlags.REGISTRY.toNames(server.getWorldData().enabledFeatures())));
        var layers = server.registries();
        var ops = layers.compositeAccess().createSerializationContext(NbtOps.INSTANCE);
        // Send complete registry entries: there is no client to negotiate known packs.
        RegistrySynchronization.packRegistries(ops, layers.getAccessFrom(RegistryLayer.WORLD), Set.of(),
            (key, entries) -> write(new ClientboundRegistryDataPacket(key, entries)));
        write(new ClientboundUpdateTagsPacket(TagNetworkSerialization.serializeTagsToNetwork(layers)));
        write(ClientboundFinishConfigurationPacket.INSTANCE);
        protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(server.registryAccess()));
        var level = camera.level();
        write(new ClientboundLoginPacket(camera.getId(), level.getLevelData().isHardcore(), server.levelKeys(),
            server.getPlayerList().getMaxPlayers(), io.papermc.paper.FeatureHooks.getViewDistance(level),
            io.papermc.paper.FeatureHooks.getSimulationDistance(level), false, true, false,
            camera.createCommonSpawnInfo(level), server.usesAuthentication(), server.enforceSecureProfile()));
        write(new ClientboundPlayerAbilitiesPacket(camera.getAbilities()));
        if (options.forceWeather != null) options.forceWeather.getPackets().forEach(this::write);
        epoch = System.nanoTime();
    }

    @Override public boolean isConnected() { return !closed; }
    @Override public boolean isConnecting() { return false; }
    @Override public void flushChannel() {}

    @Override
    public synchronized void send(Packet<?> packet, ChannelFutureListener callbacks, boolean flush) {
        if (closed || failed || epoch == 0) return;
        if (packet instanceof BundlePacket<?> bundle) {
            bundle.subPackets().forEach(p -> send(p, null, false));
            return;
        }
        // Never persist plugin messages, transfer targets, pack URLs or connection credentials.
        if (packet instanceof ClientboundCustomPayloadPacket || packet instanceof ClientboundDisconnectPacket
            || packet instanceof ClientboundStoreCookiePacket || packet instanceof ClientboundCookieRequestPacket
            || packet instanceof ClientboundResourcePackPushPacket || packet instanceof ClientboundTransferPacket
            || packet instanceof ClientboundTrackedWaypointPacket || packet instanceof ClientboundServerLinksPacket) return;
        if (options.ignoreChat && (packet instanceof ClientboundSystemChatPacket || packet instanceof ClientboundPlayerChatPacket
            || packet instanceof ClientboundDisguisedChatPacket || packet instanceof ClientboundDeleteChatPacket)) return;
        if (options.forceWeather != null && packet instanceof ClientboundGameEventPacket event) {
            var t = event.getEvent();
            if (t == ClientboundGameEventPacket.START_RAINING || t == ClientboundGameEventPacket.STOP_RAINING
                || t == ClientboundGameEventPacket.RAIN_LEVEL_CHANGE || t == ClientboundGameEventPacket.THUNDER_LEVEL_CHANGE) return;
        }
        // Paper may be asynchronously preparing anti-xray chunk data. Never encode
        // it early, and preserve ordering of the updates that belong to those chunks.
        if (pending.size() >= 8192) {
            failed = true;
            LeavesLogger.LOGGER.error("Replay packet queue exceeded its limit");
            return;
        }
        pending.add(packet);
        drain();
    }

    synchronized void drain() {
        while (!failed && !pending.isEmpty() && pending.peek().isReady()) record(pending.remove());
    }

    private void record(Packet<?> packet) {
        try {
            // This camera is deliberately outside PlayerList broadcasts. Initialize
            // only players actually tracked by this viewer, before their first spawn.
            if (packet instanceof ClientboundAddEntityPacket spawn) {
                var player = MinecraftServer.getServer().getPlayerList().getPlayer(spawn.getUUID());
                if (player != null && viewer.getBukkitEntity().canSee(player.getBukkitEntity()) && file.players.add(spawn.getUUID())) {
                    write(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(player), viewer));
                }
            }
            if (options.forceDayTime >= 0 && packet instanceof ClientboundSetTimePacket time) {
                var updates = new HashMap<>(time.clockUpdates());
                updates.put(MinecraftServer.getServer().registryAccess().getOrThrow(WorldClocks.OVERWORLD), new ClockNetworkState(options.forceDayTime, 0, 0));
                packet = new ClientboundSetTimePacket(time.gameTime(), updates);
            }
            write(packet);
        } catch (RuntimeException ex) {
            failed = true;
            LeavesLogger.LOGGER.error("Replay aborted while writing {}", packet.type(), ex);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void write(Packet<?> packet) {
        var buffer = Unpooled.buffer();
        try {
            ((ProtocolInfo) protocol).codec().encode(buffer, packet);
            long ms = epoch == 0 ? 0 : ((paused ? pausedAt : System.nanoTime()) - epoch) / 1_000_000;
            file.frame(Math.toIntExact(ms), buffer.array(), buffer.writerIndex());
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        } finally {
            buffer.release();
        }
    }

    synchronized void pause(boolean value) {
        if (value == paused) return;
        long now = System.nanoTime();
        if (value) pausedAt = now;
        else epoch += now - pausedAt;
        paused = value;
    }

    boolean failed() { return failed; }

    synchronized Runnable finish(Path path, boolean save) {
        drain();
        pending.clear();
        closed = true;
        return () -> {
            try {
                file.finish(path, options.serverName, save && !failed);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        };
    }
}
