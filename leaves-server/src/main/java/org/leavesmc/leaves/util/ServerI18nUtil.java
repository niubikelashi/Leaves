package org.leavesmc.leaves.util;

import com.mojang.logging.LogUtils;
import io.papermc.paper.ServerBuildInfo;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;
import org.leavesmc.leaves.LeavesConfig;
import org.slf4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

public final class ServerI18nUtil {
    private static final Logger LOGGER = LogUtils.getClassLogger();
    private static final int CACHE_LIMIT = 4 * 1024 * 1024;
    public static volatile boolean finishPreload;

    private ServerI18nUtil() {}

    // No remote preloading. The server reads only operator-supplied versioned translations.
    public static void preInit() {
        finishPreload = true;
    }

    public static boolean tryAppendLanguages(List<String> languages) {
        String configured = LeavesConfig.mics.serverLang;
        if (configured != null && valid(configured) && !languages.contains(configured)) languages.add(configured);
        return true;
    }

    private static boolean valid(String code) {
        return code.matches("[a-z0-9_]{2,32}");
    }

    public static void init() {
        String code = LeavesConfig.mics.serverLang;
        if (code == null || !valid(code)) {
            LOGGER.warn("Invalid server language; using English");
            return;
        }
        Map<String, String> data = new HashMap<>();
        loadLeavesI18nDefault(data::put);
        if (!Language.DEFAULT.equals(code)) {
            Path file = Path.of("cache", "leaves", ServerBuildInfo.buildInfo().minecraftVersionId(), "lang", code + ".json");
            if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                    byte[] bytes = stream.readNBytes(CACHE_LIMIT + 1);
                    if (bytes.length > CACHE_LIMIT) throw new IOException("Translation file exceeds 4 MiB");
                    Map<String, String> parsed = new HashMap<>();
                    Language.loadFromJson(new ByteArrayInputStream(bytes), parsed::put);
                    data.putAll(parsed);
                } catch (IOException | RuntimeException ex) {
                    LOGGER.warn("Ignoring unreadable language cache {} ({})", file, ex.getClass().getSimpleName());
                }
            } else {
                LOGGER.warn("No local server language file {}; using bundled translations", file);
            }
            bundled(code, data::put);
        }
        if (data.isEmpty()) return;
        Language fallback = Language.getInstance();
        Map<String, String> translations = Map.copyOf(data);
        Language.inject(new Language() {
            @Override public String getOrDefault(String key, String defaultValue) {
                String value = translations.get(key);
                return value != null ? value : fallback.getOrDefault(key, defaultValue);
            }
            @Override public boolean has(String key) {
                return translations.containsKey(key) || fallback.has(key);
            }
            @Override public boolean isDefaultRightToLeft() {
                return fallback.isDefaultRightToLeft();
            }
            @Override public FormattedCharSequence getVisualOrder(FormattedText text) {
                return fallback.getVisualOrder(text);
            }
        });
    }

    private static void bundled(String code, BiConsumer<String, String> output) {
        String resource = "/assets/leaves/lang/" + code + ".json";
        if (Language.class.getResource(resource) != null) Language.parseTranslations(output, resource);
    }

    public static void loadLeavesI18nDefault(BiConsumer<String, String> output) {
        bundled(Language.DEFAULT, output);
    }
}
