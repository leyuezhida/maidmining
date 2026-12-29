package com.leyue.maidmining.act;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;

/** 挖掘、走位和救援使用相同的地形边界。 */
public final class MiningSafety {
    private MiningSafety() {}

    public static boolean loaded(ServerLevel level, BlockPos p) {
        return !level.isOutsideBuildHeight(p) && level.getWorldBorder().isWithinBounds(p)
                && level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) != null;
    }

    public static boolean stable(ServerLevel level, BlockPos p, BlockState s) {
        return !(s.getBlock() instanceof FallingBlock) && !s.is(Blocks.MAGMA_BLOCK)
                && !s.is(Blocks.CAMPFIRE) && !s.is(Blocks.SOUL_CAMPFIRE)
                && s.getFluidState().isEmpty() && s.isFaceSturdy(level, p, Direction.UP);
    }

    public static boolean floor(ServerLevel level, BlockPos p) {
        // 天然沙砾层可站立，但只在确认整列有支撑时使用。垫脚建材仍禁止重力方块。
        for (int depth = 0; depth <= 8 && loaded(level, p); depth++, p = p.below()) {
            BlockState s = level.getBlockState(p);
            if (!(s.getBlock() instanceof FallingBlock)) return stable(level, p, s);
            if (!s.getFluidState().isEmpty() || !s.isCollisionShapeFullBlock(level, p)) return false;
        }
        return false;
    }

    // 岩浆可以从上方或侧面灌入。下方的岩浆由落脚检查处理。
    public static boolean sealed(ServerLevel level, BlockPos p) {
        if (!loaded(level, p) || level.getFluidState(p).is(FluidTags.LAVA)) return false;
        for (Direction d : Direction.values()) {
            if (d == Direction.DOWN) continue;
            BlockPos q = p.relative(d);
            if (!loaded(level, q) || level.getFluidState(q).is(FluidTags.LAVA)) return false;
        }
        return true;
    }

    public static boolean safeDig(ServerLevel level, EntityMaid maid, BlockPos p) {
        if (!sealed(level, p)) return false;
        // 不要抽走头顶沙砾柱的支撑，也不能让它落进同伴所处的竖井。
        if (level.getBlockState(p.above()).getBlock() instanceof FallingBlock
                && !level.getEntitiesOfClass(EntityMaid.class,
                        new AABB(p).expandTowards(0, -4, 0)).isEmpty()) return false;
        // 不揭开低于脚面的岩浆池。
        if (p.getY() < maid.getBlockY() && level.getFluidState(p.below()).is(FluidTags.LAVA)) return false;
        AABB support = new AABB(p).move(0, 1, 0);
        if (!level.getEntitiesOfClass(EntityMaid.class, support, other -> other != maid).isEmpty()) return false;
        // 包围盒跨格时同样保护脚下。只允许下落一格，禁止挖穿洞顶。
        return !support.intersects(maid.getBoundingBox()) || floor(level, p.below());
    }
}
