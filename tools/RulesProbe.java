import com.mojang.authlib.GameProfile;
import io.papermc.paper.configuration.GlobalConfiguration;
import java.util.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.*;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.util.RandomSource;
import net.minecraft.world.*;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.item.*;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.*;
import net.minecraft.world.level.storage.loot.*;
import net.minecraft.world.level.storage.loot.parameters.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

public class RulesProbe extends JavaPlugin implements Listener {
    private ServerLevel level;
    private boolean failed, cancel;
    private int merges, catches, exp;
    private void check(boolean pass, String msg) {
        getLogger().info((pass ? "PROBE_OK " : "PROBE_FAIL ") + msg);
        failed |= !pass;
    }
    @EventHandler public void merge(ItemMergeEvent e) { merges++; e.setCancelled(cancel); }
    @EventHandler public void fish(PlayerFishEvent e) {
        if (e.getState() == PlayerFishEvent.State.CAUGHT_FISH) {
            catches++;
            exp = e.getExpToDrop();
            e.setCancelled(cancel);
        }
    }
    private void endermanDespawn() {
        var profile = new GameProfile(UUID.randomUUID(), "RangeProbe");
        var player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        player.connection = new ServerGamePacketListenerImpl(level.getServer(), new BotConnection(), player, CommonListenerCookie.createInitial(profile, false));
        player.snapTo(6,100,6);
        player.setClientLoaded(true);
        boolean previous = LeavesConfig.modify.despawnEndermanWithBlock;
        level.addNewPlayer(player);
        try {
            for (boolean enabled : List.of(false, true)) {
                LeavesConfig.modify.despawnEndermanWithBlock = enabled;
                for (boolean carrying : List.of(false, true)) {
                    for (boolean persistent : List.of(false, true)) {
                        var mob = new net.minecraft.world.entity.monster.Enderman(EntityTypes.ENDERMAN, level);
                        mob.snapTo(518, 100, 6);
                        if (carrying) mob.setCarriedBlock(net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState());
                        if (persistent) mob.setPersistenceRequired();
                        mob.checkDespawn();
                        check(mob.isRemoved() == (!persistent && (!carrying || enabled)),
                            "enderman enabled=" + enabled + " carrying=" + carrying + " persistent=" + persistent + " removed=" + mob.isRemoved());
                    }
                }
            }
        } finally {
            LeavesConfig.modify.despawnEndermanWithBlock = previous;
            level.removePlayerImmediately(player, Entity.RemovalReason.DISCARDED);
        }
    }
    private void random(boolean enabled) {
        var cfg = LeavesConfig.modify;
        cfg.flattenTriangularDistribution = cfg.useVanillaRandom = enabled;
        var rng = RandomSource.create(1234);
        var ref = RandomSource.create(1234);
        double a = ref.nextDouble(), b = ref.nextDouble();
        float c = ref.nextFloat(), d = ref.nextFloat();
        check(rng.triangle(3d, 2d) == 3 + 2 * (enabled ? 2*b-1 : a-b), "double triangle=" + enabled);
        check(rng.triangle(3f, 2f) == 3 + 2 * (enabled ? 2*d-1 : c-d), "float triangle=" + enabled);
        check(rng.nextLong() == ref.nextLong(), "triangle stream aligned");
        var squid = new Squid(EntityTypes.SQUID, level);
        check((squid.getRandom() != Entity.SHARED_RANDOM) == enabled, "private entity RNG=" + enabled);
        if (enabled) {
            ref.setSeed(squid.getId());
            ref.nextFloat();
            check(squid.getRandom().nextLong() == ref.nextLong(), "squid uses id");
            level.getRandom().setSeed(88);
            ref.setSeed(88);
            var item = new ItemEntity(level, 5, 100, 5, new ItemStack(Items.DIRT));
            check(item.getDeltaMovement().x == ref.nextDouble()*.2-.1 && item.getDeltaMovement().z == ref.nextDouble()*.2-.1, "item uses level RNG");
            level.getRandom().setSeed(88);
            ref.setSeed(88);
            var tnt = new PrimedTnt(level, 5, 100, 5, null);
            check(tnt.getDeltaMovement().x == -Math.sin(ref.nextDouble() * (float)(Math.PI * 2)) * .02, "TNT uses level RNG");
        }
    }
    private void fishing(boolean enabled, boolean veto) {
        LeavesConfig.modify.oldMC.rngFishing = enabled;
        var profile = new GameProfile(UUID.randomUUID(), "Probe");
        var player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        player.connection = new ServerGamePacketListenerImpl(level.getServer(), new BotConnection(), player, CommonListenerCookie.createInitial(profile, false));
        player.snapTo(6,100,6);
        player.setClientLoaded(true);
        var rod = new ItemStack(Items.FISHING_ROD);
        player.setItemInHand(InteractionHand.MAIN_HAND, rod);
        var hook = new FishingHook(player, level, 0, 0);
        hook.nibble = 5;
        var ref = RandomSource.create(78);
        if (enabled) {
            var params = new LootParams.Builder(level).withParameter(LootContextParams.ORIGIN, hook.position())
                .withParameter(LootContextParams.TOOL, rod).withParameter(LootContextParams.THIS_ENTITY, hook)
                .withLuck(player.getLuck()).create(LootContextParamSets.FISHING);
            level.getServer().reloadableRegistries().getLootTable(BuiltInLootTables.FISHING).getRandomItems(params, ref);
        }
        if (hook.getRandom() == Entity.SHARED_RANDOM) { check(false, "cannot seed shared fishing hook"); return; }
        hook.getRandom().setSeed(78);
        cancel = veto;
        catches = 0;
        int result = hook.retrieve(rod, InteractionHand.MAIN_HAND);
        check(result == (veto ? 0 : 1) && catches == 1 && hook.isRemoved() != veto, "fish event veto=" + veto);
        check(exp == ref.nextInt(6) + 1 && hook.getRandom().nextLong() == ref.nextLong(), "fish stream enabled=" + enabled + " veto=" + veto);
    }
    private int pickups;
    private final List<ItemEntity> drops = new ArrayList<>();
    private boolean mutate;
    @EventHandler public void pickup(org.bukkit.event.inventory.InventoryPickupItemEvent event) {
        pickups++;
        event.setCancelled(cancel);
    }
    @EventHandler public void dropped(org.bukkit.event.entity.EntityDropItemEvent event) {
        var entity = (ItemEntity) ((org.bukkit.craftbukkit.entity.CraftEntity) event.getItemDrop()).getHandle();
        drops.add(entity);
        if (mutate && drops.size() == 1) {
            entity.getItem().shrink(6);
            event.setCancelled(true);
        }
    }
    private void oldBoxes() {
        var cfg = LeavesConfig.modify.shulkerBox;
        var pos = new net.minecraft.core.BlockPos(8,100,8);
        level.setBlockAndUpdate(pos, net.minecraft.world.level.block.Blocks.HOPPER.defaultBlockState());
        var hopper = (net.minecraft.world.level.block.entity.HopperBlockEntity) level.getBlockEntity(pos);
        var profile = new GameProfile(UUID.randomUUID(), "ProbeChest");
        var owner = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        var chest = owner.getEnderChestInventory();
        var reporter = net.minecraft.util.ProblemReporter.DISCARDING;
        var contents = ItemContainerContents.fromItems(List.of(new ItemStack(Items.STONE, 64)));
        var filled = new ItemStack(Items.SHULKER_BOX);
        filled.set(DataComponents.CONTAINER, contents);
        for (int newLimit : List.of(1,4,16)) {
            cfg.stackableShulkerBoxes = 16;
            cfg.sameNbtStackable = true;
            for (int i=0; i<27; i++) chest.setItem(i, filled.copyWithCount(16));
            var out = net.minecraft.world.level.storage.TagValueOutput.createWithContext(reporter, level.registryAccess());
            chest.storeAsSlots(out.list("EnderItems", ItemStackWithSlot.CODEC));
            chest.clearContent();
            cfg.stackableShulkerBoxes = newLimit;
            cfg.sameNbtStackable = newLimit != 16;
            var input = net.minecraft.world.level.storage.TagValueInput.create(reporter, level.registryAccess(), out.buildResult());
            chest.fromSlots(input.listOrEmpty("EnderItems", ItemStackWithSlot.CODEC));
            check(chest.getContents().stream().allMatch(s -> s.getCount() == 16 && ItemStack.isSameItemSameComponents(s, filled))
                && !ItemEntity.areMergable(chest.getItem(0), filled), "full ender chest lower="+newLimit+" slot="+chest.getItem(0).getCount());
        }
        cfg.stackableShulkerBoxes = 1;
        for (int free : List.of(5,1,0)) {
            hopper.clearContent();
            for (int i=0; i<5-free; i++) hopper.setItem(i, new ItemStack(Items.DIRT,64));
            cancel = free == 0;
            if (cancel) hopper.clearContent();
            pickups = 0;
            var entity = new ItemEntity(level, 8, 102, 8, filled.copyWithCount(16));
            level.addFreshEntity(entity);
            net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(hopper, entity);
            check(pickups == 1 && !entity.isRemoved() && entity.getItem().getCount() == 16-free
                && hopper.getContents().stream().filter(s -> s.getCount()==1 && ItemStack.isSameItemSameComponents(s,filled)).count() == free,
                "hopper free="+free+" veto="+cancel+" left="+entity.getItem().getCount());
            entity.discard();
        }
        var empty = new SimpleContainer(2);
        var rest = empty.addItem(filled.copyWithCount(16));
        check(rest.getCount()==14 && empty.getItem(0).getCount()==1 && empty.getItem(1).getCount()==1,"empty slots retain excess="+rest.getCount());
        cfg.sameNbtStackable = true;
        cfg.stackableShulkerBoxes = 16;
        hopper.clearContent();
        hopper.setItem(0, filled.copyWithCount(10));
        hopper.setMaxStackSize(3);
        rest = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(null, hopper, filled.copyWithCount(2), null);
        check(hopper.getItem(0).getCount()==10 && hopper.getItem(1).getCount()==2 && rest.isEmpty(), "over container cap unchanged="+hopper.getItem(0).getCount());
        for (boolean change : List.of(false,true)) {
            mutate = change;
            drops.clear();
            var box = new ItemEntity(level, 6, 100, 6, filled.copyWithCount(2));
            ItemUtils.onContainerDestroyed(box, contents.nonEmptyItemCopyStream());
            check(drops.size()==2 && drops.get(0).valid!=change && drops.get(1).valid,"drop events mutate="+change);
            if (!change) owner.getInventory().add(drops.get(0).getItem());
            check(drops.get(0).getItem().getCount()==(change?58:0) && drops.get(1).getItem().getCount()==64,"independent stone drops mutate="+change+" second="+drops.get(1).getItem().getCount());
            drops.forEach(ItemEntity::discard);
        }
    }
    private void boxes() throws Exception {
        var cfg = LeavesConfig.modify.shulkerBox;
        var stack = new ItemStack(Items.SHULKER_BOX);
        check(stack.getMaxStackSize() == 1, "vanilla default");
        cfg.stackableShulkerBoxes = 16;
        cfg.sameNbtStackable = false;
        check(stack.getMaxStackSize() == 16, "empty limit");
        var filled = stack.copy();
        filled.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(new ItemStack(Items.STONE))));
        check(filled.getMaxStackSize() == 1, "filled protected");
        cfg.sameNbtStackable = true;
        check(filled.getMaxStackSize() == 16 && !ItemEntity.areMergable(stack, filled), "same NBT only");
        var explicit = stack.copy();
        explicit.set(DataComponents.MAX_STACK_SIZE, 3);
        check(explicit.getMaxStackSize() == 3, "explicit component wins");
        CompoundTag tag = new CompoundTag();
        tag.putInt("Leaves.RealStackSize", 98);
        var forged = stack.copy();
        forged.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        check(forged.getMaxStackSize() == 16, "untrusted size ignored");
        check(ItemStack.validateStrict(filled.copyWithCount(16)).isSuccess() && ItemStack.validateStrict(filled.copyWithCount(17)).isError(), "strict count");
        var ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        var data = ItemStack.CODEC.encodeStart(ops, filled.copyWithCount(16)).getOrThrow();
        cfg.stackableShulkerBoxes = 1;
        var restored = ItemStack.CODEC.parse(ops, data).getOrThrow();
        check(restored.getCount() == 16 && ItemStack.isSameItemSameComponents(restored, filled), "NBT roundtrip without truncation");
        cfg.stackableShulkerBoxes = 16;
        SimpleContainer slots = new SimpleContainer(2);
        slots.setItem(0, filled.copyWithCount(15));
        var left = slots.addItem(filled.copyWithCount(3));
        check(slots.getItem(0).getCount() == 16 && slots.getItem(1).getCount() == 2 && left.isEmpty(), "transfer 15 + 3 = 16 + 2");
        var merge = ItemEntity.class.getDeclaredMethod("tryToMerge", ItemEntity.class);
        merge.setAccessible(true);
        for (boolean veto : List.of(true, false)) {
            cancel = veto;
            merges = 0;
            var x = new ItemEntity(level, 6, 100, 6, stack.copyWithCount(4));
            var y = new ItemEntity(level, 6, 100, 6, stack.copyWithCount(2));
            level.addFreshEntity(x); level.addFreshEntity(y);
            merge.invoke(x,y);
            check(merges == 1 && x.getItem().getCount() == (veto ? 4 : 6) && y.isRemoved() != veto && (!veto || y.getItem().getCount() == 2), "drop merge veto=" + veto);
            x.discard(); y.discard();
        }
        cfg.stackableShulkerBoxes = 99;
        check(stack.getMaxStackSize() == 99 && ItemStack.validateStrict(stack.copyWithCount(99)).isSuccess() && ItemStack.validateStrict(stack.copyWithCount(100)).isError(), "99 limit");
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
            level.getChunk(0,0);
            Bukkit.getPluginManager().registerEvents(this,this);
            var g = GlobalConfiguration.get();
            check(LeavesConfig.modify.mcTechnicalMode == Boolean.parseBoolean(args[0]), "mode="+args[0]);
            check(!g.unsupportedSettings.allowPistonDuplication && !g.unsupportedSettings.skipTripwireHookPlacementValidation
                && !g.itemValidation.resolveSelectorsInBooks && g.packetLimiter.allPackets.toString().contains("432.0"), "preserve Paper " + g.packetLimiter.allPackets);
            if (Boolean.parseBoolean(args[0])) {
                for (boolean enabled : List.of(false,true)) {
                    random(enabled);
                    LeavesConfig.modify.oldMC.disableItemDamageCheck = enabled;
                    var pick = new ItemStack(Items.IRON_PICKAXE);
                    pick.setDamageValue(-7);
                    check(pick.getDamageValue() == 0 && pick.get(DataComponents.DAMAGE) == 0, "negative damage rejected");
                    pick.setDamageValue(300);
                    check(pick.getDamageValue() == (enabled ? 300 : pick.getMaxDamage()) && ItemStack.validateStrict(pick).isError(), "damage enabled="+enabled);
                }
                endermanDespawn();
                boxes();
                oldBoxes();
                for (boolean enabled : List.of(false,true)) for (boolean veto : List.of(false,true)) fishing(enabled, veto);
            }
        } catch (Throwable t) { failed = true; t.printStackTrace(); }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
        return true;
    }
}
