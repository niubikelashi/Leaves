package org.leavesmc.leaves.protocol;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.NotNull;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.protocol.core.LeavesCustomPayload;
import org.leavesmc.leaves.protocol.core.LeavesProtocol;
import org.leavesmc.leaves.protocol.core.ProtocolHandler;
import org.leavesmc.leaves.protocol.core.ProtocolUtils;
import org.leavesmc.leaves.bot.ServerBot;
import org.leavesmc.leaves.util.TagFactory;
import org.leavesmc.leaves.util.TagUtil;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

@LeavesProtocol.Register(namespace = "pca")
public class PcaSyncProtocol implements LeavesProtocol {

    public static final String PROTOCOL_ID = "pca";

    // send
    private static final Identifier ENABLE_PCA_SYNC_PROTOCOL = id("enable_pca_sync_protocol");
    private static final Identifier DISABLE_PCA_SYNC_PROTOCOL = id("disable_pca_sync_protocol");

    private record BlockWatch(Pair<Identifier, BlockPos> key, BlockEntity target) {
        boolean valid(ServerPlayer viewer) {
            ServerLevel world = viewer.level();
            return !target.isRemoved() && target.getLevel() == world && world.isLoaded(key.getRight())
                && world.getBlockEntity(key.getRight()) == target;
        }
    }

    private static final Map<ServerPlayer, BlockWatch> playerWatchBlockPos = new HashMap<>();
    private static final Map<ServerPlayer, Pair<Identifier, Entity>> playerWatchEntity = new HashMap<>();
    private static final Map<Pair<Identifier, BlockPos>, Set<ServerPlayer>> blockPosWatchPlayerSet = new HashMap<>();
    private static final Map<Pair<Identifier, Entity>, Set<ServerPlayer>> entityWatchPlayerSet = new HashMap<>();
    // Network dispatch, world mutations and protocol ticks all run on the server thread.
    // Coalesce changes until tick end: never serialize containers inside a transfer callback.
    private static final Set<Entity> dirtyEntities = new HashSet<>();
    private static final Set<BlockEntity> dirtyBlocks = new HashSet<>();

    @Contract("_ -> new")
    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(PROTOCOL_ID, path);
    }

    @ProtocolHandler.PlayerJoin
    private static void onJoin(ServerPlayer player) {
        if (LeavesConfig.protocol.pca.enable) {
            enablePcaSyncProtocol(player);
        }
    }

    @ProtocolHandler.BytebufReceiver(key = "cancel_sync_block_entity")
    private static void cancelSyncBlockEntityHandler(ServerPlayer player, FriendlyByteBuf buf) {
        PcaSyncProtocol.clearPlayerWatchBlock(player);
    }

    @ProtocolHandler.BytebufReceiver(key = "cancel_sync_entity")
    private static void cancelSyncEntityHandler(ServerPlayer player, FriendlyByteBuf buf) {
        PcaSyncProtocol.clearPlayerWatchEntity(player);
    }

    @ProtocolHandler.PayloadReceiver(payload = SyncBlockEntityPayload.class)
    private static void syncBlockEntityHandler(ServerPlayer player, SyncBlockEntityPayload payload) {
        clearPlayerWatchData(player);
        ServerLevel world = player.level();
        BlockPos pos = payload.pos();
        if (!world.isLoaded(pos)) return;
        BlockEntity target = world.getBlockEntity(pos);
        if (target == null || target.isRemoved()) return;
        var key = ImmutablePair.of(world.dimension().identifier(), pos);
        playerWatchBlockPos.put(player, new BlockWatch(key, target));
        blockPosWatchPlayerSet.computeIfAbsent(key, ignored -> new HashSet<>()).add(player);
        BlockState state = world.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
            BlockPos other = pos.relative(ChestBlock.getConnectedDirection(state));
            if (world.isLoaded(other) && world.getBlockEntity(other) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity chest) {
                updateBlockEntity(player, chest);
            }
        }
        updateBlockEntity(player, target);
    }

    @ProtocolHandler.PayloadReceiver(payload = SyncEntityPayload.class)
    private static void syncEntityHandler(ServerPlayer player, SyncEntityPayload payload) {
        clearPlayerWatchData(player);
        Entity entity = player.level().getEntity(payload.entityId());
        if (entity == null || !mayWatch(player, entity)) return;
        var key = ImmutablePair.of(entity.level().dimension().identifier(), entity);
        playerWatchEntity.put(player, key);
        entityWatchPlayerSet.computeIfAbsent(key, ignored -> new HashSet<>()).add(player);
        updateEntity(player, entity);
    }

    private static boolean mayWatch(ServerPlayer player, Entity entity) {
        if (!LeavesConfig.protocol.pca.enable || player.level() != entity.level() || entity.isRemoved()
            || !player.getBukkitEntity().canSee(entity.getBukkitEntity())) return false;
        if (!(entity instanceof Player)) return true;
        if (entity instanceof ServerBot bot && !org.leavesmc.leaves.bot.BotInventoryContainer.canOpen(player, bot)) return false;
        return switch (LeavesConfig.protocol.pca.syncPlayerEntity) {
            case null -> false;
            case NOBODY -> false;
            case BOT -> entity instanceof ServerBot;
            case OPS -> MinecraftServer.getServer().getPlayerList().isOp(player.nameAndId());
            case OPS_AND_SELF -> entity == player || MinecraftServer.getServer().getPlayerList().isOp(player.nameAndId());
            case EVERYONE -> true;
        };
    }

    public static void onConfigModify(boolean enable) {
        if (enable) {
            enablePcaSyncProtocolGlobal();
        } else {
            disablePcaSyncProtocolGlobal();
        }
    }

    public static void enablePcaSyncProtocol(@NotNull ServerPlayer player) {
        ProtocolUtils.sendEmptyPacket(player, ENABLE_PCA_SYNC_PROTOCOL);
    }

    public static void disablePcaSyncProtocol(@NotNull ServerPlayer player) {
        ProtocolUtils.sendEmptyPacket(player, DISABLE_PCA_SYNC_PROTOCOL);
    }

    public static void updateEntity(@NotNull ServerPlayer player, @NotNull Entity entity) {
        if (!mayWatch(player, entity)) return;
        CompoundTag nbt;
        if (entity instanceof Player target) {
            // Players are not saved as normal entities. Never expose full player or plugin data.
            var output = TagFactory.output();
            target.getInventory().save(output.list("Inventory", net.minecraft.world.ItemStackWithSlot.CODEC));
            output.putInt("SelectedItemSlot", target.getInventory().getSelectedSlot());
            nbt = output.buildResult();
        } else {
            nbt = TagUtil.saveEntity(entity);
        }
        ProtocolUtils.sendPayloadPacket(player, new UpdateEntityPayload(entity.level().dimension().identifier(), entity.getId(), nbt));
    }

    public static void updateBlockEntity(@NotNull ServerPlayer player, @NotNull BlockEntity blockEntity) {
        Level world = blockEntity.getLevel();

        if (!LeavesConfig.protocol.pca.enable || world != player.level() || blockEntity.isRemoved()) {
            return;
        }

        ProtocolUtils.sendPayloadPacket(player, new UpdateBlockEntityPayload(world.dimension().identifier(), blockEntity.getBlockPos(), blockEntity.saveWithoutMetadata(world.registryAccess())));
    }

    public static boolean syncEntityToClient(@NotNull Entity entity) {
        if (!LeavesConfig.protocol.pca.enable || !Bukkit.isPrimaryThread() || entityWatchPlayerSet.isEmpty()) return false;
        if (!entityWatchPlayerSet.containsKey(ImmutablePair.of(entity.level().dimension().identifier(), entity))) return false;
        dirtyEntities.add(entity);
        return true;
    }

    public static boolean syncBlockEntityToClient(@NotNull BlockEntity blockEntity) {
        Level world = blockEntity.getLevel();
        return world != null && changed(world, blockEntity.getBlockPos(), blockEntity.getBlockState());
    }

    public static boolean changed(Level world, BlockPos pos, BlockState state) {
        if (!LeavesConfig.protocol.pca.enable || !Bukkit.isPrimaryThread() || blockPosWatchPlayerSet.isEmpty()) return false;
        Identifier dimension = world.dimension().identifier();
        if (!blockPosWatchPlayerSet.containsKey(ImmutablePair.of(dimension, pos))
            && !(state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE
            && blockPosWatchPlayerSet.containsKey(ImmutablePair.of(dimension, pos.relative(ChestBlock.getConnectedDirection(state)))))) return false;
        if (!world.isLoaded(pos)) return false;
        BlockEntity target = world.getBlockEntity(pos);
        if (target == null) return false;
        dirtyBlocks.add(target);
        return true;
    }

    @ProtocolHandler.Ticker
    public static void flush() {
        if (!playerWatchEntity.isEmpty()) {
            for (ServerPlayer viewer : Set.copyOf(playerWatchEntity.keySet())) {
                var key = playerWatchEntity.get(viewer);
                if (key == null) continue;
                Entity target = key.getRight();
                if (!mayWatch(viewer, target) || !viewer.level().dimension().identifier().equals(key.getLeft())) {
                    clearPlayerWatchEntity(viewer);
                } else if (dirtyEntities.contains(target)) {
                    updateEntity(viewer, target);
                }
            }
        }
        dirtyEntities.clear();
        // A position can be reused before the next tick. Drop the original watch even
        // when nothing changed while its viewer was in another world.
        if (!playerWatchBlockPos.isEmpty()) {
            for (ServerPlayer viewer : Set.copyOf(playerWatchBlockPos.keySet())) {
                BlockWatch watch = playerWatchBlockPos.get(viewer);
                if (watch != null && !watch.valid(viewer)) clearPlayerWatchBlock(viewer);
            }
        }
        if (dirtyBlocks.isEmpty()) return;
        var pending = Set.copyOf(dirtyBlocks);
        dirtyBlocks.clear();
        for (BlockEntity target : pending) {
            Level world = target.getLevel();
            if (world == null || target.isRemoved()) continue;
            Identifier dimension = world.dimension().identifier();
            BlockPos pos = target.getBlockPos();
            BlockState state = target.getBlockState();
            Set<ServerPlayer> viewers = new HashSet<>(blockPosWatchPlayerSet.getOrDefault(ImmutablePair.of(dimension, pos), Set.of()));
            if (state.getBlock() instanceof ChestBlock && state.getValue(ChestBlock.TYPE) != ChestType.SINGLE) {
                BlockPos other = pos.relative(ChestBlock.getConnectedDirection(state));
                viewers.addAll(blockPosWatchPlayerSet.getOrDefault(ImmutablePair.of(dimension, other), Set.of()));
            }
            for (ServerPlayer viewer : viewers) updateBlockEntity(viewer, target);
        }
    }

    private static void clearPlayerWatchEntity(ServerPlayer player) {
        Pair<Identifier, Entity> pair = playerWatchEntity.get(player);
        if (pair != null) {
            Set<ServerPlayer> playerSet = entityWatchPlayerSet.get(pair);
            playerSet.remove(player);
            if (playerSet.isEmpty()) {
                entityWatchPlayerSet.remove(pair);
            }
            playerWatchEntity.remove(player);
        }
    }

    private static void clearPlayerWatchBlock(ServerPlayer player) {
        BlockWatch watch = playerWatchBlockPos.remove(player);
        if (watch != null) {
            Pair<Identifier, BlockPos> pair = watch.key();
            Set<ServerPlayer> playerSet = blockPosWatchPlayerSet.get(pair);
            playerSet.remove(player);
            if (playerSet.isEmpty()) {
                blockPosWatchPlayerSet.remove(pair);
            }
        }
    }

    public static void disablePcaSyncProtocolGlobal() {
        dirtyBlocks.clear();
        dirtyEntities.clear();
        playerWatchBlockPos.clear();
        playerWatchEntity.clear();
        blockPosWatchPlayerSet.clear();
        entityWatchPlayerSet.clear();
        for (ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            disablePcaSyncProtocol(player);
        }
    }

    public static void enablePcaSyncProtocolGlobal() {
        for (ServerPlayer player : MinecraftServer.getServer().getPlayerList().getPlayers()) {
            enablePcaSyncProtocol(player);
        }
    }


    @ProtocolHandler.PlayerLeave
    public static void clearPlayerWatchData(ServerPlayer player) {
        PcaSyncProtocol.clearPlayerWatchBlock(player);
        PcaSyncProtocol.clearPlayerWatchEntity(player);
    }

    @Override
    public boolean isActive() {
        return LeavesConfig.protocol.pca.enable;
    }

    public record UpdateEntityPayload(Identifier dimension, int entityId, CompoundTag tag) implements LeavesCustomPayload {

        @ID
        public static final Identifier UPDATE_ENTITY = PcaSyncProtocol.id("update_entity");

        @Codec
        public static final StreamCodec<FriendlyByteBuf, UpdateEntityPayload> CODEC = StreamCodec.composite(
            Identifier.STREAM_CODEC,
            UpdateEntityPayload::dimension,
            ByteBufCodecs.INT,
            UpdateEntityPayload::entityId,
            ByteBufCodecs.COMPOUND_TAG,
            UpdateEntityPayload::tag,
            UpdateEntityPayload::new
        );
    }

    public record UpdateBlockEntityPayload(Identifier dimension, BlockPos blockPos, CompoundTag tag) implements LeavesCustomPayload {

        @ID
        private static final Identifier UPDATE_BLOCK_ENTITY = PcaSyncProtocol.id("update_block_entity");

        @Codec
        private static final StreamCodec<FriendlyByteBuf, UpdateBlockEntityPayload> CODEC = StreamCodec.composite(
            Identifier.STREAM_CODEC,
            UpdateBlockEntityPayload::dimension,
            BlockPos.STREAM_CODEC,
            UpdateBlockEntityPayload::blockPos,
            ByteBufCodecs.COMPOUND_TAG,
            UpdateBlockEntityPayload::tag,
            UpdateBlockEntityPayload::new
        );
    }

    public record SyncBlockEntityPayload(BlockPos pos) implements LeavesCustomPayload {
        @ID
        public static final Identifier SYNC_BLOCK_ENTITY = PcaSyncProtocol.id("sync_block_entity");

        @Codec
        private static final StreamCodec<FriendlyByteBuf, SyncBlockEntityPayload> CODEC = StreamCodec.composite(
            BlockPos.STREAM_CODEC, SyncBlockEntityPayload::pos, SyncBlockEntityPayload::new
        );
    }

    public record SyncEntityPayload(int entityId) implements LeavesCustomPayload {
        @ID
        public static final Identifier SYNC_ENTITY = PcaSyncProtocol.id("sync_entity");

        @Codec
        private static final StreamCodec<FriendlyByteBuf, SyncEntityPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.INT, SyncEntityPayload::entityId, SyncEntityPayload::new
        );
    }
}