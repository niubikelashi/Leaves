package org.leavesmc.leaves.bot.agent.actions;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.apache.commons.lang3.tuple.Pair;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.NotNull;
import org.leavesmc.leaves.bot.ServerBot;
import org.leavesmc.leaves.command.CommandArgument;
import org.leavesmc.leaves.command.CommandArgumentResult;
import org.leavesmc.leaves.command.CommandArgumentType;
import org.leavesmc.leaves.entity.bot.actions.CraftLookAction;

import java.text.DecimalFormat;
import java.util.List;
import java.util.stream.Stream;

public class ServerLookAction extends ServerBotAction<ServerLookAction> {

    private static final DecimalFormat DF = new DecimalFormat("0.0");

    private Vector pos;
    private ServerPlayer target = null;

    public ServerLookAction() {
        super("look", CommandArgument.of(CommandArgumentType.STRING, CommandArgumentType.DOUBLE, CommandArgumentType.DOUBLE), ServerLookAction::new);
        this.setSuggestion(0, (sender, arg) -> {
            MinecraftServer server = MinecraftServer.getServer();
            Stream<String> names = Stream.concat(server.getPlayerList().getPlayers().stream(), server.getBotList().bots.stream())
                .filter(target -> !(sender instanceof Player viewer) || viewer.canSee(target.getBukkitEntity()))
                .map(target -> target.getGameProfile().name());
            String x = sender instanceof Player player ? DF.format(player.getX()) : "0";
            return Pair.of(Stream.concat(names, Stream.of(x)).toList(), "<Player>|<X>");
        });
        this.setSuggestion(1, (sender, arg) -> sender instanceof Player player ? Pair.of(List.of(DF.format(player.getY())), "<Y>") : Pair.of(List.of("0"), "<Y>"));
        this.setSuggestion(2, (sender, arg) -> sender instanceof Player player ? Pair.of(List.of(DF.format(player.getZ())), "<Z>") : Pair.of(List.of("0"), "<Z>"));
    }

    @Override
    @NotNull
    public CompoundTag save(@NotNull CompoundTag nbt) {
        super.save(nbt);
        Vector snapshot = target == null ? pos : new Vector(target.getX(), target.getY(), target.getZ());
        if (snapshot != null) {
            nbt.putDouble("x", snapshot.getX());
            nbt.putDouble("y", snapshot.getY());
            nbt.putDouble("z", snapshot.getZ());
        } else {
            nbt.remove("x");
            nbt.remove("y");
            nbt.remove("z");
        }
        return nbt;
    }

    @Override
    public void load(@NotNull CompoundTag nbt) {
        super.load(nbt);
        this.target = null;
        this.pos = nbt.contains("x") && nbt.contains("y") && nbt.contains("z") ? new Vector(
            nbt.getDouble("x").orElse(0.0),
            nbt.getDouble("y").orElse(0.0),
            nbt.getDouble("z").orElse(0.0)
        ) : null;
    }

    public void setPos(Vector pos) {
        this.pos = pos == null ? null : pos.clone();
    }

    public Vector getPos() {
        return this.pos;
    }

    public void setTarget(ServerPlayer player) {
        this.target = player;
    }

    public ServerPlayer getTarget() {
        return target;
    }

    @Override
    public boolean doTick(@NotNull ServerBot bot) {
        if (target != null) {
            bot.faceLocation(target.getBukkitEntity().getLocation());
        } else if (pos != null) {
            bot.look(pos.clone().subtract(bot.getLocation().toVector()), false);
        } else {
            return false;
        }
        return true;
    }

    @Override
    public void loadCommand(ServerPlayer player, @NotNull CommandArgumentResult result) {
        String nameOrX = result.readString(player.getScoreboardName());
        Double y = result.read(Double.class);
        Double z = result.read(Double.class);
        if (y == null && z == null) {
            ServerPlayer target = player.level().getServer().getPlayerList().getPlayerByName(nameOrX);
            if (target == null) {
                throw new IllegalArgumentException("Invalid player");
            }
            this.setTarget(target);
            return;
        }
        if (y == null || z == null) {
            throw new IllegalArgumentException("Expected three coordinates");
        }
        try {
            Vector vector = new Vector(Double.parseDouble(nameOrX), y, z);
            vector.checkFinite();
            this.setPos(vector);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid vector");
        }
    }

    @Override
    public Object asCraft() {
        return new CraftLookAction(this);
    }
}