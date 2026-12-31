package org.leavesmc.leaves.util;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

final class GitHubRelease {
    static final String VERSION = "26.4.1";
    private static final String PREFIX = "leaves-" + VERSION + "-compat-";
    private static final int MAX_JAR = 256 << 20;
    private final String repository;
    private final String api;
    private final Download download;

    interface Download {
        void get(String url, OutputStream out, int limit, Consumer<String> progress) throws IOException;
    }

    record Candidate(String current, String target, String base, String name) {}

    GitHubRelease(String repository, Download download) {
        if (!repository.matches("[a-zA-Z0-9-]+/[a-zA-Z0-9_-][a-zA-Z0-9._-]*")) {
            throw new IllegalArgumentException("更新仓库应为 owner/repository");
        }
        this.repository = repository;
        this.api = "https://api.github.com/repos/" + repository;
        this.download = download;
    }

    private String text(String url, int limit) throws IOException {
        var bytes = new ByteArrayOutputStream();
        download.get(url, bytes, limit, ignored -> {});
        return bytes.toString(UTF_8);
    }

    private JsonObject query(String path) throws IOException {
        return JsonParser.parseString(text(api + path, 4 << 20)).getAsJsonObject();
    }

    Optional<Candidate> find(String revision, boolean prerelease) throws IOException {
        if (!revision.matches("[a-f0-9]{7,40}")) throw new IOException("未知本地提交");
        String current = revision.length() == 40 ? revision : query("/commits/" + revision).get("sha").getAsString();
        if (!current.matches("[a-f0-9]{40}") || !current.startsWith(revision)) throw new IOException("本地提交无法唯一解析");
        JsonObject selected = null;
        Instant latest = Instant.MIN;
        for (int page = 1; page <= 10; page++) {
            var releases = JsonParser.parseString(text(api + "/releases?per_page=30&page=" + page, 4 << 20)).getAsJsonArray();
            for (var entry : releases) {
                var release = entry.getAsJsonObject();
                String tag = release.get("tag_name").getAsString();
                if (!tag.startsWith(PREFIX) || !tag.substring(PREFIX.length()).matches("[a-f0-9]{7,40}")
                    || release.get("draft").getAsBoolean() || (!prerelease && release.get("prerelease").getAsBoolean())) continue;
                Instant published = Instant.parse(release.get("published_at").getAsString());
                if (published.equals(latest)) throw new IOException("发布时间相同，无法唯一选择版本");
                if (published.isAfter(latest)) {
                    selected = release;
                    latest = published;
                }
            }
            if (releases.size() < 30) break;
            if (page == 10) throw new IOException("发布页数过多，无法确定最新版本");
        }
        if (selected == null) return Optional.empty();
        String tag = selected.get("tag_name").getAsString();
        String suffix = tag.substring(PREFIX.length());
        String target = query("/commits/tags/" + tag).get("sha").getAsString();
        if (!target.matches("[a-f0-9]{40}") || !target.startsWith(suffix)) throw new IOException("发布标签和目标提交不匹配");
        if (target.equals(current)) return Optional.empty();
        String status = query("/compare/" + current + "..." + target + "?per_page=1").get("status").getAsString();
        if (status.equals("behind")) return Optional.empty();
        if (!status.equals("ahead")) throw new IOException("发布提交不是当前版本的后继");
        String name = "leaves-leavesclip-" + VERSION + "-" + suffix + ".jar";
        for (String required : new String[]{name, "SHA256SUMS.txt"}) {
            long count = selected.getAsJsonArray("assets").asList().stream()
                .filter(asset -> required.equals(asset.getAsJsonObject().get("name").getAsString())).count();
            if (count != 1) throw new IOException("缺失或重复附件：" + required);
        }
        return Optional.of(new Candidate(current, target, "https://github.com/" + repository + "/releases/download/" + tag + "/", name));
    }

    boolean stage(Candidate release, Path core, Path dir, boolean automatic, Consumer<String> progress) throws IOException {
        Files.createDirectories(dir);
        try (var channel = FileChannel.open(dir.resolve("stage.lock"), CREATE, WRITE); var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("其他更新正在运行");
            Path blocked = dir.resolve("blocked.txt");
            if (automatic && Files.exists(blocked) && Files.readString(blocked).strip().equals(release.target())) return false;
            String sums = text(release.base() + "SHA256SUMS.txt", 65536);
            var pattern = Pattern.compile("([0-9a-fA-F]{64})[ \\t]+\\*?" + Pattern.quote(release.name()));
            var matches = sums.lines().map(pattern::matcher).filter(m -> m.matches()).toList();
            if (matches.size() != 1) throw new IOException("SHA-256 清单缺失或重复");
            String currentHash = hash(core);
            Path candidate = Files.createTempFile(dir, "candidate-", ".tmp");
            try {
                try (var output = Files.newOutputStream(candidate)) {
                    download.get(release.base() + release.name(), output, MAX_JAR, progress);
                }
                String digest = hash(candidate);
                if (!matches.getFirst().group(1).equalsIgnoreCase(digest)) throw new IOException("SHA-256 校验失败");
                verifyVersion(candidate);
                Path marker = Files.createTempFile(dir, "pending-", ".tmp");
                try {
                    Files.writeString(marker, new Gson().toJson(Map.of("repository", repository, "minecraft", VERSION,
                        "current", release.current(), "target", release.target(), "currentSha256", currentHash, "sha256", digest)));
                    Files.move(candidate, dir.resolve("candidate.jar"), ATOMIC_MOVE, REPLACE_EXISTING);
                    Files.move(marker, dir.resolve("pending.json"), ATOMIC_MOVE, REPLACE_EXISTING);
                } finally {
                    Files.deleteIfExists(marker);
                }
            } finally {
                Files.deleteIfExists(candidate);
            }
            return true;
        } catch (OverlappingFileLockException busy) {
            throw new IOException("其他更新正在运行", busy);
        }
    }

    private static void verifyVersion(Path path) throws IOException {
        try (var zip = new ZipFile(path.toFile())) {
            var entry = zip.getEntry("META-INF/versions.list");
            if (entry == null || entry.getSize() > 1024 || zip.getEntry("META-INF/versions/" + VERSION + "/server-" + VERSION + ".jar.patch") == null) {
                throw new IOException("不是对应版本 Leavesclip");
            }
            try (var input = zip.getInputStream(entry)) {
                var fields = new String(input.readNBytes(1025), UTF_8).strip().split("\t");
                if (fields.length != 3 || !VERSION.equals(fields[1]) || !(VERSION + "/leaves-" + VERSION + ".jar").equals(fields[2])) {
                    throw new IOException("核心版本不匹配");
                }
            }
        }
    }

    private static String hash(Path path) throws IOException {
        try (var stream = Files.newInputStream(path)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[65536];
            for (int count; (count = stream.read(buffer)) != -1;) digest.update(buffer, 0, count);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    static void fetch(String url, OutputStream out, int limit, Consumer<String> progress) throws IOException {
        URI uri = URI.create(url);
        for (int redirects = 0; redirects <= 4; redirects++) {
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || !(uri.getHost().equals("github.com")
                || uri.getHost().equals("api.github.com") || uri.getHost().endsWith(".githubusercontent.com"))) {
                throw new IOException("不允许的下载地址");
            }
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            try {
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(20000);
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "Leaves-Updater/26.4.1");
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    uri = uri.resolve(connection.getHeaderField("Location"));
                    continue;
                }
                if (code != 200) throw new IOException("GitHub HTTP " + code);
                long length = connection.getContentLengthLong();
                if (length > limit) throw new IOException("下载超过大小限制");
                try (var in = connection.getInputStream()) {
                    long total = 0;
                    long last = -1;
                    byte[] buffer = new byte[65536];
                    for (int count; (count = in.read(buffer)) != -1;) {
                        total += count;
                        if (total > limit) throw new IOException("下载超过大小限制");
                        out.write(buffer, 0, count);
                        long step = length > 0 ? total * 10 / length : total >> 20;
                        if (step > last) {
                            progress.accept("下载进度：" + (length > 0 ? step * 10 + "%" : step + " MiB"));
                            last = step;
                        }
                    }
                    if (length >= 0 && total != length) throw new IOException("下载不完整");
                }
                return;
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("GitHub 重定向过多");
    }
}
