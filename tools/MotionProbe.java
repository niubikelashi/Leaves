import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.util.UUID;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import net.minecraft.core.*;
import net.minecraft.util.BlockUtil;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.item.*;
import net.minecraft.world.entity.projectile.arrow.*;
import net.minecraft.world.entity.projectile.throwableitemprojectile.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;

public class MotionProbe extends JavaPlugin implements Listener {
    private ServerLevel level;
    private boolean failed, veto;
    private int hits, boosts, damage;
    private final Vec3 start = new Vec3(6, 100, 6);
    private void check(boolean ok, String msg) {
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + msg);
        failed |= !ok;
    }
    @EventHandler public void damage(EntityDamageEvent e) { damage++; if (veto) e.setCancelled(true); }
    @EventHandler public void hit(ProjectileHitEvent e) { hits++; if (veto) e.setCancelled(true); }
    @EventHandler public void teleport(EntityTeleportEvent e) { if (veto) e.setCancelled(true); }
    @EventHandler public void boost(com.destroystokyo.paper.event.player.PlayerElytraBoostEvent e) { boosts++; if (veto) e.setCancelled(true); }
    private FallingBlockEntity falling(Block block) {
        return new FallingBlockEntity(level, 6, 100, 6, block.defaultBlockState());
    }
    private void floor() {
        Entity sand = falling(Blocks.SAND);
        Entity stick = new ItemEntity(level, 6, 100, 6, new ItemStack(Items.STICK));
        for (double y : new double[]{-1E-11, -1E-10, -0.01, 0}) {
            sand.setPos(6, y, 6);
            stick.setPos(6, y, 6);
            check(sand.getY() == y && sand.getBlockY() == (y > -1E-10 ? 0 : -1) && stick.getBlockY() == (int)Math.floor(y),
                "floor y=" + y + " sand/item=" + sand.getBlockY() + "/" + stick.getBlockY());
        }
    }
    private void end(boolean allow, boolean toEnd, boolean cancel) {
        var settings = GlobalConfiguration.get().unsupportedSettings;
        boolean was = settings.allowUnsafeEndPortalTeleportation;
        try {
            settings.allowUnsafeEndPortalTeleportation = allow;
            veto = cancel;
            var sand = falling(Blocks.SAND);
            level.addFreshEntity(sand);
            var target = level.getServer().getLevel(toEnd ? Level.END : Level.NETHER);
            Entity moved = sand.teleport(new TeleportTransition(target, start, Vec3.ZERO, 0, 0, TeleportTransition.DO_NOTHING));
            check((moved == null) == cancel && sand.isRemoved() != cancel && sand.forceTickAfterTeleportToDuplicate == (allow && toEnd && !cancel),
                "end=" + toEnd + " allow=" + allow + " veto=" + cancel + " old forced tick=" + sand.forceTickAfterTeleportToDuplicate);
            (moved == null ? sand : moved).discard();
        } finally { settings.allowUnsafeEndPortalTeleportation = was; veto = false; }
    }
    private void anvil(boolean on, boolean cancel, Block block) {
        LeavesConfig.modify.oldMC.allowAnvilDestroyItemEntities = on;
        var item = new ItemEntity(level, 6, 100.1, 6, new ItemStack(Items.STICK));
        level.addFreshEntity(item);
        var falling = falling(block);
        falling.setHurtsEntities(2, 40);
        damage = 0;
        veto = cancel;
        falling.causeFallDamage(12, 1, level.damageSources().fall());
        boolean hit = on && block == Blocks.ANVIL;
        check(item.isRemoved() == (hit && !cancel) && damage == (hit ? 1 : 0), "anvil=" + block + " enabled=" + on + " veto=" + cancel + " hits=" + damage + " removed=" + item.isRemoved());
        if (!item.isRemoved()) item.discard();
        veto = false;
    }
    private void flight(boolean on, boolean target, boolean cancel) {
        LeavesConfig.modify.oldMC.oldThrowableProjectileTickOrder = on;
        var ball = new Snowball(level, 6, 100.5, 6, new ItemStack(Items.SNOWBALL));
        var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
        cow.snapTo(7, 100, 6);
        if (target) level.addFreshEntity(cow);
        level.addFreshEntity(ball);
        ball.setDeltaMovement(2, 0, 0);
        hits = damage = 0;
        veto = cancel;
        ball.tick();
        if (!target) {
            check(!ball.isRemoved() && hits == 0 && Math.abs(ball.getX() - (on ? 8 : 7.98)) < 1E-6
                && Math.abs(ball.getY() - (on ? 100.5 : 100.4703)) < 1E-6 && Math.abs(ball.getDeltaMovement().y + (on ? .03 : .0297)) < 1E-6,
                "flight old=" + on + " position=" + ball.position() + " velocity=" + ball.getDeltaMovement());
        } else {
            check(hits == 1 && ball.isRemoved() != cancel && (cancel ? damage == 0 : damage == 1), "impact old=" + on + " cancel=" + cancel + " hits/damage=" + hits + "/" + damage + " removed=" + ball.isRemoved());
            cow.discard();
        }
        if (!ball.isRemoved()) ball.discard();
        veto = false;
    }
    private void firework(boolean on, boolean cancel) {
        LeavesConfig.modify.oldMC.keepLeashConnectWhenUseFirework = on;
        var profile = new GameProfile(UUID.randomUUID(), "Motion");
        var server = level.getServer();
        var p = new ServerPlayer(server, level, profile, ClientInformation.createDefault()) {
            @Override public boolean isFallFlying() { return true; }
        };
        p.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), p, CommonListenerCookie.createInitial(profile, false)) {
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        };
        p.snapTo(6, 100, 6);
        p.setClientLoaded(true);
        var cow = EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
        cow.snapTo(7, 100, 6);
        level.addFreshEntity(cow);
        cow.setLeashedTo(p, false);
        var rocket = new ItemStack(Items.FIREWORK_ROCKET);
        p.setItemInHand(InteractionHand.MAIN_HAND, rocket);
        boosts = 0;
        veto = cancel;
        Items.FIREWORK_ROCKET.use(level, p, InteractionHand.MAIN_HAND);
        check(boosts == 1 && cow.isLeashed() == (on || cancel) && rocket.isEmpty() != cancel, "leash enabled=" + on + " veto=" + cancel + " boosts=" + boosts + " leashed=" + cow.isLeashed());
        cow.discard();
        veto = false;
    }
    private void blast(boolean on, boolean disabled) throws Exception {
        LeavesConfig.modify.oldMC.oldProjectileExplosionBehavior = on;
        var config = level.paperConfig().environment;
        boolean previous = config.disableExplosionKnockback;
        var arrow = EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND);
        arrow.snapTo(10, 110, 8);
        level.addFreshEntity(arrow);
        var method = AbstractArrow.class.getDeclaredMethod("setInGround", boolean.class);
        method.setAccessible(true);
        method.invoke(arrow, true);
        try {
            config.disableExplosionKnockback = disabled;
            new ServerExplosion(level, null, null, null, new Vec3(9,110,8), 2, false, Explosion.BlockInteraction.KEEP).explode();
            check(!arrow.isRemoved() && (arrow.getDeltaMovement().x > .1) == (on && !disabled), "explosion old=" + on + " disabled=" + disabled + " velocity=" + arrow.getDeltaMovement());
        } finally { config.disableExplosionKnockback = previous; arrow.discard(); }
    }
    private void portal(boolean on, boolean turn, boolean cart, boolean passenger, boolean cancel) throws Exception {
        LeavesConfig.modify.oldMC.oldMinecartMotionBehavior = on;
        Entity vehicle = cart ? EntityTypes.MINECART.create(level, EntitySpawnReason.COMMAND) : EntityTypes.COW.create(level, EntitySpawnReason.COMMAND);
        vehicle.snapTo(6, 100, 6, 20, 0);
        level.addFreshEntity(vehicle);
        if (passenger) {
            Entity rider = EntityTypes.PIG.create(level, EntitySpawnReason.COMMAND);
            rider.snapTo(6, 100, 6);
            level.addFreshEntity(rider);
            if (!rider.startRiding(vehicle, true, false)) throw new AssertionError("mount failed");
            rider.setYRot(-35);
            rider.setXRot(10);
            rider.setDeltaMovement(-.15, .04, .075);
        }
        var v = new Vec3(.25, .1, -.125);
        vehicle.setDeltaMovement(v);
        var target = level.getServer().getLevel(Level.NETHER);
        var method = NetherPortalBlock.class.getDeclaredMethod("createDimensionTransition", ServerLevel.class, BlockUtil.FoundRectangle.class,
            Direction.Axis.class, Vec3.class, Entity.class, TeleportTransition.PostTeleportTransition.class);
        method.setAccessible(true);
        var exit = new BlockPos(6, 110, 6);
        target.setBlock(exit, Blocks.AIR.defaultBlockState(), 2);
        var transition = (TeleportTransition)method.invoke(null, target, new BlockUtil.FoundRectangle(exit, 2, 3), turn ? Direction.Axis.Z : Direction.Axis.X,
            new Vec3(.5,0,0), vehicle, TeleportTransition.DO_NOTHING);
        veto = cancel;
        var moved = vehicle.teleport(transition);
        veto = false;
        boolean legacy = cart && on;
        var expected = !turn ? v : legacy ? new Vec3(v.z,v.y,-v.x) : new Vec3(-v.z,v.y,v.x);
        var result = moved == null ? vehicle : moved;
        check((cancel ? moved == null && !vehicle.isRemoved() : moved != null && moved.level() == target && moved.getDeltaMovement().distanceTo(expected) < 1E-5
                && Math.abs(moved.getYRot() - (turn && !legacy ? 110 : 20)) < .01) && result.isVehicle() == passenger,
            "portal on=" + on + " turn=" + turn + " cart=" + cart + " rider=" + passenger + " veto=" + cancel + " final=" + result.getDeltaMovement() + " yaw=" + result.getYRot());
        if (passenger) {
            var rider = result.getFirstPassenger();
            Vec3 expectedRider = turn ? new Vec3(-.075, .04, -.15) : new Vec3(-.15, .04, .075);
            check(rider != null && rider.getVehicle() == result && rider.level() == target && rider.getDeltaMovement().distanceTo(expectedRider) < 1E-5
                    && Math.abs(rider.getYRot() - (turn ? 55 : -35)) < .01 && Math.abs(rider.getXRot() - 10) < .01,
                "passenger old=" + on + " turn=" + turn + (rider == null ? " missing" : " final=" + rider.getDeltaMovement() + " yaw=" + rider.getYRot() + " pitch=" + rider.getXRot()));
        }
        for (var rider : result.getPassengers()) rider.discard();
        result.discard();
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
            level.getWorld().setChunkForceLoaded(0, 0, true);
            Bukkit.getPluginManager().registerEvents(this, this);
            floor();
            for (boolean on : new boolean[]{false,true}) {
                end(on, true, false);
                anvil(on, false, Blocks.ANVIL);
                flight(on, false, false);
                flight(on, true, false);
                flight(on, true, true);
                blast(on, false);
                portal(on, false, true, false, false);
                portal(on, true, true, false, false);
                portal(on, true, false, false, false);
            }
            end(true, false, false);
            end(true, true, true);
            anvil(true, true, Blocks.ANVIL);
            anvil(true, false, Blocks.SAND);
            blast(true, true);
            for (boolean on : new boolean[]{false, true}) {
                portal(on, false, true, true, false);
                portal(on, true, true, true, false);
            }
            portal(true, true, true, false, true);
            firework(false, false);
            firework(true, false);
            firework(false, true);
        } catch (Throwable t) { failed = true; t.printStackTrace(); }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
        return true;
    }
}
