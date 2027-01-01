import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import java.util.UUID;
import net.minecraft.core.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.world.*;
import net.minecraft.world.effect.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.item.*;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.vault.*;
import net.minecraft.world.entity.monster.illager.Pillager;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.phys.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

public class MobilityProbe extends JavaPlugin implements Listener {
    private ServerLevel level;
    private final BlockPos box = new BlockPos(6,100,6);
    private boolean failed, veto, denied;
    private int targets, attacks;
    private String spawned;
    private void check(boolean pass, String msg) {
        getLogger().info((pass ? "PROBE_OK " : "PROBE_FAIL ") + msg);
        failed |= !pass;
    }
    private ServerPlayer player(GameType mode) {
        var profile = new GameProfile(UUID.randomUUID(), "Probe");
        var server = level.getServer();
        var p = new ServerPlayer(server, level, profile, ClientInformation.createDefault()) {
            @Override public boolean isImmobile() { return false; }
            @Override public GameType gameMode() { return mode; }
            @Override public boolean mayInteract(ServerLevel world, BlockPos pos) { return !denied && super.mayInteract(world, pos); }
            @Override public void postPiercingAttack() { attacks++; }
            { attackStrengthTicker = 100; }
        };
        p.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), p, CommonListenerCookie.createInitial(profile, false)) {
            @Override public boolean hasClientLoaded() { return true; }
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        };
        p.snapTo(6.5,100,3.5);
        p.setClientLoaded(true);
        return p;
    }
    @EventHandler public void target(PlayerInteractEvent e) {
        if (e.getClickedBlock() != null && e.getClickedBlock().getType() == org.bukkit.Material.BARREL) {
            targets++;
            if (veto) e.setCancelled(true);
        }
    }
    private void container(boolean sign, String test) {
        LeavesConfig.modify.containerPassthrough = !test.equals("off");
        veto = test.equals("cancel");
        denied = test.equals("protected");
        targets = 0;
        var p = player(test.equals("spectator") ? GameType.SPECTATOR : GameType.SURVIVAL);
        if (test.equals("far")) p.snapTo(6,100,-5);
        p.setShiftKeyDown(test.equals("shift"));
        var pos = box.north();
        if (sign) {
            level.setBlock(pos, Blocks.OAK_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, Direction.NORTH), 2);
            var hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.NORTH, pos, false);
            level.getBlockState(pos).useWithoutItem(level,p,hit);
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2);
        } else {
            var frame = new ItemFrame(level,pos,Direction.NORTH);
            frame.setItem(new ItemStack(Items.APPLE));
            frame.interact(p, InteractionHand.MAIN_HAND, Vec3.ZERO);
            check(frame.getRotation() == (test.equals("off") || test.equals("shift") ? 1 : 0), "frame rotation " + test);
        }
        boolean opened = p.containerMenu != p.inventoryMenu;
        check(opened == test.equals("use") && targets == (test.equals("use") || veto ? 1 : 0), (sign ? "sign " : "frame ") + test + " target=" + targets + " open=" + opened);
        if (opened) p.closeContainer();
        denied = veto = false;
    }
    @EventHandler public void spawn(CreatureSpawnEvent e) {
        if (e.getSpawnReason() == CreatureSpawnEvent.SpawnReason.REINFORCEMENTS) {
            spawned = e.getEntityType().name();
            e.setCancelled(true);
        }
    }
    private void zombie(boolean old) {
        LeavesConfig.modify.oldMC.oldZombieReinforcement = old;
        spawned = null;
        var p = player(GameType.SURVIVAL);
        int y = level.getWorld().getHighestBlockYAt(24,24) + 1;
        for (int i=0; i<12 && spawned==null; i++) {
            var husk = new Husk(EntityTypes.HUSK, level);
            husk.snapTo(24,y,24);
            husk.getAttribute(Attributes.SPAWN_REINFORCEMENTS_CHANCE).setBaseValue(1);
            husk.hurtServer(level,level.damageSources().playerAttack(p),1);
        }
        check((old ? "ZOMBIE" : "HUSK").equals(spawned), "y=" + y + " difficulty=" + level.getDifficulty() + " mobs=" + level.isSpawningMonsters() + " reinforcement old=" + old + " spawned=" + spawned);
    }
    private int triggers, grants, deaths, bottles;
    private boolean cancelDeath, allowRaid, equipmentOnly;
    private int spawnedBottles;
    @EventHandler public void bottle(org.bukkit.event.entity.ItemSpawnEvent event) {
        if (event.getEntity().getItemStack().getType()==org.bukkit.Material.OMINOUS_BOTTLE) spawnedBottles++;
    }
    @EventHandler public void death(org.bukkit.event.entity.EntityDeathEvent e) {
        if (e.getEntity() instanceof org.bukkit.entity.Pillager) {
            deaths++;
            bottles += (int)e.getDrops().stream().filter(i -> i.getType()==org.bukkit.Material.OMINOUS_BOTTLE).count();
            if (cancelDeath) e.setCancelled(true);
        }
    }
    @EventHandler public void raid(org.bukkit.event.raid.RaidTriggerEvent event) {
        triggers++;
        event.setCancelled(!allowRaid);
    }
    @EventHandler public void potion(org.bukkit.event.entity.EntityPotionEffectEvent event) {
        if (event.getCause() == org.bukkit.event.entity.EntityPotionEffectEvent.Cause.PATROL_CAPTAIN) {
            grants++;
            if (veto) event.setCancelled(true);
        }
    }
    private void captain(boolean old, boolean cancel) {
        LeavesConfig.modify.oldMC.oldRaidBehavior = old;
        veto = cancel;
        grants = deaths = bottles = spawnedBottles = 0;
        var p = player(GameType.SURVIVAL);
        p.addEffect(new MobEffectInstance(MobEffects.BAD_OMEN,500,1));
        var captain = new Pillager(EntityTypes.PILLAGER,level);
        captain.snapTo(6,100,4);
        captain.setPatrolLeader(true);
        captain.setItemSlot(EquipmentSlot.HEAD,Raid.getOminousBannerInstance(level.registryAccess().lookupOrThrow(Registries.BANNER_PATTERN)));
        if (equipmentOnly) {
            captain.lootTable = EntityTypes.COW.getDefaultLootTable();
            captain.setItemSlot(EquipmentSlot.MAINHAND, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OMINOUS_BOTTLE));
            captain.setGuaranteedDrop(EquipmentSlot.MAINHAND);
        }
        boolean local = level.getRaidAt(captain.blockPosition()) != null;
        check(captain.getCurrentRaid()==null && captain.hasRaid()==local,"unjoined captain local="+local);
        captain.die(level.damageSources().playerAttack(p));
        var omen = p.getEffect(MobEffects.BAD_OMEN);
        boolean eligible = old && !cancelDeath && !local;
        check(deaths==1 && grants==(eligible?1:0) && omen!=null && omen.getAmplifier()==(eligible && !cancel ? 2:1),
            "captain old="+old+" cancel="+cancel+" deathVeto="+cancelDeath+" local="+local+" grants="+grants+" omen="+omen+" bottles="+bottles);
        if (cancelDeath) check(captain.isAlive() && captain.isCaptain(),"revived captain retains banner and leadership");
        if (equipmentOnly) check(bottles==1 && spawnedBottles==1, "guaranteed hand bottle listed="+bottles+" spawned="+spawnedBottles);
        else check(spawnedBottles == (cancelDeath || eligible && !cancel ? 0 : bottles),"captain drops spawned="+spawnedBottles+" listed="+bottles);
        veto = false;
    }
    private void village() {
        var poi = level.getPoiManager();
        var pos = box.north(3);
        poi.add(pos,PoiTypes.HOME);
        poi.take(type -> type.equals(PoiTypes.HOME), (type,at) -> at.equals(pos),pos,1).orElseThrow();
        check(level.isVillage(pos),"occupied village POI");
        for (boolean old : new boolean[]{false,true}) {
            LeavesConfig.modify.oldMC.oldRaidBehavior = old;
            triggers = 0;
            var p = player(GameType.SURVIVAL);
            p.addEffect(new MobEffectInstance(MobEffects.BAD_OMEN,500,1));
            MobEffects.BAD_OMEN.value().applyEffectTick(level,p,1);
            check(triggers==(old?1:0) && level.getRaidAt(pos)==null && p.hasEffect(MobEffects.RAID_OMEN)!=old,
                "raid trigger old="+old+" cancelled="+triggers);
        }
        for (boolean instant : new boolean[]{false,true}) for (boolean allow : new boolean[]{false,true}) {
            triggers = 0;
            allowRaid = allow;
            var p = player(GameType.SURVIVAL);
            p.addEffect(new MobEffectInstance(MobEffects.BAD_OMEN,500,2));
            p.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN,1,0));
            p.setRaidOmenPosition(pos);
            (instant ? MobEffects.BAD_OMEN : MobEffects.RAID_OMEN).value().applyEffectTick(level,p,instant?2:0);
            var raid = level.getRaidAt(pos);
            check(triggers==1 && (allow ? raid!=null && raid.getRaidOmenLevel()==(instant?3:1) : raid==null
                && p.hasEffect(MobEffects.BAD_OMEN)!=instant && p.hasEffect(MobEffects.RAID_OMEN)==instant),
                "dual instant="+instant+" allow="+allow+" level="+(raid==null?0:raid.getRaidOmenLevel())+" bad="+p.hasEffect(MobEffects.BAD_OMEN)+" raid="+p.hasEffect(MobEffects.RAID_OMEN));
            if (raid != null) {
                captain(true,false);
                raid.stop();
            }
        }
        poi.remove(pos);
    }
    private void test() throws Exception {
        level = ((CraftWorld)Bukkit.getWorlds().getFirst()).getHandle();
        level.getChunk(0,0);
        for (var mode : new GameType[]{GameType.SPECTATOR,GameType.SURVIVAL}) {
            var p = player(mode);
            p.setItemInHand(InteractionHand.MAIN_HAND,new ItemStack(Items.IRON_SPEAR));
            attacks = 0;
            check(!p.cannotAttackWithItem(p.getMainHandItem(),5),"spear charged " + mode);
            p.connection.handlePlayerAction(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.STAB,BlockPos.ZERO,Direction.UP));
            check(attacks == (mode == GameType.SPECTATOR ? 0 : 1), "stab " + mode + " attacks=" + attacks);
        }
        var p = player(GameType.SURVIVAL);
        var collision = ServerGamePacketListenerImpl.class.getDeclaredMethod("hasNewCollision",ServerLevel.class,Entity.class,AABB.class,AABB.class);
        collision.setAccessible(true);
        var config = level.paperConfig().chunks;
        boolean saved = config.preventMovingIntoUnloadedChunks;
        for (boolean on : new boolean[]{false,true}) {
            LeavesConfig.modify.elytraAeronautics.enableNoChunkLoad = on;
            p.startFallFlying();
            LeavesConfig.modify.elytraAeronautics.noChunkHeight = 90;
            p.snapTo(6,100,6);
            p.setDeltaMovement(2,0,0);
            for (boolean protect : new boolean[]{false,true}) {
                config.preventMovingIntoUnloadedChunks = protect;
                boolean hit = (boolean)collision.invoke(p.connection,level,p,p.getBoundingBox(),p.getBoundingBox().move(16000,0,0));
                check(hit == protect && level.getChunkIfLoadedImmediately(1000,0)==null,"glide=" + on + " protect=" + protect + " collision=" + hit);
            }
        }
        config.preventMovingIntoUnloadedChunks = saved;
        LeavesConfig.modify.elytraAeronautics.enableNoChunkLoad = false;
        level.setBlock(box,Blocks.BARREL.defaultBlockState(),2);
        for (boolean sign : new boolean[]{false,true}) for (String test : new String[]{"off","use","cancel","far","protected","spectator","shift"}) container(sign,test);
        var has = VaultServerData.class.getDeclaredMethod("hasRewardedPlayer",Player.class);
        has.setAccessible(true);
        var vault = new VaultServerData();
        vault.addToRewardedPlayers(p);
        var shared = new VaultSharedData();
        var defaults = VaultConfig.DEFAULT;
        var detector = new VaultConfig(defaults.lootTable(),4,4.5,defaults.keyItem(),defaults.overrideLootTableToDisplay(),
            (world,selector,pos,distance,sight) -> java.util.List.of(p.getUUID()), defaults.entitySelector());
        var update = VaultSharedData.class.getDeclaredMethod("updateConnectedPlayersWithinRange",ServerLevel.class,BlockPos.class,VaultServerData.class,VaultConfig.class,double.class);
        update.setAccessible(true);
        for (boolean on : new boolean[]{false,true,false}) {
            LeavesConfig.modify.disableVaultBlacklist = on;
            update.invoke(shared,level,box,vault,detector,4.0);
            check(shared.getConnectedPlayers().contains(p.getUUID())==on,"vault activation bypass="+on);
            check((boolean)has.invoke(vault,p) != on && vault.getRewardedPlayers().contains(p.getUUID()) && vault.addToRewardedPlayers(UUID.randomUUID()) != on,"vault bypass=" + on);
            LeavesConfig.modify.oldMC.oldRaidBehavior = on;
            var raider = player(GameType.SURVIVAL);
            raider.addEffect(new MobEffectInstance(MobEffects.BAD_OMEN,500,2));
            raider.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN,500,0));
            var raid = new Raid(box,Difficulty.HARD);
            check(raid.absorbRaidOmen(raider) && raid.getRaidOmenLevel()==1,"default RAID_OMEN overload old=" + on + " level=" + raid.getRaidOmenLevel());
            LeavesConfig.modify.creativeNoClip = on;
            for (GameType mode : new GameType[]{GameType.CREATIVE,GameType.SURVIVAL,GameType.SPECTATOR}) {
                var fly = player(mode);
                fly.valid = true;
                fly.getAbilities().flying = true;
                fly.doTick();
                boolean clip = mode==GameType.SPECTATOR || on && mode==GameType.CREATIVE;
                check(fly.noPhysics==clip && fly.canBeHitByProjectile()!=clip,"flight=" + on + " mode=" + mode + " physicsOff=" + fly.noPhysics);
                fly.getAbilities().flying = false;
                fly.doTick();
                check(fly.noPhysics==(mode==GameType.SPECTATOR),"landed " + mode);
            }
        }
        equipmentOnly = true;
        captain(true,false);
        equipmentOnly = false;
        cancelDeath = true;
        captain(true,false);
        cancelDeath = false;
        captain(false,false);
        captain(true,true);
        captain(true,false);
        village();
        level.getServer().setDifficulty(level,Difficulty.HARD,null,true);
        level.getWorld().setTime(18000);

    }
    @Override public void onEnable() { Bukkit.getPluginManager().registerEvents(this,this); }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try { test(); } catch (Throwable t) { failed=true; t.printStackTrace(); }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { zombie(false); zombie(true); } catch (Throwable t) { failed=true; t.printStackTrace(); }
            getLogger().info("PROBE_FINISH " + (failed?"FAIL":"PASS"));
        }, 10L);
        return true;
    }
}
