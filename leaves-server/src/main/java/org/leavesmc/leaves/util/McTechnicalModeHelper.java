package org.leavesmc.leaves.util;

import io.papermc.paper.configuration.WorldConfiguration;
import org.leavesmc.leaves.LeavesConfig;

/** Legacy preset entry points. Paper owns these settings, including explicit false values. */
public class McTechnicalModeHelper {
    public static void doMcTechnicalModeIf() {
        if (LeavesConfig.modify.mcTechnicalMode) {
            doMcTechnicalMode();
        }
    }

    public static void doMcTechnicalMode() {
        com.mojang.logging.LogUtils.getLogger().warn("mc-technical-survival-mode no longer overrides Paper settings. "
            + "Review unsupported-settings, packet-limiter, item-validation and scoreboards in config/paper-global.yml "
            + "and entities.spawning in paper-world-defaults.yml. Set this legacy switch to false to silence this warning.");
    }

    public static void onWorldConfigCreate(WorldConfiguration config) {
        // Never override the world owner's Paper values.
    }
}
