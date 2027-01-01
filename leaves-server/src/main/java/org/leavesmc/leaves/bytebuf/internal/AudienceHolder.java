package org.leavesmc.leaves.bytebuf.internal;

import io.netty.channel.Channel;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.leavesmc.leaves.bytebuf.Bytebuf;
import org.leavesmc.leaves.bytebuf.PacketAudience;
import org.leavesmc.leaves.bytebuf.PacketType;

public class AudienceHolder {

    private final PacketAudience audience;

    private volatile String name;

    private volatile Player player;

    AudienceHolder(Channel initChannel) {
        this.audience = new PacketAudience() {
            @Override
            public void send(PacketType packetType, Bytebuf bytebuf) {
                InternalBytebufHandler.sendPacket(this, packetType, bytebuf);
            }

            @Override
            public @Nullable Player getPlayer() {
                return null;
            }

            @Override
            public @Nullable String getName() {
                return name;
            }

            @Override
            public @NotNull Object getChannel() {
                return initChannel;
            }
        };
    }

    public void setPlayer(@Nullable Player player) {
        this.player = player;
    }

    public PacketAudience get() {
        Player current = player;
        return current == null ? audience : current;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }
}
