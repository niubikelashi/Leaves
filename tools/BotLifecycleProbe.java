import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import java.io.File;
import java.util.Map;
import java.util.UUID;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.PlayerList;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;
import org.leavesmc.leaves.event.bot.*;

// Isolated server only: synthetic CraftPlayers exercise Bukkit dispatch, not networking or login.
public class BotLifecycleProbe extends JavaPlugin implements Listener {
    private Map<UUID, ServerPlayer> ids;
    private Map<String, ServerPlayer> names;
    private boolean failed, cancelledCreate, cancelledRemove, veto = true;
    private boolean denyOpen, opened;
    @EventHandler public void inventory(BotInventoryOpenEvent e) {
        opened = true;
        if (denyOpen) e.setCancelled(true);
    }
    private void controls(Player revoked, Player gone, Runnable next) {
        var flags = LeavesConfig.modify.fakeplayer;
        flags.canOpenInventory = true;
        var player = ids.get(revoked.getUniqueId());
        var bot = org.leavesmc.leaves.bot.BotList.INSTANCE.getBotByName("Access");
        Runnable interact = () -> bot.interact(player, net.minecraft.world.InteractionHand.MAIN_HAND, net.minecraft.world.phys.Vec3.ZERO);
        interact.run();
        check("inventoryDenied", player.containerMenu == player.inventoryMenu && !opened);
        player.closeContainer();
        var grant = revoked.addAttachment(this, ROOT, true);
        denyOpen = true;
        opened = false;
        interact.run();
        check("inventoryVeto", opened && player.containerMenu == player.inventoryMenu);
        denyOpen = false;
        interact.run();
        var menu = player.containerMenu;
        check("inventoryOpen", menu != player.inventoryMenu && menu.stillValid(player));
        flags.canOpenInventory = false;
        check("inventoryToggle", !menu.stillValid(player));
        flags.canOpenInventory = true;
        Bukkit.dispatchCommand(revoked, "bot remove Access 0 0 1");
        grant.remove();
        check("inventoryRevoke", !menu.stillValid(player));
        player.closeContainer();
        Bukkit.dispatchCommand(gone, "bot remove Operator 0 0 1");
        offline(gone);
        later(() -> {
            check("removeRevoke", present("Access"));
            check("removeOffline", present("Operator"));
            Bukkit.dispatchCommand(actor, "bot remove Worker 0 0 1");
            flags.enable = false;
            later(() -> {
                flags.enable = true;
                check("removeDisabled", present("Worker"));
                offline(revoked);
                next.run();
            }, 30);
        }, 30);
    }
    private final java.util.List<String> replies = new java.util.ArrayList<>();
    private void configInputs(org.leavesmc.leaves.bot.ServerBot bot) {
        for (String key : java.util.List.of("skip_sleep", "spawn_phantom", "enable_locator_bar", "always_send_data", "tick_type", "simulation_distance")) {
            var setting = bot.getConfig(org.leavesmc.leaves.bot.agent.Configs.getConfig(key));
            String command = "bot config Access " + key;
            String original = setting.getValue().toString();
            String valid = switch (key) {
                case "tick_type" -> "network";
                case "simulation_distance" -> "3";
                default -> "true";
            };
            try {
                Bukkit.dispatchCommand(actor, command + " " + valid);
                Object before = setting.getValue();
                check("configSet_" + key, valid.equalsIgnoreCase(before.toString()));
                replies.clear();
                Bukkit.dispatchCommand(actor, command);
                check("configRead_" + key, replies.contains("Access's " + key + ": " + before));
                String extra = switch (key) {
                    case "tick_type" -> "entity_list extra";
                    case "simulation_distance" -> "4 extra";
                    default -> "false extra";
                };
                var invalid = new java.util.LinkedHashMap<String, String>();
                invalid.put("ture", before instanceof Boolean ? "Expected true or false" : "Invalid argument 1");
                invalid.put(extra, "Too many arguments");
                if (key.equals("simulation_distance")) {
                    for (String limit : java.util.List.of("1", "33")) {
                        invalid.put(limit, "simulation_distance must be a number between 2 and 32, got: " + limit);
                    }
                    invalid.put("2147483648", "Invalid argument 1");
                    invalid.put("-2147483649", "Invalid argument 1");
                }
                for (String bad : invalid.keySet()) {
                    replies.clear();
                    try {
                        Bukkit.dispatchCommand(actor, command + " " + bad);
                        getLogger().info("PROBE_CONFIG " + key + " input=" + bad + " value=" + setting.getValue() + " reply=" + replies);
                        check("configRejected_" + key + "_" + bad, before.equals(setting.getValue()) && replies.equals(java.util.List.of(invalid.get(bad))));
                    } catch (RuntimeException ex) {
                        getLogger().info("PROBE_CONFIG exception=" + ex);
                        check("configException_" + key, false);
                    } finally {
                        if (!before.equals(setting.getValue())) Bukkit.dispatchCommand(actor, command + " " + valid);
                    }
                }
            } finally {
                Bukkit.dispatchCommand(actor, command + " " + original);
                check("configRestore_" + key, original.equals(setting.getValue().toString()));
            }
        }
    }
    private void expectReply(String key, String command, String expected) {
        replies.clear();
        Bukkit.dispatchCommand(actor, command);
        getLogger().info("PROBE_REPLY " + command + " => " + replies);
        check(key, replies.equals(java.util.List.of(expected)));
    }
    private Player actor;
    private World extra;
    private static final String ROOT = "bukkit.command.bot";
    private void check(String name, boolean ok) {
        getLogger().info("PROBE_CHECK " + name + "=" + ok);
        failed |= !ok;
    }
    @EventHandler public void create(BotCreateEvent e) {
        if (e.getBot().equals("Veto")) {
            e.setCancelled(true);
            cancelledCreate = true;
        }
    }
    private boolean reenter, nestedResult;
    private int accessRemovals;
    @EventHandler public void remove(BotRemoveEvent e) {
        if (e.getBot().getName().equals("Access")) {
            accessRemovals++;
            if (reenter) {
                reenter = false;
                nestedResult = e.getBot().remove(false);
            }
        }
        if (veto && e.getBot().getName().equals("Access")) {
            e.setCancelled(true);
            cancelledRemove = true;
        }
    }
    private final java.util.Queue<String> reportReplies = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private final java.util.Queue<String> reportLinks = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private Player online(String name) {
        var server = MinecraftServer.getServer();
        var profile = new GameProfile(UUID.randomUUID(), name);
        var nms = new ServerPlayer(server, server.overworld(), profile, ClientInformation.createDefault());
        nms.connection = new ServerGamePacketListenerImpl(server, new BotConnection(), nms, CommonListenerCookie.createInitial(profile, false)) {
            @Override public void send(Packet<?> packet, ChannelFutureListener listener) {
                if (nms.getBukkitEntity() == actor && packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket chat) {
                    String message = chat.content().getString();
                    if (message.startsWith("Successfully generated report url for ")) {
                        reportReplies.add(Bukkit.isPrimaryThread() + ":" + message);
                        chat.content().visitWithoutResult((style, text) -> {
                            if (style.getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.OpenUrl link) {
                                reportLinks.add(link.uri().toString());
                            }
                            return java.util.Optional.empty();
                        }, net.minecraft.network.chat.Style.EMPTY);
                    } else {
                        replies.add(message);
                    }
                }
            }
        };
        nms.snapTo(512.5, 70, 512.5);
        ids.put(profile.id(), nms);
        names.put(name.toLowerCase(java.util.Locale.ROOT), nms);
        return nms.getBukkitEntity();
    }
    private void offline(Player p) {
        ids.remove(p.getUniqueId());
        names.remove(p.getName().toLowerCase(java.util.Locale.ROOT));
    }
    private void later(Runnable task, long ticks) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { task.run(); } catch (Throwable e) { e.printStackTrace(); finish(false); }
        }, ticks);
    }
    private void finish(boolean ok) {
        if (actor != null) offline(actor);
        getLogger().info("PROBE_FINISH " + (ok && !failed ? "PASS" : "FAIL"));
    }
    private void toggle(boolean enabled) {
        var file = new File("leaves.yml");
        var config = YamlConfiguration.loadConfiguration(file);
        config.set("settings.modify.fakeplayer.enable", enabled);
        try { config.save(file); } catch (Exception e) { throw new IllegalStateException(e); }
        LeavesConfig.reload();
        check("reload_" + enabled, LeavesConfig.modify.fakeplayer.enable == enabled);
    }
    @Override @SuppressWarnings("unchecked") public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        try {
            var list = MinecraftServer.getServer().getPlayerList();
            var byId = PlayerList.class.getDeclaredField("playersByUUID");
            var byName = PlayerList.class.getDeclaredField("playersByName");
            byId.setAccessible(true);
            byName.setAccessible(true);
            ids = (Map<UUID, ServerPlayer>) byId.get(list);
            names = (Map<String, ServerPlayer>) byName.get(list);
            Bukkit.getPluginManager().registerEvents(this, this);
            var world = Bukkit.getWorlds().getFirst();
            world.getBlockAt(512,69,512).setType(Material.STONE);
            world.getBlockAt(524,69,512).setType(Material.STONE);
            extra = Bukkit.createWorld(new WorldCreator("probe_extra").type(WorldType.FLAT));
            actor = online("Fixture");
            check("online", Bukkit.getPlayerExact("Fixture") == actor && actor.isOnline());
            Bukkit.dispatchCommand(actor, "bot create Denied");
            var grants = actor.addAttachment(this);
            grants.setPermission(ROOT + ".create", true);
            Bukkit.dispatchCommand(actor, "leaves:bot create Child");
            actor.setOp(true);
            var repository = MinecraftServer.getServer().getPackRepository();
            var selected = repository.getSelectedPacks();
            var enabled = java.util.List.copyOf(selected);
            var available = java.util.List.copyOf(repository.getAvailablePacks());
            var flags = MinecraftServer.getServer().getWorldData().enabledFeatures();
            long alternatives = available.stream().filter(pack -> !enabled.contains(pack) && pack.getRequestedFeatures().isSubsetOf(flags)).count();
            Bukkit.dispatchCommand(actor, "leaves report bug-report");
            Bukkit.dispatchCommand(actor, "leaves report not-vanilla");
            Bukkit.dispatchCommand(actor, "bot create Operator");
            later(() -> {
                getLogger().info("PROBE_REPORT " + reportReplies);
                for (String type : java.util.List.of("bug-report", "not-vanilla")) {
                    check("reportMain_" + type, reportReplies.stream().anyMatch(reply -> reply.startsWith("true:Successfully generated report url for " + type + ",")));
                }
                check("reportReadOnly", selected == repository.getSelectedPacks() && enabled.equals(java.util.List.copyOf(repository.getSelectedPacks()))
                    && available.equals(java.util.List.copyOf(repository.getAvailablePacks())));
                String base = "https://github.com/LeavesMC/Leaves/issues/new?template=";
                String version = "&leaves-version=" + java.net.URLEncoder.encode(Bukkit.getVersionMessage(), java.nio.charset.StandardCharsets.UTF_8);
                check("reportVersionOnly", reportLinks.size() == 2 && reportLinks.contains(base + "2-not-vanilla.yml" + version));
                String prefix = base + "1-bug-report.yml" + version + "&plugin-list=";
                String payload = reportLinks.stream().filter(url -> url.startsWith(prefix)).map(url -> url.substring(prefix.length())).findFirst().orElse("");
                String decoded = java.net.URLDecoder.decode(payload, java.nio.charset.StandardCharsets.UTF_8);
                check("reportEncoded", !payload.contains("&") && !payload.contains("#") && decoded.startsWith("Server Plugins (") && decoded.contains(getName()));
                check("reportCounts_" + enabled.size() + "_" + alternatives, decoded.contains("There are " + enabled.size() + " data pack(s) enabled:")
                    && decoded.contains(alternatives == 0 ? "There are no more data packs available" : "There are " + alternatives + " data pack(s) available:"));
                check("op", present("Operator"));
                actor.setOp(false);
                grants.setPermission(ROOT, true);
                Bukkit.dispatchCommand(actor, "leaves:bot create Access Access world 0 0 0");
                Bukkit.dispatchCommand(actor, "bot create Fixture");
                Bukkit.dispatchCommand(actor, "bot create Veto");
                var revoked = online("Former");
                var perm = revoked.addAttachment(this, ROOT, true);
                Bukkit.dispatchCommand(revoked, "bot create Revoked");
                perm.remove();
                var gone = online("Logout");
                gone.addAttachment(this, ROOT, true);
                Bukkit.dispatchCommand(gone, "bot create Departed");
                offline(gone);
                Bukkit.dispatchCommand(sender, "bot create Worker Worker world 524.5 70 512.5");
                Bukkit.dispatchCommand(sender, "bot create Abroad Abroad probe_extra 20 70 20");
                later(() -> {

                    check("ordinary", !present("Denied"));
                    check("childOnly", !present("Child"));
                    check("collision", !present("Fixture"));
                    check("revoked", !present("Revoked"));
                    check("offline", !present("Departed"));
                    check("createVeto", cancelledCreate && !present("Veto"));
                    check("rootAliasLocation", present("Access") && Bukkit.getBotManager().getBot("Access").getLocation().distance(actor.getLocation()) < .1);
                    Bukkit.dispatchCommand(actor, "bot remove Access");
                    later(() -> {
                        check("removeVeto", cancelledRemove && present("Access"));
                        var access = Bukkit.getBotManager().getBot("Access");
                        var handle = org.leavesmc.leaves.bot.BotList.INSTANCE.getBotByName("Access");
                        boolean previousConfig = LeavesConfig.modify.fakeplayer.canModifyConfig;
                        try {
                            LeavesConfig.modify.fakeplayer.canModifyConfig = true;
                            configInputs(handle);
                        } finally {
                            LeavesConfig.modify.fakeplayer.canModifyConfig = previousConfig;
                        }
                        boolean originalResume = handle.resume;
                        cancelledRemove = false;
                        check("apiRemoveVeto", !access.remove(false) && cancelledRemove && present("Access"));
                        cancelledRemove = false;
                        check("apiResumeVeto", !access.remove(true, !originalResume) && cancelledRemove && present("Access"));
                        check("apiResumePreserved", handle.resume == originalResume);
                        accessRemovals = 0;
                        reenter = true;
                        check("apiRemoveReentry", !access.remove(false) && !reenter && !nestedResult && accessRemovals == 1);
                        veto = false;
                        var departing = online("Leaving");
                        departing.addAttachment(this, ROOT, true);
                        controls(revoked, departing, () -> {
                        check("extra", present("Abroad") && Bukkit.getBotManager().getBot("Abroad").getWorld() == extra);
                        expectReply("worldCount", "bot list probe_extra", "probe_extra(1): Abroad");
                        expectReply("unknownWorld", "bot list missing_world", "Unknown world");
                        boolean manual = LeavesConfig.modify.fakeplayer.canManualSaveAndLoad;
                        try {
                            LeavesConfig.modify.fakeplayer.canManualSaveAndLoad = true;
                            expectReply("loadUsage", "bot load", "Use /bot load <name> to load a fakeplayer");
                        } finally {
                            LeavesConfig.modify.fakeplayer.canManualSaveAndLoad = manual;
                        }
                        check("unload", Bukkit.unloadWorld(extra, false) && !present("Abroad"));
                        var target = world.getBlockAt(524,71,514);
                        target.setType(Material.SLIME_BLOCK);
                        check("worker", present("Worker"));
                        Bukkit.dispatchCommand(sender, "bot action Worker start break 0 1 1");
                        Bukkit.dispatchCommand(actor, "bot create Pending");
                        toggle(false);
                        Bukkit.dispatchCommand(actor, "bot create Blocked");
                        later(() -> {
                            check("disabled", Bukkit.getBotManager().getBots().isEmpty());
                            check("actionStopped", target.getType() == Material.SLIME_BLOCK);
                            toggle(true);
                            Bukkit.dispatchCommand(actor, "bot create Stale");
                            toggle(false);
                            toggle(true);
                            Bukkit.dispatchCommand(actor, "bot create Reenabled");
                            Bukkit.dispatchCommand(actor, "bot create Access");
                            later(() -> {
                                var manager = Bukkit.getBotManager();
                                var replacement = manager.getBot("Access");
                                int before = accessRemovals;
                                check("apiStale", !access.remove(false) && accessRemovals == before);
                                check("apiReplacement", replacement != null && replacement != access
                                    && manager.getBot("Access") == replacement && manager.getBot(replacement.getUniqueId()) == replacement);
                                check("apiSuccess", replacement != null && replacement.remove(false, false) && !present("Access")
                                    && manager.getBot(replacement.getUniqueId()) == null);
                                finish(present("Reenabled") && !present("Stale") && !present("Pending") && !present("Blocked"));
                            }, 100);
                        }, 100);
                        });
                    }, 10);
                }, 100);
            }, 100);
        } catch (Throwable e) { e.printStackTrace(); finish(false); }
        return true;
    }
    private static boolean present(String name) { return Bukkit.getBotManager().getBot(name) != null; }
}
