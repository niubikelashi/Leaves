import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.BoundingBox;

public final class PerfProbe extends JavaPlugin {
    private void sample(String phase, int round, long start, long digest) {
        long ns = System.nanoTime() - start;
        getLogger().info("PROBE_SAMPLE " + phase + " " + round + " " + ns + " " + digest);
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            World w = Bukkit.getWorlds().getFirst();
            if (w.getSeed() != 2641001L) throw new AssertionError("seed");
            long start = System.nanoTime(), terrain = 1;
            for (int x = 256; x < 258; x++) for (int z = -258; z < -256; z++) {
                if (x == 256 && z == -258 && w.isChunkGenerated(x, z)) throw new AssertionError("warm chunk");
                var chunk = w.getChunkAt(x, z);
                for (int i = 0; i < 16; i++) for (int j = 0; j < 16; j++) {
                    int y = w.getHighestBlockYAt(x * 16 + i, z * 16 + j);
                    terrain = 31 * terrain + y;
                    terrain = 31 * terrain + chunk.getBlock(i, y, j).getType().name().hashCode();
                }
            }
            sample("terrain", 0, start, terrain);
            var mobs = new ArrayList<Zombie>();
            for (int i = 0; i < 64; i++) {
                var at = new Location(w, 4096.5 + i % 8, 260, -4127.5 + i / 8);
                w.getBlockAt(at.clone().subtract(0, 1, 0)).setType(Material.STONE, false);
                mobs.add(w.spawn(at, Zombie.class, false, z -> { z.setAI(false); z.setAdult(); z.setSilent(true); }));
            }
            var area = new BoundingBox(4096, 259, -4128, 4104, 264, -4120);
            var helmet = new ItemStack(Material.IRON_HELMET);
            for (int r = 0; r < 9; r++) {
                long hits = 0;
                start = System.nanoTime();
                for (int j = 0; j < 1000; j++) hits += w.getNearbyEntities(area, e -> e instanceof Zombie).size();
                sample("query", r, start, hits);
                if (hits != 64000) throw new AssertionError("query count " + hits);
                long digest = 0;
                start = System.nanoTime();
                for (int j = 0; j < 64; j++) for (var z : mobs) {
                    var eq = z.getEquipment();
                    eq.setHelmet((j & 1) == 0 ? helmet : null, true);
                    if (eq.getHelmet().getType() == Material.IRON_HELMET) digest++;
                }
                sample("equipment", r, start, digest);
                if (digest != 2048) throw new AssertionError("equipment count " + digest);
                long collisions = 0;
                start = System.nanoTime();
                for (int j = 0; j < 128; j++) for (var z : mobs) {
                    if (z.wouldCollideUsing(z.getBoundingBox().shift(0, -(j & 1), 0))) collisions++;
                }
                sample("collision", r, start, collisions);
                if (collisions != 4096) throw new AssertionError("collision count " + collisions);
            }
            mobs.forEach(Entity::remove);
            getLogger().info("PROBE_FINISH PASS");
        } catch (Throwable t) {
            t.printStackTrace();
            getLogger().info("PROBE_FINISH FAIL " + t);
        }
        return true;
    }
}
