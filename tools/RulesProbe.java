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
                boxes();
                for (boolean enabled : List.of(false,true)) for (boolean veto : List.of(false,true)) fishing(enabled, veto);
            }
        } catch (Throwable t) { failed = true; t.printStackTrace(); }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
        return true;
    }
}
