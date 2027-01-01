import com.mojang.authlib.GameProfile;
import java.util.UUID;
import io.netty.channel.ChannelFutureListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.phys.*;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import net.minecraft.core.*;
import net.minecraft.server.level.*;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.piston.PistonBaseBlock;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.scores.*;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.command.leaves.subcommands.BlockUpdateCommand;

// Console-only fixture; all state is confined to a disposable flat world.
public class RedstoneProbe extends JavaPlugin implements Listener {
    private final BlockPos p = new BlockPos(6, 120, 6);
    private ServerLevel level;
    private boolean failed, nest, veto, cancelPhysics;
    private int physics;
    private String order = "";
    private void check(boolean ok, String note) {
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + note);
        failed |= !ok;
    }
    @EventHandler public void physics(BlockPhysicsEvent event) {
        physics++;
        if (cancelPhysics) event.setCancelled(true);
        if (nest) {
            if (event.getBlock().getX() == p.getX()) {
                order += "A";
                level.neighborChanged(p.east(), Blocks.STONE, null);
                order += "C";
            } else order += "B";
        }
    }
    @EventHandler public void power(BlockRedstoneEvent event) {
        if (veto) event.setNewCurrent(event.getOldCurrent());
    }
    @EventHandler public void retract(BlockPistonRetractEvent event) { event.setCancelled(veto); }
    private void updates(boolean legacy) {
        var cfg = LeavesConfig.modify.oldMC.updater;
        cfg.instantBlockUpdaterReintroduced = legacy;
        order = "";
        nest = true;
        level.neighborChanged(p, Blocks.STONE, null);
        nest = false;
        check(order.equals(legacy ? "ABC" : "ACB"), "nested=" + order + " instant=" + legacy);
        if (legacy) {
            var updater = new net.minecraft.world.level.redstone.CollectingNeighborUpdater(level, 1);
            int[] visits = {0};
            updater.setDebugListener(pos -> {
                if (++visits[0] == 1) updater.neighborChanged(p.east(), Blocks.STONE, null);
            });
            updater.neighborChanged(p, Blocks.STONE, null);
            check(visits[0] == 1, "chain limit preserved");
        }
        cfg.instantBlockUpdaterReintroduced = false;
        cfg.redstoneIgnoreUpwardsUpdate = legacy;
        for (var block : new Block[]{Blocks.REDSTONE_WIRE, Blocks.REPEATER, Blocks.COMPARATOR}) {
            var state = block.defaultBlockState();
            var result = state.updateShape(level, level, p, Direction.DOWN, p.below(), Blocks.AIR.defaultBlockState(), level.getRandom());
            check(legacy ? result == state : result.isAir(), block + " support legacy=" + legacy);
        }
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;
        level.setBlock(p.east(), Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true), flags);
        level.setBlock(p.east().above(), Blocks.REDSTONE_WIRE.defaultBlockState(), flags);
        var side = Blocks.REDSTONE_WIRE.defaultBlockState().updateShape(level, level, p, Direction.EAST, p.east(), level.getBlockState(p.east()), level.getRandom());
        check(side.getValue(RedstoneWireBlock.EAST).isConnected() != legacy, "trapdoor side legacy=" + legacy);
        level.setBlock(p.east().above(), Blocks.AIR.defaultBlockState(), flags);
        level.setBlock(p, Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.HALF, Half.TOP), flags);
        level.setBlock(p.above(), Blocks.REDSTONE_WIRE.defaultBlockState(), flags);
        level.setBlock(p.east(), Blocks.REDSTONE_BLOCK.defaultBlockState(), flags);
        cancelPhysics = true;
        level.neighborChanged(p, Blocks.REDSTONE_BLOCK, null);
        cancelPhysics = false;
        check(!level.getBlockState(p).getValue(TrapDoorBlock.OPEN), "physics veto " + legacy);
        veto = true;
        level.neighborChanged(p, Blocks.REDSTONE_BLOCK, null);
        veto = false;
        check(!level.getBlockState(p).getValue(TrapDoorBlock.OPEN) && level.getBlockState(p.above()).is(Blocks.REDSTONE_WIRE), "power veto " + legacy);
        level.neighborChanged(p, Blocks.REDSTONE_BLOCK, null);
        check(level.getBlockState(p).getValue(TrapDoorBlock.OPEN) && level.getBlockState(p.above()).is(Blocks.REDSTONE_WIRE) == legacy, "trapdoor wire " + legacy);
        level.setBlock(p.above(), Blocks.AIR.defaultBlockState(), flags);
        level.setBlock(p.east(), Blocks.AIR.defaultBlockState(), flags);
        level.setBlock(p, Blocks.AIR.defaultBlockState(), flags);
        cfg.redstoneIgnoreUpwardsUpdate = false;
        cfg.oldBlockRemoveBehaviour = legacy;
        level.setBlock(p, Blocks.LEVER.defaultBlockState().setValue(LeverBlock.POWERED, true), flags);
        physics = 0;
        level.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        check((physics > 0) == legacy, "quiet powered lever removal=" + physics + " legacy=" + legacy);
        var pos = p.north(legacy ? 4 : 2);
        level.setBlockAndUpdate(pos, Blocks.BARREL.defaultBlockState());
        var barrel = (BarrelBlockEntity) level.getBlockEntity(pos);
        barrel.setItem(0, new ItemStack(Items.DIAMOND, 7));
        check(!barrel.isValidBlockState(Blocks.STONE.defaultBlockState()), "entity validation " + legacy);
        level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
        int drops = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(pos))
            .stream().filter(e -> e.getItem().is(Items.DIAMOND)).mapToInt(e -> e.getItem().getCount()).sum();
        check(level.getBlockEntity(pos) == null && drops == 7, "barrel items=" + drops + " legacy=" + legacy);
        cfg.oldBlockRemoveBehaviour = false;
    }
    private boolean cancelSand;
    private int sandEvents;
    @EventHandler public void place(BlockPlaceEvent event) {
        if (event.getBlockPlaced().getType() == org.bukkit.Material.SAND) {
            sandEvents++;
            if (cancelSand) event.setCancelled(true);
        }
    }
    private void sand(boolean silent, boolean cancel) {
        var profile = new GameProfile(UUID.randomUUID(), "SandProbe");
        var server = level.getServer();
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        player.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), player, CommonListenerCookie.createInitial(profile, false)) {
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        };
        var target = p.south(3).above((silent ? 0 : 6) + (cancel ? 3 : 0));
        var anchor = target.west();
        level.setBlockAndUpdate(anchor, Blocks.STONE.defaultBlockState());
        var stack = new ItemStack(Items.SAND, 2);
        player.setItemInHand(InteractionHand.MAIN_HAND, stack);
        var hit = new BlockHitResult(Vec3.atCenterOf(anchor).add(0.5, 0, 0), Direction.EAST, anchor, false);
        sandEvents = 0;
        cancelSand = cancel;
        var result = stack.useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, hit));
        cancelSand = false;
        String label = "sand silent=" + silent + " cancel=" + cancel;
        check(sandEvents == 1 && result.consumesAction() != cancel && stack.getCount() == (cancel ? 2 : 1)
            && (cancel ? level.getBlockState(target).isAir() : level.getBlockState(target).is(Blocks.SAND)),
            label + " events=" + sandEvents + " count=" + stack.getCount() + " result=" + result);
        boolean scheduled = level.getBlockTicks().hasScheduledTick(target, Blocks.SAND);
        check(scheduled == (!silent && !cancel), label + " tick=" + scheduled);
    }
    private void command() {
        LeavesConfig.modify.noBlockUpdateCommand = true;
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "leaves blockupdate disable");
        check(BlockUpdateCommand.isNoBlockUpdate(), "console disabled");
        sand(true, false);
        sand(true, true);
        physics = 0;
        level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
        level.neighborChanged(p, Blocks.STONE, null);
        check(physics == 0 && level.getBlockState(p).is(Blocks.STONE), "silent placement and direct NC=" + physics);
        level.setBlockAndUpdate(p, Blocks.BARREL.defaultBlockState());
        ((BarrelBlockEntity) level.getBlockEntity(p)).setItem(0, new ItemStack(Items.STICK, 5));
        level.setBlockAndUpdate(p, Blocks.STONE.defaultBlockState());
        int sticks = level.getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class, new net.minecraft.world.phys.AABB(p))
            .stream().filter(e -> e.getItem().is(Items.STICK)).mapToInt(e -> e.getItem().getCount()).sum();
        check(sticks == 5 && level.getBlockEntity(p) == null, "silent barrel contents=" + sticks);
        LeavesConfig.modify.noBlockUpdateCommand = false;
        check(!BlockUpdateCommand.isNoBlockUpdate(), "config gate");
        LeavesConfig.modify.noBlockUpdateCommand = true;
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "leaves blockupdate enable");
        sand(false, false);
        sand(false, true);
        physics = 0;
        level.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
        check(!BlockUpdateCommand.isNoBlockUpdate() && physics > 0, "physics restored");
        LeavesConfig.modify.noBlockUpdateCommand = false;
    }
    private Objective objective(String name) {
        return level.getScoreboard().addObjective(name, ObjectiveCriteria.DUMMY, net.minecraft.network.chat.Component.literal(name), ObjectiveCriteria.RenderType.INTEGER, false, null);
    }
    private int score(Objective obj, ScoreHolder who) {
        var info = level.getScoreboard().getPlayerScoreInfo(who, obj);
        return info == null ? 0 : info.value();
    }
    private void bedrock() {
        var personal = objective("probe.bbl");
        var machine = objective("probe.mbb");
        var total = ScoreHolder.forNameOnly("$total");
        var player = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "Piston"), ClientInformation.createDefault());
        var settings = io.papermc.paper.configuration.GlobalConfiguration.get().unsupportedSettings;
        boolean old = settings.allowPermanentBlockBreakExploits;
        try {
            var state = Blocks.PISTON.defaultBlockState().setValue(PistonBaseBlock.FACING, Direction.EAST).setValue(PistonBaseBlock.EXTENDED, true);
            for (int i = 0; i < 5; i++) {
                var pos = p.above(5 + 3 * i);
                LeavesConfig.modify.bedrockBreakList = i != 0;
                settings.allowPermanentBlockBreakExploits = i != 1;
                veto = i == 2;
                level.setBlock(pos.east(), Blocks.BEDROCK.defaultBlockState(), Block.UPDATE_CLIENTS);
                level.setBlock(pos, state, Block.UPDATE_SKIP_ON_PLACE | Block.UPDATE_KNOWN_SHAPE);
                if (i == 4) Blocks.PISTON.setPlacedBy(level, pos, state, player, ItemStack.EMPTY);
                state.triggerEvent(level, pos, 1, Direction.EAST.get3DDataValue());
                check(level.getBlockState(pos.east()).isAir() == (i == 0 || i >= 3), "removal gate " + i);
                check(score(machine, total) == (i >= 3 ? 1 : 0) && score(personal, player) == (i == 4 ? 1 : 0), "attribution case=" + i + " machine=" + score(machine, total) + " player=" + score(personal, player));
            }
        } finally {
            settings.allowPermanentBlockBreakExploits = old;
            LeavesConfig.modify.bedrockBreakList = veto = false;
        }
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender)) return false;
        Bukkit.getPluginManager().registerEvents(this, this);
        level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        level.getWorld().setChunkForceLoaded(0, 0, true);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { updates(false); updates(true); command(); bedrock(); }
            catch (Throwable t) { t.printStackTrace(); failed = true; }
            getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
        }, 10);
        return true;
    }
}
