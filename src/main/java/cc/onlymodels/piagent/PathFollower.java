package cc.onlymodels.piagent;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Follows a path with normal WASD/jump keys and re-plans when stuck. */
public final class PathFollower {
    private final Actions actions;
    private List<BlockPos> path;
    private int index;
    private BlockPos goal;
    private double range = 1.4;
    private int repaths;
    private int stuck;
    private int jumpCooldown;
    private double lastDistance = Double.MAX_VALUE;
    private int checkTicks;
    private boolean sprint = true;

    public PathFollower(Actions actions) {
        this.actions = actions;
    }

    public void start(BlockPos goal, double range, boolean sprint) {
        this.goal = goal;
        this.range = Math.max(0.6, range);
        this.sprint = sprint;
        this.path = null;
        this.index = 0;
        this.repaths = 0;
        this.stuck = 0;
        this.lastDistance = Double.MAX_VALUE;
        this.checkTicks = 0;
    }

    public boolean tick(Minecraft mc) {
        if (mc.player == null || mc.level == null || goal == null) {
            return false;
        }
        Vec3 player = mc.player.position();
        double dist = Math.sqrt(mc.player.distanceToSqr(goal.getX() + 0.5, goal.getY() + 0.5, goal.getZ() + 0.5));
        double horizontal = Math.sqrt((player.x - (goal.getX() + 0.5)) * (player.x - (goal.getX() + 0.5))
                + (player.z - (goal.getZ() + 0.5)) * (player.z - (goal.getZ() + 0.5)));
        double vertical = Math.abs(player.y - goal.getY());
        if (horizontal <= range && vertical <= 4.0) {
            actions.releaseAll();
            return true;
        }
        if (path == null) {
            plan(mc);
            if (path == null) {
                return false;
            }
        }
        while (index < path.size()) {
            BlockPos node = path.get(index);
            double hd = Math.sqrt((player.x - (node.getX() + 0.5)) * (player.x - (node.getX() + 0.5))
                    + (player.z - (node.getZ() + 0.5)) * (player.z - (node.getZ() + 0.5)));
            double vy = Math.abs(player.y - node.getY());
            if (hd < 0.75 && vy < 1.6) {
                index++;
            } else {
                break;
            }
        }
        if (index >= path.size()) {
            index = path.size() - 1;
        }
        BlockPos node = path.get(index);
        Vec3 target = new Vec3(node.getX() + 0.5, node.getY() + (mc.player.onGround() ? 0.35 : 0.9), node.getZ() + 0.5);
        actions.lookAt(target);

        KeyState keys = new KeyState();
        keys.forward = true;
        keys.sprint = sprint && dist > 4.0;
        if (jumpCooldown > 0) {
            jumpCooldown--;
            keys.jump = true;
        }
        if (node.getY() > mc.player.blockPosition().getY() && mc.player.onGround()) {
            keys.jump = true;
        }
        if (mc.player.isInWater()) {
            keys.jump = player.y < node.getY() + 0.9;
        }
        if (stuck >= 2) {
            // Blocked for a while: step back and strafe instead of pushing the wall.
            keys.forward = false;
            keys.back = true;
            keys.left = stuck % 4 >= 2;
            keys.right = !keys.left;
            keys.jump = true;
        } else if (mc.player.horizontalCollision && mc.player.onGround()) {
            keys.jump = true;
        }
        apply(mc, keys);

        every20:
        if (++checkTicks >= 20) {
            checkTicks = 0;
            if (lastDistance - dist < 0.15) {
                stuck++;
                if (stuck >= 2) {
                    jumpCooldown = 6;
                }
                if (stuck >= 4 && repaths < 6) {
                    repaths++;
                    path = null;
                    stuck = 0;
                    plan(mc);
                }
            } else {
                stuck = 0;
            }
            lastDistance = dist;
        }
        if (path == null) {
            // No path: walk straight at the goal as a fallback.
            return horizontal <= range + 0.5;
        }
        return false;
    }

    private void plan(Minecraft mc) {
        if (mc.player == null || mc.level == null) {
            return;
        }
        BlockPos start = mc.player.blockPosition();
        List<BlockPos> found = Pathfinder.find(mc.level, start, goal, 9000);
        if (found.isEmpty()) {
            double d = Math.sqrt(mc.player.distanceToSqr(goal.getX() + 0.5, goal.getY() + 0.5, goal.getZ() + 0.5));
            if (d < 64.0) {
                path = List.of(goal);
                index = 0;
                return;
            }
            path = null;
            actions.releaseAll();
            return;
        }
        path = found;
        index = 0;
    }

    private void apply(Minecraft mc, KeyState keys) {
        set(mc, mc.options.keyUp, keys.forward);
        set(mc, mc.options.keyDown, keys.back);
        set(mc, mc.options.keyLeft, keys.left);
        set(mc, mc.options.keyRight, keys.right);
        set(mc, mc.options.keySprint, keys.sprint);
        set(mc, mc.options.keyJump, keys.jump);
    }

    private static void set(Minecraft mc, net.minecraft.client.KeyMapping key, boolean down) {
        key.setDown(down);
    }

    public void stop(Minecraft mc) {
        actions.releaseAll();
        path = null;
        goal = null;
    }

    public BlockPos goal() {
        return goal;
    }

    public int waypoints() {
        return path == null ? 0 : path.size();
    }

    public int index() {
        return index;
    }

    private static final class KeyState {
        boolean forward;
        boolean back;
        boolean left;
        boolean right;
        boolean jump;
        boolean sprint;
    }
}
