import com.mojang.authlib.GameProfile;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.TripWireBlock;
import net.minecraft.world.level.block.TripWireHookBlock;
import net.minecraft.world.level.levelgen.feature.EndPlatformFeature;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.LeavesConfig.ModifyConfig.MinecraftOLDConfig.TripwireConfig.TripwireBehavior;

/** Test-only server plugin. All mutations are restricted to a disposable flat world. */
public final class WireProbe extends JavaPlugin implements Listener {
    private final BlockPos wire = new BlockPos(6, 120, 6);
    private ServerLevel level;
    private ServerPlayer player;
    private int drops, hooks, dirt, flows, portalEvents, failures, round;
    private boolean cancelFlow, cancelPortal;
    private final String[] modes = {"off", "disabled", "cancel", "on"};

    @EventHandler public void item(ItemSpawnEvent event) {
        if (event.getLocation().getY() < 118) return;
        var stack = event.getEntity().getItemStack();
        switch (stack.getType()) {
            case STRING -> drops += stack.getAmount();
            case TRIPWIRE_HOOK -> hooks += stack.getAmount();
            case DIRT -> dirt += stack.getAmount();
            default -> { return; }
        }
        // Never cancel item spawns. Verify surviving world entities after the last pulse.
    }

    @EventHandler public void flow(BlockFromToEvent event) {
        if (event.getToBlock().getType() == Material.TRIPWIRE) {
            flows++;
            if (cancelFlow) event.setCancelled(true);
        }
    }

    @EventHandler public void portal(PortalCreateEvent event) {
        portalEvents++;
        if (cancelPortal) event.setCancelled(true);
    }

    private void check(boolean ok, String label) {
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + label);
        if (!ok) failures++;
    }

    private void later(int ticks, Runnable action) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try {
                action.run();
            } catch (Throwable t) {
                t.printStackTrace();
                getLogger().info("PROBE_FINISH ERROR");
            }
        }, ticks);
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) || level != null) return false;
        Bukkit.getPluginManager().registerEvents(this, this);
        later(1, () -> {
            CraftWorld world = (CraftWorld) Bukkit.getWorlds().getFirst();
            world.setChunkForceLoaded(0, 0, true);
            level = world.getHandle();
            player = new ServerPlayer(level.getServer(), level, new GameProfile(UUID.randomUUID(), "ShearProbe"), ClientInformation.createDefault());
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.SHEARS));
            var config = LeavesConfig.modify.oldMC.tripwire;
            check(!config.stringTripwireHookDuplicate && config.tripwireBehavior == TripwireBehavior.VANILLA_21, "defaults");
            getLogger().info("PROBE_CONFIG skipTripwireHookPlacementValidation=" + GlobalConfiguration.get().unsupportedSettings.skipTripwireHookPlacementValidation);
            GlobalConfiguration.get().unsupportedSettings.skipTripwireHookPlacementValidation = false;
            later(20, () -> waterControls(false));
        });
        return true;
    }

    private int torches;

    @EventHandler public void torch(ItemSpawnEvent event) {
        var stack = event.getEntity().getItemStack();
        if (stack.getType() == Material.TORCH && event.getLocation().getY() >= 118) torches += stack.getAmount();
    }

    private void waterControls(boolean enabled) {
        LeavesConfig.modify.oldMC.tripwire.stringTripwireHookDuplicate = enabled;
        GlobalConfiguration.get().blockUpdates.disableTripwireUpdates = false;
        BlockPos source = new BlockPos(enabled ? 11 : 4, 130, 10);
        for (int x = -2; x <= 2; x++) {
            for (int z = -1; z <= 1; z++) {
                level.setBlockAndUpdate(source.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                if (Math.abs(x) == 2 || z != 0) level.setBlockAndUpdate(source.offset(x, 0, z), Blocks.STONE.defaultBlockState());
            }
        }
        level.setBlockAndUpdate(source.west(), Blocks.TRIPWIRE.defaultBlockState());
        level.setBlockAndUpdate(source.east(), Blocks.TORCH.defaultBlockState());
        check(!level.getBlockState(source.west()).getValue(TripWireBlock.DISARMED)
            && level.getBlockState(source.east()).is(Blocks.TORCH), "ordinary controls ready enabled=" + enabled);
        drops = torches = 0;
        level.setBlockAndUpdate(source, Blocks.WATER.defaultBlockState());
        later(20, () -> {
            boolean washed = level.getBlockState(source.west()).is(Blocks.WATER) && level.getBlockState(source.east()).is(Blocks.WATER);
            level.setBlockAndUpdate(source, Blocks.AIR.defaultBlockState());
            later(20, () -> {
                check(washed && level.getBlockState(source.west()).isAir() && level.getBlockState(source.east()).isAir()
                    && drops == 1 && torches == 1, "ordinary water enabled=" + enabled + " washed=" + washed + " strings=" + drops + " torches=" + torches);
                if (enabled) setup();
                else waterControls(true);
            });
        });
    }

    private boolean attached() {
        return level.getBlockState(wire.west()).getOptionalValue(TripWireHookBlock.ATTACHED).orElse(false)
            && level.getBlockState(wire.east(2)).getOptionalValue(TripWireHookBlock.ATTACHED).orElse(false);
    }

    private void setup() {
        String mode = modes[round];
        var config = LeavesConfig.modify.oldMC.tripwire;
        config.stringTripwireHookDuplicate = !mode.equals("off");
        var updates = GlobalConfiguration.get().blockUpdates;
        updates.disableTripwireUpdates = false;
        for (int x = -2; x <= 3; x++) {
            for (int z = -2; z <= 1; z++) {
                level.setBlockAndUpdate(wire.offset(x, -1, z), Blocks.STONE.defaultBlockState());
                boolean empty = z == 0 && x >= -1 && x <= 2 || z == -1 && x == 0;
                level.setBlockAndUpdate(wire.offset(x, 0, z), (empty ? Blocks.AIR : Blocks.STONE).defaultBlockState());
            }
        }
        level.setBlockAndUpdate(wire.west(), Blocks.TRIPWIRE_HOOK.defaultBlockState().setValue(TripWireHookBlock.FACING, Direction.EAST));
        level.setBlockAndUpdate(wire.east(2), Blocks.TRIPWIRE_HOOK.defaultBlockState().setValue(TripWireHookBlock.FACING, Direction.WEST));
        level.setBlockAndUpdate(wire, Blocks.TRIPWIRE.defaultBlockState());
        level.setBlockAndUpdate(wire.east(), Blocks.TRIPWIRE.defaultBlockState());
        check(attached(), mode + " attached before shearing");
        updates.disableTripwireUpdates = mode.equals("disabled");
        var state = level.getBlockState(wire);
        state.getBlock().playerWillDestroy(level, wire, state, player);
        check(level.getBlockState(wire).getValue(TripWireBlock.DISARMED) != updates.disableTripwireUpdates, mode + " shears");
        level.destroyBlock(wire, true, player);
        later(15, () -> {
            check(level.getBlockState(wire).is(Blocks.TRIPWIRE) == (round >= 2), mode + " restored after shearing");
            level.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).forEach(org.bukkit.entity.Item::remove);
            drops = hooks = flows = 0;
            cancelFlow = mode.equals("cancel");
            pulse(1);
        });
    }

    private void pulse(int n) {
        level.setBlockAndUpdate(wire.north(), Blocks.WATER.defaultBlockState());
        later(7, () -> {
            level.setBlockAndUpdate(wire.north(), Blocks.AIR.defaultBlockState());
            later(17, () -> {
                String mode = modes[round];
                boolean reattached = attached() && level.getBlockState(wire).is(Blocks.TRIPWIRE) && level.getBlockState(wire.east()).is(Blocks.TRIPWIRE);
                String msg = mode + " cycle=" + n + " drops=" + drops + " hooks=" + hooks + " flows=" + flows + " attached=" + reattached + " block=" + level.getBlockState(wire);
                check(switch (mode) {
                    case "on" -> reattached && drops >= n && flows >= n && hooks == 0;
                    case "cancel" -> reattached && flows >= n && drops == 0;
                    default -> !reattached && drops <= 2;
                }, msg);
                if (n < 3) pulse(n + 1);
                else {
                    if (mode.equals("on")) {
                        int actual = level.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).stream()
                            .map(org.bukkit.entity.Item::getItemStack).filter(s -> s.getType() == Material.STRING)
                            .mapToInt(org.bukkit.inventory.ItemStack::getAmount).sum();
                        check(actual == drops && actual > 2, "live strings=" + actual);
                    }
                    cancelFlow = false;
                    GlobalConfiguration.get().blockUpdates.disableTripwireUpdates = false;
                    if (++round < modes.length) setup();
                    else platforms();
                }
            });
        });
    }

    private boolean breakEmitter;

    @EventHandler public void redstone(org.bukkit.event.block.BlockRedstoneEvent event) {
        if (breakEmitter && event.getBlock().getX() == wire.west().getX() && event.getNewCurrent() > 0) {
            breakEmitter = false;
            level.destroyBlock(wire.west(), true);
        }
    }

    private void testHooks(boolean skip) {
        var settings = GlobalConfiguration.get().unsupportedSettings;
        settings.skipTripwireHookPlacementValidation = skip;
        level.setBlockAndUpdate(wire.west(), Blocks.TRIPWIRE_HOOK.defaultBlockState().setValue(TripWireHookBlock.FACING, Direction.EAST));
        level.setBlockAndUpdate(wire, Blocks.TRIPWIRE.defaultBlockState());
        level.setBlockAndUpdate(wire.east(), Blocks.TRIPWIRE.defaultBlockState());
        var hook = level.getBlockState(wire.west());
        hooks = 0;
        breakEmitter = true;
        TripWireHookBlock.calculateState(level, wire.west(), hook, false, true, 1,
            Blocks.TRIPWIRE.defaultBlockState().setValue(TripWireBlock.POWERED, true));
        boolean restored = level.getBlockState(wire.west()).is(Blocks.TRIPWIRE_HOOK);
        check(!breakEmitter && hooks == 1 && restored == skip, "hook skip=" + skip + " drops=" + hooks + " restored=" + restored);
        settings.skipTripwireHookPlacementValidation = false;
    }

    private void platforms() {
        testHooks(false);
        testHooks(true);
        var config = LeavesConfig.modify.oldMC.tripwire;
        BlockPos origin = new BlockPos(7, 150, 7);
        for (var mode : TripwireBehavior.values()) {
            config.tripwireBehavior = mode;
            for (boolean cancel : new boolean[]{true, false}) {
                cancelPortal = cancel;
                level.setBlockAndUpdate(origin, Blocks.TRIPWIRE.defaultBlockState().setValue(TripWireBlock.DISARMED, true));
                level.setBlockAndUpdate(origin.east(), Blocks.TRIPWIRE.defaultBlockState());
                level.setBlockAndUpdate(origin.south().east(), Blocks.TRIPWIRE.defaultBlockState());
                level.setBlockAndUpdate(origin.west(), Blocks.DIRT.defaultBlockState());
                drops = dirt = portalEvents = 0;
                EndPlatformFeature.createEndPlatform(level, origin, true, player);
                int expected = cancel ? 0 : switch (mode) { case VANILLA_21 -> 3; case VANILLA_20 -> 0; case MIXED -> 1; };
                check(portalEvents == 1 && level.getBlockState(origin).is(Blocks.TRIPWIRE) == cancel && drops == expected
                    && dirt == (cancel || mode == TripwireBehavior.VANILLA_20 ? 0 : 1), mode + " cancel=" + cancel + " strings=" + drops + " dirt=" + dirt);
            }
        }
        getLogger().info("PROBE_FINISH " + (failures == 0 ? "PASS" : "FAIL"));
    }
}
