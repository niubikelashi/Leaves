import com.mojang.authlib.GameProfile;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.*;
import net.minecraft.network.protocol.game.*;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.*;
import net.minecraft.server.network.*;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.animal.armadillo.Armadillo;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.*;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.LeavesConfig.ProtocolConfig.AlternativePlaceType;
import org.leavesmc.leaves.LeavesConfig.ProtocolConfig.PCAConfig.PcaPlayerEntityType;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import org.leavesmc.leaves.protocol.PcaSyncProtocol.*;
import org.leavesmc.leaves.protocol.core.*;
import org.leavesmc.leaves.protocol.jade.accessor.EntityAccessor;
import org.leavesmc.leaves.protocol.jade.payload.*;
import org.leavesmc.leaves.protocol.jade.provider.entity.NextEntityDropProvider;

public final class ModHooksProbe extends JavaPlugin implements Listener {
    private final EmbeddedChannel pipe = new EmbeddedChannel();
    private final List<LeavesCustomPayload> sent = new ArrayList<>();
    private ServerPlayer player;
    private ServerLevel level;
    private int teleport, sequence, events;
    private boolean failed, cancel;
    private final BlockPos pos = new BlockPos(6, 125, 4);
    private ChestBlockEntity chest;
    private Armadillo animal;
    private final class ProbeConnection extends BotConnection {
        ProbeConnection() {
            channel = pipe;
            address = new java.net.InetSocketAddress("127.0.0.1", 12345);
        }
        @Override public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> info, T listener) {}
        @Override public void setupOutboundProtocol(ProtocolInfo<?> protocol) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundPlayerPositionPacket p) teleport = p.id();
            if (packet instanceof ClientboundCustomPayloadPacket p && p.payload() instanceof LeavesCustomPayload data) {
                var buf = ProtocolUtils.decorate(Unpooled.buffer());
                try {
                    ClientboundCustomPayloadPacket.GAMEPLAY_STREAM_CODEC.encode(buf, p);
                    var id = buf.readIdentifier();
                    sent.add(LeavesProtocolManager.decode(id, buf));
                } finally { buf.release(); }
            }
        }
    }
    private void check(boolean ok, String what) {
        if (!ok) failed = true;
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + what);
    }
    private void finish(Throwable error) {
        if (error != null) { failed = true; error.printStackTrace(); }
        getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
    }
    private void later(Runnable action) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { action.run(); } catch (Throwable e) { finish(e); }
        }, 3L);
    }
    private void request(Object payload) {
        var buf = ProtocolUtils.decorate(Unpooled.buffer());
        try {
            if (payload instanceof String id) buf.writeIdentifier(Identifier.parse(id));
            else LeavesProtocolManager.encode(buf, (LeavesCustomPayload)payload);
            ServerboundCustomPayloadPacket.STREAM_CODEC.decode(buf).handle(player.connection);
        } finally { buf.release(); }
    }
    private boolean entity() {
        return sent.stream().anyMatch(p -> p instanceof UpdateEntityPayload u && u.entityId() == player.getId() && !u.tag().isEmpty());
    }
    private boolean block() {
        return sent.stream().anyMatch(p -> p instanceof UpdateBlockEntityPayload u && u.blockPos().equals(pos) && u.tag().contains("Items"));
    }
    @EventHandler public void place(BlockPlaceEvent event) {
        events++;
        if (cancel) event.setCancelled(true);
    }
    private void click(AlternativePlaceType mode, double x, double y, boolean cancelled, Direction expected) {
        LeavesConfig.protocol.alternativeBlockPlacement = mode;
        cancel = cancelled;
        events = 0;
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.GLAZED_TERRACOTTA.pick(DyeColor.WHITE)));
        var hit = new BlockHitResult(Vec3.atLowerCornerOf(pos.below()).add(x, y, 0.5), Direction.UP, pos.below(), false);
        new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, hit, ++sequence).handle(player.connection);
        var state = level.getBlockState(pos);
        check(expected == null ? state.isAir() && events == (cancelled ? 1 : 0) && player.getMainHandItem().getCount() == 1
            : events == 1 && state.is(Blocks.GLAZED_TERRACOTTA.pick(DyeColor.WHITE)) && state.getValue(GlazedTerracottaBlock.FACING) == expected,
            mode + " x=" + x + " y=" + y + " cancel=" + cancelled + " events=" + events + " result=" + state);
    }
    private void side(Direction face, AlternativePlaceType mode) {
        LeavesConfig.protocol.alternativeBlockPlacement = mode;
        cancel = false;
        events = 0;
        var support = pos.relative(face.getOpposite());
        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        level.setBlockAndUpdate(support, Blocks.STONE.defaultBlockState());
        player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.GLAZED_TERRACOTTA.pick(DyeColor.WHITE)));
        double x = (face == Direction.EAST ? 1 : 0) + (mode == AlternativePlaceType.NONE ? 0 : 12);
        var hit = new BlockHitResult(Vec3.atLowerCornerOf(support).add(x, .5, .5), face, support, false);
        new ServerboundUseItemOnPacket(InteractionHand.MAIN_HAND, hit, ++sequence).handle(player.connection);
        var state = level.getBlockState(pos);
        check(events == 1 && state.is(Blocks.GLAZED_TERRACOTTA.pick(DyeColor.WHITE)) && state.getValue(GlazedTerracottaBlock.FACING)
            == (mode == AlternativePlaceType.NONE ? Direction.NORTH : Direction.EAST), mode + " face=" + face + " x=" + x + " result=" + state);
        level.setBlockAndUpdate(support, Blocks.AIR.defaultBlockState());
    }
    private void start() {
        level = ((CraftWorld) Bukkit.getWorlds().getFirst()).getHandle();
        var profile = new GameProfile(UUID.randomUUID(), "ModHooksProbe");
        player = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        player.setPos(4, 125, 4);
        level.getServer().getPlayerList().placeNewPlayer(new ProbeConnection(), player, CommonListenerCookie.createInitial(profile, false));
        player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(teleport, 4, 125, 4, 0, 0));
        player.connection.setClientLoaded(true);
        player.snapTo(4, 125, 4, 0, 0);
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        check(!LeavesConfig.protocol.jadeProtocol && !LeavesConfig.protocol.pca.enable && !LeavesConfig.modify.disableDistanceCheckForUseItem
            && LeavesConfig.protocol.alternativeBlockPlacement == AlternativePlaceType.NONE, "defaults");
        click(AlternativePlaceType.NONE, .5, 1, false, Direction.NORTH);
        click(AlternativePlaceType.CARPET, 12.5, 1, false, null);
        LeavesConfig.modify.disableDistanceCheckForUseItem = true;
        click(AlternativePlaceType.NONE, 12.5, 1, false, null);
        for (var mode : List.of(AlternativePlaceType.CARPET, AlternativePlaceType.CARPET_FIX, AlternativePlaceType.LITEMATICA)) {
            click(mode, 12.5, 1, false, Direction.EAST);
        }
        click(AlternativePlaceType.CARPET, 12.5, 1, true, null);
        click(AlternativePlaceType.CARPET, 12.5, 8, false, null);
        click(AlternativePlaceType.CARPET, 999999.5, 1, false, null);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(teleport, 4, 125, 4, 0, 0));
            player.snapTo(4, 125, 4, 0, 0);
            player.connection.setClientLoaded(true);
            for (var mode : AlternativePlaceType.values()) {
                side(Direction.EAST, mode);
                side(Direction.WEST, mode);
            }
            setupChest();
        }, 12L);
    }
    private void setupChest() {
        LeavesConfig.protocol.alternativeBlockPlacement = AlternativePlaceType.NONE;
        level.setBlockAndUpdate(pos, Blocks.CHEST.defaultBlockState());
        chest = (ChestBlockEntity)level.getBlockEntity(pos);
        chest.setItem(0, new ItemStack(Items.STONE));
        animal = new Armadillo(EntityTypes.ARMADILLO, level);
        animal.setPos(5, 125, 6);
        animal.scuteTime = 125;
        level.addFreshEntity(animal);
        sent.clear();
        request(new ClientHandshakePayload("9"));
        request(new SyncBlockEntityPayload(pos));
        later(this::enable);
    }
    private void enable() {
        check(sent.stream().noneMatch(p -> p instanceof ServerHandshakePayload) && !block(), "disabled Jade and PCA");
        LeavesConfig.protocol.jadeProtocol = true;
        LeavesConfig.protocol.pca.enable = true;
        request(new ClientHandshakePayload("9"));
        check(sent.stream().anyMatch(p -> p instanceof ServerHandshakePayload h && !h.shearableBlocks().isEmpty()), "Jade handshake with loot results");
        request(new RequestEntityPayload(new EntityAccessor.SyncData(false, animal.getId(), -1, animal.position(), new CompoundTag()), List.of(NextEntityDropProvider.INSTANCE)));
        request(new SyncBlockEntityPayload(pos));
        later(this::updateBlock);
    }
    private void updateBlock() {
        check(sent.stream().anyMatch(p -> p instanceof ReceiveDataPayload r && r.tag().getIntOr("EntityId", -1) == animal.getId()
            && r.tag().getIntOr("NextScuteIn", -1) > 0 && r.tag().getIntOr("NextScuteIn", -1) <= 125), "Jade scute timer");
        check(block(), "initial chest");
        sent.clear();
        chest.setItem(0, new ItemStack(Items.DIAMOND));
        later(() -> {
            check(block() && sent.toString().contains("diamond"), "chest update");
            request("pca:cancel_sync_block_entity");
            sent.clear();
            chest.setItem(0, new ItemStack(Items.GOLD_INGOT));
            request(new SyncEntityPayload(player.getId()));
            later(this::access);
        });
    }
    private void access() {
        check(!block(), "unsubscribe chest");
        check(!entity(), "OPS denies ordinary player");
        LeavesConfig.protocol.pca.syncPlayerEntity = PcaPlayerEntityType.OPS_AND_SELF;
        request(new SyncEntityPayload(player.getId()));
        later(() -> {
            check(entity(), "self allowed");
            sent.clear();
            player.getInventory().setItem(5, new ItemStack(Items.DIAMOND));
            player.getInventory().setChanged();
            later(this::revoke);
        });
    }
    private void revoke() {
        check(entity() && sent.toString().contains("diamond"), "inventory update");
        sent.clear();
        LeavesConfig.protocol.pca.syncPlayerEntity = PcaPlayerEntityType.NOBODY;
        player.getInventory().setChanged();
        later(() -> {
            check(!entity(), "revocation stops updates");
            LeavesConfig.protocol.pca.syncPlayerEntity = PcaPlayerEntityType.BOT;
            request(new SyncEntityPayload(player.getId()));
            later(() -> {
                check(!entity(), "BOT excludes real players");
                LeavesConfig.protocol.pca.syncPlayerEntity = PcaPlayerEntityType.EVERYONE;
                request(new SyncEntityPayload(player.getId()));
                request("pca:cancel_sync_entity");
                sent.clear();
                player.getInventory().setChanged();
                later(() -> {
                    check(!entity(), "same-tick cancel wins");
                    villager();
                });
            });
        });
    }
    private void villager() {
        var target = new net.minecraft.world.entity.npc.villager.Villager(EntityTypes.VILLAGER, level);
        target.setPos(5, 125, 7);
        level.addFreshEntity(target);
        sent.clear();
        request(new SyncEntityPayload(target.getId()));
        later(() -> {
            check(sent.stream().anyMatch(p -> p instanceof UpdateEntityPayload u && u.entityId() == target.getId()), "villager initial");
            sent.clear();
            target.getInventory().setItem(0, new ItemStack(Items.CARROT));
            later(() -> {
                check(sent.stream().anyMatch(p -> p instanceof UpdateEntityPayload u && u.entityId() == target.getId() && u.tag().toString().contains("carrot")), "villager inventory update");
                request("pca:cancel_sync_entity");
                sent.clear();
                target.getInventory().setItem(0, new ItemStack(Items.BREAD));
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bot create PcaBot PcaBot world 5 125 8");
                waitBot(36);
            });
        });
    }
    private void waitBot(int retries) {
        var bot = Bukkit.getBotManager().getBot("PcaBot");
        if (bot == null && retries > 0) { later(() -> waitBot(retries - 1)); return; }
        check(sent.stream().noneMatch(p -> p instanceof UpdateEntityPayload), "villager cancel");
        check(bot != null, "bot joined");
        if (bot == null) { finish(null); return; }
        player.snapTo(4, 125, 4, 0, 0);
        player.setNoGravity(true);
        var owner = level.getEntity(bot.getEntityId());
        owner.snapTo(5, 125, 8, 0, 0);
        owner.setNoGravity(true);
        var config = LeavesConfig.modify.fakeplayer;
        config.canOpenInventory = true;
        var perm = player.getBukkitEntity().addAttachment(this, "bukkit.command.bot", false);
        for (var mode : List.of(PcaPlayerEntityType.BOT, PcaPlayerEntityType.EVERYONE)) {
            LeavesConfig.protocol.pca.syncPlayerEntity = mode;
            request(new SyncEntityPayload(bot.getEntityId()));
            check(sent.stream().noneMatch(p -> p instanceof UpdateEntityPayload), mode + " requires bot permission");
            sent.clear();
        }
        perm.setPermission("bukkit.command.bot", true);
        LeavesConfig.protocol.pca.syncPlayerEntity = PcaPlayerEntityType.BOT;
        config.canOpenInventory = false;
        request(new SyncEntityPayload(bot.getEntityId()));
        check(sent.stream().noneMatch(p -> p instanceof UpdateEntityPayload), "inventory switch");
        sent.clear();
        config.canOpenInventory = true;
        config.enable = false;
        request(new SyncEntityPayload(bot.getEntityId()));
        check(sent.stream().noneMatch(p -> p instanceof UpdateEntityPayload), "fakeplayer switch");
        sent.clear();
        config.enable = true;
        owner.snapTo(45, 125, 8, 0, 0);
        request(new SyncEntityPayload(bot.getEntityId()));
        check(sent.stream().noneMatch(p -> p instanceof UpdateEntityPayload), "bot outside inventory range");
        sent.clear();
        owner.snapTo(5, 125, 8, 0, 0);
        request(new SyncEntityPayload(bot.getEntityId()));
        check(sent.stream().anyMatch(p -> p instanceof UpdateEntityPayload u && u.entityId() == bot.getEntityId()
            && u.tag().contains("SelectedItemSlot") && !u.tag().contains("BukkitValues")), "BOT allows only bot inventory");
        sent.clear();
        ((ServerPlayer)owner).getInventory().setChanged();
        later(() -> {
            check(sent.stream().anyMatch(p -> p instanceof UpdateEntityPayload u && u.entityId() == bot.getEntityId()), "authorized bot update");
            sent.clear();
            ((ServerPlayer)owner).getInventory().setChanged();
            perm.setPermission("bukkit.command.bot", false);
            later(this::finishBot);
        });
    }
    private void finishBot() {
        check(sent.stream().noneMatch(p -> p instanceof UpdateEntityPayload), "bot permission revoked before flush");
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bot remove PcaBot");
        sent.clear();
        var type = net.minecraft.world.level.block.ChestBlock.TYPE;
        var base = Blocks.CHEST.defaultBlockState().setValue(net.minecraft.world.level.block.ChestBlock.FACING, Direction.NORTH);
        level.setBlock(pos, base.setValue(type, net.minecraft.world.level.block.state.properties.ChestType.LEFT), 2);
        level.setBlock(pos.east(), base.setValue(type, net.minecraft.world.level.block.state.properties.ChestType.RIGHT), 2);
        var other = (ChestBlockEntity)level.getBlockEntity(pos.east());
        request(new SyncBlockEntityPayload(pos));
        check(sent.stream().filter(p -> p instanceof UpdateBlockEntityPayload).count() == 2, "double chest initial");
        sent.clear();
        other.setItem(0, new ItemStack(Items.DIAMOND));
        later(() -> {
            check(sent.stream().anyMatch(p -> p instanceof UpdateBlockEntityPayload u && u.blockPos().equals(pos.east()) && u.tag().toString().contains("diamond")), "double chest other half update");
            sent.clear();
            level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(pos.east(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(pos, base);
            chest = (ChestBlockEntity)level.getBlockEntity(pos);
            chest.setItem(0, new ItemStack(Items.DIAMOND));
            later(this::dimension);
        });
    }
    private void dimension() {
        check(!block(), "new chest at same position requires new request");
        request(new SyncBlockEntityPayload(pos));
        check(block(), "replacement chest resubscribed");
        sent.clear();
        var nether = level.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        check(player.getBukkitEntity().teleport(new org.bukkit.Location(nether.getWorld(), 4, 110, 4)) && player.level() == nether, "leave dimension");
        later(() -> {
            check(player.getBukkitEntity().teleport(new org.bukkit.Location(level.getWorld(), 4, 125, 4)) && player.level() == level, "return dimension");
            chest.setItem(0, new ItemStack(Items.GOLD_INGOT));
            later(this::stopProbe);
        });
    }
    private void stopProbe() {
        check(!block(), "returning requires new subscription");
        later(() -> {
            LeavesConfig.protocol.jadeProtocol = false;
            LeavesConfig.protocol.pca.enable = false;
            sent.clear();
            request(new ClientHandshakePayload("9"));
            request(new SyncBlockEntityPayload(pos));
            check(!block() && sent.stream().noneMatch(p -> p instanceof ServerHandshakePayload), "disabled again");
            level.getServer().getPlayerList().remove(player);
            pipe.finishAndReleaseAll();
            finish(null);
        });
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        Bukkit.getPluginManager().registerEvents(this, this);
        later(this::start);
        return true;
    }
}
