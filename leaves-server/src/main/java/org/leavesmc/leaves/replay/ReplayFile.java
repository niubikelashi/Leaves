package org.leavesmc.leaves.replay;

import com.google.gson.Gson;
import net.minecraft.SharedConstants;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Only our unique scratch files may be deleted. Never replace a previous recording. */
final class ReplayFile {
    private final Path stream = Files.createTempFile("leaves-record-", ".tmcpr");
    private final CRC32 checksum = new CRC32();
    private final DataOutputStream frames;
    private final long date = System.currentTimeMillis();
    final Set<UUID> players = new LinkedHashSet<>();
    private int duration;

    ReplayFile() throws IOException {
        try {
            frames = new DataOutputStream(new CheckedOutputStream(new BufferedOutputStream(Files.newOutputStream(stream)), checksum));
        } catch (IOException e) {
            Files.deleteIfExists(stream);
            throw e;
        }
    }

    void frame(int timestamp, byte[] data, int length) throws IOException {
        frames.writeInt(timestamp);
        frames.writeInt(length);
        frames.write(data, 0, length);
        duration = timestamp;
    }

    void finish(Path destination, String id, String serverName, boolean save) throws IOException {
        try {
            frames.close();
            if (!save) return;
            var version = SharedConstants.getCurrentVersion();
            var metadata = Map.of("singleplayer", false, "serverName", serverName, "duration", duration,
                "date", date, "mcversion", version.name(), "fileFormat", "MCPR", "fileFormatVersion", 14,
                "protocol", version.protocolVersion(), "generator", "Leaves", "players", players);
            boolean automatic = destination == null;
            if (automatic) destination = Path.of("replay", id + ".mcpr");
            Path parent = destination.toAbsolutePath().getParent();
            Files.createDirectories(parent);
            Path archive = Files.createTempFile(parent, "leaves-", ".part");
            try {
                try (var zip = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(archive)))) {
                    zip.putNextEntry(new ZipEntry("recording.tmcpr"));
                    Files.copy(stream, zip);
                    zip.putNextEntry(new ZipEntry("recording.tmcpr.crc32"));
                    zip.write(Long.toString(checksum.getValue()).getBytes(StandardCharsets.UTF_8));
                    zip.putNextEntry(new ZipEntry("metaData.json"));
                    zip.write(new Gson().toJson(metadata).getBytes(StandardCharsets.UTF_8));
                }
                // Serialize only publication: two asynchronous saves may finish together.
                synchronized (ReplayFile.class) {
                    if (automatic && Files.exists(destination, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        destination = parent.resolve(id + "-" + UUID.randomUUID() + ".mcpr");
                    }
                    Files.move(archive, destination);
                }
            } finally {
                Files.deleteIfExists(archive);
            }
        } finally {
            Files.deleteIfExists(stream);
        }
    }
}
