package org.leavesmc.leaves.util;

import io.papermc.paper.command.brigadier.CommandSourceStack;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.Test;
import org.leavesmc.leaves.command.leaves.subcommands.UpdateCommand;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static java.nio.charset.StandardCharsets.UTF_8;

class GitHubReleaseTest {
    private static final String CURRENT = "a".repeat(40);
    private static final String NEXT = "b".repeat(40);
    private static final String JAR = "leaves-leavesclip-26.4.1-bbbbbbb.jar";
    private static final String RELEASE = """
        [{"tag_name":"leaves-26.4.1-compat-bbbbbbb","draft":false,"prerelease":true,
          "published_at":"2026-12-30T00:00:00Z","assets":[{"name":"%s"},{"name":"SHA256SUMS.txt"}]}]
        """.formatted(JAR);
    @TempDir Path dir;
    private String releases = RELEASE;
    private String status = "ahead";
    private String target = NEXT;
    private String sums;
    private byte[] jar;

    private GitHubRelease client() {
        return new GitHubRelease("niubikelashi/Leaves", (url, out, limit, report) -> {
            if (url.endsWith("/" + JAR)) {
                out.write(jar);
                return;
            }
            String response;
            if (url.contains("/releases?")) response = releases;
            else if (url.endsWith("/commits/aaaaaaa")) response = "{\"sha\":\"" + CURRENT + "\"}";
            else if (url.endsWith("/commits/tags/leaves-26.4.1-compat-bbbbbbb")) response = "{\"sha\":\"" + target + "\"}";
            else if (url.contains("/compare/" + CURRENT + "..." + NEXT)) response = "{\"status\":\"" + status + "\"}";
            else if (url.endsWith("/SHA256SUMS.txt")) response = sums;
            else throw new AssertionError(url);
            out.write(response.getBytes(UTF_8));
        });
    }

    @Test
    void testSelection() throws IOException {
        var client = client();
        assertEquals(NEXT, client.find("aaaaaaa", true).orElseThrow().target());
        assertTrue(client.find("aaaaaaa", false).isEmpty());
        releases = RELEASE.replace("26.4.1", "26.3");
        assertTrue(client.find("aaaaaaa", true).isEmpty());
        releases = RELEASE.replace("false", "true");
        assertTrue(client.find("aaaaaaa", true).isEmpty());
        releases = RELEASE;
        assertTrue(client.find(NEXT, true).isEmpty());
        status = "diverged";
        assertThrows(IOException.class, () -> client.find(CURRENT, true));
        target = CURRENT;
        assertThrows(IOException.class, () -> client.find(CURRENT, true));
    }

    @Test
    void testFailure() throws Exception {
        var offline = new GitHubRelease("a/b", (url, out, limit, report) -> { throw new SocketTimeoutException(); });
        assertThrows(SocketTimeoutException.class, () -> offline.find(CURRENT, true));
        var client = client();
        var release = client.find(CURRENT, true).orElseThrow();
        var core = Files.writeString(dir.resolve("server.jar"), "old");
        jar = "wrong".getBytes(UTF_8);
        sums = "0".repeat(64) + "  " + JAR + "\n";
        assertThrows(IOException.class, () -> client.stage(release, core, dir, true, ignored -> {}));
        sums += sums;
        jar = null;
        assertThrows(IOException.class, () -> client.stage(release, core, dir, true, ignored -> {}));
        assertFalse(Files.exists(dir.resolve("pending.json")));
        assertEquals("old", Files.readString(core));
    }

    @Test
    void testRollbackAndRetry() throws Exception {
        var client = client();
        var release = client.find(CURRENT, true).orElseThrow();
        var core = Files.writeString(dir.resolve("server.jar"), "old");
        Files.writeString(dir.resolve("blocked.txt"), NEXT + "\n");
        assertFalse(client.stage(release, core, dir, true, ignored -> {}));
        assertFalse(Files.exists(dir.resolve("pending.json")));
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("META-INF/versions.list"));
            zip.write(("f".repeat(64) + "\t26.4.1\t26.4.1/leaves-26.4.1.jar\n").getBytes(UTF_8));
            zip.putNextEntry(new ZipEntry("META-INF/versions/26.4.1/server-26.4.1.jar.patch"));
            zip.write(1);
        }
        jar = bytes.toByteArray();
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
        sums = digest + "  " + JAR + "\n";
        try (var channel = FileChannel.open(dir.resolve("stage.lock"), StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            assertThrows(IOException.class, () -> client.stage(release, core, dir, false, ignored -> {}));
        }
        assertTrue(client.stage(release, core, dir, false, ignored -> {}));
        var marker = JsonParser.parseString(Files.readString(dir.resolve("pending.json"))).getAsJsonObject();
        assertEquals(CURRENT, marker.get("current").getAsString());
        assertEquals(NEXT, marker.get("target").getAsString());
        assertEquals(digest, marker.get("sha256").getAsString());
        assertArrayEquals(jar, Files.readAllBytes(dir.resolve("candidate.jar")));
        assertEquals("old", Files.readString(core));
    }

    @Test
    void testPermission() {
        var command = new UpdateCommand();
        var source = mock(CommandSourceStack.class);
        var sender = mock(CommandSender.class);
        when(source.getSender()).thenReturn(sender);
        assertFalse(command.requires(source));
        when(sender.hasPermission("bukkit.command.leaves.update")).thenReturn(true);
        assertTrue(command.requires(source));
        var console = mock(ConsoleCommandSender.class);
        when(source.getSender()).thenReturn(console);
        assertTrue(command.requires(source));
    }
}
