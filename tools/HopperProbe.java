import java.lang.reflect.Method;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.util.CraftMagicNumbers;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.util.HopperCounter;

// Disposable, force-loaded flat world; no player connections.
public final class HopperProbe extends JavaPlugin implements Listener {
    private final BlockPos pos = new BlockPos(4, 120, 4);
    private ServerLevel level;
    private boolean fail, veto, watch;
    private String mode = "";
    private int moves, neighbors, merged, pickups;
    private Source source;
    private HopperBlockEntity hopper;
    private MinecartHopper cart;
    private org.bukkit.entity.minecart.StorageMinecart chestCart;
    private boolean teleported;
    private org.bukkit.World nether;

    private class Source extends BarrelBlockEntity {
        int removed;
        Source() { super(pos.above(), HopperProbe.this.level.getBlockState(pos.above())); }
        @Override public ItemStack removeItem(int slot, int count) {
            removed++;
            return super.removeItem(slot, count);
        }
    }
    private void check(boolean ok, String note) {
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + note);
        fail |= !ok;
    }
    @EventHandler public void move(InventoryMoveItemEvent e) {
        moves++;
        switch (mode) {
            case "split" -> level.setBlockAndUpdate(pos.above(), Blocks.AIR.defaultBlockState());
            case "teleport" -> teleported = chestCart.teleport(new org.bukkit.Location(nether, 4.5, 120, 4.5));
            case "cancel" -> e.setCancelled(true);
            case "swap" -> e.setItem(new org.bukkit.inventory.ItemStack(Material.DIAMOND, 3));
            case "resize" -> e.setItem(new org.bukkit.inventory.ItemStack(Material.STICK, 1));
            case "equal" -> e.setItem(e.getItem().clone());
            case "rewrite" -> e.getSource().setItem(0, new org.bukkit.inventory.ItemStack(Material.APPLE, 7));
        }
    }
    @EventHandler public void merge(ItemMergeEvent e) { merged++; e.setCancelled(veto); }
    @EventHandler public void pickup(InventoryPickupItemEvent e) { pickups++; e.setCancelled(veto); }
    @EventHandler public void physics(BlockPhysicsEvent e) {
        if (watch && e.getSourceBlock().getX() == pos.getX() && e.getSourceBlock().getY() == pos.getY()
            && e.getSourceBlock().getZ() == pos.getZ() && e.getBlock().getY() == pos.getY() - 1) neighbors++;
    }
    private void place(boolean locked) {
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pos.east(), (locked ? Blocks.REDSTONE_BLOCK : Blocks.AIR).defaultBlockState());
        neighbors = 0;
        watch = true;
        level.setBlockAndUpdate(pos, Blocks.HOPPER.defaultBlockState().setValue(HopperBlock.ENABLED, !locked));
        watch = false;
        hopper = (HopperBlockEntity) level.getBlockEntity(pos);
        check(level.getBlockState(pos).getValue(HopperBlock.ENABLED) != locked && (locked ? neighbors == 0 : neighbors > 0),
            "place locked=" + locked + " neighbor updates=" + neighbors);
    }
    private void reset(String behavior, int amount) {
        mode = behavior;
        source.clearContent();
        hopper.clearContent();
        source.setItem(0, new ItemStack(Items.STICK, amount));
        source.removed = moves = 0;
    }
    private void pull(String behavior, int amount, int initial, int left, int received, int removes) {
        reset(behavior, amount);
        Item target = mode.equals("swap") ? Items.DIAMOND : Items.STICK;
        if (initial > 0) {
            hopper.setItem(0, new ItemStack(target, initial));
            for (int i = 1; i < 5; i++) hopper.setItem(i, new ItemStack(Items.STONE, 64));
        }
        HopperBlockEntity.suckInItems(level, hopper);
        ItemStack from = source.getItem(0), to = hopper.getItem(0);
        check(moves == 1 && from.getCount() == left && (left == 0 || from.is(mode.equals("rewrite") ? Items.APPLE : Items.STICK))
            && to.getCount() == initial + received && (to.isEmpty() || to.is(target)) && source.removed == removes,
            "vanilla=" + LeavesConfig.fix.vanillaHopper + " mode=" + mode + " initial=" + initial + " left=" + from + " dest=" + to + " removes=" + source.removed + " events=" + moves);
    }
    private void tick() {
        hopper.setCooldown(0);
        HopperBlockEntity.pushItemsTick(level, pos, hopper.getBlockState(), hopper);
    }
    private void transfers() {
        level.setBlockAndUpdate(pos.above(), Blocks.BARREL.defaultBlockState());
        source = new Source();
        level.setBlockEntity(source);
        level.paperConfig().hopper.amount = 3;
        reset("", 3);
        tick();
        check(source.getItem(0).getCount() == 3 && hopper.isEmpty() && moves == 0, "locked no transfers");
        level.setBlockAndUpdate(pos.east(), Blocks.AIR.defaultBlockState());
        LeavesConfig.fix.vanillaHopper = false;
        pull("normal", 3, 0, 0, 3, 0);
        LeavesConfig.fix.vanillaHopper = true;
        pull("normal", 5, 0, 2, 3, 0);
        pull("normal", 3, 0, 0, 3, 1);
        pull("normal", 3, 63, 2, 1, 1);
        pull("normal", 3, 64, 3, 0, 1);
        pull("cancel", 3, 0, 3, 0, 0);
        pull("equal", 3, 0, 0, 3, 1);
        pull("swap", 3, 0, 3, 3, 0);
        pull("swap", 3, 63, 3, 1, 0);
        pull("resize", 3, 0, 3, 1, 0);
        pull("rewrite", 3, 0, 7, 0, 0);
        level.setBlockAndUpdate(pos.below(), CraftMagicNumbers.getBlock(Material.RED_WOOL).defaultBlockState());
        LeavesConfig.modify.hopperCounter.enable = true;
        LeavesConfig.modify.hopperCounter.unlimitedSpeed = true;
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "leaves counter enable");
        var counter = HopperCounter.getCounter(DyeColor.RED);
        reset("normal", 6);
        tick();
        check(counter.getTotalItems() == 6 && source.isEmpty() && hopper.isEmpty(), "wool counts 6 once");
        reset("swap", 3);
        for (int round = 1; round <= 2; round++) {
            tick();
            check(moves == round && counter.getTotalItems() == 6 + 3 * round && source.getItem(0).getCount() == 3 && hopper.isEmpty(),
                "wool replacement round=" + round + " events=" + moves + " total=" + counter.getTotalItems());
        }
        reset("cancel", 3);
        tick();
        check(moves == 1 && counter.getTotalItems() == 12 && source.getItem(0).getCount() == 3, "wool cancelled");
        mode = "";
        source.clearContent();
        LeavesConfig.modify.hopperCounter.enable = false;
        level.paperConfig().hopper.amount = 1;
    }
    private void invalidation() {
        var top = pos.above();
        var side = top.east();
        level.setBlockAndUpdate(top, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(side, Blocks.CHEST.defaultBlockState());
        level.setBlockAndUpdate(top, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.TYPE,
            net.minecraft.world.level.block.state.properties.ChestType.LEFT));
        var neighbor = (net.minecraft.world.Container) level.getBlockEntity(side);
        for (String operation : new String[]{"normal", "split"}) {
            mode = operation;
            hopper.clearContent();
            moves = 0;
            neighbor.setItem(0, new ItemStack(Items.STICK, 1));
            HopperBlockEntity.suckInItems(level, hopper);
            boolean split = operation.equals("split");
            check(moves == 1 && level.getBlockState(top).isAir() == split && neighbor.getItem(0).getCount() == (split ? 1 : 0)
                && hopper.getItem(0).getCount() == (split ? 0 : 1), "double chest " + mode + " source=" + neighbor.getItem(0) + " hopper=" + hopper.getItem(0));
        }
        neighbor.clearContent();
        level.setBlockAndUpdate(side, Blocks.AIR.defaultBlockState());
        hopper.clearContent();
        nether = Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == org.bukkit.World.Environment.NETHER).findFirst().orElseThrow();
        nether.getChunkAt(0, 0);
        var vehicle = new net.minecraft.world.entity.vehicle.minecart.MinecartChest(EntityTypes.CHEST_MINECART, level);
        vehicle.setPos(4.5, 121, 4.5);
        vehicle.setItem(0, new ItemStack(Items.STICK, 1));
        level.addFreshEntity(vehicle);
        chestCart = (org.bukkit.entity.minecart.StorageMinecart) vehicle.getBukkitEntity();
        mode = "teleport";
        moves = 0;
        HopperBlockEntity.suckInItems(level, hopper);
        check(moves == 1 && teleported && vehicle.isRemoved() && chestCart.getWorld() == nether
            && chestCart.getInventory().contains(Material.STICK, 1) && hopper.isEmpty(),
            "source cart changed dimension=" + teleported + " old removed=" + vehicle.isRemoved() + " hopper=" + hopper.getItem(0));
        mode = "";
        hopper.clearContent();
    }
    private ItemEntity drop(int size) {
        var item = new ItemEntity(level, 4.5, 121.1, 4.5, new ItemStack(Items.STICK, size));
        level.addFreshEntity(item);
        return item;
    }
    private void ground() {
        level.setBlockAndUpdate(pos.above(), Blocks.STONE.defaultBlockState());
        var item = drop(4);
        LeavesConfig.modify.oldMC.oldHopperSuckInBehavior = false;
        HopperBlockEntity.suckInItems(level, hopper);
        check(!item.isRemoved() && hopper.isEmpty() && pickups == 0, "solid cover blocks");
        LeavesConfig.modify.oldMC.oldHopperSuckInBehavior = true;
        veto = true;
        HopperBlockEntity.suckInItems(level, hopper);
        check(!item.isRemoved() && hopper.isEmpty() && pickups == 1, "solid cover veto");
        veto = false;
        HopperBlockEntity.suckInItems(level, hopper);
        check(item.isRemoved() && hopper.getItem(0).getCount() == 4 && pickups == 2, "solid cover old pickup");
        item.discard();
        hopper.clearContent();
    }
    private void mergeItems(boolean ordered, boolean cancel) throws Exception {
        LeavesConfig.modify.followTickSequenceMerge = ordered;
        veto = cancel;
        merged = 0;
        var a = drop(1);
        var b = drop(5);
        Method method = ItemEntity.class.getDeclaredMethod("tryToMerge", ItemEntity.class);
        method.setAccessible(true);
        method.invoke(a, b);
        check(merged == 1 && (cancel ? !a.isRemoved() && !b.isRemoved() && a.getItem().getCount() == 1 && b.getItem().getCount() == 5
            : (ordered ? a : b).getItem().getCount() == 6 && (ordered ? b : a).isRemoved()), "merge tick order=" + ordered + " veto=" + cancel);
        a.discard(); b.discard(); veto = false;
    }
    private void minecart() {
        var base = pos.east(5);
        level.setBlockAndUpdate(base.below(), Blocks.STONE.defaultBlockState());
        cart = new MinecartHopper(EntityTypes.HOPPER_MINECART, level);
        cart.setPos(9.5, 120, 4.5);
        level.addFreshEntity(cart);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            var item = new ItemEntity(level, 9.5, 120.1, 4.5, new ItemStack(Items.STICK, 2));
            level.addFreshEntity(item);
            Bukkit.getScheduler().runTaskLater(this, () -> {
                check(level.players().isEmpty() && item.isRemoved() && cart.getItem(0).getCount() == 2, "ticketed cart without players ticks=" + cart.tickCount);
                getLogger().info("PROBE_FINISH " + (fail ? "FAIL" : "PASS"));
            }, 4);
        }, 230);
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender)) return false;
        Bukkit.getPluginManager().registerEvents(this, this);
        level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        level.getWorld().setChunkForceLoaded(0, 0, true);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                place(false); place(true); transfers(); invalidation(); ground();
                mergeItems(false, false); mergeItems(true, false); mergeItems(true, true);
                minecart();
            } catch (Throwable t) { t.printStackTrace(); getLogger().info("PROBE_FINISH FAIL"); }
        }, 20);
        return true;
    }
}
