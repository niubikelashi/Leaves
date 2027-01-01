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
            check(Bukkit.getOnlinePlayers().isEmpty() && Bukkit.getPlayer(camera.getUniqueId()) == null && Bukkit.getPlayerExact("Camera01") == null && Bukkit.selectEntities(sender, "@a").isEmpty(), "ordinary players isolated");
            check(camera.getLocation().distanceSquared(loc) < 0.01 && camera.getGameMode() == org.bukkit.GameMode.SPECTATOR, "location and spectator");
            var target = new File("probe.mcpr");
            camera.setRecordFile(target);
            var handle = ((CraftPlayer) camera).getHandle();
            handle.connection.send(new ClientboundSystemChatPacket(Component.literal("DO_NOT_RECORD"), false));
            camera.pauseRecording();
            camera.resumeRecording();
            Bukkit.getScheduler().runTaskLater(this, () -> {
                try {
                    handle.connection.send(new ClientboundSetHealthPacket(17.25f, 4, 1));
                    camera.stopRecording(false, true);
                    check(manager.getPhotographers().isEmpty() && world.getEntity(camera.getUniqueId()) == null, "detached");
                    verify(target);
                    var second = manager.createPhotographer("Camera01", loc);
                    second.stopRecording(false, false);
                    check(!Files.exists(Path.of("replay/Camera01.mcpr")) && manager.getPhotographers().isEmpty(), "discard");
                    var third = manager.createPhotographer("Camera02", loc);
                    manager.removePhotographer(third.getUniqueId());
                    check(manager.getPhotographers().isEmpty(), "async remove");
                    manager.createPhotographer("Camera03", loc);
                    getLogger().info("PROBE_FINISH PASS");
                } catch (Throwable ex) { fail(ex); }
            }, 50);
        } catch (Throwable ex) { fail(ex); }
        return true;
    }
    private void verify(File file) throws IOException {
        try (var zip = new ZipFile(file)) {
            var meta = JsonParser.parseReader(new InputStreamReader(zip.getInputStream(zip.getEntry("metaData.json")))).getAsJsonObject();
            check(meta.get("protocol").getAsInt() == SharedConstants.getCurrentVersion().protocolVersion() && meta.get("serverName").getAsString().equals("ReplayProbe") && meta.get("fileFormat").getAsString().equals("MCPR"), "metadata");
            var crc = new CRC32();
            var in = new DataInputStream(new CheckedInputStream(zip.getInputStream(zip.getEntry("recording.tmcpr")), crc));
            ProtocolInfo<?> protocol = LoginProtocols.CLIENTBOUND;
            int last = 0, count = 0, chunks = 0;
            boolean login = false, marker = false, rain = false;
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
                    else if (packet instanceof ClientboundLevelChunkWithLightPacket) chunks++;
                    else if (packet instanceof ClientboundSystemChatPacket || packet instanceof ClientboundPlayerChatPacket) throw new IOException("chat not filtered");
                    else if (packet instanceof ClientboundSetHealthPacket h && h.getHealth() == 17.25f) marker = true;
                    else if (packet instanceof ClientboundGameEventPacket g && g.getEvent() == ClientboundGameEventPacket.START_RAINING) rain = true;
                    count++;
                } finally { b.release(); }
            }
            check(login && marker && rain && chunks > 0 && last > 0 && meta.get("duration").getAsInt() == last, "decoded frames=" + count + " chunks=" + chunks + " duration=" + last + " login=" + login + " marker=" + marker + " rain=" + rain);
            check(Long.parseLong(new String(zip.getInputStream(zip.getEntry("recording.tmcpr.crc32")).readAllBytes())) == crc.getValue(), "CRC");
        }
    }
}
