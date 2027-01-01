import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import java.util.UUID;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.dispenser.BlockSource;
import net.minecraft.core.dispenser.GrowPlantDispenseBehavior;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.monster.*;
import net.minecraft.world.item.*;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.*;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.LeavesConfig.ModifyConfig.RenewableCoralType;

public final class RenewablesProbe extends JavaPlugin implements Listener {
    private ServerLevel level;
    private boolean failed, vetoForm, vetoPiston;
    private int forms, pistons, transforms, spawns, fertilized, wings;
    private String veto = "";
    private final BlockPos piston = new BlockPos(4, 91, 4);
    private void check(boolean test, String msg) {
        getLogger().info((test ? "PROBE_OK " : "PROBE_FAIL ") + msg);
        failed |= !test;
    }
    @EventHandler public void form(BlockFormEvent event) {
        forms++;
        if (vetoForm) event.setCancelled(true);
    }
    private void lava(int x, int y, boolean enabled, boolean cancel, Block side, Block down) throws Exception {
        LeavesConfig.modify.renewableDeepslate = enabled;
        vetoForm = cancel;
        forms = 0;
        var a = new BlockPos(x, y, 1);
        var b = a.south(3);
        var c = a.south(6);
        level.setBlock(a.east(), Blocks.WATER.defaultBlockState(), 2);
        level.setBlock(a, Blocks.LAVA.defaultBlockState().setValue(LiquidBlock.LEVEL, 2), 2);
        level.setBlock(b, Blocks.WATER.defaultBlockState(), 2);
        var spread = LavaFluid.class.getDeclaredMethod("spreadTo", LevelAccessor.class, BlockPos.class, BlockState.class, Direction.class, FluidState.class);
        spread.setAccessible(true);
        spread.invoke(Fluids.LAVA, level, b, level.getBlockState(b), Direction.DOWN, Blocks.LAVA.defaultBlockState().setValue(LiquidBlock.LEVEL, 8).getFluidState());
        level.setBlock(c.east(), Blocks.WATER.defaultBlockState(), 2);
        level.setBlock(c, Blocks.LAVA.defaultBlockState(), 2);
        check(forms == 3 && level.getBlockState(a).is(side) && level.getBlockState(b).is(down) && level.getBlockState(c).is(cancel ? Blocks.LAVA : Blocks.OBSIDIAN),
            "lava y=" + y + " enabled=" + enabled + " veto=" + cancel + " events=" + forms + " side=" + level.getBlockState(a) + " down=" + level.getBlockState(b));
        vetoForm = false;
    }
    private int zaps;
    @EventHandler public void zap(com.destroystokyo.paper.event.entity.EntityZapEvent event) {
        zaps++;
        if (veto.equals("zap")) event.setCancelled(true);
    }
    @EventHandler public void transform(EntityTransformEvent event) {
        if (event.getTransformReason() == EntityTransformEvent.TransformReason.LIGHTNING) {
            transforms++;
            if (veto.equals("transform")) event.setCancelled(true);
        }
    }
    @EventHandler public void spawn(CreatureSpawnEvent event) {
        if (event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.LIGHTNING) {
            spawns++;
            if (veto.equals("spawn")) event.setCancelled(true);
        }
    }
    private void guardian(boolean enabled, String cancel) {
        LeavesConfig.modify.renewableSponges = enabled;
        veto = cancel;
        zaps = transforms = spawns = 0;
        var guardian = new Guardian(EntityTypes.GUARDIAN, level);
        guardian.snapTo(7, 110, 7);
        guardian.setNoAi(true);
        guardian.setCustomName(Component.literal("Test"));
        guardian.setCustomNameVisible(true);
        level.addFreshEntity(guardian);
        var bolt = new LightningBolt(EntityTypes.LIGHTNING_BOLT, level);
        guardian.thunderHit(level, bolt);
        var elders = level.getEntitiesOfClass(ElderGuardian.class, guardian.getBoundingBox().inflate(4));
        boolean convert = enabled && cancel.isEmpty();
        check(zaps == (enabled ? 1 : 0) && transforms == (enabled && !cancel.equals("zap") ? 1 : 0) && spawns == (convert || cancel.equals("spawn") ? 1 : 0)
            && guardian.isRemoved() == convert && elders.size() == (convert ? 1 : 0), "guardian enabled=" + enabled + " veto=" + cancel + " elders=" + elders.size() + " events=" + transforms + "/" + spawns);
        for (var elder : elders) {
            elder.thunderHit(level, bolt);
            check(elder.isAlive() && elder.isNoAi() && elder.isCustomNameVisible() && guardian.getCustomName().equals(elder.getCustomName()) && transforms == 1, "elder retained name/AI; no reconversion");
            var server = level.getServer();
            var profile = new GameProfile(UUID.randomUUID(), "SpongeProbe");
            var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
            player.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), player, CommonListenerCookie.createInitial(profile, false)) {
                @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
            };
            player.snapTo(7, 110, 8);
            ((org.bukkit.entity.LivingEntity) elder.getBukkitEntity()).setNoDamageTicks(0);
            elder.hurtServer(level, level.damageSources().playerAttack(player), 200);
            int sponges = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, elder.getBoundingBox().inflate(5)).stream()
                .filter(item -> item.getItem().is(Items.WET_SPONGE)).mapToInt(item -> item.getItem().getCount()).sum();
            check(sponges == 1, "elder dropped wet sponge=" + sponges);
            elder.discard();
        }
        guardian.discard();
    }
    @EventHandler public void death(EntityDeathEvent event) {
        for (var drop : event.getDrops()) if (drop.getType() == Material.ELYTRA) wings += drop.getAmount();
        if (veto.equals("drop")) event.getDrops().clear();
    }
    private void phantom(double chance, boolean shulker, String cancel, int expected, int inWorld) {
        LeavesConfig.modify.renewableElytra = chance;
        veto = cancel;
        wings = 0;
        var phantom = new Phantom(EntityTypes.PHANTOM, level);
        phantom.snapTo(5, 114, 5);
        level.addFreshEntity(phantom);
        var attacker = new Shulker(EntityTypes.SHULKER, level);
        phantom.hurtServer(level, shulker ? level.damageSources().mobProjectile(new LightningBolt(EntityTypes.LIGHTNING_BOLT, level), attacker) : level.damageSources().generic(), 100);
        int count = 0;
        for (var item : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, phantom.getBoundingBox().inflate(5))) {
            if (item.getItem().is(Items.ELYTRA)) {
                count += item.getItem().getCount();
                check(item.getItem().getDamageValue() == 431, "elytra damage 431");
            }
            item.discard();
        }
        check(!phantom.isAlive() && wings == expected && count == inWorld, "phantom chance=" + chance + " shulker=" + shulker + " veto=" + cancel + " drops=" + wings + "/" + count);
        phantom.discard();
    }
    @EventHandler public void fertilize(BlockFertilizeEvent event) {
        fertilized++;
        if (veto.equals("fertilize")) event.setCancelled(true);
    }
    private void coral() {
        var p = new BlockPos(7, 130, 7);
        level.setBlock(p.below(), Blocks.STONE.defaultBlockState(), 2);
        level.setBlock(p.above(), Blocks.WATER.defaultBlockState(), 2);
        for (var mode : RenewableCoralType.values()) {
            LeavesConfig.modify.renewableCoral = mode;
            for (Block block : new Block[]{Blocks.TUBE_CORAL, Blocks.TUBE_CORAL_FAN, Blocks.TUBE_CORAL_WALL_FAN, Blocks.DEAD_TUBE_CORAL}) {
                level.setBlock(p.above(), Blocks.WATER.defaultBlockState(), 2);
                level.setBlock(p, block.defaultBlockState(), 2);
                boolean want = block == Blocks.TUBE_CORAL ? mode != RenewableCoralType.FALSE : block != Blocks.DEAD_TUBE_CORAL && mode == RenewableCoralType.EXPANDED;
                var meal = new ItemStack(Items.BONE_MEAL, 2);
                boolean used = BoneMealItem.growCrop(meal, level, p);
                check(used == want && meal.getCount() == (want ? 1 : 2), "coral " + mode + " " + block + " consumed=" + used);
            }
        }
        LeavesConfig.modify.renewableCoral = RenewableCoralType.TRUE;
        level.setBlock(p, Blocks.TUBE_CORAL.defaultBlockState(), 2);
        level.setBlock(p.above(), Blocks.AIR.defaultBlockState(), 2);
        check(!BoneMealItem.growCrop(new ItemStack(Items.BONE_MEAL), level, p), "coral requires water above");
        if (!(Blocks.TUBE_CORAL instanceof BonemealableBlock coral)) return;
        for (int variant = 0; variant < 3; variant++) {
            long seed = 0;
            while (RandomSource.create(seed).nextInt(3) != variant) seed++;
            for (var q : BlockPos.betweenClosed(p.offset(-6, -3, -6), p.offset(6, 7, 6))) {
                level.setBlock(q, (q.getY() < 130 ? Blocks.STONE : Blocks.WATER).defaultBlockState(), 2);
            }
            level.setBlock(p, Blocks.TUBE_CORAL.defaultBlockState(), 2);
            coral.performBonemeal(level, RandomSource.create(seed), p, level.getBlockState(p), BonemealSource.INTERACTION);
            int blue = 0, broken = 0;
            for (var q : BlockPos.betweenClosed(p.offset(-6, -3, -6), p.offset(6, 7, 6))) {
                if (q.getY() < 130 && !level.getBlockState(q).is(Blocks.STONE)) broken++;
                if (level.getBlockState(q).is(Blocks.TUBE_CORAL_BLOCK)) blue++;
            }
            check(blue > 0 && broken == 0, "coral variant=" + variant + " blue=" + blue + " damaged foundation=" + broken);
        }
        var pos = p.west();
        level.setBlock(pos, Blocks.DISPENSER.defaultBlockState().setValue(DispenserBlock.FACING, Direction.EAST), 2);
        var source = new BlockSource(level, pos, level.getBlockState(pos), (DispenserBlockEntity) level.getBlockEntity(pos), null);
        level.setBlock(p, Blocks.TUBE_CORAL.defaultBlockState(), 2);
        level.setBlock(p.above(), Blocks.WATER.defaultBlockState(), 2);
        veto = "fertilize";
        for (int i = 0; i < 256 && fertilized == 0; i++) GrowPlantDispenseBehavior.INSTANCE.execute(source, new ItemStack(Items.BONE_MEAL));
        check(fertilized == 1 && level.getBlockState(p).is(Blocks.TUBE_CORAL), "cancel dispenser fertilization");
    }
    @EventHandler public void piston(BlockPistonExtendEvent event) {
        pistons++;
        if (vetoPiston) event.setCancelled(true);
    }
    private void push(boolean enabled, boolean cancel, Runnable next) {
        LeavesConfig.modify.movableBuddingAmethyst = enabled;
        vetoPiston = cancel;
        pistons = 0;
        level.setBlockAndUpdate(piston.east(), Blocks.BUDDING_AMETHYST.defaultBlockState());
        level.setBlockAndUpdate(piston, Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.EAST));
        level.setBlockAndUpdate(piston.west(), Blocks.REDSTONE_BLOCK.defaultBlockState());
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                var near = level.getBlockState(piston.east());
                var far = level.getBlockState(piston.east(2));
                check(pistons > 0 && near.is(cancel ? Blocks.BUDDING_AMETHYST : Blocks.PISTON_HEAD) && far.is(enabled && !cancel ? Blocks.BUDDING_AMETHYST : Blocks.AIR),
                    "piston enabled=" + enabled + " veto=" + cancel + " far=" + far + " near=" + near);
                for (int x = -1; x <= 2; x++) level.setBlock(piston.offset(x, 0, 0), Blocks.AIR.defaultBlockState(), 2);
                next.run();
            } catch (Throwable t) { error(t); }
        }, 10);
    }
    private void error(Throwable t) { t.printStackTrace(); getLogger().info("PROBE_FINISH FAIL"); }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
            level.getWorld().setChunkForceLoaded(0, 0, true);
            Bukkit.getPluginManager().registerEvents(this, this);
            lava(1, -1, false, false, Blocks.COBBLESTONE, Blocks.STONE);
            lava(4, 0, true, false, Blocks.COBBLESTONE, Blocks.STONE);
            lava(7, -1, true, false, Blocks.COBBLED_DEEPSLATE, Blocks.DEEPSLATE);
            lava(10, -1, true, true, Blocks.LAVA, Blocks.WATER);
            guardian(false, ""); guardian(true, "zap"); guardian(true, "transform"); guardian(true, "spawn"); guardian(true, "");
            phantom(-1, true, "", 0, 0); phantom(1, false, "", 0, 0); phantom(1, true, "drop", 1, 0); phantom(1, true, "", 1, 1);
            coral();
            push(false, false, () -> push(true, false, () -> push(true, true, () -> {
                check(!PistonBaseBlock.isPushable(Blocks.BEDROCK.defaultBlockState(), level, piston, Direction.EAST, true, Direction.EAST), "bedrock protected");
                getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
            })));
        } catch (Throwable t) { error(t); }
        return true;
    }
}
