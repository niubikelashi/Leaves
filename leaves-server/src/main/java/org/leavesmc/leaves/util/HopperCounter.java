package org.leavesmc.leaves.util;

import it.unimi.dsi.fastutil.objects.Object2LongLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.leavesmc.leaves.LeavesConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;



// Powered by fabric-carpet(https://github.com/gnembon/fabric-carpet)

public class HopperCounter {

    private static final Map<Block, HopperCounter> BY_WOOL = new java.util.IdentityHashMap<>();
    private static boolean enabled = false;
    private static final Map<DyeColor, HopperCounter> COUNTERS;

    static {
        EnumMap<DyeColor, HopperCounter> counterMap = new EnumMap<>(DyeColor.class);
        for (DyeColor color : DyeColor.values()) {
            counterMap.put(color, new HopperCounter(color));
        }
        COUNTERS = Collections.unmodifiableMap(counterMap);
        counterMap.forEach((color, counter) -> BY_WOOL.put(Blocks.WOOL.pick(color), counter));
    }

    public final DyeColor color;
    private final TextComponent coloredName;
    private final Object2LongMap<Item> counter = new Object2LongLinkedOpenHashMap<>();
    private long startTick;
    private long startMillis;

    private HopperCounter(DyeColor color) {
        this.startTick = -1;
        this.color = color;
        this.coloredName = Component.text(color.getName(), TextColor.color(org.bukkit.DyeColor.valueOf(color.name()).getColor().asRGB()));
    }

    public void add(MinecraftServer server, ItemStack stack) {
        if (startTick < 0) {
            startTick = server.overworld().getGameTime();
            startMillis = System.currentTimeMillis();
        }
        Item item = stack.getItem();
        counter.put(item, counter.getLong(item) + stack.getCount());
    }

    public void reset(MinecraftServer server) {
        counter.clear();
        startTick = server.overworld().getGameTime();
        startMillis = System.currentTimeMillis();
    }

    public static void resetAll(MinecraftServer server, boolean fresh) {
        for (HopperCounter counter : COUNTERS.values()) {
            counter.reset(server);
            if (fresh) {
                counter.startTick = -1;
            }
        }
    }

    public List<Component> format(MinecraftServer server, boolean realTime) {
        long ticks = Math.max(realTime ? (System.currentTimeMillis() - startMillis) / 50 : server.overworld().getGameTime() - startTick, -1);

        if (startTick < 0 || ticks == -1) {
            return Collections.singletonList(Component.text().append(coloredName, Component.text(" hasn't started counting yet")).build());
        }

        long total = getTotalItems();
        if (total <= 0) {
            return Collections.singletonList(Component.text()
                .append(Component.text("No items for "), coloredName)
                .append(Component.text(" yet ("), Component.text(String.format("%.2f ", ticks / (20.0 * 60.0)), Style.style(TextDecoration.BOLD)))
                .append(Component.text("min"), Component.text(realTime ? " - real time" : ""), Component.text(")"))
                .build());
        }

        List<Component> items = new ArrayList<>();
        items.add(Component.text()
            .append(Component.text("Items for "), coloredName, Component.text(" "))
            .append(Component.text("("), Component.text(String.format("%.2f ", ticks * 1.0 / (20 * 60)), Style.style(TextDecoration.BOLD)))
            .append(Component.text("min"), Component.text(realTime ? " - real time" : ""), Component.text("), "))
            .append(Component.text("total: "), Component.text(total, Style.style(TextDecoration.BOLD)), Component.text(", "))
            .append(Component.text("("), Component.text(String.format("%.1f", total * 1.0 * (20 * 60 * 60) / Math.max(1L, ticks)), Style.style(TextDecoration.BOLD)))
            .append(Component.text("/h):"))
            .build());

        items.addAll(counter.object2LongEntrySet().stream().sorted((e, f) -> Long.compare(f.getLongValue(), e.getLongValue())).map(entry -> {
            Item item = entry.getKey();
            Component name = Component.translatable(item.getDescriptionId());
            long count = entry.getLongValue();
            return Component.text()
                .append(Component.text("- ", NamedTextColor.GRAY))
                .append(name)
                .append(Component.text(": ", NamedTextColor.GRAY))
                .append(Component.text(count, Style.style(TextDecoration.BOLD)), Component.text(", ", NamedTextColor.GRAY))
                .append(Component.text(String.format("%.1f", count * (20.0 * 60.0 * 60.0) / Math.max(1L, ticks)), Style.style(TextDecoration.BOLD)))
                .append(Component.text("/h"))
                .build();
        }).toList());
        return items;
    }

    public long getTotalItems() {
        return counter.isEmpty() ? 0 : counter.values().longStream().sum();
    }

    public static @org.jetbrains.annotations.Nullable HopperCounter forWool(net.minecraft.world.level.Level level, net.minecraft.core.BlockPos pos) {
        var state = level.getBlockStateIfLoaded(pos);
        return state == null ? null : BY_WOOL.get(state.getBlock());
    }

    public static HopperCounter getCounter(DyeColor color) {
        return COUNTERS.get(color);
    }

    public static void setEnabled(boolean is) {
        enabled = is;
    }

    public static boolean isEnabled() {
        return LeavesConfig.modify.hopperCounter.enable && enabled;
    }
}
