import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public class BotProbe extends JavaPlugin {
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (Bukkit.getCommandMap().getCommand("bot") == null || Bukkit.getBotManager() == null) {
            getLogger().warning("PROBE_FAIL missing bot command or manager");
            getLogger().warning("PROBE_FINISH FAIL");
            return true;
        }
        Bukkit.dispatchCommand(sender, "bot create Probe Probe world 128 70 128");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Bukkit.dispatchCommand(sender, "bot list");
            var bots = Bukkit.getBotManager().getBots();
            boolean valid = bots.size() == 1 && bots.iterator().next().getClass().getSimpleName().equals("CraftBot");
            getLogger().info("PROBE_FINISH " + (valid ? "PASS" : "FAIL"));
        }, 100L);
        return true;
    }
}
