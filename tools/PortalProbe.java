import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import java.util.UUID;
import net.minecraft.core.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.boss.enderdragon.*;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.block.state.pattern.BlockPattern;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

public class PortalProbe extends JavaPlugin implements Listener {
    private ServerLevel world, end, nether;
    private boolean failed;
    private int mode, tickets, calls, checks;
    private float pitch;
    private final BlockPos origin = new BlockPos(78, 100, 4);
    private final BlockPos near = new BlockPos(4, 100, 4);
    private void check(boolean pass, String text) {
        failed |= !pass;
        getLogger().info((pass ? "PROBE_OK " : "PROBE_FAIL ") + text);
    }
    private ServerPlayer player(ServerLevel level) {
        var profile = new GameProfile(UUID.randomUUID(), "Probe");
        var server = level.getServer();
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault()) {
            @Override public void placePortalTicket(BlockPos pos) { tickets++; super.placePortalTicket(pos); }
        };
        player.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), player, CommonListenerCookie.createInitial(profile, false)) {
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        };
        return player;
    }
    @EventHandler public void exit(EntityPortalExitEvent event) {
        calls++;
        if (mode == 1) event.setCancelled(true);
        if (mode == 2) {
            event.setTo(new org.bukkit.Location(world.getWorld(), 15, 120, 15, 34, 7));
            event.setAfter(new org.bukkit.util.Vector(.1, .2, .3));
        }
    }
    @EventHandler public void portal(EntityPortalEvent event) {
        pitch = event.getTo().getPitch();
        if (mode == 1) event.setCancelled(true);
        if (mode == 2) event.setTo(new org.bukkit.Location(nether.getWorld(), 15, 120, 15, 34, 7));
    }
    @EventHandler public void playerExit(PlayerTeleportEvent event) {
        if (mode == 7) event.setCancelled(true);
    }
    @EventHandler public void playerPortal(PlayerPortalEvent event) {
        if (mode == 1) event.setCancelled(true);
        if (mode == 2) event.setTo(new org.bukkit.Location(world.getWorld(), 4, 100, 4));
        if (mode == 3) event.setSearchRadius(6);
    }
    private void gateway(boolean disabled, boolean pearl) {
        LeavesConfig.modify.oldMC.disableGatewayPortalEntityTicking = disabled;
        world.setBlock(near, Blocks.END_GATEWAY.defaultBlockState(), 2);
        ((TheEndGatewayBlockEntity)world.getBlockEntity(near)).setExitPosition(origin, true);
        Entity entity = pearl ? new ThrownEnderpearl(world, player(world), new ItemStack(Items.ENDER_PEARL)) {
            @Override public void placePortalTicket(BlockPos pos) { tickets++; super.placePortalTicket(pos); }
        } : player(world);
        tickets = 0;
        var transition = ((EndGatewayBlock)Blocks.END_GATEWAY).getPortalDestination(world, entity, near);
        if (!pearl) {
            transition.postTeleportTransition().onTransition(entity);
            check(tickets == (disabled ? 0 : 1), "gateway player disabled=" + disabled + " ticket calls=" + tickets);
            return;
        }
        entity.snapTo(Vec3.atCenterOf(near));
        world.addFreshEntity(entity);
        entity.portalProcess = new PortalProcessor((EndGatewayBlock)Blocks.END_GATEWAY, near);
        mode = 1;
        calls = 0;
        check(entity.teleport(transition) == null && calls == 1 && tickets == 0 && entity.blockPosition().equals(near),
            "cancelled gateway pearl disabled=" + disabled + " ticket calls=" + tickets);
        mode = 0;
        var moved = entity.teleport(transition);
        check(moved == entity && entity.position().equals(transition.position()) && tickets == (disabled ? 0 : 2),
            "gateway pearl disabled=" + disabled + " ticket calls=" + tickets);
        entity.portalProcess = null;
        tickets = 0;
        var other = new TeleportTransition(world, new Vec3(8, 112, 8), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING);
        check(entity.teleport(other) == entity && entity.position().equals(other.position()) && tickets == 1,
            "non-gateway pearl disabled=" + disabled + " ticket calls=" + tickets);
        entity.discard();
    }
    private void exitTest(int action) {
        mode = action;
        var cart = EntityTypes.MINECART.create(world, EntitySpawnReason.COMMAND);
        var pig = EntityTypes.PIG.create(world, EntitySpawnReason.COMMAND);
        cart.snapTo(9, 115, 9); pig.snapTo(9, 115, 9);
        world.addFreshEntity(cart); world.addFreshEntity(pig);
        if (!pig.startRiding(cart, true, false)) throw new AssertionError("mount");
        cart.portalProcess = new PortalProcessor((NetherPortalBlock)Blocks.NETHER_PORTAL, near);
        cart.setDeltaMovement(.2, .1, .3);
        int[] callbacks = {0};
        calls = 0;
        var moved = cart.teleport(new TeleportTransition(nether, new Vec3(4, 105, 4), Vec3.ZERO, 0, 0, arrived -> callbacks[0]++));
        var result = moved == null ? cart : moved;
        check(calls == 1 && result.isVehicle() && (action == 1 ? moved == null && callbacks[0] == 0 && !cart.isRemoved() && pig.getVehicle() == cart && cart.getX() == 9 && cart.getDeltaMovement().lengthSqr() == 0
            : moved != null && callbacks[0] > 0 && (action == 2 ? moved.level() == world && moved.getX() == 15 && moved.getYRot() == 34 && moved.getDeltaMovement().distanceTo(new Vec3(.1,.2,.3)) < 1E-6 : moved.level() == nether)),
            "exit action=" + action + " calls=" + calls + " callbacks=" + callbacks[0] + " result=" + result + " v=" + result.getDeltaMovement());
        for (var rider : result.getPassengers()) rider.discard();
        result.discard(); mode = 0;
    }
    private void endTest(int action) {
        var cow = EntityTypes.COW.create(world, EntitySpawnReason.COMMAND);
        cow.snapTo(5, 108, 5, 21, 16);
        world.addFreshEntity(cow);
        mode = action; pitch = -100;
        var t = ((EndPortalBlock)Blocks.END_PORTAL).getPortalDestination(world, cow, near);
        var moved = t == null ? null : cow.teleport(t);
        check(pitch == 0 && (action == 1 ? t == null : moved != null && (action == 2 ? moved.level() == nether && moved.getYRot() == 34 && moved.getXRot() == 7 && moved.getX() == 15 : moved.level() == end && moved.getXRot() == 16 && t.relatives().contains(Relative.X_ROT))),
            "end action=" + action + " event pitch=" + pitch + " result pitch=" + (moved == null ? "cancel" : moved.getXRot()));
        (moved == null ? cow : moved).discard(); mode = 0;
    }
    private void leaveEnd() {
        var cow = EntityTypes.COW.create(end, EntitySpawnReason.COMMAND);
        cow.snapTo(5, 108, 5, 21, 16);
        pitch = -100;
        var t = ((EndPortalBlock)Blocks.END_PORTAL).getPortalDestination(end, cow, near);
        var moved = PositionMoveRotation.calculateAbsolute(PositionMoveRotation.of(cow), PositionMoveRotation.of(t), t.relatives());
        check(pitch == 0 && t.relatives().containsAll(Relative.ROTATION) && t.newLevel() == world
            && moved.yRot() == 21 + end.getRespawnData().yaw() && moved.xRot() == 16 + end.getRespawnData().pitch(),
            "from end event pitch=" + pitch + " yaw=" + moved.yRot() + " pitch=" + moved.xRot());
    }
    private void netherTest() {
        var block = (NetherPortalBlock)Blocks.NETHER_PORTAL;
        world.setBlock(new BlockPos(36, 100, 36), block.defaultBlockState(), 2);
        world.setBlock(origin, block.defaultBlockState(), 2);
        nether.setBlock(near, block.defaultBlockState(), 2);
        var p = player(world);
        p.snapTo(78.5, 100, 4.5);
        LeavesConfig.modify.netherPortalFix = true;
        var outbound = block.getPortalDestination(world, p, origin);
        check(p.getLeavesData().getListOrEmpty("ReturnPortalList").isEmpty(), "no return mapping before success");
        var back = player(nether);
        back.snapTo(outbound.position());
        world.addNewPlayer(p);
        mode = 7;
        check(p.teleport(outbound) == null && p.level() == world && p.getLeavesData().getListOrEmpty("ReturnPortalList").isEmpty(), "cancelled player arrival not recorded");
        mode = 0;
        check(p.teleport(outbound) == p && p.level() == nether, "player reached nether");
        check(p.getLeavesData().getListOrEmpty("ReturnPortalList").size() == 1, "record successful arrival");
        for (int i : new int[]{0,1,2,3,4,5,6}) {
            mode = i;
            LeavesConfig.modify.netherPortalFix = i != 4;
            if (i == 6) world.setBlock(origin, Blocks.AIR.defaultBlockState(), 2);
            var t = block.getPortalDestination(nether, i == 5 ? back : p, near);
            check(i == 1 ? t == null : t != null && Math.abs(t.position().x - (i == 0 ? 78 : 36)) < 2,
                "return action=" + i + " result=" + (t == null ? "cancel" : t.position()));
        }
        p.level().removePlayerImmediately(p, Entity.RemovalReason.DISCARDED);
        mode = 0;
    }
    private void dragonPart(boolean enabled) {
        LeavesConfig.modify.oldMC.enderDragonPartCanUseEndPortal = enabled;
        var dragon = EntityTypes.ENDER_DRAGON.create(end, EntitySpawnReason.COMMAND);
        var part = dragon.getSubEntities()[0];
        int before = world.getWorld().getEntitiesByClass(org.bukkit.entity.EnderDragon.class).size();
        var result = part.teleport(new TeleportTransition(world, new Vec3(4,100,4), Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING).withCause(PlayerTeleportEvent.TeleportCause.END_PORTAL));
        int after = world.getWorld().getEntitiesByClass(org.bukkit.entity.EnderDragon.class).size();
        check(result == null && !part.valid && !part.isRemoved() && before == after, "invalid part enabled=" + enabled + " dragons=" + before + "->" + after);
    }
    private void dragon() throws Exception {
        var fight = end.getDragonFight();
        var killed = fight.getClass().getDeclaredField("dragonKilled"); killed.setAccessible(true); killed.setBoolean(fight, true);
        var pattern = fight.getClass().getDeclaredField("exitPortalPattern"); pattern.setAccessible(true);
        var cells = ((BlockPattern)pattern.get(fight)).getPattern();
        var original = cells[0][0][0];
        fight.exitPortalLocation = new BlockPos(0, 90, 0);
        fight.spawnExitPortal(false);
        end.setBlock(new BlockPos(0, 105, 0), Blocks.OBSIDIAN.defaultBlockState(), 2);
        cells[0][0][0] = cell -> { checks++; return original.test(cell); };
        int full = 0;
        try {
            for (boolean on : new boolean[]{false,true}) {
                LeavesConfig.performance.optimizedDragonRespawn = on;
                checks = 0;
                var match = fight.findExitPortal();
                var center = match == null ? null : match.getBlock(3,3,3).getPos();
                if (!on) full = checks;
                check(fight.exitPortalLocation.equals(center) && checks > 0 && (!on || checks < full), "podium optimized=" + on + " center=" + center + " predicates=" + checks);
            }
        } finally { cells[0][0][0] = original; }
        for (var d : Direction.Plane.HORIZONTAL) {
            var pos = fight.exitPortalLocation.above().relative(d, 3);
            end.addFreshEntity(new EndCrystal(end, pos.getX()+.5, pos.getY(), pos.getZ()+.5));
        }
        var p = player(end);
        var misc = end.paperConfig().misc;
        check(!misc.allowRemoteEnderDragonRespawning, "remote respawn guarded by default");
        for (boolean allowed : new boolean[]{false,true}) {
            misc.allowRemoteEnderDragonRespawning = allowed;
            var pos = new BlockPos(allowed ? 28 : 20, 115, 5);
            end.setBlock(pos, Blocks.OBSIDIAN.defaultBlockState(), 2);
            var item = new ItemStack(Items.END_CRYSTAL);
            p.setItemInHand(InteractionHand.MAIN_HAND, item);
            Items.END_CRYSTAL.useOn(new UseOnContext(p, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false)));
            check(item.isEmpty() && (fight.respawnStage != null) == allowed, "remote crystal allowed=" + allowed + " stage=" + fight.respawnStage);
        }
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            Bukkit.getPluginManager().registerEvents(this, this);
            world = ((CraftWorld)Bukkit.getWorlds().getFirst()).getHandle();
            end = world.getServer().getLevel(Level.END); nether = world.getServer().getLevel(Level.NETHER);
            for (boolean on : new boolean[]{false,true}) { gateway(on, false); gateway(on, true); dragonPart(on); }
            for (int i = 0; i <= 2; ++i) { exitTest(i); endTest(i); }
            leaveEnd();
            netherTest();
            dragon();
        } catch (Throwable e) { check(false, e.toString()); e.printStackTrace(); }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
        return true;
    }
}
