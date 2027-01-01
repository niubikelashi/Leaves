package org.leavesmc.leaves.util;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DirectionalBlock;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.leavesmc.leaves.LeavesConfig;

import java.util.HashMap;
import java.util.Map;

public class BreakBedrockList {

    private static final Map<Level, Map<BlockPos, Player>> pistonCache = new HashMap<>();

    public static void endTick() {
        pistonCache.clear();
    }

    public static void onPlayerPlacePiston(Level level, Player player, BlockPos pos) {
        if (!LeavesConfig.modify.bedrockBreakList || player == null) return;
        var state = level.getBlockState(pos);
        if (!state.is(Blocks.PISTON) && !state.is(Blocks.STICKY_PISTON)) return;
        Direction facing = state.getValue(DirectionalBlock.FACING);
        BlockPos target = pos.relative(facing);
        if (level.getBlockState(target).is(Blocks.BEDROCK)) {
            pistonCache.computeIfAbsent(level, k -> new HashMap<>()).put(target.immutable(), player);
        }
    }

    public static void onPistonBreakBedrock(Level level, BlockPos bedrock) {
        if (!LeavesConfig.modify.bedrockBreakList) return;
        Map<BlockPos, Player> map = pistonCache.get(level);
        Player player = map == null ? null : map.remove(bedrock);
        // Breaks are rare. Resolve the live objectives so reloads, removals and other scoreboards cannot leak scores.
        var board = level.getScoreboard();
        for (Objective objective : board.getObjectives()) {
            if (objective.getCriteria() != ObjectiveCriteria.DUMMY) continue;
            String name = objective.getName();
            if (player != null && name.endsWith(".bbl")) {
                board.getOrCreatePlayerScore(player, objective).increment();
            } else if (player == null && name.endsWith(".mbb")) {
                ScoreHolder world = ScoreHolder.forNameOnly("$" + level.dimension().identifier());
                board.getOrCreatePlayerScore(world, objective).increment();
                board.getOrCreatePlayerScore(ScoreHolder.forNameOnly("$total"), objective).increment();
            } else if (name.endsWith(".lbl") && !level.players().isEmpty()) {
                Player nearest = level.getNearestPlayer(bedrock.getX(), bedrock.getY(), bedrock.getZ(), 10.5, null);
                if (nearest != null) board.getOrCreatePlayerScore(nearest, objective).increment();
            }
        }
    }
}
