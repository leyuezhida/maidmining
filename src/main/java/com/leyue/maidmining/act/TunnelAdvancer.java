package com.leyue.maidmining.act;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.leyue.maidmining.mining.MiningValidator;
import com.leyue.maidmining.cfg.MiningConfig;
import com.leyue.maidmining.mining.BreakResult;
import com.leyue.maidmining.session.MiningBlackboard;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;

/** 每次只执行一步。直路不可用时在已加载范围内进行有界广度优先搜索。 */
public final class TunnelAdvancer {
    private TunnelAdvancer() {}

    private static final Direction[] SIDES = {
            Direction.NORTH, Direction.SOUTH,
            Direction.EAST, Direction.WEST
    };

    public static BlockPos detour(BlockPos start,
                                  Predicate<BlockPos> open,
                                  Predicate<BlockPos> goal) {
        var path = new ArrayDeque<BlockPos>();
        plan(start, open, goal, path);
        return path.peekFirst();
    }

    private static void plan(BlockPos start, Predicate<BlockPos> open, Predicate<BlockPos> goal,
                             java.util.Deque<BlockPos> path) {
        record Node(BlockPos pos, Node parent, int depth) {}
        var queue = new ArrayDeque<Node>();
        var seen = new HashSet<BlockPos>();
        queue.add(new Node(start, null, 0));
        seen.add(start);
        while (!queue.isEmpty()) {
            Node node = queue.remove();
            if (node.depth() >= 6) continue;
            for (var side : SIDES) {
                BlockPos p = node.pos().relative(side);
                if (!seen.add(p) || !open.test(p)) continue;
                Node child = new Node(p, node, node.depth() + 1);
                if (goal.test(p)) {
                    for (Node step = child; step.parent() != null; step = step.parent()) {
                        path.addFirst(step.pos());
                    }
                    return;
                }
                queue.add(child);
            }
        }
    }

    private static boolean corridor(ServerLevel level, EntityMaid maid, MiningBlackboard board,
                                    BlockPos p, int height) {
        if (board.wallBlocks().contains(p) || !MiningSafety.floor(level, p.below())
                || (MiningConfig.respectRestriction() && maid.hasRestriction() && !maid.isWithinRestriction(p))) {
            return false;
        }
        for (int i = 0; i < height; i++) {
            BlockPos q = p.above(i);
            if (!MiningSafety.sealed(level, q)) return false;
            if (!VerticalMover.isPassable(level, q)
                    && MiningValidator.classifyDig(level, q, maid.getMainHandItem())
                        != BreakResult.SUCCESS) return false;
        }
        return true;
    }

    private static boolean canDescend(ServerLevel level, BlockPos feet) {
        return MiningSafety.floor(level, feet.below(2)) && MiningSafety.sealed(level, feet.below())
                && !level.getBlockState(feet.below()).is(Blocks.BEDROCK);
    }

    public static boolean advance(ServerLevel level, EntityMaid maid, MiningBlackboard board,
                                  StepOutcome outcome) {
        if (!maid.onGround() && !maid.isInWater()) return false;
        BlockPos target = board.target(), feet = maid.blockPosition();
        int x = target.getX() - feet.getX(), z = target.getZ() - feet.getZ();
        int dx = Math.abs(x) >= Math.abs(z) ? Integer.signum(x) : 0;
        int dz = dx == 0 ? Integer.signum(z) : 0;
        int dy = target.getY() - feet.getY();
        int height = VerticalMover.requiredHeight(maid);
        BlockPos straight = feet.offset(dx, 0, dz);
        if (dy >= 2 && !board.wallBlocks().contains(straight)
                && MiningSafety.loaded(level, straight)
                && (!MiningConfig.respectRestriction() || !maid.hasRestriction() || maid.isWithinRestriction(straight))) {
            if (outcome.stepUp(level, maid, feet, dx, dz, height)) {
                board.resetStuck();
                return false;
            }
            if (board.bumpStuck() <= Math.min(height + 1, MiningConfig.maxStuckCount())) return false;
            board.recordWall(straight);
            board.resetStuck();
        }
        boolean down = dy <= -2;
        if (down && canDescend(level, feet) && !board.wallBlocks().contains(feet.below())) {
            // 跨格站立时，挖掉正下方的支撑后仍可能被邻格托住。
            // 只在原格和下一格都有完整净空且落差为一格时向格心靠拢。
            if (level.getBlockState(feet.below()).isAir()) {
                if (VerticalMover.canStandAt(level, maid, feet.below())
                        && VerticalMover.bodyFits(level, maid, feet)) {
                    board.pendingStep(null);
                    maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                    maid.getNavigation().stop();
                    maid.setDeltaMovement(0, 0, 0);
                    maid.setPos(feet.getX() + 0.5, maid.getY(), feet.getZ() + 0.5);
                    return false;
                }
                board.recordWall(feet.below());
            } else {
                BreakResult result = DigExecutor.dig(level, maid, feet.below());
                if (result == BreakResult.SUCCESS) {
                    board.pendingStep(null);
                    maid.getNavigation().stop();
                    maid.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
                    return false;
                }
                if (result == BreakResult.TEMPORARY) return outcome.temporaryFailure();
                board.recordWall(feet.below());
            }
        }

        Predicate<BlockPos> open = p -> corridor(level, maid, board, p, height);
        // 保存整条绕行路径，避免刚侧移一步就被贪心方向拉回原点。
        // 实体可能被推离路线，且前方方块可能变化，因此每步重新校验。
        var route = board.detour();
        if (feet.equals(route.peekFirst())) route.removeFirst();
        if (!route.isEmpty() && (feet.distSqr(route.peekFirst()) != 1
                || feet.getY() != route.peekFirst().getY() || !open.test(route.peekFirst()))) {
            route.clear();
        }
        if (route.isEmpty()) {
            if (!straight.equals(feet) && open.test(straight)) {
                route.add(straight);
            } else {
                plan(feet, open, p -> down
                        ? canDescend(level, p) && !board.wallBlocks().contains(p.below())
                        : p.distSqr(target) < feet.distSqr(target), route);
            }
        }
        BlockPos next = route.peekFirst();
        if (next == null) {
            outcome.abandon("no safe local route from " + feet + " walls=" + board.wallBlocks().size());
            return true;
        }
        for (int i = 0; i < height; i++) {
            BlockPos need = next.above(i);
            if (VerticalMover.isPassable(level, need)) continue;
            BreakResult result = DigExecutor.dig(level, maid, need);
            if (result == BreakResult.TEMPORARY) return outcome.temporaryFailure();
            if (result != BreakResult.SUCCESS) {
                board.recordWall(next);
                outcome.wall(need, result);
            }
            return false;
        }
        if (!VerticalMover.canStandAt(level, maid, next)) {
            board.recordWall(next);
            return false;
        }
        board.pendingStep(next);
        BehaviorUtils.setWalkAndLookTargetMemories(maid, next, MiningConfig.moveSpeed(), 0);
        return false;
    }

    public interface StepOutcome {
        /** 上行一格。返回 false 表示这一步暂时做不到。 */
        boolean stepUp(ServerLevel level, EntityMaid maid, BlockPos feet, int dx, int dz, int height);

        /** 记录一块"永远挖不动"的方块。 */
        void wall(BlockPos pos, BreakResult result);

        /** 暂时性破坏失败计数。返回 true 表示已放弃目标。 */
        boolean temporaryFailure();

        /** 放弃当前目标并记录原因。 */
        void abandon(String reason);
    }
}
