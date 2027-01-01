package org.leavesmc.leaves.replay;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import org.bukkit.Location;
import org.leavesmc.leaves.entity.photographer.CraftPhotographer;
import org.leavesmc.leaves.entity.photographer.CraftPhotographerManager;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

/** A world tracking client only; never participates in player login, saves or network ticks. */
public final class ServerPhotographer extends ServerPlayer {
    public final String cameraId;
    private final Recorder recorder;
    private Path output;
    private ServerPlayer follow;
    private boolean stopping;
    private boolean disconnect;

    public ServerPhotographer(ServerLevel world, String id, RecorderOption options) throws IOException {
        super(world.getServer(), world, new GameProfile(UUID.randomUUID(), id), ClientInformation.createDefault());
        cameraId = id;
        gameMode = new ServerPhotographerGameMode(this);
        output = Path.of("replay", id + ".mcpr");
        recorder = new Recorder(options);
    }

    public void start(Location location) {
        var server = level().getServer();
        connection = new ServerGamePacketListenerImpl(server, recorder, this, CommonListenerCookie.createInitial(getGameProfile(), false)) {
            @Override public void disconnect(DisconnectionDetails reason) { ServerPhotographer.this.disconnect = true; }
        };
        getBukkitEntity().setPersistent(false);
        spawnIn(level());
        setPosRaw(location.getX(), location.getY(), location.getZ());
        setRot(location.getYaw(), location.getPitch());
        recorder.start(this);
        server.getPlayerList().sendLevelInfo(this, level());
        sendPosition();
        // Moonrise requires this flag for both attachment and removal of chunk tracking.
        // It is independent of PlayerList membership and authentication.
        moonrise$setRealPlayer(true);
        level().addNewPlayer(this);
        if (!valid || recorder.failed()) throw new IllegalStateException("Camera tracking unavailable");
    }

    private void sendPosition() {
        connection.resetPosition();
        connection.send(ClientboundPlayerPositionPacket.of(getId(), PositionMoveRotation.of(this), Set.of()));
    }

    @Override public void tick() {}
    @Override public boolean broadcastToPlayer(ServerPlayer viewer) { return false; }
    @Override public boolean hurtServer(ServerLevel world, DamageSource source, float amount) { return false; }
    @Override public void die(DamageSource source) { disconnect = true; }

    public void cameraTick() {
        recorder.drain();
        if (disconnect || isRemoved() || recorder.failed()) {
            remove(true, !recorder.failed());
            return;
        }
        if (follow != null) {
            if (follow.isRemoved() || follow.level() != level() || !getBukkitEntity().canSee(follow.getBukkitEntity())) {
                follow = null;
            } else {
                snapTo(follow.getX(), follow.getY(), follow.getZ(), follow.getYRot(), follow.getXRot());
                level().getChunkSource().move(this);
                sendPosition();
            }
        }
        if (MinecraftServer.currentTick % 20 == 0) {
            connection.send(level().clockManager().createFullSyncPacket(this));
        }
    }

    public void remove(boolean async, boolean save) {
        CraftPhotographerManager.checkThread();
        if (stopping) return;
        stopping = true;
        follow = null;
        try {
            if (valid) level().removePlayerImmediately(this, Entity.RemovalReason.UNLOADED_WITH_PLAYER);
        } finally {
            CraftPhotographerManager.INSTANCE.detach(this, recorder.finish(output, save), async);
        }
    }

    public void setFollowPlayer(ServerPlayer player) {
        CraftPhotographerManager.checkThread();
        if (player instanceof ServerPhotographer) throw new IllegalArgumentException("Cannot follow a camera");
        follow = player;
    }

    public void setSaveFile(File file) {
        CraftPhotographerManager.checkThread();
        if (!file.getName().endsWith(".mcpr")) throw new IllegalArgumentException("Expected .mcpr file");
        output = file.toPath();
    }

    public void pauseRecording() { recorder.pause(true); }
    public void resumeRecording() { recorder.pause(false); }
    @Override public CraftPhotographer getBukkitEntity() { return (CraftPhotographer) super.getBukkitEntity(); }
}
