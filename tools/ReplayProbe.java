import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import java.util.UUID;
import com.google.gson.JsonParser;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.configuration.*;
import net.minecraft.network.protocol.login.*;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.entity.photographer.*;
import org.leavesmc.leaves.replay.BukkitRecorderOption;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;

public class ReplayProbe extends JavaPlugin {
    private final EmbeddedChannel pipe = new EmbeddedChannel();
    private final class ProbeConnection extends BotConnection {
        ProbeConnection() {
            channel = pipe;
            address = new java.net.InetSocketAddress("127.0.0.1", 12345);
        }
        @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {}
        @Override public void setupOutboundProtocol(ProtocolInfo<?> protocol) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {}
    }
    private void check(boolean ok, String description) {
        if (!ok) throw new AssertionError(description);
        getLogger().info("PROBE_OK " + description);
    }
    private void fail(Throwable error) {
        error.printStackTrace();
        getLogger().info("PROBE_FAIL " + error);
        getLogger().info("PROBE_FINISH FAIL");
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            var manager = Bukkit.getPhotographerManager();
            check(manager != null && manager == Bukkit.getServer().getPhotographerManager(), "manager");
            var world = Bukkit.getWorlds().getFirst();
            var loc = world.getSpawnLocation().clone().add(0, 6, 0);
            var options = new BukkitRecorderOption();
            options.ignoreChat = true;
            options.forceWeather = BukkitRecorderOption.BukkitRecordWeather.RAIN;
            options.forceDayTime = 6000;
            options.serverName = "ReplayProbe";
            var camera = manager.createPhotographer("Camera01", loc, options);
            check(camera != null && manager.getPhotographer(camera.getUniqueId()) == camera && manager.getPhotographer("Camera01") == camera && manager.getPhotographers().size() == 1, "lookup");
            check(Bukkit.getOnlinePlayers().isEmpty() && Bukkit.getPlayer(camera.getUniqueId()) == null && Bukkit.getPlayerExact("Camera01") == null && Bukkit.selectEntities(sender, "@a").isEmpty() && world.getPlayers().isEmpty() && Bukkit.selectEntities(sender, "@a[distance=0..]").isEmpty(), "ordinary players isolated");
            check(camera.getLocation().distanceSquared(loc) < 0.01 && camera.getGameMode() == org.bukkit.GameMode.SPECTATOR, "location and spectator");
            check(manager.createPhotographer("camera01", loc) == null && manager.createPhotographer("../escape", loc) == null, "duplicate and invalid id rejected");
            check(Bukkit.selectEntities(sender, camera.getUniqueId().toString()).isEmpty(), "direct UUID selector isolated");
            var target = new File("probe.mcpr");
            camera.setRecordFile(target);
            var handle = ((CraftPlayer) camera).getHandle();
            handle.connection.send(new ClientboundSystemChatPacket(Component.literal("DO_NOT_RECORD"), false));
            var level = handle.level();
            var profile = new GameProfile(UUID.randomUUID(), "Witness");
            var witness = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
            witness.setPos(4, 125, 4);
            level.getServer().getPlayerList().placeNewPlayer(new ProbeConnection(), witness, CommonListenerCookie.createInitial(profile, false));
            witness.getBukkitEntity().setPersistent(false);
            witness.connection.setClientLoaded(true);
            witness.snapTo(4, 125, 4, 0, 0);
            check(!witness.getBukkitEntity().canSee(camera) && Bukkit.getOnlinePlayers().size() == 1 && Bukkit.getPlayer(witness.getUUID()) == witness.getBukkitEntity(), "ordinary viewer cannot see camera");
            camera.setFollowPlayer(witness.getBukkitEntity());
            Files.writeString(Path.of("witness.id"), witness.getUUID().toString());
            camera.pauseRecording();
            handle.connection.send(new ClientboundSetHealthPacket(16.25f, 4, 1));
            Bukkit.getScheduler().runTaskLater(this, () -> {
                handle.connection.send(new ClientboundSetHealthPacket(16.75f, 4, 1));
                camera.resumeRecording();
            }, 5);
            Bukkit.getScheduler().runTaskLater(this, () -> {
                try {
                    handle.connection.send(new ClientboundSetHealthPacket(17.25f, 4, 1));
                    check(camera.getLocation().distanceSquared(witness.getBukkitEntity().getLocation()) < 0.01, "follow");
                    camera.stopRecording(false, true);
                    check(Bukkit.getPlayer(witness.getUUID()) == witness.getBukkitEntity(), "witness still online");
                    level.getServer().getPlayerList().remove(witness);
                    pipe.finishAndReleaseAll();
                    check(manager.getPhotographers().isEmpty() && world.getEntity(camera.getUniqueId()) == null, "detached");
                    verify(target);
                    var second = manager.createPhotographer("Camera01", loc);
                    second.stopRecording(false, false);
                    check(!Files.exists(Path.of("replay/Camera01.mcpr")) && manager.getPhotographers().isEmpty(), "discard");
                    var third = manager.createPhotographer("Camera02", loc);
                    manager.removePhotographer(third.getUniqueId());
                    check(manager.getPhotographers().isEmpty(), "async remove");
                    manager.createPhotographer("Camera03", loc);
                    finishCases(manager, loc);
                } catch (Throwable ex) { fail(ex); }
            }, 50);
        } catch (Throwable ex) { fail(ex); }
        return true;
    }
    private boolean cancelUnload = true;
    private void finishCases(PhotographerManager manager, org.bukkit.Location loc) throws Exception {
        manager.createPhotographer("Again", loc).stopRecording(false, true);
        byte[] first = Files.readAllBytes(Path.of("replay/Again.mcpr"));
        var overlap = manager.createPhotographer("Again", loc);
        var delayed = manager.createPhotographer("Delayed", loc);
        var handle = ((CraftPlayer) delayed).getHandle();
        var level = handle.level();
        var chunk = new ClientboundLevelChunkWithLightPacket(level.getChunkAt(handle.blockPosition()), level.getChunkSource().getLightEngine(), null, null, false);
        chunk.setReady(false);
        ((CraftPlayer) overlap).getHandle().connection.send(chunk);
        overlap.stopRecording();
        manager.createPhotographer("Again", loc).stopRecording();
        var blocked = manager.createPhotographer("Blocked", loc);
        ((CraftPlayer) blocked).getHandle().connection.send(chunk);
        boolean reported = false;
        try { blocked.stopRecording(false, true); }
        catch (IllegalStateException ex) { reported = ex.getMessage().contains("Incomplete replay"); }
        check(reported && !Files.exists(Path.of("replay/Blocked.mcpr")), "synchronous incomplete stop explicit without archive");
        handle.connection.send(chunk);
        handle.connection.send(new ClientboundSetHealthPacket(17.25f, 4, 1));
        delayed.stopRecording();
        Bukkit.getScheduler().runTaskLater(this, () -> chunk.setReady(true), 2);
        var extra = new org.bukkit.WorldCreator("recordtest").type(org.bukkit.WorldType.FLAT).createWorld();
        Bukkit.getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler public void unload(org.bukkit.event.world.WorldUnloadEvent e) {
                if (e.getWorld() == extra && cancelUnload) e.setCancelled(true);
            }
        }, this);
        var cam = manager.createPhotographer("Unloading", extra.getSpawnLocation());
        check(!Bukkit.unloadWorld(extra, false) && manager.getPhotographer("Unloading") == cam, "cancel unload preserves camera");
        cancelUnload = false;
        boolean removed = Bukkit.unloadWorld(extra, true) && manager.getPhotographer("Unloading") == null;
        getLogger().info("unload detached immediately=" + removed);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                var again = Path.of("replay");
                try (var paths = Files.list(again)) {
                    var files = paths.filter(p -> p.getFileName().toString().startsWith("Again") && p.toString().endsWith(".mcpr")).toList();
                    check(files.size() == 3, "three repeated archives");
                    for (var path : files) {
                        try (var zip = new ZipFile(path.toFile())) {
                            var crc = new CRC32();
                            crc.update(zip.getInputStream(zip.getEntry("recording.tmcpr")).readAllBytes());
                            check(crc.getValue() == Long.parseLong(new String(zip.getInputStream(zip.getEntry("recording.tmcpr.crc32")).readAllBytes())), "repeat CRC " + path);
                        }
                    }
                }
                check(java.util.Arrays.equals(first, Files.readAllBytes(again.resolve("Again.mcpr"))), "original recording preserved");
                verify(again.resolve("Delayed.mcpr").toFile());
                check(removed && Files.isRegularFile(again.resolve("Unloading.mcpr")), "unload detached and saved");
                var replacement = new org.bukkit.WorldCreator("recordtest").createWorld();
                var fresh = manager.createPhotographer("Unloading", replacement.getSpawnLocation());
                check(fresh != null && fresh != cam && fresh.getWorld() == replacement, "replacement world fresh camera");
                fresh.stopRecording(false, false);
                getLogger().info("PROBE_FINISH PASS");
            } catch (Throwable ex) { fail(ex); }
        }, 35);
    }
    private void verify(File file) throws IOException {
        boolean delayed = file.getName().equals("Delayed.mcpr");
        try (var zip = new ZipFile(file)) {
            var meta = JsonParser.parseReader(new InputStreamReader(zip.getInputStream(zip.getEntry("metaData.json")))).getAsJsonObject();
            if (!delayed) check(meta.get("protocol").getAsInt() == SharedConstants.getCurrentVersion().protocolVersion() && meta.get("serverName").getAsString().equals("ReplayProbe") && meta.get("fileFormat").getAsString().equals("MCPR"), "metadata");
            var crc = new CRC32();
            var in = new DataInputStream(new CheckedInputStream(zip.getInputStream(zip.getEntry("recording.tmcpr")), crc));
            ProtocolInfo<?> protocol = LoginProtocols.CLIENTBOUND;
            int last = 0, count = 0, chunks = 0, pause = -1;
            UUID witness = UUID.fromString(Files.readString(Path.of("witness.id")));
            if (!delayed) check(meta.getAsJsonArray("players").size() == 1 && meta.getAsJsonArray("players").get(0).getAsString().equals(witness.toString()), "tracked player metadata");
            boolean known = false, spawned = false;
            boolean login = false, marker = false, rain = false, clock = false;
            while (in.available() > 0) {
                int time = in.readInt(), size = in.readInt();
                if (time < last || size <= 0 || size > 8388608) throw new IOException("invalid frame");
                last = time;
                var b = Unpooled.wrappedBuffer(in.readNBytes(size));
                try {
                    var packet = protocol.codec().decode(b);
                    if (b.isReadable()) throw new IOException("trailing bytes " + packet.type());
                    if (packet instanceof ClientboundLoginFinishedPacket) protocol = ConfigurationProtocols.CLIENTBOUND;
                    else if (packet instanceof ClientboundFinishConfigurationPacket) protocol = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(MinecraftServer.getServer().registryAccess()));
                    else if (packet instanceof ClientboundLoginPacket) login = true;
                    else if (packet instanceof ClientboundLevelChunkWithLightPacket) { if (delayed && marker) throw new IOException("late chunk ordering"); chunks++; }
                    else if (packet instanceof ClientboundSystemChatPacket || packet instanceof ClientboundPlayerChatPacket) throw new IOException("chat not filtered");
                    else if (packet instanceof ClientboundSetTimePacket t && t.clockUpdates().values().stream().anyMatch(c -> c.totalTicks() == 6000 && c.rate() == 0)) clock = true;
                    else if (packet instanceof ClientboundPlayerInfoUpdatePacket info && info.entries().stream().anyMatch(e -> e.profileId().equals(witness))) known = true;
                    else if (packet instanceof ClientboundAddEntityPacket add && add.getUUID().equals(witness)) {
                        check(known, "late player info precedes spawn");
                        spawned = true;
                    }
                    else if (packet instanceof ClientboundSetHealthPacket h && h.getHealth() == 16.25f) pause = time;
                    else if (packet instanceof ClientboundSetHealthPacket h && h.getHealth() == 16.75f) check(time == pause, "paused timeline");
                    else if (packet instanceof ClientboundSetHealthPacket h && h.getHealth() == 17.25f) marker = true;
                    else if (packet instanceof ClientboundGameEventPacket g && g.getEvent() == ClientboundGameEventPacket.START_RAINING) rain = true;
                    count++;
                } finally { b.release(); }
            }
            if (delayed) {
                check(chunks > 0 && marker, "delayed chunk and following marker");
                return;
            }
            check(spawned, "witness spawned");
            check(login && marker && rain && clock && chunks > 0 && last > 0 && meta.get("duration").getAsInt() == last, "decoded frames=" + count + " chunks=" + chunks + " duration=" + last + " login=" + login + " marker=" + marker + " rain=" + rain + " clock=" + clock);
            check(Long.parseLong(new String(zip.getInputStream(zip.getEntry("recording.tmcpr.crc32")).readAllBytes())) == crc.getValue(), "CRC");
        }
    }
}
