import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import java.net.InetSocketAddress;
import java.util.*;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.server.network.CommonListenerCookie;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.event.*;
import org.leavesmc.leaves.event.bot.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.*;
import org.bukkit.entity.*;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

public class BotActionsProbe extends JavaPlugin implements Listener {
    private class Link extends BotConnection {
        int teleport;
        List<String> messages = new ArrayList<>();
        Link() { channel = new EmbeddedChannel(); address = new InetSocketAddress("127.0.0.1", 12345); }
        @Override public <T extends net.minecraft.network.PacketListener> void setupInboundProtocol(net.minecraft.network.ProtocolInfo<T> info, T listener) {}
        @Override public void setupOutboundProtocol(net.minecraft.network.ProtocolInfo<?> protocol) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            if (packet instanceof ClientboundPlayerPositionPacket p) teleport = p.id();
            if (packet instanceof ClientboundSystemChatPacket p) messages.add(p.content().getString());
        }
    }
    private class Viewer extends ServerPlayer {
        final Link link = new Link();
        Viewer(MinecraftServer s, String name, int z) {
            super(s, s.overworld(), new GameProfile(UUID.randomUUID(), name), ClientInformation.createDefault());
            setPos(4.5, 125, z + .5);
            s.getPlayerList().placeNewPlayer(link, this, CommonListenerCookie.createInitial(getGameProfile(), false));
            connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(link.teleport, 4.5, 125, z + .5, 0, 0));
            connection.setClientLoaded(true);
            snapTo(4.5, 125, z + .5, 0, 0);
        }
    }
    private World world;
    private Viewer viewer;
    private ServerBot bot;
    private boolean failed, denyStart, denyStop;
    private int denied, tick, origin;
    private final List<String> commandStops = new ArrayList<>();
    private String cancel = "";
    private final List<Integer> attempts = new ArrayList<>();
    private final Map<Integer, Runnable> steps = new TreeMap<>();
    private void after(int delay, Runnable task) { steps.put(tick += delay, task); }
    private void check(boolean ok, String text) {
        failed |= !ok;
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + text);
    }
    private String command(String line) {
        viewer.link.messages.clear();
        Bukkit.dispatchCommand(viewer.getBukkitEntity(), "bot " + line);
        return String.join(";", viewer.link.messages);
    }
    private String action(String args) { return command("action Probe " + args); }
    private void start(String args) {
        String reply = action("start " + args);
        getLogger().info("PROBE_COMMAND " + args + " => " + reply);
    }
    private int size() { return bot.getBotActions().size(); }
    private void reset(float pitch) {
        if (size() > 0) action("stop all");
        bot.snapTo(4.5,125,6.5,0,pitch);
        bot.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
        bot.getBukkitEntity().getInventory().clear();
    }
    private void hands(Material main, Material off) {
        var inv = bot.getBukkitEntity().getInventory();
        inv.setItemInMainHand(new ItemStack(main));
        inv.setItemInOffHand(new ItemStack(off));
        bot.detectEquipmentUpdates();
    }
    private boolean holding(Material main, Material off) {
        var inv = bot.getBukkitEntity().getInventory();
        return inv.getItemInMainHand().getType() == main && inv.getItemInOffHand().getType() == off;
    }
    private int schedules;
    private Runnable duringSchedule;
    @EventHandler public void schedule(BotActionScheduleEvent e) {
        schedules++;
        if (duringSchedule != null) {
            var run = duringSchedule;
            duringSchedule = null;
            run.run();
        }
        if (denyStart) { e.setCancelled(true); denied++; }
    }
    @EventHandler public void stop(BotActionStopEvent e) {
        if (e.getReason() == BotActionStopEvent.Reason.COMMAND) {
            commandStops.add(e.getActionName() + ":" + (e.getSender() == viewer.getBukkitEntity()));
        }
        if (watched.contains(e.getActionUUID())) stops.add(e.getActionUUID() + ":" + e.getReason());
        if (duringStop != null) {
            var run = duringStop;
            duringStop = null;
            run.run();
        }
        if (denyStop) { e.setCancelled(true); denied++; }
    }
    @EventHandler public void execute(BotActionExecuteEvent e) {
        if (duringExecute != null) {
            var run = duringExecute;
            duringExecute = null;
            run.run();
        }
        if (!e.getActionName().equals("jump")) return;
        attempts.add(MinecraftServer.getServer().getTickCount() - origin);
        if (cancel.equals("soft")) e.setCancelled(true);
        if (cancel.equals("hard")) e.hardCancel();
        cancel = "";
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String alias, String[] args) {
        Bukkit.getPluginManager().registerEvents(this,this);
        world = Bukkit.getWorlds().getFirst();
        for (int x=0;x<10;x++) for (int z=0;z<16;z++) world.getBlockAt(x,124,z).setType(Material.STONE);
        viewer = new Viewer(MinecraftServer.getServer(), "Director", 2);
        var player = viewer.getBukkitEntity();
        player.addAttachment(this,"bukkit.command.bot",true);
        check(!player.isOp() && player.hasPermission("bukkit.command.bot"),"authorized non-op");
        command("create Probe");
        viewer.snapTo(4.5,125,1.5,0,0);
        new org.bukkit.scheduler.BukkitRunnable() {
            int age, wait;
            @Override public void run() {
                try {
                    if (bot == null) {
                        bot = BotList.INSTANCE.getBotByName("Probe");
                        if (bot == null && ++wait < 200) return;
                        if (bot == null) throw new AssertionError("create failed");
                        reset(0);
                        plan();
                    }
                    Runnable step = steps.remove(++age);
                    if (step != null) step.run();
                    if (!steps.isEmpty()) return;
                } catch (Throwable ex) { ex.printStackTrace(); failed = true; }
                cancel();
                getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS"));
            }
        }.runTaskTimer(this,1,1);
        return true;
    }
    private void jump(String args, String mode) {
        attempts.clear();
        origin = MinecraftServer.getServer().getTickCount();
        cancel = mode;
        start("jump " + args);
    }
    private final List<UUID> watched = new ArrayList<>(), callbacks = new ArrayList<>();
    private final List<String> stops = new ArrayList<>();
    private Runnable duringExecute, duringStop;
    private boolean spawnChecked;
    @EventHandler public void spawn(BotSpawnLocationEvent event) {
        if (bot == null) return;
        var pending = event.getBot();
        var api = bot.getBukkitEntity();
        start("sneak");
        var same = (org.leavesmc.leaves.entity.bot.action.BotAction) api.getAction(0);
        api.stopAllActions();
        pending.addAction(same);
        api.addAction(same);
        check(pending.getActionSize() == 1 && size() == 0,
            "pending owner size=" + pending.getActionSize() + " registered size=" + size());
        pending.stopAllActions();
        api.stopAllActions();
        spawnChecked = true;
    }
    private void apiStops() {
        var api = bot.getBukkitEntity();
        after(2, () -> { reset(0); command("create Pending"); });
        after(30, () -> { check(spawnChecked, "pending spawn callback"); command("remove Pending"); });
        after(2, () -> {
            reset(0);
            start("sneak");
            var same = (org.leavesmc.leaves.entity.bot.action.BotAction) api.getAction(0);
            var run = bot.getBotActions().getFirst().currentRun();
            int before = schedules;
            api.addAction(same);
            check(size() == 1 && schedules == before && run == bot.getBotActions().getFirst().currentRun(),
                "active duplicate size=" + size() + " extra events=" + (schedules-before));
            api.stopAllActions();
            before = schedules;
            duringSchedule = () -> api.addAction(same);
            api.addAction(same);
            check(size() == 1 && schedules == before + 1 && duringSchedule == null,
                "recursive schedule size=" + size() + " events=" + (schedules-before));
            api.stopAllActions();
        });
        for (boolean all : List.of(false, true)) {
            after(3, () -> {
                reset(0);
                watched.clear(); callbacks.clear(); stops.clear();
                start("sneak");
                if (all) start("move forward");
                for (int i = 0; i < (all ? 2 : 1); i++) {
                    var current = api.getAction(i);
                    watched.add(current.getUUID());
                    current.setOnStop(a -> callbacks.add(((org.leavesmc.leaves.entity.bot.action.BotAction<?>) a).getUUID()));
                }
                if (all) api.stopAllActions(); else api.stopAction(0);
            });
            after(3, () -> check(size() == 0 && !bot.isShiftKeyDown() && bot.zza == 0 && callbacks.equals(watched)
                && stops.equals(watched.stream().map(id -> id + ":PLUGIN").toList()),
                "plugin stop all=" + all + " expected=" + watched + " callbacks=" + callbacks + " events=" + stops));
        }
        after(3, () -> {
            start("sneak"); start("move forward"); start("swim");
            var survivor = bot.getBotActions().get(2);
            duringStop = () -> api.stopAction(0);
            action("stop 1");
            check(duringStop == null && size() == 1 && bot.getBotActions().getFirst() == survivor, "stop by identity after listener removed earlier action");
            reset(0);
            hands(Material.DIAMOND, Material.EMERALD);
            duringExecute = () -> { api.stopAction(0); start("sneak"); };
            start("swap");
        });
        after(4, () -> {
            check(duringExecute == null && size() == 1 && bot.isShiftKeyDown() && holding(Material.DIAMOND, Material.EMERALD), "execute listener replaces swap before effect");
            reset(0);
        });
    }
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void reentrantStops() {
        var api = bot.getBukkitEntity();
        after(3, () -> {
            watched.clear(); callbacks.clear(); stops.clear();
            start("swap");
            var single = api.getAction(0);
            watched.add(single.getUUID());
            single.setOnStop(a -> callbacks.add(single.getUUID()));
            duringStop = api::stopAllActions;
        });
        after(5, () -> {
            check(size() == 0 && duringStop == null && callbacks.equals(watched)
                && stops.equals(List.of(watched.getFirst() + ":DONE")), "DONE reentry callbacks=" + callbacks + " stops=" + stops);
            watched.clear(); callbacks.clear(); stops.clear();
            reset(0);
            hands(Material.DIAMOND, Material.EMERALD);
            start("swap");
            var handle = bot.getBotActions().getFirst();
            var same = api.getAction(0);
            duringExecute = () -> {
                api.stopAction(0);
                handle.setStartDelayTick(30);
                api.addAction((org.leavesmc.leaves.entity.bot.action.BotAction) same);
            };
        });
        after(5, () -> {
            check(duringExecute == null && size() == 1 && holding(Material.DIAMOND, Material.EMERALD), "same instance respects new delay");
        });
        after(32, () -> {
            check(size() == 0 && holding(Material.EMERALD, Material.DIAMOND), "rescheduled swap completes once");
            reset(0);
        });
    }
    private void lookContract() {
        reset(0);
        var look = (org.leavesmc.leaves.entity.bot.actions.CraftLookAction) org.leavesmc.leaves.entity.bot.action.LookAction.create();
        var peer = org.leavesmc.leaves.entity.bot.action.LookAction.create();
        try {
            check(look.getTarget() == null && look.getPos() == null, "look API initially unset");
        } catch (NullPointerException ex) { check(false, "look API unset target threw"); }
        look.setTarget(viewer.getBukkitEntity());
        var tag = look.getHandle().save(new net.minecraft.nbt.CompoundTag());
        check(peer.getPos() == null && look.getPos() == null && tag.getDouble("y").orElseThrow() == viewer.getY(), "look save isolates instances");
        var point = new org.bukkit.util.Vector(123, 125, 6.5);
        look.setPos(point);
        look.getHandle().save(new net.minecraft.nbt.CompoundTag());
        check(point.getX() == 123 && look.getPos().getX() == 123, "look save preserves fallback");
        try {
            look.setTarget(null);
            check(look.getTarget() == null, "look API clear target");
        } catch (NullPointerException ex) { check(false, "look API clear target threw"); }
        var repeat = (org.leavesmc.leaves.entity.bot.actions.CraftLookAction) org.leavesmc.leaves.entity.bot.action.LookAction.create();
        var absolute = new org.bukkit.util.Vector(123, 125, 6.5);
        repeat.setPos(absolute);
        repeat.doTick(bot);
        repeat.doTick(bot);
        check(absolute.getX() == 123 && repeat.getPos().getY() == 125 && Math.abs(Math.IEEEremainder(bot.getYRot()+90,360)) < .1, "look repeat absolute position yaw=" + bot.getYRot());
        reset(0);
    }
    @SuppressWarnings({"rawtypes", "unchecked"})
    private void replacedRuns() {
        var api = bot.getBukkitEntity();
        for (String mode : List.of("indexed", "all", "sibling", "plugin")) {
            after(3, () -> {
                reset(0);
                boolean sibling = mode.equals("sibling") || mode.equals("plugin");
                if (sibling) start("sneak");
                start("swap");
                int index = sibling ? 1 : 0;
                var handle = bot.getBotActions().get(index);
                var same = api.getAction(index);
                duringStop = () -> {
                    api.stopAction(mode.equals("plugin") ? 0 : index);
                    api.addAction((org.leavesmc.leaves.entity.bot.action.BotAction) same);
                };
                if (mode.equals("plugin")) api.stopAllActions();
                else action(mode.equals("indexed") ? "stop 0" : "stop all");
                check(duringStop == null && size() == 1 && bot.getBotActions().getFirst() == handle, "replacement survives stop " + mode);
                reset(0);
            });
        }
        after(3, () -> {
            start("sneak");
            start("swap");
            var same = api.getAction(1);
            duringExecute = () -> {
                int scheduled = MinecraftServer.getServer().getTickCount();
                api.stopAction(1);
                api.addAction((org.leavesmc.leaves.entity.bot.action.BotAction) same);
                same.setOnSuccess(a -> {
                    int elapsed = MinecraftServer.getServer().getTickCount() - scheduled;
                    check(elapsed == 1, "replacement first tick delay=" + elapsed);
                    replacementRan = true;
                });
            };
        });
        after(6, () -> {
            check(replacementRan, "replacement actually executed");
            reset(0);
        });
    }
    private boolean replacementRan;
    private void plan() {
        after(3, this::lookContract);
        replacedRuns();
        apiStops();
        reentrantStops();
        after(30, () -> {
            String missing = command("action Absent start jump");
            check(missing.contains("not in server"), "missing=" + missing);
            for (String args : List.of("action Probe", "action Probe jump start", "action Probe start")) {
                String reply = command(args);
                check(reply.contains("start <action>") && size()==0, args + " usage=" + reply);
            }
            for (String args : List.of("start unknown", "start move nonsense", "stop 90", "start jump wrong", "start jump 0 1 2 extra", "start rotation NaN 0", "start look 0 Infinity 0", "start look NaN 0 0", "start look Director 1 2", "list extra")) {
                String reply = action(args);
                check(!reply.isBlank() && !reply.contains("issued") && !reply.contains("action list:") && size()==0, args + " error=" + reply);
                if (size()>0) action("stop all");
            }
            denyStart = true;
            String blocked = action("start sneak");
            check(blocked.contains("cancelled"),"schedule feedback="+blocked);
            denyStart = false;
            check(denied==1 && size()==0,"cancel schedule");
            start("rotation 64 23");
        });
        after(4, () -> {
            check(Math.abs(bot.getYRot()-64)<.1 && Math.abs(bot.getXRot()-23)<.1,"rotation " + bot.getYRot()+":"+bot.getXRot());
            start("look Director");
        });
        after(4, () -> {
            check(Math.abs(Math.abs(bot.getYRot())-180)<.1,"look player yaw="+bot.getYRot());
            Viewer numeric = new Viewer(MinecraftServer.getServer(), "123", 3);
            numeric.snapTo(4.5,125,3.5,0,0);
            reset(0);
            start("look 123");
        });
        after(4, () -> {
            check(Math.abs(Math.abs(bot.getYRot())-180)<.1,"look numeric player yaw="+bot.getYRot());
            start("look 123 125 6.5");
        });
        after(4, () -> {
            check(Math.abs(Math.IEEEremainder(bot.getYRot()+90,360))<.1,"look coordinates yaw="+bot.getYRot());
            reset(0); start("sneak"); start("move forward");
            String list = action("list");
            check(list.contains("0 sneak") && list.contains("1 move"),"parallel list="+list);
        });
        after(12, () -> {
            check(bot.isShiftKeyDown() && bot.getZ()>6.6,"sneak + move z="+bot.getZ());
            commandStops.clear();
            denyStop=true;
            String reply=action("stop all");
            denyStop=false;
            check(denied==3 && size()==2 && reply.contains("2 remaining"),"stop cancelled size="+size()+" reply="+reply);
            denyStop=true;
            String single=action("stop 0");
            denyStop=false;
            check(denied==4 && size()==2 && single.contains("cancelled"),"stop index cancellation="+single);
            check(commandStops.equals(List.of("sneak:true", "move:true", "sneak:true")),"cancelled stop events="+commandStops);
            commandStops.clear();
            action("stop 0");
            check(!bot.isShiftKeyDown() && size()==1 && action("list").contains("0 move"),"stop by index");
            action("stop all");
            check(commandStops.equals(List.of("sneak:true", "move:true")),"successful stop index/all events="+commandStops);
            check(size()==0 && bot.zza==0,"stop all"); reset(0);
        });
        after(5, () -> jump("4 16 2", ""));
        after(4, () -> check(attempts.isEmpty() && bot.getY()==125,"jump delayed"));
        after(4, () -> check(bot.getY()>125.2,"jump height="+bot.getY()));
        after(18, () -> check(attempts.equals(List.of(4,21)) && bot.getY()>125.2 && size()==0,"finite jumps ticks="+attempts+" y="+bot.getY()));
        after(14, () -> jump("0 5 1","soft"));
        after(3, () -> check(bot.getY()==125 && size()==1,"soft cancel retains jump"));
        after(7, () -> check(attempts.equals(List.of(0,6)) && bot.getY()>125 && size()==0,"soft retry ticks="+attempts));
        after(14, () -> jump("0 5 1","hard"));
        after(4, () -> {
            check(attempts.equals(List.of(0)) && bot.getY()==125 && size()==0,"hard cancel consumed jump ticks="+attempts);
            jump("0 15 -1","");
        });
        after(36, () -> {
            check(attempts.equals(List.of(0,16,32)) && size()==1 && bot.getY()>125,"infinite jumps="+attempts);
            action("stop all");
        });
        after(20, () -> check(attempts.size()==3 && bot.getY()==125,"no jump after stop"));
        after(2, () -> jump("", ""));
        after(25, () -> check(attempts.equals(List.of(0)) && size()==0,"default jump count="+attempts));
        effects();
    }
    private Cow cow;
    private org.bukkit.entity.Entity cart;
    private void effects() {
        var wall = world.getBlockAt(4,126,9);
        var placed = world.getBlockAt(4,126,8);
        after(2, () -> {
            reset(18);
            cow = world.spawn(new Location(world,4.5,125,8.5), Cow.class, c -> { c.setAdult(); c.setAI(false); });
            start("attack 0 20 1");
        });
        after(5, () -> {
            check(cow.getHealth()<10 && size()==0,"attack cow hp="+cow.getHealth()); cow.remove();
            reset(0); wall.setType(Material.SLIME_BLOCK); start("break 0 20 1");
        });
        after(8, () -> {
            check(wall.isEmpty() && size()==0,"break block="+wall.getType());
            reset(0); hands(Material.DIAMOND,Material.EMERALD); start("swap");
        });
        after(4, () -> {
            check(holding(Material.EMERALD,Material.DIAMOND),"swap hands");
            bot.getBukkitEntity().getInventory().setItem(15,new ItemStack(Material.AMETHYST_SHARD,3));
            start("drop");
        });
        after(4, () -> {
            int total = 0;
            for (Item i: world.getEntitiesByClass(Item.class)) {
                if (Set.of(Material.DIAMOND,Material.EMERALD,Material.AMETHYST_SHARD).contains(i.getItemStack().getType())) total += i.getItemStack().getAmount();
                i.remove();
            }
            check(total==5 && holding(Material.AIR,Material.AIR) && !bot.getBukkitEntity().getInventory().contains(Material.AMETHYST_SHARD),"drop count="+total);
        });
        for (boolean off : List.of(false,true)) {
            String suffix = off ? "_offhand" : "";
            after(3, () -> {
                reset(0); wall.setType(Material.STONE); placed.setType(Material.AIR);
                hands(Material.GOLD_BLOCK, Material.IRON_BLOCK); start("use_on"+suffix+" 0 1 1");
            });
            after(5, () -> {
                check(placed.getType()==(off ? Material.IRON_BLOCK : Material.GOLD_BLOCK) && size()==0
                    && (off ? holding(Material.GOLD_BLOCK,Material.AIR) : holding(Material.AIR,Material.IRON_BLOCK)),"use_on"+suffix+" block="+placed.getType());
                placed.setType(Material.AIR); wall.setType(Material.AIR);
                reset(18); hands(Material.BUCKET,Material.BUCKET);
                cow = world.spawn(new Location(world,4.5,125,8.5),Cow.class,c -> { c.setAdult(); c.setAI(false); });
                start("use_to"+suffix+" 0 1 1");
            });
            after(5, () -> {
                check(size()==0 && (off ? holding(Material.BUCKET,Material.MILK_BUCKET) : holding(Material.MILK_BUCKET,Material.BUCKET)),"use_to"+suffix+" milk main="+bot.getMainHandItem()+" off="+bot.getOffhandItem());
                cow.remove();
            });
        }
        for (String use : List.of("use", "use_offhand", "use_auto")) {
            after(5, () -> {
                reset(0); bot.getFoodData().setFoodLevel(6); hands(Material.APPLE,Material.BREAD);
                start(use+" 0 20 1 -1");
            });
            after(6, () -> check(bot.isUsingItem(),use+" active"));
            after(34, () -> check(size()==0 && bot.getFoodData().getFoodLevel()>6 && (use.equals("use_offhand") ? holding(Material.APPLE,Material.AIR) : holding(Material.AIR,Material.BREAD)),use+" food="+bot.getFoodData().getFoodLevel()+" main="+bot.getMainHandItem()+" off="+bot.getOffhandItem()));
        }
        after(5, () -> {
            reset(0); bot.getFoodData().setFoodLevel(6); hands(Material.AIR,Material.BREAD);
            start("use_auto 0 20 1 -1");
        });
        after(6, () -> check(bot.isUsingItem() && bot.getUsedItemHand()==net.minecraft.world.InteractionHand.OFF_HAND,"auto chose offhand"));
        after(34, () -> check(size()==0 && bot.getFoodData().getFoodLevel()==11 && holding(Material.AIR,Material.AIR),"auto ate offhand bread food="+bot.getFoodData().getFoodLevel()));
        after(3, () -> {
            reset(0); hands(Material.BOW,Material.ARROW); start("use 0 20 1 12");
        });
        after(8, () -> check(bot.isUsingItem() && holding(Material.BOW,Material.ARROW),"bow held before timeout"));
        after(8, () -> check(!bot.isUsingItem() && holding(Material.BOW,Material.AIR) && !world.getEntitiesByClass(Arrow.class).isEmpty() && size()==0,"use timeout released bow, arrows="+world.getEntitiesByClass(Arrow.class).size()));
        after(3, () -> {
            reset(10); hands(Material.FISHING_ROD,Material.AIR); start("fish 0 2 1");
        });
        after(4, () -> {
            check(bot.fishing!=null && !bot.fishing.isRemoved(),"fish cast");
            if (bot.fishing!=null) bot.fishing.nibble=10; // Deterministic bite, not a loot or wait-time test.
        });
        after(5, () -> {
            check(bot.fishing==null && size()==0,"fish reeled on bite");
            reset(0); cart = world.spawn(new Location(world,4.5,125,7.7),org.bukkit.entity.minecart.RideableMinecart.class); start("mount");
        });
        after(5, () -> {
            check(cart.getPassengers().contains(bot.getBukkitEntity()),"mount cart"); cart.remove();
            reset(0);
            for (int x=3;x<=5;x++) for (int z=5;z<=7;z++) for (int y=125;y<=129;y++) world.getBlockAt(x,y,z).setType(Material.WATER,false);
        });
        after(6, () -> {
            check(bot.isInWater() && bot.getY()<125.1,"submerged at rest y="+bot.getY()); start("swim");
        });
        after(20, () -> {
            check(bot.getY()>125.25 && bot.isInWater(),"swim buoyancy y="+bot.getY()); action("stop all");
        });
    }
}
