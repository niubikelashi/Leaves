import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import java.util.UUID;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.gossip.*;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.throwableitemprojectile.*;
import net.minecraft.world.inventory.*;
import net.minecraft.world.item.*;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.phys.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;

public class InteractionsProbe extends JavaPlugin implements Listener {
    private ServerLevel level;
    private boolean failed;
    private String veto = "";
    private int damage, knock, spins, points, manipulations;
    private final BlockPos origin = new BlockPos(6, 100, 6);
    private final InteractionHand hand = InteractionHand.MAIN_HAND;
    private void check(boolean test, String msg) {
        getLogger().info((test ? "PROBE_OK " : "PROBE_FAIL ") + msg);
        failed |= !test;
    }
    private ServerPlayer player(boolean lava, boolean wet, boolean riding) {
        var profile = new GameProfile(UUID.randomUUID(), "Probe");
        var server = level.getServer();
        var p = new ServerPlayer(server, level, profile, ClientInformation.createDefault()) {
            { spawnInvulnerableTime = 0; }
            @Override public boolean isInLava() { return lava; }
            @Override public boolean isInWaterOrRain() { return wet; }
            @Override public boolean isPassenger() { return riding; }
        };
        p.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), p, CommonListenerCookie.createInitial(profile, false)) {
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        };
        p.snapTo(6, 100, 6);
        p.setClientLoaded(true);
        return p;
    }
    private ServerPlayer player() { return player(false, false, false); }
    @EventHandler public void damage(EntityDamageEvent e) { damage++; if (veto.equals("damage")) e.setCancelled(true); }
    @EventHandler public void knock(io.papermc.paper.event.entity.EntityKnockbackEvent e) { knock++; if (veto.equals("knock")) e.setCancelled(true); }
    private void projectile(boolean snow, boolean enabled, String cancel) throws Exception {
        LeavesConfig.modify.snowballAndEggCanKnockback = enabled;
        veto = cancel;
        damage = knock = 0;
        var p = player();
        ThrowableItemProjectile ball = snow ? new Snowball(level, 5, 100, 6, new ItemStack(Items.SNOWBALL)) : new ThrownEgg(level, 5, 100, 6, new ItemStack(Items.EGG));
        ball.setDeltaMovement(1, 0, 0);
        var hit = (snow ? ThrowableBallProjectile.class : ThrownEgg.class).getDeclaredMethod("onHitEntity", EntityHitResult.class);
        hit.setAccessible(true);
        hit.invoke(ball, new EntityHitResult(p));
        boolean canPush = snow || enabled; // 26.4.1 tags vanilla snowballs for zero-damage knockback.
        boolean push = canPush && cancel.isEmpty();
        check(damage == 1 && knock == (canPush && !cancel.equals("damage") ? 1 : 0) && p.getHealth() == 20 && (push ? p.getDeltaMovement().x > 0.39 : p.getDeltaMovement().length() == 0),
            (snow ? "snow" : "egg") + " enabled=" + enabled + " veto=" + veto + " damage/knock=" + damage + "/" + knock + " motion=" + p.getDeltaMovement());
    }
    @EventHandler public void dispense(BlockDispenseEvent e) { if (veto.equals("dispense")) e.setCancelled(true); }
    private void shear(boolean enabled, boolean cancel) {
        LeavesConfig.modify.oldMC.shearsInDispenserCanZeroAmount = enabled;
        veto = cancel ? "dispense" : "";
        var pos = origin.west();
        level.setBlock(pos, Blocks.DISPENSER.defaultBlockState().setValue(DispenserBlock.FACING, Direction.EAST), 2);
        var dispenser = (DispenserBlockEntity) level.getBlockEntity(pos);
        var tool = new ItemStack(Items.SHEARS);
        tool.setDamageValue(tool.getMaxDamage() - 2);
        dispenser.setItem(0, tool);
        for (int i = 0; i < 3; i++) {
            level.setBlock(origin, Blocks.BEEHIVE.defaultBlockState().setValue(BeehiveBlock.HONEY_LEVEL, 5), 2);
            ((DispenserBlock) Blocks.DISPENSER).dispenseFrom(level, level.getBlockState(pos), pos);
            tool = dispenser.getItem(0);
            int honey = level.getBlockState(origin).getValue(BeehiveBlock.HONEY_LEVEL);
            check(honey == (cancel ? 5 : 0) && tool.getCount() == (cancel || enabled || i == 0 ? 1 : 0) && (tool.isEmpty() || tool.getDamageValue() == tool.getMaxDamage() - (cancel ? 2 : i == 0 ? 1 : 0)),
                "shear enabled=" + enabled + " veto=" + cancel + " step=" + i + " honey=" + honey + " count=" + tool.getCount() + " wear=" + tool.getDamageValue());
            if (cancel || tool.isEmpty()) break;
        }
    }
    @EventHandler public void manipulate(PlayerArmorStandManipulateEvent e) { manipulations++; if (veto.equals("arm")) e.setCancelled(true); }
    private void arms(boolean enabled, boolean locked, boolean cancel) {
        LeavesConfig.modify.stickChangeArmorStandArmStatus = enabled;
        manipulations = 0;
        veto = cancel ? "arm" : "";
        var stand = new ArmorStand(level, 7, 100, 6);
        stand.disabledSlots = locked ? -1 : 0;
        stand.setShowArms(false);
        var p = player();
        p.setItemInHand(hand, new ItemStack(Items.STICK));
        p.setShiftKeyDown(true);
        stand.interact(p, hand, Vec3.ZERO);
        boolean expect = enabled && !locked && !cancel;
        check(stand.showArms() == expect && p.getItemInHand(hand).is(Items.STICK) && manipulations == (enabled && !locked ? 1 : 0), "arms enabled=" + enabled + " locked=" + locked + " veto=" + cancel + " show=" + stand.showArms());
        if (expect) {
            stand.interact(p, hand, Vec3.ZERO);
            check(!stand.showArms() && p.getItemInHand(hand).is(Items.STICK) && stand.getItemBySlot(EquipmentSlot.MAINHAND).isEmpty(), "hide arms without swapping");
        }
    }
    @EventHandler public void change(EntityChangeBlockEvent e) { if (veto.equals("farm")) e.setCancelled(true); }
    private void farm(boolean enabled, boolean boots, boolean cancel) {
        LeavesConfig.modify.noFeatherFallingTrample = enabled;
        veto = cancel ? "farm" : "";
        var p = player();
        var shoe = new ItemStack(Items.IRON_BOOTS);
        if (boots) shoe.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.FEATHER_FALLING), 1);
        p.setItemSlot(EquipmentSlot.FEET, shoe);
        level.setBlock(origin, Blocks.FARMLAND.defaultBlockState(), 2);
        Blocks.FARMLAND.fallOn(level, level.getBlockState(origin), origin, p, 8.0);
        check(level.getBlockState(origin).is(cancel || enabled && boots ? Blocks.FARMLAND : Blocks.DIRT) && p.getHealth() < 20, "farm enabled=" + enabled + " boots=" + boots + " veto=" + cancel + " block=" + level.getBlockState(origin) + " hp=" + p.getHealth());
    }
    private void gossip(boolean enabled) {
        LeavesConfig.modify.sharedVillagerDiscounts = enabled;
        var g = new GossipContainer();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        g.add(a, GossipType.MAJOR_POSITIVE, 15);
        g.add(b, GossipType.MINOR_NEGATIVE, 10);
        check(g.getReputation(b, t -> true) == (enabled ? 65 : -10) && g.getReputation(a, t -> true) == 75 && g.getReputation(b, t -> t == GossipType.MINOR_NEGATIVE) == -10, "shared enabled=" + enabled + " b=" + g.getReputation(b, t -> true));
        g.add(c, GossipType.MAJOR_POSITIVE, 15);
        check(g.getReputation(b, t -> true) == (enabled ? 90 : -10), "shared cap enabled=" + enabled + " b=" + g.getReputation(b, t -> true));
    }
    @EventHandler public void spin(PlayerRiptideEvent e) { spins++; if (veto.equals("spin")) e.setCancelled(true); }
    private void spin(boolean enabled, boolean lava, boolean wet, boolean riding, boolean cancel) {
        LeavesConfig.modify.lavaRiptide = enabled;
        spins = 0;
        veto = cancel ? "spin" : "";
        var p = player(lava, wet, riding);
        var spear = new ItemStack(Items.TRIDENT);
        spear.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.RIPTIDE), 1);
        p.setItemInHand(hand, spear);
        boolean used = Items.TRIDENT.use(level, p, hand) == InteractionResult.CONSUME;
        boolean released = Items.TRIDENT.releaseUsing(spear, level, p, 71980);
        boolean ready = wet || enabled && lava && !riding;
        boolean push = ready && !riding && !cancel;
        check(used == ready && released == push && (p.getDeltaMovement().length() > 0) == push && spins == (ready && !riding ? 1 : 0), "riptide enabled=" + enabled + " lava/wet/riding/veto=" + lava + "/" + wet + "/" + riding + "/" + cancel + " used/released/events=" + used + "/" + released + "/" + spins);
    }
    private void anvil(boolean enabled, boolean valid) {
        LeavesConfig.modify.avoidAnvilTooExpensive = enabled;
        var p = player();
        var menu = new AnvilMenu(1, p.getInventory(), ContainerLevelAccess.create(level, origin));
        var pick = new ItemStack(Items.IRON_PICKAXE);
        pick.set(DataComponents.REPAIR_COST, 45);
        pick.setDamageValue(50);
        menu.getSlot(0).set(pick);
        menu.getSlot(1).set(new ItemStack(valid ? Items.IRON_INGOT : Items.DIRT));
        menu.createResult();
        var out = menu.getSlot(2);
        check((!out.getItem().isEmpty()) == (valid && enabled) && !out.mayPickup(p), "anvil enabled=" + enabled + " valid=" + valid + " cost=" + menu.getCost() + " out=" + out.getItem());
        p.experienceLevel = 55;
        check(out.mayPickup(p) == (valid && enabled), "anvil paid pickup enabled=" + enabled + " valid=" + valid);
        if (enabled && valid) {
            org.bukkit.inventory.view.AnvilView view = menu.getBukkitView();
            for (int cap : new int[]{40, 30, 60}) {
                view.setMaximumRepairCost(cap);
                menu.createResult();
                check(view.getMaximumRepairCost() == cap && out.mayPickup(p) == (46 < cap)
                    && out.getItem().isEmpty() == (46 >= cap), "Bukkit anvil cap=" + cap + " result=" + out.getItem());
            }
            if (out.mayPickup(p)) {
                out.onTake(p, out.remove(1));
                check(p.experienceLevel == 9 && menu.getSlot(0).getItem().isEmpty() && menu.getSlot(1).getItem().isEmpty(), "anvil charged 46 levels and consumed inputs");
            } else check(false, "anvil cap restored");
        }
    }
    @EventHandler public void cooldown(PlayerExpCooldownChangeEvent e) { if (veto.equals("cooldown")) e.setNewCooldown(6); }
    @EventHandler public void pickup(com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent e) { if (veto.equals("xp")) e.setCancelled(true); }
    @EventHandler public void change(PlayerExpChangeEvent e) {
        points++;
        e.setAmount(3);
        if (points == 1 && veto.equals("mid-batch")) e.getPlayer().setExpCooldown(6);
    }
    private void xp(boolean fast, boolean cancel) {
        LeavesConfig.modify.fastAbsorbPredicate = p -> fast;
        points = 0;
        veto = cancel ? "xp" : "";
        var p = player();
        var orb = new ExperienceOrb(level, 6, 100, 6, 2);
        orb.count = 3;
        level.addFreshEntity(orb);
        orb.playerTouch(p);
        int n = cancel ? 0 : fast ? 3 : 1;
        check(points == n && p.totalExperience == 3*n && orb.count == 3-n && orb.isRemoved() == (n == 3) && p.takeXpDelay == (cancel || fast ? 0 : 2), "xp fast=" + fast + " veto=" + cancel + " points/events/left/delay=" + p.totalExperience + "/" + points + "/" + orb.count + "/" + p.takeXpDelay);
        if (!orb.isRemoved()) orb.discard();
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
            level.getWorld().setChunkForceLoaded(0, 0, true);
            Bukkit.getPluginManager().registerEvents(this, this);
            for (boolean on : new boolean[]{false, true}) {
                for (boolean snow : new boolean[]{false, true}) {
                    projectile(snow, on, "");
                    if (on) { projectile(snow, true, "damage"); projectile(snow, true, "knock"); }
                }
                shear(on, false);
                arms(on, false, false);
                farm(on, true, false);
                gossip(on);
                spin(on, true, false, false, false);
                anvil(on, true);
                xp(on, false);
            }
            shear(true, true);
            arms(true, true, false);
            arms(true, false, true);
            farm(true, false, false);
            farm(true, false, true);
            spin(true, true, false, true, false);
            spin(true, true, false, false, true);
            spin(true, false, false, false, false);
            spin(true, false, true, false, false);
            spin(true, false, true, true, false);
            var thrower = player(true, false, false);
            var plain = new ItemStack(Items.TRIDENT);
            thrower.setItemInHand(hand, plain);
            check(Items.TRIDENT.use(level, thrower, hand) == InteractionResult.CONSUME && Items.TRIDENT.releaseUsing(plain, level, thrower, 71980)
                && plain.isEmpty() && thrower.getDeltaMovement().length() == 0, "plain lava trident still thrown");
            anvil(true, false);
            xp(true, true);
            for (String mode : new String[]{"cooldown", "mid-batch"}) {
                veto = mode;
                points = 0;
                var p = player();
                var orb = new ExperienceOrb(level, 7, 100, 6, 2);
                orb.count = 3;
                level.addFreshEntity(orb);
                orb.playerTouch(p);
                check(points == 1 && p.takeXpDelay == 6 && p.totalExperience == 3 && orb.count == 2 && !orb.isRemoved(),
                    "plugin " + mode + " events/left/delay=" + points + "/" + orb.count + "/" + p.takeXpDelay);
                if (!orb.isRemoved()) orb.discard();
            }
        } catch (Throwable t) { failed = true; t.printStackTrace(); }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
        return true;
    }
}
