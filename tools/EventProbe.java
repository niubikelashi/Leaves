import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.SculkCatalystBlockEntity;
import net.minecraft.world.phys.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.entity.CraftLivingEntity;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import org.leavesmc.leaves.event.player.PlayerOperationLimitEvent;

// Disposable loopback world only. All observations are synchronous with actual game actions.
public final class EventProbe extends JavaPlugin implements Listener {
    private ServerLevel level;
    private final BlockPos origin = new BlockPos(4, 125, 4);
    private String mode = "";
    private boolean failed, fired, defaultShrink, forced;
    private int initial, dropped;
    private final List<String> limits = new ArrayList<>();
    private ServerPlayer miner;

    private void check(boolean result, String detail) {
        failed |= !result;
        getLogger().info((result ? "PROBE_OK " : "PROBE_FAIL ") + detail);
    }

    private ServerPlayer player() {
        var server = level.getServer();
        var profile = new GameProfile(UUID.randomUUID(), "EventProbe");
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        player.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), player, CommonListenerCookie.createInitial(profile, false)) {
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        };
        player.snapTo(4.5, 125, 4.5);
        return player;
    }

    @EventHandler public void protect(EntityResurrectEvent event) {
        if (event.getHand() == null) return;
        fired = true;
        defaultShrink = event.isShrink();
        if (mode.equals("save")) event.setShrink(false);
        if (mode.equals("veto")) event.setCancelled(true);
    }

    private Cow cow() {
        return level.getWorld().spawn(new Location(level.getWorld(), 4.5, 125, 4.5), Cow.class);
    }

    private void protect(String action) {
        mode = action;
        fired = false;
        var cow = cow();
        var stack = new ItemStack(Items.TOTEM_OF_UNDYING);
        ((CraftLivingEntity) cow).getHandle().setItemInHand(InteractionHand.OFF_HAND, stack);
        cow.damage(200);
        check(fired && defaultShrink && cow.isDead() == mode.equals("veto") && stack.getCount() == (mode.equals("consume") ? 0 : 1),
            "totem " + mode + " remaining=" + stack.getCount() + " dead=" + cow.isDead());
        cow.remove();
    }

    @EventHandler public void death(EntityDeathEvent event) {
        fired = true;
        if (mode.equals("veto")) return;
        initial = event.getRewardExp();
        dropped = event.getDroppedExp();
        if (mode.startsWith("dragon")) {
            if (mode.equals("dragonOverride")) event.setRewardExp(17);
            return;
        }
        if (mode.equals("cancel")) event.setCancelled(true);
        event.setDroppedExp(7);
        if (mode.equals("zero")) event.setRewardExp(0);
        else if (!mode.equals("linked")) event.setRewardExp(17);
        if (event instanceof PlayerDeathEvent playerEvent) {
            if (mode.equals("force") || mode.equals("deny")) playerEvent.setShouldDropExperience(mode.equals("force"));
            forced = playerEvent.forceUseEventDropStatus();
        }
    }

    private void death(String action, boolean player, boolean sculk) {
        mode = action;
        fired = forced = false;
        var pos = origin.below();
        level.setBlockAndUpdate(pos, (sculk ? Blocks.SCULK_CATALYST : Blocks.STONE).defaultBlockState());
        if (player) {
            var victim = player();
            victim.experienceLevel = 3;
            victim.die(level.damageSources().generic());
            check(forced == (mode.equals("force") || mode.equals("deny")), mode + " explicit=" + forced);
        } else {
            var victim = cow();
            victim.damage(200);
            check(victim.isDead() != action.equals("cancel") && initial > 0 && dropped == 0,
                mode + " natural reward=" + initial + " dropped=" + dropped + " dead=" + victim.isDead());
            victim.remove();
        }
        int charge = sculk ? ((SculkCatalystBlockEntity) level.getBlockEntity(pos)).getListener().getSculkSpreader().getCursors()
            .stream().mapToInt(cursor -> cursor.getCharge()).sum() : 0;
        int orbs = 0;
        for (var orb : level.getWorld().getEntitiesByClass(ExperienceOrb.class)) {
            orbs += orb.getExperience();
            orb.remove();
        }
        int expected = !sculk || mode.equals("cancel") || mode.equals("zero") ? 0 : mode.equals("linked") ? 7 : 17;
        check(fired && charge == expected && orbs == (mode.equals("force") || mode.equals("plain") ? 7 : 0),
            mode + " player=" + player + " charge=" + charge + " orbs=" + orbs);
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
    }

    private void dragon(String action) throws ReflectiveOperationException {
        mode = action;
        fired = false;
        var entity = level.getWorld().spawn(new Location(level.getWorld(), 4.5, 125, 4.5), EnderDragon.class);
        var dragon = (net.minecraft.world.entity.boss.enderdragon.EnderDragon) ((CraftLivingEntity) entity).getHandle();
        int natural = dragon.getExperienceReward(level, null);
        dragon.setHealth(0);
        dragon.die(level.damageSources().generic());
        check(fired && dropped == 500 && initial == natural, action + " dropped=" + dropped + " reward=" + initial + " natural=" + natural);
        var tick = dragon.getClass().getDeclaredMethod("tickDeath");
        tick.setAccessible(true);
        var pos = origin.above(19);
        int orbs = 0;
        for (int i = 1; i <= 200; i++) {
            if (i == 175) level.setBlockAndUpdate(pos, Blocks.SCULK_CATALYST.defaultBlockState());
            tick.invoke(dragon);
            for (var orb : level.getWorld().getEntitiesByClass(ExperienceOrb.class)) {
                var handle = (net.minecraft.world.entity.ExperienceOrb) ((org.bukkit.craftbukkit.entity.CraftEntity) orb).getHandle();
                orbs += handle.getValue() * handle.count;
                orb.remove();
            }
        }
        var catalyst = (SculkCatalystBlockEntity) level.getBlockEntity(pos);
        int charge = catalyst.getListener().getSculkSpreader().getCursors().stream().mapToInt(c -> c.getCharge()).sum();
        check(dragon.isRemoved() && orbs == 500 && charge == 0, action + " orbs=" + orbs + " late charge=" + charge);
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
    }

    @EventHandler public void limit(PlayerOperationLimitEvent event) {
        limits.add(event.getOperation() + ":" + event.getBlock().getX() + ":" + event.getPlayer().getUniqueId());
    }

    private boolean mine(ServerPlayer player, int x) {
        var pos = new BlockPos(x, 125, 7);
        level.setBlockAndUpdate(pos, Blocks.DIRT.defaultBlockState());
        player.gameMode.destroyAndAck(pos, x, "insta mine");
        return level.getBlockState(pos).isAir();
    }

    private boolean place(ServerPlayer player, int x) {
        var base = new BlockPos(x, 124, 9);
        level.setBlockAndUpdate(base, Blocks.STONE.defaultBlockState());
        var hit = new BlockHitResult(Vec3.atCenterOf(base), Direction.UP, base, false);
        var stack = player.getMainHandItem();
        stack.useOn(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit));
        return level.getBlockState(base.above()).is(Blocks.DIRT);
    }

    private void operations(boolean enable) {
        limits.clear();
        LeavesConfig.modify.playerOperationLimiter = enable;
        miner = player();
        var builder = player();
        builder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 5));
        miner.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 5));
        int x = enable ? 7 : 1;
        check(mine(miner, x) && mine(miner, x+1) != enable, "mine enabled=" + enable);
        check(place(builder, x) && place(builder, x+1) && place(builder, x+2) != enable && builder.getMainHandItem().getCount() == (enable ? 3 : 2),
            "place enabled=" + enable + " remaining=" + builder.getMainHandItem().getCount());
        check(place(miner, x+3) != enable && mine(builder, x+2) != enable, "mixed enabled=" + enable);
        check(limits.equals(enable ? List.of("MINE:8:" + miner.getUUID(), "PLACE:9:" + builder.getUUID(), "PLACE:10:" + miner.getUUID(), "MINE:9:" + builder.getUUID()) : List.of()),
            "limit signals=" + limits);
    }

    private int vetoes;

    @EventHandler public void vetoBreak(org.bukkit.event.block.BlockBreakEvent event) {
        if (event.getBlock().getX() == 13) { event.setCancelled(true); vetoes++; }
    }

    @EventHandler public void vetoPlace(org.bukkit.event.block.BlockPlaceEvent event) {
        if (event.getBlock().getX() == 13) { event.setCancelled(true); vetoes++; }
    }

    private void protection() {
        var builder = player();
        builder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 5));
        check(!mine(player(), 13) && !place(builder, 13) && builder.getMainHandItem().getCount() == 5 && vetoes == 2 && limits.size() == 4,
            "Paper cancellations=" + vetoes + " remaining=" + builder.getMainHandItem().getCount());
        var mixed = player();
        mixed.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 5));
        check(place(mixed, 14) && !mine(mixed, 14) && limits.size() == 5 && limits.getLast().equals("MINE:14:" + mixed.getUUID()),
            "first place blocks first mine");
    }

    private void finish(Throwable error) {
        if (error != null) { error.printStackTrace(); failed = true; }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
            level.getChunkAt(origin);
            Bukkit.getPluginManager().registerEvents(this, this);
            for (String action : List.of("consume", "save", "veto")) protect(action);
            operations(false);
            operations(true);
            protection();
            for (String action : List.of("plain", "reward", "cancel", "linked", "zero")) death(action, false, !action.equals("plain"));
            for (String action : List.of("plain", "reward", "force", "deny", "cancel")) death(action, true, !action.equals("plain") && !action.equals("deny"));
            dragon("dragonDefault");
            dragon("dragonOverride");
            Bukkit.getScheduler().runTaskLater(this, () -> {
                try {
                    check(mine(miner, 12) && limits.size() == 5, "next tick allows mining");
                    finish(null);
                } catch (Throwable error) { finish(error); }
            }, 2L);
        } catch (Throwable error) { finish(error); }
        return true;
    }
}
