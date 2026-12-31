package org.leavesmc.leaves.util;

import io.papermc.paper.ServerBuildInfo;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.LeavesLogger;

public final class LeavesUpdateHelper {
    private static final AtomicBoolean RUNNING = new AtomicBoolean();

    private LeavesUpdateHelper() {}

    public static void init() {
        if (LeavesConfig.update.enabled && LeavesConfig.update.checkOnStartup) {
            start(!LeavesConfig.update.autoDownload, true, message -> LeavesLogger.LOGGER.info("{}", message));
        }
    }

    public static void request(boolean checkOnly, Consumer<String> report) {
        start(checkOnly, false, report);
    }

    private static void start(boolean checkOnly, boolean automatic, Consumer<String> report) {
        if (!LeavesConfig.update.enabled) {
            report.accept("已禁用 Leaves 更新");
            return;
        }
        if (!RUNNING.compareAndSet(false, true)) {
            report.accept("已有更新任务正在进行");
            return;
        }
        String repository = LeavesConfig.update.repository;
        boolean prerelease = LeavesConfig.update.allowPrerelease;
        Thread.ofPlatform().daemon().name("Leaves GitHub update").start(() -> {
            try {
                var version = ServerBuildInfo.buildInfo();
                String revision = version.gitCommit().orElseThrow(() -> new IOException("未知本地提交"));
                if (!GitHubRelease.VERSION.equals(version.minecraftVersionId())) throw new IOException("Minecraft 版本不匹配");
                var client = new GitHubRelease(repository, GitHubRelease::fetch);
                report.accept("正在检查 " + repository + "，当前版本：" + GitHubRelease.VERSION + "-" + revision);
                var candidate = client.find(revision, prerelease);
                if (candidate.isEmpty()) {
                    report.accept("没有可用的同版本更新");
                    return;
                }
                var release = candidate.get();
                report.accept("发现更新：" + release.name());
                if (checkOnly) return;
                var args = Arrays.asList(ProcessHandle.current().info().arguments().orElse(new String[0]));
                int index = args.indexOf("-jar");
                if (index < 0 || index + 1 >= args.size()) throw new IOException("无法识别启动 JAR，请使用独立更新脚本");
                boolean staged = client.stage(release, Path.of(args.get(index + 1)), Path.of(".leaves-update"), automatic, report);
                report.accept(staged ? "SHA-256 校验通过，已暂存。请通过更新启动脚本重启生效。" : "已跳过曾回滚的提交");
            } catch (Exception ex) {
                report.accept("更新失败：" + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage().split("https?://")[0]));
            } finally {
                RUNNING.set(false);
            }
        });
    }
}
