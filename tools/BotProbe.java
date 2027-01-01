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
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        var manager = Bukkit.getBotManager();
        if (Bukkit.getCommandMap().getCommand("bot") == null || manager == null) {
            getLogger().warning("PROBE_FAIL missing bot command or manager");
            finish(false);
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
