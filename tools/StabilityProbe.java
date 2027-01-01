import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import org.bukkit.Bukkit;
import org.leavesmc.leaves.event.player.UpdateSuppressionEvent;
import org.leavesmc.leaves.util.UpdateSuppressionException;
import net.minecraft.world.level.block.Blocks;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

import org.bukkit.event.EventHandler;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.block.*;
import net.minecraft.world.effect.*;
import net.minecraft.world.phys.*;
import net.minecraft.world.item.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.*;

public final class StabilityProbe extends JavaPlugin implements org.bukkit.event.Listener {
    private boolean failed;
    private void check(boolean ok, String what) {
        if (!ok) failed = true;
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + what);
    }
    private static final class Link extends BotConnection {
        Link(EmbeddedChannel pipe) {
            channel = pipe;
            address = new java.net.InetSocketAddress("127.0.0.1", 12345);
        }
        @Override public <T extends net.minecraft.network.PacketListener> void setupInboundProtocol(net.minecraft.network.ProtocolInfo<T> info, T listener) {}
        @Override public void setupOutboundProtocol(net.minecraft.network.ProtocolInfo<?> protocol) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
        }
    }
    private ServerPlayer player;
    private final List<UpdateSuppressionEvent> notices = new ArrayList<>();
    @EventHandler public void suppression(UpdateSuppressionEvent event) {
        notices.add(event);
        if (event.getThrowable() == overflow && notices.size() == 1) {
            ((CraftWorld) event.getPosition().getWorld()).getHandle().leavesFlushOverflow();
        }
    }
    private StackOverflowError overflow;
    private void testPhysicsBoundary(ServerLevel level) {
        var pos = new BlockPos.MutableBlockPos(6, 125, 4);
        var original = net.minecraft.world.level.Level.lastPhysicsProblem;
        overflow = new StackOverflowError("synthetic physics boundary");
        var state = new net.minecraft.world.level.block.state.BlockState(Blocks.DIRT,
            new net.minecraft.world.level.block.state.properties.Property<?>[0], new Comparable<?>[0]) {
            int calls;
            @Override public void handleNeighborChanged(net.minecraft.world.level.Level world, BlockPos at,
                    net.minecraft.world.level.block.Block block, net.minecraft.world.level.redstone.Orientation orientation, boolean moved) {
                if (++calls != 2) throw overflow;
                // Do not construct a CrashReport here: hardware diagnostics can stall the server thread.
            }
        };
        try {
            net.minecraft.world.level.Level.lastPhysicsProblem = null;
            net.minecraft.world.level.redstone.NeighborUpdater.executeUpdate(level, state, pos, Blocks.CLAY, null, false);
            pos.set(7, 125, 4);
            check(new BlockPos(6, 125, 4).equals(net.minecraft.world.level.Level.lastPhysicsProblem), "physics overflow recorded immutable position");
            net.minecraft.world.level.redstone.NeighborUpdater.executeUpdate(level, state, pos, Blocks.CLAY, null, false);
            check(state.calls == 2 && notices.isEmpty(), "next physics notification delivered before deferred event");
            net.minecraft.world.level.redstone.NeighborUpdater.executeUpdate(level, state, pos, Blocks.DIRT, null, false);
        } finally {
            net.minecraft.world.level.Level.lastPhysicsProblem = original;
        }
    }
    private void testNotice(ServerLevel level) {
        var pos = new BlockPos.MutableBlockPos(6, 125, 4);
        var missing = new UpdateSuppressionException(null, null, null, null, fault);
        missing.provideBlock(level, pos, Blocks.DIRT);
        var supplied = new UpdateSuppressionException(pos, level, Blocks.DIRT, player, fault);
        pos.set(9, 90, 9);
        supplied.provideBlock(level.getServer().getLevel(net.minecraft.world.level.Level.NETHER), pos, Blocks.CLAY);
        for (var notice : List.of(missing, supplied)) {
            check(notice.getMessage().contains("from DIRT at [x:6,y:125,z:4] in minecraft:overworld"), notice.getMessage());
            notice.consume();
        }
        check(notices.size() == 2 && notices.getFirst().getPlayer() == null && notices.getLast().getPlayer() == player.getBukkitEntity()
            && notices.stream().allMatch(e -> e.getThrowable() == fault && e.getMaterial() == org.bukkit.Material.DIRT
                && new org.bukkit.Location(level.getWorld(), 6, 125, 4).equals(e.getPosition())), "suppression event payload count=" + notices.size());
    }
    private boolean cancel, inject, nest, inside;
    private final List<String> batches = new ArrayList<>();
    private final RuntimeException fault = new IllegalStateException("probe break failure");
    private int expired, places, breaks, drops;
    @EventHandler public void effect(EntityPotionEffectEvent event) {
        if (player == null || event.getEntity() != player.getBukkitEntity() || event.getCause() != EntityPotionEffectEvent.Cause.EXPIRATION) return;
        expired++;
        if (expired == 1) {
            player.addEffect(new MobEffectInstance(MobEffects.REGENERATION, 100), null, EntityPotionEffectEvent.Cause.FOOD);
            check(!player.hasEffect(MobEffects.REGENERATION), "non-plugin effect deferred during iteration");
        }
    }
    private ItemStack replacement;
    @EventHandler public void place(BlockPlaceEvent e) {
        if (e.getPlayer() == player.getBukkitEntity()) {
            places++;
            if (replacement != null) player.setItemInHand(InteractionHand.MAIN_HAND, replacement);
            e.setCancelled(cancel);
        }
    }
    @EventHandler public void destroy(BlockBreakEvent e) {
        if (e.getPlayer() == player.getBukkitEntity()) { breaks++; e.setCancelled(cancel); }
    }
    @EventHandler public void drop(BlockDropItemEvent e) {
        if (e.getPlayer() == player.getBukkitEntity()) drops += e.getItems().size();
        if (nest) {
            batches.add(e.getBlock().getX() + ":" + e.getItems().stream().map(item -> item.getItemStack().getType().name()).toList());
            if (e.getBlock().getX() == 6) e.setCancelled(true);
        }
    }
    private boolean cancelChange;
    private int changes;
    @EventHandler public void change(org.bukkit.event.entity.EntityChangeBlockEvent event) {
        if (event.getEntity() == player.getBukkitEntity() && event.getBlock().getType() == org.bukkit.Material.SNOW) {
            changes++;
            if (cancelChange) event.setCancelled(true);
        }
    }
    private String snowMode;
    private int wearEvents, breakEvents;
    @EventHandler public void wear(org.bukkit.event.player.PlayerItemDamageEvent event) {
        if (snowMode == null || event.getPlayer() != player.getBukkitEntity()) return;
        wearEvents++;
        if (snowMode.equals("wearCancel")) event.setCancelled(true);
        if (snowMode.equals("wearSwap")) {
            replacement = new ItemStack(Items.DIAMOND_SHOVEL);
            player.setItemInHand(InteractionHand.MAIN_HAND, replacement);
        }
    }
    @EventHandler public void broken(org.bukkit.event.player.PlayerItemBreakEvent event) {
        if (snowMode != null && event.getPlayer() == player.getBukkitEntity()) breakEvents++;
    }
    private ItemStack physicsSwap;
    @EventHandler public void physics(org.bukkit.event.block.BlockPhysicsEvent event) {
        if (physicsSwap != null && event.getSourceBlock().getType() == org.bukkit.Material.SNOW) {
            replacement = physicsSwap;
            physicsSwap = null;
            player.setItemInHand(InteractionHand.MAIN_HAND, replacement);
        }
    }
    private void snow(ServerLevel level, BlockPos pos) {
        var config = org.leavesmc.leaves.LeavesConfig.modify;
        boolean saved = config.shaveSnowLayers;
        var layers = net.minecraft.world.level.block.SnowLayerBlock.LAYERS;
        try {
            for (String mode : List.of("off", "bottom", "pick", "change", "place", "swapCancel", "swap", "physics", "physicsSilk", "wearCancel", "wearSwap", "break", "plain", "silk", "last")) {
                config.shaveSnowLayers = !mode.equals("off");
                cancelChange = mode.equals("change");
                cancel = mode.equals("place") || mode.equals("swapCancel");
                replacement = mode.startsWith("swap") ? new ItemStack(Items.DIAMOND_SHOVEL) : null;
                int count = mode.equals("last") ? 1 : 8;
                level.setBlockAndUpdate(pos, Blocks.SNOW.defaultBlockState().setValue(layers, count));
                var tool = new ItemStack(mode.equals("pick") ? Items.IRON_PICKAXE : Items.IRON_SHOVEL);
                boolean silk = mode.equals("silk") || mode.equals("physicsSilk");
                boolean breaking = mode.equals("break");
                if (breaking) tool.setDamageValue(tool.getMaxDamage() - 1);
                if (silk) tool.enchant(level.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                    .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.SILK_TOUCH), 1);
                player.setItemInHand(InteractionHand.MAIN_HAND, tool);
                int p = places, c = changes;
                var face = mode.equals("bottom") ? Direction.DOWN : Direction.UP;
                var hit = new BlockHitResult(Vec3.atCenterOf(pos), face, pos, false);
                boolean physics = mode.startsWith("physics");
                physicsSwap = physics ? new ItemStack(Items.DIAMOND_SHOVEL) : null;
                wearEvents = breakEvents = 0;
                snowMode = mode;
                try {
                    player.gameMode.useItemOn(player, level, tool, InteractionHand.MAIN_HAND, hit);
                } finally {
                    physicsSwap = null;
                    snowMode = null;
                }
                var state = level.getBlockState(pos);
                int left = state.isAir() ? 0 : state.is(Blocks.SNOW) ? state.getValue(layers) : -1;
                var loot = new ArrayList<Item>();
                for (var entity : level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new AABB(pos).inflate(2))) {
                    var stack = entity.getItem();
                    if (!stack.is(Items.SNOW) && !stack.is(Items.SNOWBALL)) continue;
                    for (int i = 0; i < stack.getCount(); i++) loot.add(stack.getItem());
                    entity.discard();
                }
                boolean swapped = physics || mode.equals("wearSwap");
                boolean used = swapped || breaking || List.of("wearCancel", "plain", "silk", "last").contains(mode);
                int damage = player.getMainHandItem().getDamageValue();
                check(left == count - (used ? 1 : 0)
                    && (breaking ? tool.isEmpty() && player.getMainHandItem().isEmpty() : damage == (used && !swapped && !mode.equals("wearCancel") ? 1 : 0))
                    && wearEvents == (used ? 1 : 0) && breakEvents == (breaking ? 1 : 0)
                    && loot.equals(used ? List.of(silk ? Items.SNOW : Items.SNOWBALL) : List.of())
                    && (!swapped || replacement != null)
                    && (replacement == null || (player.getMainHandItem() == replacement && tool.getDamageValue() == (swapped ? 1 : 0)))
                    && changes - c == (used || cancelChange || cancel || replacement != null ? 1 : 0)
                    && places - p == (used || cancel || replacement != null ? 1 : 0),
                    "snow=" + mode + " left=" + left + " loot=" + loot + " damage=" + damage + " original=" + tool.getDamageValue() + " wear/break=" + wearEvents + "/" + breakEvents + " events=" + (changes-c) + "/" + (places-p));
            }
        } finally {
            cancel = cancelChange = false;
            config.shaveSnowLayers = saved;
            level.removeBlock(pos, false);
        }
    }
    private UpdateSuppressionException placementFault;
    private void placementFailure(ServerLevel level, BlockPos base) {
        var pos = base.above();
        var hit = new BlockHitResult(Vec3.atCenterOf(base), Direction.UP, base, false);
        var outer = new ArrayList<net.minecraft.world.entity.item.ItemEntity>();
        var saved = level.captureDrops;
        var expected = new UpdateSuppressionException(null, null, null, null, fault);
        int prior = places;
        try {
            level.captureDrops = outer;
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 2));
            placementFault = expected;
            boolean propagated = false;
            try {
                player.getMainHandItem().useOn(new net.minecraft.world.item.context.UseOnContext(player, InteractionHand.MAIN_HAND, hit));
            } catch (UpdateSuppressionException ex) {
                if (ex != expected) throw ex;
                propagated = true;
            }
            var state = level.getBlockState(pos);
            boolean clean = !level.captureBlockStates && level.capturedBlockStates.isEmpty() && level.capturedBlockEntities.isEmpty()
                && level.captureDrops == outer && outer.isEmpty();
            check(propagated && placementFault == null && state.isAir() && player.getMainHandItem().getCount() == 2
                && places == prior && clean, "place fault propagated=" + propagated + " block=" + state + " count="
                + player.getMainHandItem().getCount() + " events=" + (places-prior) + " clean=" + clean);
        } finally {
            placementFault = null;
            level.captureDrops = saved;
            level.removeBlock(pos, false);
        }
        player.getMainHandItem().useOn(new net.minecraft.world.item.context.UseOnContext(player, InteractionHand.MAIN_HAND, hit));
        check(level.getBlockState(pos).is(Blocks.DIRT) && player.getMainHandItem().getCount() == 1 && places == prior + 1,
            "next placement consumes one item and fires once");
        level.removeBlock(pos, false);
    }
    private void test(ServerLevel level) throws Exception {
        var api = player.getBukkitEntity();
        api.setGameMode(org.bukkit.GameMode.SURVIVAL);
        var v = new Vec3(0.125, 0, 0);
        player.setDeltaMovement(v);
        player.setDeltaMovement(Double.NaN, 0, 0);
        check(player.getDeltaMovement().equals(v), "reject NaN motion");
        player.addDeltaMovement(0, Double.POSITIVE_INFINITY, 0);
        check(player.getDeltaMovement().equals(v), "reject infinite impulse");
        player.setDeltaMovement(Vec3.ZERO);
        player.addEffect(new MobEffectInstance(MobEffects.SPEED, 1));
        player.addEffect(new MobEffectInstance(MobEffects.JUMP_BOOST, 1));
        var tick = net.minecraft.world.entity.LivingEntity.class.getDeclaredMethod("tickEffects");
        tick.setAccessible(true);
        tick.invoke(player);
        check(expired == 2 && !player.hasEffect(MobEffects.SPEED) && !player.hasEffect(MobEffects.JUMP_BOOST)
            && player.hasEffect(MobEffects.REGENERATION), "queue drained after both expirations=" + expired);
        var base = new BlockPos(6,124,4);
        level.setBlockAndUpdate(base, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        var block = api.getWorld().getBlockAt(6,125,4);
        var hit = new BlockHitResult(new Vec3(6.5,125,4.5), Direction.UP, base, false);
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIRT, 2));
        for (boolean veto : new boolean[]{true,false}) {
            cancel = veto;
            player.gameMode.useItemOn(player, level, player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
            check(places == (veto ? 1 : 2) && block.getType() == (veto ? org.bukkit.Material.AIR : org.bukkit.Material.DIRT)
                && player.getMainHandItem().getCount() == (veto ? 2 : 1), "place veto="+veto+" events="+places+" block="+block.getType()+" count="+player.getMainHandItem().getCount());
        }
        for (boolean veto : new boolean[]{true,false}) {
            cancel = veto;
            api.breakBlock(block);
            int items = api.getWorld().getNearbyEntities(block.getLocation(),2,2,2).stream()
                .filter(e -> e instanceof org.bukkit.entity.Item).map(e -> ((org.bukkit.entity.Item)e).getItemStack())
                .filter(i -> i.getType()==org.bukkit.Material.DIRT).mapToInt(i -> i.getAmount()).sum();
            check(breaks == (veto ? 1 : 2) && block.getType() == (veto ? org.bukkit.Material.DIRT : org.bukkit.Material.AIR)
                && items == (veto ? 0 : 1) && drops == items && player.getMainHandItem().getCount()==1,
                "break veto="+veto+" events="+breaks+" dirt="+items+" drops="+drops);
        }
        for (boolean nested : new boolean[]{false, true}) {
            var outer = nested ? new ArrayList<net.minecraft.world.entity.item.ItemEntity>() : null;
            level.captureDrops = outer;
            try {
                block.setType(org.bukkit.Material.DIRT);
                inject = true;
                boolean propagated = false;
                try {
                    player.gameMode.destroyBlock(base.above());
                } catch (RuntimeException error) {
                    if (error != fault) throw error;
                    propagated = true;
                } finally {
                    inject = false;
                }
                check(propagated && block.getType().isAir() && level.captureDrops == outer,
                    "break fault propagated=" + propagated + " nested=" + nested + " restored=" + (level.captureDrops == outer));
            } finally {
                level.captureDrops = null;
            }
        }
        block.setType(org.bukkit.Material.DIRT);
        java.util.function.IntSupplier dirt = () -> api.getWorld().getNearbyEntities(block.getLocation(),3,3,3).stream()
            .filter(e -> e instanceof org.bukkit.entity.Item).map(e -> ((org.bukkit.entity.Item)e).getItemStack())
            .filter(i -> i.getType()==org.bukkit.Material.DIRT).mapToInt(i -> i.getAmount()).sum();
        int prior = drops, before = dirt.getAsInt();
        check(api.breakBlock(block) && drops == prior + 1 && dirt.getAsInt() == before + 1 && level.captureDrops == null, "next break delivers one drop");
        var inner = api.getWorld().getBlockAt(7,125,4);
        block.setType(org.bukkit.Material.DIRT);
        inner.setType(org.bukkit.Material.CLAY);
        nest = true;
        try {
            api.breakBlock(block);
        } finally {
            nest = false;
        }
        int clay = api.getWorld().getNearbyEntities(inner.getLocation(),3,3,3).stream()
            .filter(e -> e instanceof org.bukkit.entity.Item).map(e -> ((org.bukkit.entity.Item)e).getItemStack())
            .filter(i -> i.getType()==org.bukkit.Material.CLAY_BALL).mapToInt(i -> i.getAmount()).sum();
        check(batches.size() == 2 && batches.getFirst().startsWith("7:[CLAY_BALL") && batches.getLast().equals("6:[DIRT]")
            && clay == 4 && dirt.getAsInt() == before + 1 && level.captureDrops == null, "nested batches=" + batches + " clay=" + clay + " dirt=" + dirt.getAsInt());
        snow(level, base.above());
        placementFailure(level, base);
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        var level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        var profile = new GameProfile(UUID.randomUUID(), "StableProbe");
        var pipe = new EmbeddedChannel();
        var list = level.getServer().getPlayerList();
        try {
            player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault()) {
                @Override public boolean hasInfiniteMaterials() {
                    if (placementFault != null && level.captureBlockStates && !level.capturedBlockStates.isEmpty()
                        && level.getBlockState(new BlockPos(6,125,4)).is(Blocks.DIRT)) {
                        var error = placementFault;
                        placementFault = null;
                        throw error;
                    }
                    return super.hasInfiniteMaterials();
                }
                @Override public boolean preventsBlockDrops() {
                    if (inject && level.captureDrops != null) throw fault;
                    if (nest && !inside && level.captureDrops != null) {
                        inside = true;
                        try {
                            gameMode.destroyBlock(new BlockPos(7,125,4));
                        } finally {
                            inside = false;
                        }
                    }
                    return super.preventsBlockDrops();
                }
            };
            player.setPos(4,125,4);
            list.placeNewPlayer(new Link(pipe), player, CommonListenerCookie.createInitial(profile,false));
            Bukkit.getPluginManager().registerEvents(this,this);
            test(level);
            testNotice(level);
            notices.clear();
            testPhysicsBoundary(level);
        } catch (Throwable t) { t.printStackTrace(); failed = true; }
        finally {

            if (list.getPlayer(profile.id()) != null) list.remove(player);
            pipe.finishAndReleaseAll();
        }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            check(notices.size() == 1 && notices.getFirst().getThrowable() == overflow
                && notices.getFirst().getMaterial() == org.bukkit.Material.CLAY
                && new org.bukkit.Location(level.getWorld(), 6, 125, 4).equals(notices.getFirst().getPosition()),
                "deferred physics origin, one event per world tick: " + notices.size());
            boolean enabled = org.leavesmc.leaves.LeavesConfig.modify.updateSuppressionCrashFix;
            notices.clear();
            try {
                org.leavesmc.leaves.LeavesConfig.modify.updateSuppressionCrashFix = false;
                testPhysicsBoundary(level);
            } catch (Throwable t) { t.printStackTrace(); failed = true; }
            finally { org.leavesmc.leaves.LeavesConfig.modify.updateSuppressionCrashFix = enabled; }
            Bukkit.getScheduler().runTaskLater(this, () -> {
                check(notices.isEmpty(), "disabled suppression retains Spigot protection without events");
                org.bukkit.event.HandlerList.unregisterAll((org.bukkit.event.Listener)this);
                getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
            }, 3L);
        }, 3L);
        return true;
    }
}
