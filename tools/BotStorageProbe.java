import java.nio.file.*;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.*;
import org.leavesmc.leaves.event.bot.BotLoadEvent;

public class BotStorageProbe extends JavaPlugin implements Listener {
    private boolean cancel, failed, seen;
    @EventHandler public void intercept(BotLoadEvent e) {
        seen = true;
        if (cancel) e.setCancelled(true);
    }
    private void check(String label, boolean pass) {
        failed |= !pass;
        getLogger().info("PROBE_CHECK " + label + "=" + pass);
    }
    private void finish() { getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS")); }
    private static Path data(String name) { return Path.of("world/fakeplayerdata/" + BotUtil.getBotUUID(name) + ".dat"); }
    private static boolean saved(String name) { return BotList.INSTANCE.getSavedBotList().contains(name) && Files.isRegularFile(data(name)); }
    private static boolean present(String name) { return BotList.INSTANCE.getBotByName("Z" + name + "X") != null; }
    private static void run(String command) { Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bot " + command); }
    private void later(Runnable task, int ticks) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { task.run(); } catch (Throwable e) { e.printStackTrace(); failed = true; finish(); }
        }, ticks);
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            Bukkit.getPluginManager().registerEvents(this, this);
            if (args[0].equals("paused")) {
                check("pendingNotLoaded", saved("Keep") && BotList.INSTANCE.bots.isEmpty());
                run("create Short Short world 25 70 25");
                later(() -> { check("nonresidentActive", present("Short")); finish(); }, 100);
                return true;
            }
            if (args[0].equals("resume")) {
                check("residentOnly", present("Keep") && !present("Short") && !saved("Short") && !saved("Keep"));
                finish();
                return true;
            }
            var world = Bukkit.getWorlds().getFirst();
            world.getBlockAt(512,69,512).setType(Material.STONE);
            world.getBlockAt(512,71,514).setType(Material.SLIME_BLOCK);
            var extra = Bukkit.createWorld(new WorldCreator("storage_extra").type(WorldType.FLAT));
            Path legacy = Path.of("world/players/stats/ZKeepX.json");
            Files.createDirectories(legacy.getParent());
            Files.writeString(legacy, "{}");
            run("create Keep Keep world 512.5 70 512.5");
            run("create Lost Lost storage_extra 20 70 20");
            run("create Verify Verify world 25 70 25");
            later(() -> {
                check("created", present("Keep") && present("Lost") && present("Verify"));
                check("legacyStats", Files.isRegularFile(legacy));
                run("action ZKeepX start break 0 1 1");
                LeavesConfig.modify.fakeplayer.enable = false;
                later(() -> {
                    check("directDisable", world.getBlockAt(512,71,514).getType() == Material.SLIME_BLOCK);
                    LeavesConfig.modify.fakeplayer.enable = true;
                    check("worldSaved", Bukkit.unloadWorld(extra, true) && saved("Lost"));
                    check("unavailable", BotList.INSTANCE.loadNewBot("Lost") == null && saved("Lost"));
                    var restored = Bukkit.createWorld(new WorldCreator("storage_extra").type(WorldType.FLAT));
                    check("worldRetry", present("Lost") && BotList.INSTANCE.getBotByName("ZLostX").level().getWorld() == restored && !saved("Lost"));
                    run("save ZVerifyX");
                    later(() -> {
                        try {
                            check("saved", saved("Verify"));
                            cancel = true;
                            check("cancel", BotList.INSTANCE.loadNewBot("Verify") == null && seen && saved("Verify"));
                            cancel = false;
                            Path file = data("Verify");
                            var original = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
                            var bad = original.copy();
                            bad.store("UUID", UUIDUtil.CODEC, UUID.randomUUID());
                            NbtIo.writeCompressed(bad, file);
                            check("uuidMismatch", BotList.INSTANCE.loadNewBot("Verify") == null && saved("Verify"));
                            Files.writeString(file, "broken");
                            check("corrupt", BotList.INSTANCE.loadNewBot("Verify") == null && saved("Verify"));
                            NbtIo.writeCompressed(original, file);
                            check("retry", BotList.INSTANCE.loadNewBot("Verify") != null && present("Verify") && !Files.exists(file) && !BotList.INSTANCE.getSavedBotList().contains("Verify"));
                            run("remove ZVerifyX");
                            run("remove ZLostX");
                            check("onlyKeep", BotList.INSTANCE.bots.size() == 1 && present("Keep"));
                        } catch (Throwable e) { e.printStackTrace(); failed = true; }
                        finish();
                    }, 10);
                }, 20);
            }, 100);
        } catch (Throwable e) { e.printStackTrace(); failed = true; finish(); }
        return true;
    }
}
