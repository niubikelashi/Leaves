import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Barrel;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** A freshly generated flat chunk must not be mistaken for a successful read. */
public final class RegionProbe extends JavaPlugin {
    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            boolean write = args[0].equals("write");
            if (!write && !args[0].equals("read")) throw new IllegalArgumentException();
            World world = Bukkit.getWorlds().getFirst();
            List<Material> palette = new ArrayList<>();
            for (String suffix : List.of("_WOOL", "_CONCRETE", "_TERRACOTTA", "_STAINED_GLASS", "_GLAZED_TERRACOTTA")) {
                for (var dye : org.bukkit.DyeColor.values()) {
                    palette.add(Material.valueOf(dye.name() + suffix));
                }
            }
            int cx = -3;
            for (int count : new int[]{1, 16, 17, 32, 33, 64, 65}) {
                int x = cx * 16;
                for (int i = 0; i < 4096; i++) {
                    var block = world.getBlockAt(x + (i & 15), 128 + (i >> 8), (i >> 4) & 15);
                    var expected = palette.get((i * 37 + 13) % count);
                    if (write) block.setType(expected, false);
                    if (block.getType() != expected) throw new AssertionError(block + " expected " + expected);
                }
                getLogger().info("PROBE_OK " + args[0] + " chunk=" + cx++ + " states=" + count + " cells=4096");
            }
            for (int x : new int[]{-1, 0}) {
                var block = world.getBlockAt(x, 145, -1);
                if (write) {
                    block.setType(Material.BARREL, false);
                    var barrel = (Barrel) block.getState();
                    barrel.setCustomName("border_" + x);
                    if (!barrel.update()) throw new AssertionError("barrel update");
                    barrel.getInventory().setItem(26, new ItemStack(Material.DIAMOND, 19 + x));
                }
                var saved = (Barrel) block.getState();
                if (!("border_" + x).equals(saved.getCustomName()) || !new ItemStack(Material.DIAMOND, 19 + x).equals(saved.getInventory().getItem(26))) {
                    throw new AssertionError("barrel data at " + x);
                }
                getLogger().info("PROBE_OK barrel " + x);
            }
            if (write) world.save();
            getLogger().info("PROBE_FINISH PASS");
        } catch (Throwable error) {
            error.printStackTrace();
            getLogger().severe("PROBE_FINISH FAIL " + error);
        }
        return true;
    }
}
