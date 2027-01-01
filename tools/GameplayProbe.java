import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.world.Container;
import org.bukkit.craftbukkit.util.CraftMagicNumbers;
import org.bukkit.Material;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.*;
import net.minecraft.world.item.trading.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

// Runs on a disposable loopback server, never on a persistent world.
public final class GameplayProbe extends JavaPlugin implements Listener {
    private ServerLevel level;
    private boolean fail, veto, vetoTrade;
    private int moves, trades;
    private final BlockPos origin = new BlockPos(3, 120, 3);
    private void check(boolean ok, String message) {
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + message);
        fail |= !ok;
    }
    @EventHandler public void move(InventoryMoveItemEvent event) {
        if (veto) { moves++; event.setCancelled(true); }
    }
    @EventHandler public void trade(io.papermc.paper.event.player.PlayerTradeEvent event) {
        trades++;
        if (vetoTrade) event.setCancelled(true);
    }
    private void command(String sub) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "leaves counter" + sub);
    }
    private long count(DyeColor color) throws Exception {
        Class<?> type = Class.forName("org.leavesmc.leaves.util.HopperCounter");
        return (long) type.getMethod("getTotalItems").invoke(type.getMethod("getCounter", DyeColor.class).invoke(null, color));
    }
    private HopperBlockEntity hopper(BlockPos pos, Block wool, int amount) {
        level.setBlockAndUpdate(pos.below(), wool.defaultBlockState());
        level.setBlockAndUpdate(pos, Blocks.HOPPER.defaultBlockState());
        var hopper = (HopperBlockEntity) level.getBlockEntity(pos);
        hopper.setItem(0, new ItemStack(Items.DIAMOND, amount));
        return hopper;
    }
    private void push(HopperBlockEntity hopper) {
        hopper.setCooldown(0);
        HopperBlockEntity.pushItemsTick(level, hopper.getBlockPos(), hopper.getBlockState(), hopper);
    }
    private void counters() throws Exception {
        var cfg = LeavesConfig.modify.hopperCounter;
        var red = hopper(origin, CraftMagicNumbers.getBlock(Material.RED_WOOL), 7);
        red.setItem(1, new ItemStack(Items.STICK, 2));
        var blue = hopper(origin.east(3), CraftMagicNumbers.getBlock(Material.BLUE_WOOL), 5);
        cfg.enable = true;
        push(red);
        check(red.getItem(0).getCount() == 7, "runtime initially disabled");
        command(""); command(" enable");
        push(red); push(blue);
        check(red.isEmpty() && blue.isEmpty(), "counter consumed input");
        if (!red.isEmpty()) return;
        command(" red"); command(" blue realtime");
        check(count(DyeColor.RED) == 9 && count(DyeColor.BLUE) == 5, "red=9 blue=5");
        command(" red reset");
        check(count(DyeColor.RED) == 0 && count(DyeColor.BLUE) == 5, "single reset");
        command(" reset");
        check(count(DyeColor.BLUE) == 0, "all reset");
        var top = origin.above();
        level.setBlockAndUpdate(top, Blocks.CHEST.defaultBlockState());
        var source = (Container) level.getBlockEntity(top);
        source.setItem(0, new ItemStack(Items.IRON_INGOT, 12));
        push(red);
        check(source.getItem(0).getCount() == 11 && red.getItem(0).getCount() == 1, "normal speed");
        cfg.unlimitedSpeed = true;
        veto = true;
        push(red);
        check(moves > 0 && source.getItem(0).getCount() == 11 && count(DyeColor.RED) == 1, "veto moves=" + moves);
        veto = false;
        push(red);
        check(source.isEmpty() && red.isEmpty() && count(DyeColor.RED) == 12, "unlimited drain");
        cfg.enable = false;
        red.setItem(0, new ItemStack(Items.STONE, 3)); push(red);
        check(!red.isEmpty(), "config disable");
        cfg.enable = true;
        command(" disable"); push(red);
        check(!red.isEmpty() && count(DyeColor.RED) == 12, "command disable");
    }
    private ServerPlayer traveler;
    private String mode;
    private boolean teleportEvent;

    @EventHandler public void teleport(org.bukkit.event.player.PlayerTeleportEvent event) {
        if (event.getPlayer() != traveler.getBukkitEntity()) return;
        teleportEvent = true;
        if (mode.equals("cancel")) event.setCancelled(true);
        if (mode.equals("switch")) traveler.containerMenu = replacement;
    }
    private MerchantMenu replacement;
    private void merchant(String mode) {
        this.mode = mode;
        boolean force = !mode.equals("normal");
        boolean temporary = mode.equals("force") || mode.equals("toggle");
        var server = level.getServer();
        var profile = new GameProfile(UUID.randomUUID(), "TradeProbe");
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        player.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), player, CommonListenerCookie.createInitial(profile, false)) {
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        };
        var villager = (Villager) ((org.bukkit.craftbukkit.entity.CraftVillager) level.getWorld().spawn(new org.bukkit.Location(level.getWorld(), 3, 120, 3), org.bukkit.entity.Villager.class)).getHandle();
        villager.snapTo(3, 120, 3);
        var offer = new MerchantOffer(new ItemCost(Items.EMERALD), new ItemStack(Items.DIAMOND), 1, 2, 0F);
        villager.getOffers().clear(); villager.getOffers().add(offer);
        villager.setTradingPlayer(player);
        var menu = new MerchantMenu(1, player.getInventory(), villager);
        player.containerMenu = menu;
        player.snapTo(40, 120, 3);
        LeavesConfig.modify.oldMC.voidTrade = false;
        check(!menu.stillValid(player), "ordinary far invalid");
        LeavesConfig.modify.oldMC.voidTrade = true;
        check(menu.stillValid(player), "void far valid");
        LeavesConfig.modify.forceVoidTrade = force;
        var gate = origin.south(8);
        level.setBlockAndUpdate(gate, Blocks.END_GATEWAY.defaultBlockState());
        ((TheEndGatewayBlockEntity) level.getBlockEntity(gate)).setExitPosition(origin, true);
        var destination = ((EndGatewayBlock) Blocks.END_GATEWAY).getPortalDestination(level, player, gate);
        traveler = player;
        teleportEvent = false;
        replacement = new MerchantMenu(2, player.getInventory(), villager);
        var arrived = player.teleport(destination);
        check(teleportEvent && (arrived == null) == mode.equals("cancel"), "gateway event " + mode);
        if (mode.equals("switch")) {
            check(player.containerMenu == replacement, "menu replaced");
            menu = replacement;
        }
        menu.getSlot(0).set(new ItemStack(Items.EMERALD, 2));
        var result = menu.getSlot(2);
        int before = trades;
        vetoTrade = true;
        var rejected = result.getItem().copy();
        result.onTake(player, rejected);
        check(rejected.isEmpty() && trades == before + 1 && menu.getSlot(0).getItem().getCount() == 2 && !offer.isOutOfStock(), "trade veto");
        vetoTrade = false;
        var bought = result.remove(1);
        result.onTake(player, bought);
        check(bought.is(Items.DIAMOND) && menu.getSlot(0).getItem().getCount() == 1 && offer.isOutOfStock() && trades == before + 2, "trade payment and stock");
        check(offer.getUses() == (temporary ? 0 : 1) && villager.getVillagerXp() == (temporary ? 0 : 2), "mode=" + mode + " uses=" + offer.getUses() + " xp=" + villager.getVillagerXp());
        if (mode.equals("toggle")) {
            LeavesConfig.modify.forceVoidTrade = false;
            check(menu.stillValid(player) && !offer.isOutOfStock(), "toggle releases temporary stock");
            menu.getSlot(0).set(new ItemStack(Items.EMERALD));
            var second = result.remove(1);
            result.onTake(player, second);
            check(second.is(Items.DIAMOND) && menu.getSlot(0).getItem().isEmpty()
                && offer.getUses() == 1 && villager.getVillagerXp() == 2, "toggle restores normal settlement");
            temporary = false;
        }
        villager.setTradingPlayer(null);
        check(!menu.stillValid(player) && offer.isOutOfStock() != temporary, "close resets temporary uses only");
    }
    private void redstone(boolean delayed) {
        LeavesConfig.modify.oldMC.copperBulb1gt = delayed;
        LeavesConfig.modify.oldMC.crafter1gt = delayed;
        var bulb = origin.south(4).east(delayed ? 6 : 0);
        var crafter = bulb.east(2);
        level.setBlockAndUpdate(bulb, CraftMagicNumbers.getBlock(Material.COPPER_BULB).defaultBlockState());
        level.setBlockAndUpdate(crafter, Blocks.CRAFTER.defaultBlockState());
        var input = (Container) level.getBlockEntity(crafter);
        input.setItem(0, new ItemStack(Items.OAK_LOG));
        level.setBlockAndUpdate(bulb.east(), Blocks.REDSTONE_BLOCK.defaultBlockState());
        long start = level.getGameTime();
        new Runnable() {
            long light = -1, craft = -1;
            public void run() {
                try {
                    long delta = level.getGameTime() - start;
                    if (light < 0 && level.getBlockState(bulb).getValue(CopperBulbBlock.LIT)) light = delta;
                    if (craft < 0 && input.isEmpty()) craft = delta;
                    if (delta < 5) { Bukkit.getScheduler().runTaskLater(GameplayProbe.this, this, 1); return; }
                    check(light == (delayed ? 1 : 0) && craft == (delayed ? 1 : 4), "delayed=" + delayed + " bulb=" + light + " craft=" + craft);
                    if (!delayed) redstone(true); else finish();
                } catch (Throwable t) { t.printStackTrace(); fail = true; finish(); }
            }
        }.run();
    }
    private void finish() { getLogger().info("PROBE_FINISH " + (fail ? "FAIL" : "PASS")); }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender)) return false;
        Bukkit.getPluginManager().registerEvents(this, this);
        level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        level.getWorld().setChunkForceLoaded(0, 0, true);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { counters(); } catch (Throwable t) { t.printStackTrace(); fail = true; }
            try { for (String test : new String[]{"normal", "force", "cancel", "switch", "toggle"}) merchant(test); } catch (Throwable t) { t.printStackTrace(); fail = true; }
            try { redstone(false); } catch (Throwable t) { t.printStackTrace(); fail = true; finish(); }
        }, 15);
        return true;
    }
}
