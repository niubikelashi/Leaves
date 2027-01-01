package org.leavesmc.leaves.bot;

import com.google.common.collect.Maps;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.logging.LogUtils;
import io.papermc.paper.adventure.PaperAdventure;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.ValueInput;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.event.bot.BotCreateEvent;
import org.leavesmc.leaves.event.bot.BotJoinEvent;
import org.leavesmc.leaves.event.bot.BotLoadEvent;
import org.leavesmc.leaves.event.bot.BotRemoveEvent;
import org.leavesmc.leaves.event.bot.BotSpawnLocationEvent;
import org.slf4j.Logger;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

public class BotList {

    public static BotList INSTANCE;

    private static final Logger LOGGER = LogUtils.getLogger();

    private final MinecraftServer server;

    public final List<ServerBot> bots = new CopyOnWriteArrayList<>();
    private final BotDataStorage dataStorage;

    private final Map<UUID, ServerBot> botsByUUID = Maps.newHashMap();
    private final Map<String, ServerBot> botsByName = Maps.newHashMap();
    private final Map<String, Set<String>> botsNameByWorldUuid = Maps.newHashMap();

    public BotList(MinecraftServer server) {
        this.server = server;
        this.dataStorage = new BotDataStorage(server.storageSource);
        INSTANCE = this;
    }

    private long generation;

    long generation() {
        return this.generation;
    }

    public void disable() {
        ++this.generation;
        this.removeAll();
    }

    private static boolean authorized(BotCreateState state) {
        if (state.createReason() != BotCreateEvent.CreateReason.COMMAND) return true;
        return canControl(state.creator());
    }

    public static boolean canControl(CommandSender sender) {
        if (!LeavesConfig.modify.fakeplayer.enable) return false;
        if (sender instanceof org.bukkit.entity.Player player && Bukkit.getPlayer(player.getUniqueId()) != player) return false;
        return sender != null && sender.hasPermission("bukkit.command.bot");
    }

    public boolean hasSavedIdentity(String raw) {
        return this.dataStorage.reserved(raw);
    }

    public ServerBot createNewBot(BotCreateState state) {
        long request = this.generation;
        if (!authorized(state) || hasSavedIdentity(state.realName()) || !state.location().isWorldLoaded()) return null;
        BotCreateEvent event = new BotCreateEvent(state.name(), state.skinName(), state.location(), state.createReason(), state.creator());
        event.setCancelled(!BotUtil.isCreateLegal(state.name()));
        this.server.server.getPluginManager().callEvent(event);

        if (request != this.generation || !authorized(state) || event.isCancelled() || !BotUtil.isCreateLegal(state.name()) || getBot(BotUtil.getBotUUID(state)) != null) return null;

        Location location = event.getCreateLocation();
        if (!location.isWorldLoaded()) return null;
        ServerLevel world = ((CraftWorld) location.getWorld()).getHandle();

        GameProfile profile = createCustomGameProfile(BotUtil.getBotUUID(state), state.name(), state.skin());
        ServerBot bot = new ServerBot(this.server, world, profile);
        bot.createState = state;
        if (event.getCreator() instanceof org.bukkit.entity.Player player) {
            bot.createPlayer = player.getUniqueId();
        }

        return this.placeNewBot(bot, world, location, null);
    }

    public ServerBot loadNewBot(String realName) {
        return this.loadNewBot(realName, this.dataStorage);
    }

    public ServerBot loadNewBot(String realName, IPlayerDataStorage playerIO) {
        UUID uuid = BotUtil.getBotUUID(realName);

        BotLoadEvent event = new BotLoadEvent(realName, uuid);
        this.server.server.getPluginManager().callEvent(event);
        if (event.isCancelled() || !BotUtil.isCreateLegal(BotUtil.getFullName(realName)) || getBot(uuid) != null) return null;

        ServerBot bot = new ServerBot(this.server, this.server.getLevel(Level.OVERWORLD), new GameProfile(uuid, realName));
        bot.connection = new ServerBotPacketListenerImpl(this.server, bot);
        Optional<ValueInput> optional;
        try (ProblemReporter.ScopedCollector scopedCollector = new ProblemReporter.ScopedCollector(bot.problemPath(), LOGGER)) {
            optional = playerIO.load(bot, scopedCollector);
        } catch (Exception e) {
            LOGGER.warn("Failed to restore fakeplayer {}", realName, e);
            return null;
        }

        if (optional.isEmpty() || !uuid.equals(bot.getUUID()) || bot.createState == null || !realName.equals(bot.createState.realName())) {
            return null;
        }
        ValueInput nbt = optional.get();

        ResourceKey<Level> resourcekey = null;
        if (nbt.getLong("WorldUUIDMost").isPresent() && nbt.getLong("WorldUUIDLeast").isPresent()) {
            org.bukkit.World bWorld = Bukkit.getServer().getWorld(new UUID(nbt.getLong("WorldUUIDMost").orElseThrow(), nbt.getLong("WorldUUIDLeast").orElseThrow()));
            if (bWorld != null) {
                resourcekey = ((CraftWorld) bWorld).getHandle().dimension();
            }
        }
        if (resourcekey == null) {
            return null;
        }

        ServerLevel world = this.server.getLevel(resourcekey);
        if (world == null) return null;
        Location location = bot.getLocation();
        location.setWorld(world.getWorld());
        ServerBot joined = this.placeNewBot(bot, world, location, nbt);
        if (joined != null && playerIO == this.dataStorage) this.dataStorage.consume(realName);
        return joined;
    }

    public ServerBot placeNewBot(@NotNull ServerBot bot, ServerLevel world, Location location, ValueInput save) {
        Optional<ValueInput> optional = Optional.ofNullable(save);

        bot.isRealPlayer = true;
        bot.loginTime = System.currentTimeMillis();
        bot.connection = new ServerBotPacketListenerImpl(this.server, bot);
        bot.setServerLevel(world);

        BotSpawnLocationEvent event = new BotSpawnLocationEvent(bot.getBukkitEntity(), location);
        this.server.server.getPluginManager().callEvent(event);
        location = event.getSpawnLocation();

        if (save == null && (hasSavedIdentity(bot.createState.realName()) || !authorized(bot.createState))) return null;
        if (!BotUtil.isCreateLegal(bot.getScoreboardName()) || getBot(bot.getUUID()) != null || location == null || !location.isWorldLoaded()) return null;
        world = ((CraftWorld) location.getWorld()).getHandle();
        bot.spawnIn(world);
        bot.gameMode.setLevel(bot.level());

        bot.setPosRaw(location.getX(), location.getY(), location.getZ());
        bot.setRot(location.getYaw(), location.getPitch());

        bot.connection.teleport(bot.getX(), bot.getY(), bot.getZ(), bot.getYRot(), bot.getXRot());

        this.bots.add(bot);
        this.botsByName.put(bot.getScoreboardName().toLowerCase(Locale.ROOT), bot);
        this.botsByUUID.put(bot.getUUID(), bot);

        bot.suppressTrackerForLogin = true;
        world.addNewPlayer(bot);
        optional.ifPresent(nbt -> {
            bot.loadAndSpawnEnderPearls(nbt);
            bot.loadAndSpawnParentVehicle(nbt);
        });

        BotJoinEvent event1 = new BotJoinEvent(bot.getBukkitEntity(), PaperAdventure.asAdventure(Component.translatable("multiplayer.player.joined", bot.getDisplayName())).style(Style.style(NamedTextColor.YELLOW)));
        this.server.server.getPluginManager().callEvent(event1);

        net.kyori.adventure.text.Component joinMessage = event1.joinMessage();
        if (joinMessage != null && !joinMessage.equals(net.kyori.adventure.text.Component.empty())) {
            this.server.getPlayerList().broadcastSystemMessage(PaperAdventure.asVanilla(joinMessage), false);
        }

        bot.renderInfo();
        bot.suppressTrackerForLogin = false;

        bot.level().getChunkSource().chunkMap.addEntity(bot);
        bot.renderData();
        bot.initInventoryMenu();
        botsNameByWorldUuid
            .computeIfAbsent(bot.level().uuid.toString(), (k) -> new HashSet<>())
            .add(bot.getBukkitEntity().getRawName());
        BotList.LOGGER.info("{}[{}] logged in with entity id {} at ([{}]{}, {}, {})", bot.getName().getString(), "Local", bot.getId(), bot.level().serverLevelData.getLevelName(), bot.getX(), bot.getY(), bot.getZ());
        return bot;
    }

    public boolean removeBot(@NotNull ServerBot bot, @NotNull BotRemoveEvent.RemoveReason reason, @Nullable CommandSender remover, boolean saved) {
        return this.removeBot(bot, reason, remover, saved, this.dataStorage);
    }

    private final Set<UUID> removing = new HashSet<>();

    public boolean removeBot(@NotNull ServerBot bot, @NotNull BotRemoveEvent.RemoveReason reason, @Nullable CommandSender remover, boolean saved, IPlayerDataStorage playerIO) {
        return this.removeBot(bot, reason, remover, saved, playerIO, bot.resume);
    }

    public boolean removeBot(@NotNull ServerBot bot, boolean saved, boolean resume) {
        return this.removeBot(bot, BotRemoveEvent.RemoveReason.PLUGIN, null, saved, this.dataStorage, resume);
    }

    private boolean removeBot(ServerBot bot, BotRemoveEvent.RemoveReason reason, @Nullable CommandSender remover, boolean saved, IPlayerDataStorage playerIO, boolean resume) {
        UUID id = bot.getUUID();
        if (this.botsByUUID.get(id) != bot || !this.removing.add(id)) {
            return false;
        }
        boolean previous = bot.resume;
        boolean removed = false;
        try {
            bot.resume = resume;
            removed = this.performRemoval(bot, reason, remover, saved, playerIO);
            return removed;
        } finally {
            if (!removed) {
                bot.resume = previous;
            }
            this.removing.remove(id);
        }
    }

    private boolean performRemoval(ServerBot bot, BotRemoveEvent.RemoveReason reason, @Nullable CommandSender remover, boolean saved, IPlayerDataStorage playerIO) {
        BotRemoveEvent event = new BotRemoveEvent(bot.getBukkitEntity(), reason, remover, PaperAdventure.asAdventure(Component.translatable("multiplayer.player.left", bot.getDisplayName())).style(Style.style(NamedTextColor.YELLOW)), saved);
        this.server.server.getPluginManager().callEvent(event);

        if (event.isCancelled() && event.getReason() != BotRemoveEvent.RemoveReason.INTERNAL) {
            return false;
        }

        if (bot.removeTaskId != -1) {
            Bukkit.getScheduler().cancelTask(bot.removeTaskId);
            bot.removeTaskId = -1;
        }

        if (event.shouldSave()) {
            if (playerIO == this.dataStorage) {
                if (!this.dataStorage.saveBot(bot) && reason != BotRemoveEvent.RemoveReason.INTERNAL) return false;
            } else {
                playerIO.save(bot);
            }
        }
        bot.disconnect();
        if (!event.shouldSave()) {
            bot.dropAll(true);
        }
        if (!event.shouldSave() || !bot.resume) {
            botsNameByWorldUuid.getOrDefault(bot.level().uuid.toString(), new HashSet<>()).remove(bot.getBukkitEntity().getRawName());
        }

        if (bot.isPassenger() && event.shouldSave()) {
            Entity entity = bot.getRootVehicle();
            if (entity.hasExactlyOnePlayerPassenger()) {
                bot.stopRiding();
                entity.getPassengersAndSelf().forEach((entity1) -> {
                    if (!org.leavesmc.leaves.LeavesConfig.modify.oldMC.voidTrade && entity1 instanceof AbstractVillager villager) {
                        final Player human = villager.getTradingPlayer();
                        if (human != null) {
                            villager.setTradingPlayer(null);
                        }
                    }
                    entity1.setRemoved(Entity.RemovalReason.UNLOADED_WITH_PLAYER);
                });
            }
        }

        bot.unRide();
        for (ThrownEnderpearl thrownEnderpearl : bot.getEnderPearls()) {
            if (!thrownEnderpearl.level().paperConfig().misc.legacyEnderPearlBehavior) {
                thrownEnderpearl.setRemoved(Entity.RemovalReason.UNLOADED_WITH_PLAYER, EntityRemoveEvent.Cause.PLAYER_QUIT);
            } else {
                thrownEnderpearl.setOwner(null);
            }
        }

        bot.level().removePlayerImmediately(bot, Entity.RemovalReason.UNLOADED_WITH_PLAYER);
        this.bots.remove(bot);
        String name = bot.getScoreboardName().toLowerCase(Locale.ROOT);
        if (this.botsByName.get(name) == bot) {
            this.botsByName.remove(name);
        }

        UUID uuid = bot.getUUID();
        ServerBot bot1 = this.botsByUUID.get(uuid);
        if (bot1 == bot) {
            this.botsByUUID.remove(uuid);
        }

        bot.removeTab();
        ClientboundRemoveEntitiesPacket packet = new ClientboundRemoveEntitiesPacket(bot.getId());
        for (ServerPlayer player : bot.level().players()) {
            if (!(player instanceof ServerBot)) {
                player.connection.send(packet);
            }
        }

        net.kyori.adventure.text.Component removeMessage = event.removeMessage();
        if (removeMessage != null && !removeMessage.equals(net.kyori.adventure.text.Component.empty())) {
            this.server.getPlayerList().broadcastSystemMessage(PaperAdventure.asVanilla(removeMessage), false);
        }
        return true;
    }

    public void removeAllIn(String worldUuid) {
        for (ServerBot bot : this.bots) {
            if (bot.level().uuid.toString().equals(worldUuid)) {
                bot.resume = LeavesConfig.modify.fakeplayer.canResident;
                this.removeBot(bot, BotRemoveEvent.RemoveReason.INTERNAL, null, LeavesConfig.modify.fakeplayer.canResident);
            }
        }
    }

    public void removeAll() {
        for (ServerBot bot : this.bots) {
            bot.resume = LeavesConfig.modify.fakeplayer.canResident;
            this.removeBot(bot, BotRemoveEvent.RemoveReason.INTERNAL, null, LeavesConfig.modify.fakeplayer.canResident);
        }
    }

    public void loadBotInfo() {
        if (!LeavesConfig.modify.fakeplayer.enable || !LeavesConfig.modify.fakeplayer.canResident) {
            return;
        }
        CompoundTag savedBotList = this.getSavedBotList().copy();
        for (String realName : savedBotList.keySet()) {
            CompoundTag nbt = savedBotList.getCompound(realName).orElse(null);
            if (nbt == null) continue;
            if (!nbt.getBoolean("resume").orElse(false)) {
                continue;
            }
            UUID levelUuid = BotUtil.getBotLevel(realName, this.dataStorage);
            if (levelUuid == null) {
                LOGGER.warn("Bot {} has no world UUID, skipping loading.", realName);
                continue;
            }
            this.botsNameByWorldUuid
                .computeIfAbsent(levelUuid.toString(), (k) -> new HashSet<>())
                .add(realName);
        }
    }

    public void loadResume(String worldUuid) {
        if (!LeavesConfig.modify.fakeplayer.enable || !LeavesConfig.modify.fakeplayer.canResident) {
            return;
        }
        Set<String> bots = this.botsNameByWorldUuid.get(worldUuid);
        if (bots == null) {
            return;
        }
        Set<String> botsCopy = new HashSet<>(bots);
        for (String raw : botsCopy) {
            if (getSavedBotList().getCompound(raw).flatMap(entry -> entry.getBoolean("resume")).orElse(false)
                && worldUuid.equals(String.valueOf(BotUtil.getBotLevel(raw, this.dataStorage)))) {
                this.loadNewBot(raw);
            }
        }
    }

    public void updateBotLevel(ServerBot bot, ServerLevel level) {
        String prevUuid = bot.level().uuid.toString();
        String newUuid = level.uuid.toString();
        this.botsNameByWorldUuid
            .computeIfAbsent(newUuid, (k) -> new HashSet<>())
            .add(bot.getBukkitEntity().getRawName());
        this.botsNameByWorldUuid
            .computeIfAbsent(prevUuid, (k) -> new HashSet<>())
            .remove(bot.getBukkitEntity().getRawName());
    }

    public void networkTick() {
        this.bots.forEach(ServerBot::networkTick);
    }

    @Nullable
    public ServerBot getBot(@NotNull UUID uuid) {
        return this.botsByUUID.get(uuid);
    }

    @Nullable
    public ServerBot getBotByName(@NotNull String name) {
        return this.botsByName.get(name.toLowerCase(Locale.ROOT));
    }

    public CompoundTag getSavedBotList() {
        return this.dataStorage.getSavedBotList();
    }

    // 26.3: authlib GameProfile is final - static factory replaces the baseline 1.21.8 CustomGameProfile subclass.
    // 26.3 authlib Property ctor order is (name, value, signature); 1.21.8 was (name, signature, value),
    // so skin[0] (signature) / skin[1] (value) swap relative to the baseline setSkin call.
    public static GameProfile createCustomGameProfile(UUID uuid, String name, String[] skin) {
        if (skin == null) {
            return new GameProfile(uuid, name);
        }
        com.google.common.collect.ImmutableMultimap.Builder<String, com.mojang.authlib.properties.Property> builder =
                com.google.common.collect.ImmutableMultimap.builder();
        builder.put("textures", new com.mojang.authlib.properties.Property("textures", skin[1], skin[0]));
        return new GameProfile(uuid, name, new com.mojang.authlib.properties.PropertyMap(builder.build()));
    }
}
