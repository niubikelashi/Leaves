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
import org.bukkit.event.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.leavesmc.leaves.LeavesConfig;
import org.leavesmc.leaves.bot.*;
import org.leavesmc.leaves.bot.agent.Configs;
import org.leavesmc.leaves.bot.ServerBotPacketListenerImpl.BotConnection;

public class BotDamageProbe extends JavaPlugin implements Listener {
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
        void ready() { attackStrengthTicker = 100; }
    }
    private boolean failed, cancel;
    private int events, deaths;
    private Viewer player, control;
    private World world;
    private ServerBot bot;
    private ServerBot.TickType mode;
    private void check(boolean ok, String what) {
        failed |= !ok;
        getLogger().info((ok ? "PROBE_OK " : "PROBE_FAIL ") + mode + " " + what);
    }
    private void later(int delay, Runnable run) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            try { run.run(); } catch (Throwable t) { t.printStackTrace(); check(false, t.toString()); finish(); }
        }, delay);
    }
    private void finish() { getLogger().info("PROBE_FINISH " + (failed ? "FAIL" : "PASS")); }
    @EventHandler public void damage(EntityDamageEvent e) {
        if ((bot != null && e.getEntity() == bot.getBukkitEntity()) || (control != null && e.getEntity() == control.getBukkitEntity())) {
            events++;
            if (cancel) e.setCancelled(true);
            getLogger().info("PROBE_EVENT " + e.getEntity().getName() + " " + e.getCause() + " " + e.getFinalDamage() + " cancelled=" + e.isCancelled());
        }
    }
    @EventHandler public void death(org.leavesmc.leaves.event.bot.BotDeathEvent e) { if (e.getBot() == bot.getBukkitEntity()) deaths++; }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String alias, String[] args) {
        Bukkit.getPluginManager().registerEvents(this, this);
        later(1, () -> {
            world = Bukkit.getWorlds().getFirst();
            for (int x=0; x<=9; x++) for (int z=0; z<=10; z++) world.getBlockAt(x,124,z).setType(Material.STONE);
            player = new Viewer(MinecraftServer.getServer(), "Attacker", 4);
            control = new Viewer(MinecraftServer.getServer(), "Control", 2);
            player.getBukkitEntity().setOp(true);
            player.getBukkitEntity().addAttachment(this,"bukkit.command.bot",true);
            world.setPVP(true);
            check(player.getBukkitEntity().getGameMode() == GameMode.SURVIVAL && LeavesConfig.modify.fakeplayer.regenAmount == 0, "survival, no extra regen");
            create(ServerBot.TickType.NETWORK);
        });
        return true;
    }
    private void create(ServerBot.TickType type) {
        mode = type;
        LeavesConfig.modify.oldMC.spawnInvulnerableTime = mode == ServerBot.TickType.NETWORK;
        LeavesConfig.modify.fakeplayer.inGame.tickType = type;
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "bot create Probe Probe world 4.5 125 6.5");
        waitForBot(160);
    }
    private void waitForBot(int ticks) {
        bot = BotList.INSTANCE.getBotByName("Probe");
        if (bot == null && ticks > 0) { later(1, () -> waitForBot(ticks-1)); return; }
        check(bot != null && mode == bot.getConfigValue(Configs.TICK_TYPE), "created");
        if (bot == null) { finish(); return; }
        check(!Bukkit.getOnlinePlayers().contains(bot.getBukkitEntity()), "real player isolation");
        bot.getFoodData().setFoodLevel(12); // No vanilla regeneration during the damage sequence.
        check(bot.connection.hasClientLoaded() && bot.getHealth() == 20 && bot.getArmorValue() == 0, "loaded, full health, unarmored");
        hit(bot,"early",!LeavesConfig.modify.oldMC.spawnInvulnerableTime);
        later(85, this::test);
    }
    private void query(String command) {
        player.link.messages.clear();
        Bukkit.dispatchCommand(player.getBukkitEntity(),command);
        String answer = player.link.messages.toString();
        boolean found = answer.contains("Probe") && answer.contains(bot.getHealth() + "f");
        if (command.equals("bot list")) check(answer.contains("Probe"), command + " => " + answer);
        else if (command.contains("type=minecraft:player")) check(answer.equals("[No entity was found]"), command + " => " + answer);
        else check(found, command + " => " + answer);
    }
    private void hit(ServerPlayer target, String what, boolean expect) {
        target.snapTo(4.5,125,target == control ? 2.5 : 6.5,0,0);
        player.snapTo(4.5,125,4.5,target == control ? 180 : 0,0);
        player.ready();
        float hp = target.getHealth();
        events=0;
        new ServerboundAttackPacket(target.getId()).handle(player.connection);
        String result = what + " " + hp + "->" + target.getHealth() + " age=" + target.tickCount + " events=" + events;
        check((expect ? target.getHealth() < hp : target.getHealth() == hp) && events == (expect || cancel ? 1 : 0), result);
    }
    private void test() {
        var tracker = bot.moonrise$getTrackedEntity();
        check(tracker != null && tracker.seenBy.contains(player.connection), "attacker tracks bot");
        check(player.level().getEntity(bot.getId()) == bot && player.hasLineOfSight(bot) && player.distanceTo(bot) < 3, "bot in reach and line of sight");
        query("bot list");
        query("minecraft:data get entity @e[type=minecraft:player,name=Probe,limit=1] Health");
        query("minecraft:data get entity @e[name=Probe,distance=..5,limit=1] Health");
        query("minecraft:data get entity Probe Health");
        hit(control,"control fist",true);
        hit(bot,"fist",true);
        hit(bot,"immediate repeat blocked",false);
        check(bot.damageCooldownTime == 20, "initial damage cooldown=" + bot.damageCooldownTime);
        bot.setInvulnerableTime(4); // A distinct, short entity protection window, not damage cooldown.
        later(2, () -> check(bot.damageCooldownTime == 18 && bot.getInvulnerableTime() == 2,
            "two ticks: cooldown=" + bot.damageCooldownTime + " entity=" + bot.getInvulnerableTime()));
        later(9, () -> hit(bot,"same damage before half cooldown",false));
        later(10, () -> hit(bot,"same damage at half cooldown",true));
        later(11, () -> {
            player.getBukkitEntity().getInventory().setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
            player.detectEquipmentUpdates();
        });
        later(35, this::sword);
    }
    private void sword() {
        world.setPVP(false); hit(bot,"PvP off",false); world.setPVP(true);
        var team = Bukkit.getScoreboardManager().getMainScoreboard().registerNewTeam("friends");
        team.addEntry("Probe"); team.addEntry("Attacker"); team.setAllowFriendlyFire(false);
        hit(bot,"teammates",false); team.unregister();
        cancel = true; hit(bot,"cancelled",false); check(events == 1,"plugin received event"); cancel = false;
        hit(bot,"sword",true);
        query("minecraft:data get entity Probe Health");
        check(bot.connection.hasClientLoaded(), "bot listener loaded; entity=" + bot.getInvulnerableTime() + " cooldown=" + bot.damageCooldownTime);
        later(25,this::other);
    }
    private void other() {
        check(bot.damageCooldownTime == 0, "damage cooldown after 25 ticks=" + bot.damageCooldownTime);
        damage("zombie", () -> {
            var enemy = world.spawn(bot.getBukkitEntity().getLocation(),org.bukkit.entity.Zombie.class);
            enemy.getEquipment().setItemInMainHand(null);
            ((org.bukkit.craftbukkit.entity.CraftZombie)enemy).getHandle().doHurtTarget(bot.level(),bot);
            enemy.remove();
        });
        later(25, () -> damage("fall", () -> bot.causeFallDamage(4,1,bot.damageSources().fall())));
        later(50, () -> damage("fire", () -> bot.hurtServer(bot.level(),bot.damageSources().onFire(),1)));
        later(75, () -> {
            var home = bot.level();
            var nether = MinecraftServer.getServer().getLevel(net.minecraft.world.level.Level.NETHER);
            travel(nether, 105);
            damage("generic after dimension change", () -> bot.hurtServer(bot.level(),bot.damageSources().generic(),1));
            travel(home, 125);
        });
        later(100, this::lethal);
    }
    private void travel(ServerLevel level, int y) {
        var position = new net.minecraft.world.phys.Vec3(4.5, y, 6.5);
        level.getChunk(0, 0);
        var moved = bot.teleport(new net.minecraft.world.level.portal.TeleportTransition(level, position,
            net.minecraft.world.phys.Vec3.ZERO, 0, 0, net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
        check(moved == bot && bot.level() == level && level.getEntity(bot.getId()) == bot
            && !bot.isChangingDimension() && bot.connection.hasClientLoaded(), "dimension " + level.dimension());
    }
    private void lethal() {
        bot.getBukkitEntity().getInventory().addItem(new ItemStack(Material.EMERALD,3));
        check(bot.getHealth() > 0 && bot.getHealth() <= 7, "lethal range=" + bot.getHealth());
        deaths=0;
        hit(bot,"lethal",true);
        later(5, () -> {
            int drops = 0;
            for (var item : world.getEntitiesByClass(org.bukkit.entity.Item.class)) {
                if (item.getItemStack().getType() == Material.EMERALD) {
                    drops += item.getItemStack().getAmount();
                    item.remove();
                }
            }
            check(deaths == 1 && drops == 3 && BotList.INSTANCE.getBotByName("Probe") == null && player.level().getEntity(bot.getId()) == null,"death=" + deaths + " drops=" + drops + " removed=" + bot.isRemoved());
            if (mode == ServerBot.TickType.NETWORK && BotList.INSTANCE.getBotByName("Probe") == null) {
                player.getBukkitEntity().getInventory().clear();
                player.detectEquipmentUpdates();
                create(ServerBot.TickType.ENTITY_LIST);
            } else finish();
        });
    }
    private void damage(String name, Runnable action) {
        float hp = bot.getHealth();
        events=0;
        action.run();
        check(events==1 && bot.getHealth()<hp, name + " " + hp + "->" + bot.getHealth() + " events=" + events);
    }
}
