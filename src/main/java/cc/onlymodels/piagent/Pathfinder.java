package cc.onlymodels.piagent;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Small A* over walkable blocks. Client-side only: it uses the chunk data the player already has,
 * and the player is moved with normal key presses, so the server sees a legitimate walk.
 *
 * <p>Limits: no ladders/scaffolding, no door opening, no long jumps. Good enough for "go to the
 * chest / go to the crafting table".</p>
 */
public final class Pathfinder {
    private static final int[][] DIRS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private Pathfinder() {
    }

    public static List<BlockPos> find(BlockGetter level, BlockPos start, BlockPos target, int maxNodes) {
        List<BlockPos> goals = candidateGoals(level, target);
        if (goals.isEmpty()) {
            goals = List.of(target);
        }
        Set<BlockPos> goalSet = new HashSet<>(goals);
        BlockPos nearestGoal = goals.get(0);

        Map<BlockPos, Double> gScore = new HashMap<>();
        Map<BlockPos, BlockPos> parent = new HashMap<>();
        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        gScore.put(start, 0.0);
        open.add(new Node(start, 0.0, heuristic(start, nearestGoal)));

        int expanded = 0;
        while (!open.isEmpty() && expanded < maxNodes) {
            Node node = open.poll();
            if (goalSet.contains(node.pos)) {
                return reconstruct(parent, node.pos);
            }
            if (node.g > gScore.getOrDefault(node.pos, Double.MAX_VALUE)) {
                continue;
            }
            expanded++;
            for (Step step : neighbors(level, node.pos)) {
                double g = node.g + step.cost;
                if (g >= gScore.getOrDefault(step.pos, Double.MAX_VALUE)) {
                    continue;
                }
                gScore.put(step.pos, g);
                parent.put(step.pos, node.pos);
                open.add(new Node(step.pos, g, g + heuristic(step.pos, nearestGoal)));
            }
        }
        return List.of();
    }

    private static List<BlockPos> candidateGoals(BlockGetter level, BlockPos target) {
        List<BlockPos> goals = new ArrayList<>();
        for (int dy = 1; dy >= -2; dy--) {
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    BlockPos p = target.offset(dx, dy, dz);
                    if (standable(level, p) && isLoaded(level, p)) {
                        goals.add(p);
                    }
                }
            }
        }
        goals.sort(Comparator.comparingDouble(p -> p.distSqr(target)));
        return goals.size() > 12 ? goals.subList(0, 12) : goals;
    }

    private static List<BlockPos> reconstruct(Map<BlockPos, BlockPos> parent, BlockPos end) {
        List<BlockPos> path = new ArrayList<>();
        BlockPos cur = end;
        while (cur != null) {
            path.add(0, cur);
            cur = parent.get(cur);
        }
        if (path.size() > 1) {
            path.remove(0);
        }
        return path;
    }

    private static List<Step> neighbors(BlockGetter level, BlockPos feet) {
        List<Step> out = new ArrayList<>(8);
        for (int[] dir : DIRS) {
            int dx = dir[0];
            int dz = dir[1];
            boolean diagonal = dx != 0 && dz != 0;
            for (int dy = 0; dy >= -3; dy--) {
                BlockPos cand = feet.offset(dx, dy, dz);
                if (!isLoaded(level, cand) || !standable(level, cand)) {
                    continue;
                }
                if (dy > 0 && !passable(level, feet.above(2))) {
                    continue;
                }
                if (diagonal) {
                    BlockPos a = feet.offset(dx, dy, 0);
                    BlockPos b = feet.offset(0, dy, dz);
                    if (!passable(level, a) || !passable(level, b)) {
                        continue;
                    }
                }
                if (feet.getY() - cand.getY() > 3) {
                    continue;
                }
                double cost = diagonal ? 1.4142 : 1.0;
                cost += Math.abs(dy) * 0.8;
                if (water(level, cand)) {
                    cost += 2.5;
                }
                if (lava(level, cand)) {
                    cost += 8.0;
                }
                out.add(new Step(cand, cost));
                break;
            }
        }
        return out;
    }

    private static double heuristic(BlockPos from, BlockPos to) {
        double dx = from.getX() - to.getX();
        double dy = (from.getY() - to.getY()) * 0.6;
        double dz = from.getZ() - to.getZ();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public static boolean standable(BlockGetter level, BlockPos feet) {
        if (!passable(level, feet) || !passable(level, feet.above())) {
            return false;
        }
        BlockState below = level.getBlockState(feet.below());
        boolean ground = !below.getCollisionShape(level, feet.below()).isEmpty();
        return ground || water(level, feet);
    }

    private static boolean passable(BlockGetter level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean water(BlockGetter level, BlockPos pos) {
        return !level.getBlockState(pos).getFluidState().isEmpty()
                && level.getBlockState(pos).getFluidState().getType() == net.minecraft.world.level.material.Fluids.WATER;
    }

    private static boolean lava(BlockGetter level, BlockPos pos) {
        return level.getBlockState(pos).getFluidState().getType() == net.minecraft.world.level.material.Fluids.LAVA;
    }

    private static boolean isLoaded(BlockGetter level, BlockPos pos) {
        if (level instanceof net.minecraft.world.level.Level real) {
            return real.hasChunk(pos.getX() >> 4, pos.getZ() >> 4);
        }
        return true;
    }

    private static Direction side(BlockPos from, BlockPos to) {
        int dx = to.getX() - from.getX();
        int dy = to.getY() - from.getY();
        int dz = to.getZ() - from.getZ();
        if (Math.abs(dx) > Math.abs(dz)) {
            return dx > 0 ? Direction.EAST : Direction.WEST;
        }
        if (dz != 0) {
            return dz > 0 ? Direction.SOUTH : Direction.NORTH;
        }
        return dy > 0 ? Direction.UP : Direction.DOWN;
    }

    private record Node(BlockPos pos, double g, double f) {
    }

    private record Step(BlockPos pos, double cost) {
    }
}
