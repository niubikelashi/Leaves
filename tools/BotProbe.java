import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.entity.bot.Bot;

public class BotProbe extends JavaPlugin implements Listener {
    private int breaks;
    @EventHandler public void onBreak(BlockBreakEvent event) {
        if (event.getPlayer() instanceof Bot && ++breaks == 1) event.setCancelled(true);
    }
    private void finish(boolean ok) {
        getLogger().info("PROBE_FINISH " + (ok ? "PASS" : "FAIL"));
    }
    private void archive(CommandSender sender) {
        var manager = Bukkit.getBotManager();
        var world = Bukkit.createWorld(new org.bukkit.WorldCreator("archive").type(org.bukkit.WorldType.FLAT));
        Bukkit.dispatchCommand(sender, "bot create Archive Archive archive 20 70 20");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            var bot = manager.getBot("Archive");
            if (bot == null) { finish(false); return; }
            bot.getInventory().setItem(9, new org.bukkit.inventory.ItemStack(Material.DIAMOND, 17));
            Bukkit.dispatchCommand(sender, "bot action Archive start break 1000 1 1");
            Bukkit.dispatchCommand(sender, "bot save Archive");
            Bukkit.getScheduler().runTaskLater(this, () -> {
                boolean saved = manager.getBot("Archive") == null && Bukkit.unloadWorld(world, true);
                Bukkit.createWorld(new org.bukkit.WorldCreator("archive").type(org.bukkit.WorldType.FLAT));
                boolean manual = saved && manager.getBot("Archive") == null;
                getLogger().info("PROBE_manual=" + manual);
                if (!manual) Bukkit.dispatchCommand(sender, "bot save Archive");
                Bukkit.dispatchCommand(sender, "bot create Archive Archive archive 20 70 20");
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    boolean reserved = manager.getBot("Archive") == null;
                    getLogger().info("PROBE_reserved=" + reserved);
                    if (!reserved) Bukkit.dispatchCommand(sender, "bot save Archive");
                    Bukkit.dispatchCommand(sender, "bot load Archive");
                    Bukkit.getScheduler().runTaskLater(this, () -> {
                        var restored = manager.getBot("Archive");
                        boolean items = restored != null && restored.getInventory().contains(Material.DIAMOND, 17);
                        boolean actions = restored != null && restored.getActionSize() == 1;
                        getLogger().info("PROBE_items=" + items + " actions=" + actions);
                        finish(manual && reserved && items && actions);
                    }, 10L);
                }, 100L);
            }, 10L);
        }, 100L);
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        var manager = Bukkit.getBotManager();
        if (Bukkit.getCommandMap().getCommand("bot") == null || manager == null) {
            getLogger().warning("PROBE_FAIL missing bot command or manager");
            finish(false);
            return true;
        }
        if (args.length > 0) {
            String phase = args[0];
            getLogger().info("PROBE_PHASE " + phase + " initial=" + manager.getBots().size());
            if (phase.equals("archive")) { archive(sender); return true; }
            if (phase.startsWith("empty")) {
                finish(manager.getBots().isEmpty());
                return true;
            }
            if (phase.equals("resume1")) {
                boolean restored = manager.getBots().size() == 1;
                if (restored) Bukkit.dispatchCommand(sender, "bot remove " + manager.getBots().iterator().next().getName());
                Bukkit.getScheduler().runTaskLater(this, () -> finish(restored && manager.getBots().isEmpty()), 10L);
                return true;
            }
            Bukkit.dispatchCommand(sender, "bot create Probe Probe world 512.5 70 512.5");
            Bukkit.dispatchCommand(sender, "leaves:bot create Other Other world 513.5 70 512.5");
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (phase.equals("disabled1")) finish(manager.getBots().isEmpty());
                else finish(manager.getBots().size() == 1);
            }, 100L);
            return true;
        }
        Bukkit.getPluginManager().registerEvents(this, this);
        var world = Bukkit.getWorlds().getFirst();
        world.getBlockAt(512, 69, 512).setType(Material.STONE);
        var target = world.getBlockAt(512, 71, 514);
        target.setType(Material.SLIME_BLOCK);
        Bukkit.dispatchCommand(sender, "bot create Probe Probe world 512.5 70 512.5");
        Bukkit.dispatchCommand(sender, "leaves:bot create Probe Probe world 512.5 70 512.5");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Bukkit.dispatchCommand(sender, "bot list");
            var bot = manager.getBot("Probe");
            if (manager.getBots().size() != 1 || bot == null || !bot.getClass().getSimpleName().equals("CraftBot")) {
                finish(false);
                return;
            }
            int age = bot.getTicksLived();
            Bukkit.dispatchCommand(sender, "bot action Probe start break 0 1 1");
            Bukkit.getScheduler().runTaskLater(this, () -> {
                boolean cancelled = breaks == 1 && target.getType() == Material.SLIME_BLOCK;
                Bukkit.dispatchCommand(sender, "bot action Probe start break 0 1 1");
                Bukkit.getScheduler().runTaskLater(this, () -> {
                    boolean ticking = world.isChunkLoaded(32, 32) && bot.getTicksLived() > age + 50;
                    getLogger().info("PROBE_BREAK count=" + breaks + " cancelled=" + cancelled + " block=" + target.getType() + " ticking=" + ticking);
                    Bukkit.dispatchCommand(sender, "bot remove Probe");
                    finish(cancelled && breaks == 2 && target.isEmpty() && ticking && manager.getBots().isEmpty());
                }, 80L);
            }, 20L);
        }, 100L);
        return true;
    }
}
