package com.leyue.maidmining.mining;

import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import com.leyue.maidmining.cfg.MiningConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 目标搜索器：以女仆为中心，在配置半径内寻找最近的、可挖的目标方块（包括埋在地下的）。
 * <p>
 * 「目标」的判定在 {@link MiningValidator#isTarget}，由 {@code targets.*} 配置决定；
 * 默认仍是矿石，与 1.0.2 等价。
 * <p>
 * 与露天搜索不同，这里不做"可达性"过滤 —— 找到的矿即使被岩石埋住，
 * 也会交给隧道挖掘行为去挖开一条巷道抵达。
 * <p>
 * <b>1.02 的三处性能修正</b>（OPTIMIZATION.md MM-101 / MM-102 / MM-105）：
 * <ol>
 *   <li><b>绝不触碰未加载的区块</b>（最重要）。{@code level.getBlockState} 在未加载区块上会
 *       <b>同步加载甚至生成</b>区块：{@code getBlockState → getChunk(x,z,FULL) → requireChunk=true
 *       → ServerChunkCache.addTicket + managedBlock 阻塞等待主线程}。
 *       在低 {@code simulation-distance} 服务器上，旧实现每轮扫描都可能强制生成数十个区块。
 *       现在只用 {@code getChunkNow(x,z)}（已核实：不加载、不生成，拿不到就返回 null）；</li>
 *   <li><b>段级剪枝</b>：先用 {@code LevelChunkSection.hasOnlyAir()} 跳过整段空气，
 *       再用 {@code maybeHas} 走调色板预过滤（{@code false} ⇒ 该段确定没有匹配）。
 *       旧实现是逐 y 逐方块读，搜索区 52 层里绝大多数段全是石头，等于白读；</li>
 *   <li><b>热路径零分配</b>：复用 {@link BlockPos.MutableBlockPos}，
 *       旧实现一轮 ≈ 9,409 列 × 52 层 = <b>48.9 万次 {@code new BlockPos}</b>。</li>
 * </ol>
 * 另加<b>空扫指数退避</b>：扫不到东西时冷却逐次翻倍到上限，
 * 而不是每 5.7 秒空转一轮近 50 万次方块查询。
 */
public class MiningTunnelFinder {

    // MM-104：仅共享最近一种半径的只读偏移表。每个女仆独立推进游标。
    private record Offset(int dx, int dz) {
        int distanceSquared() {
            return dx * dx + dz * dz;
        }
    }

    private record SearchOrder(int radius, List<Offset> offsets) {}
    private static SearchOrder sharedOrder;
    private SearchOrder order;
    /** 当前扫描到的偏移下标。 */
    private int cursor;
    /** 冷却倒计时。 */
    private int cooldown;
    /** 连续空扫次数，驱动指数退避。 */
    private int emptyPasses;
    /** 因未加载而跳过的段数（MM-805 计数器；>0 说明前置检查确实在起作用）。 */
    private int skippedUnloadedSegments;
    /** 最近一次见到的配置代数；变化时说明玩家改过工具/目标，需要重头扫。 */
    private int seenConfigGeneration = -1;

    /** 复用的可变坐标：避免每格分配新 BlockPos。 */
    private final BlockPos.MutableBlockPos cursorPos = new BlockPos.MutableBlockPos();
    public MiningTunnelFinder() {
        rebuildOffsetsIfNeeded();
    }

    /** 重新开始一轮搜索（冷却清零；退避次数保留 —— 那是"这片区域确实没矿"的证据）。 */
    public void reset() {
        cursor = 0;
        cooldown = 0;
    }

    /**
     * 每 tick 调用一次。找到最近的目标方块返回其坐标，否则返回空。
     * <p>
     * {@code exclude} 为要跳过的位置（挖不到的目标）。
     * <p>
     * 方法名在 1.1.0 从 {@code findNearestOre} 改为 {@code findNearestTarget}：
     * 目标不再限于矿石（见 {@code targets.mode}），叫 ore 会误导。
     */
    public Optional<BlockPos> findNearestTarget(ServerLevel level, EntityMaid maid, ItemStack tool,
                                                ItemStack offhand, Set<BlockPos> exclude) {
        // 玩家刚改过配置（工具/目标名单）：之前的扫描结果不再作数。
        // 必须把游标打回起点并清掉退避，否则近处那一列在改动前已被扫过，
        // 要等一整轮扫描（半径 48 时约 73 秒）加最长 30 秒退避才会回头看它。
        int generation = MiningConfig.configGeneration();
        if (generation != this.seenConfigGeneration) {
            this.seenConfigGeneration = generation;
            this.cursor = 0;
            this.cooldown = 0;
            this.emptyPasses = 0;
        }

        if (cooldown > 0) {
            cooldown--;
            return Optional.empty();
        }
        // 配置可能被改，半径变了要重建偏移表
        rebuildOffsetsIfNeeded();

        int baseX = maid.getBlockX();
        int baseY = maid.getBlockY();
        int baseZ = maid.getBlockZ();
        int yTop = Math.min(baseY + MiningConfig.searchHeightUp(), level.getMaxBuildHeight() - 1);
        int yBottom = Math.max(baseY - MiningConfig.searchHeightDown(), level.getMinBuildHeight() + 1);
        if (yTop < yBottom) {
            return Optional.empty();
        }

        var targets = MiningConfig.currentTargetRules();
        var tools = MiningConfig.currentToolRules();
        boolean restricted = MiningConfig.respectRestriction() && maid.hasRestriction();
        List<Offset> offsets = order.offsets();
        int budget = MiningConfig.columnsPerTick();
        for (int i = 0; i < budget; i++) {
            if (cursor >= offsets.size()) {
                // 整轮扫完：进入冷却，等待下一轮
                cursor = 0;
                startCooldown();
                return Optional.empty();
            }
            Offset off = offsets.get(cursor++);
            int x = baseX + off.dx();
            int z = baseZ + off.dz();

            // 只找在女仆活动范围内的目标（居家模式下不超出家门范围）
            if (restricted) {
                cursorPos.set(x, baseY, z);
                if (!maid.isWithinRestriction(cursorPos)) {
                    continue;
                }
            }

            // getChunkNow 不加载、不生成：拿不到就是没加载，直接跳过，绝不触碰它
            LevelChunk chunk = level.getChunkSource().getChunkNow(x >> 4, z >> 4);
            if (chunk == null) {
                skippedUnloadedSegments++;
                continue;
            }
            BlockPos found = searchColumn(level, chunk, x, z, yTop, yBottom, exclude, tool, offhand, targets, tools);
            if (found != null) {
                emptyPasses = 0;
                return Optional.of(found);
            }
        }
        return Optional.empty();
    }

    /**
     * 在一列里自上而下找矿。
     * <p>
     * 段级剪枝：先按 16 高的段跳过 {@code hasOnlyAir()} 的整段，
     * 再用 {@code maybeHas} 走调色板预过滤 —— 两者都能把「读 16 次方块状态」压成「读 1 次计数」。
     */
    private BlockPos searchColumn(ServerLevel level, LevelChunk chunk, int x, int z,
                                  int yTop, int yBottom, Set<BlockPos> exclude,
                                  ItemStack tool, ItemStack offhand,
                                  MiningConfig.TargetRules targets, MiningConfig.ToolRules tools) {
        LevelChunkSection[] sections = chunk.getSections();
        // 1.18+ 的世界最低点是 y=-64，段落下标必须减去 minSection，不能直接用 y>>4：
        // 否则地下（y<0）会算出负数下标，循环一次都不执行 —— 表现就是"整轮扫描什么都没找到"，
        // 而实际上目标就在她旁边（1.1.0 实测：女仆在 y=-60，旁边就有可挖目标）。
        int minSectionCoord = level.getMinSection();
        int minIndex = Math.max(0, sectionIndexFor(yBottom, minSectionCoord));
        int maxIndex = Math.min(sections.length - 1, sectionIndexFor(yTop, minSectionCoord));

        for (int index = maxIndex; index >= minIndex; index--) {
            LevelChunkSection section = sections[index];
            if (section == null || section.hasOnlyAir()) {
                continue;
            }
            // maybeHas 走调色板：false ⇒ 该段确定没有匹配方块（true 只是"可能有"）
            if (!section.maybeHas(state -> MiningValidator.isTarget(state, targets))) {
                continue;
            }
            int sectionCoord = index + minSectionCoord;
            int segTop = Math.min(yTop, (sectionCoord << 4) + 15);
            int segBottom = Math.max(yBottom, sectionCoord << 4);
            for (int y = segTop; y >= segBottom; y--) {
                // 段内使用局部坐标，负坐标同样取低 4 位。仅在命中时构造世界坐标。
                var state = section.getBlockState(x & 15, y & 15, z & 15);
                if (!MiningValidator.isTarget(state, targets)) {
                    continue;
                }
                cursorPos.set(x, y, z);
                if (!exclude.contains(cursorPos) && MiningValidator.canMineTarget(state, tool, offhand, targets, tools)) {
                    return cursorPos.immutable();
                }
            }
        }
        return null;
    }

    /**
     * 方块 Y → 区块段数组下标。
     * <p>
     * {@code LevelChunk#getSections()} 的 0 号元素对应 {@code minBuildHeight} 所在段
     * （1.20.1 主世界是 -64 ⇒ 段坐标 -4），所以必须减去 {@code minSection}。
     * 直接用 {@code y >> 4} 是 1.16 及以前的写法，在 1.18+ 会整体偏移 4 段，
     * 地下还会变成负数下标。
     *
     * @param blockY          方块 Y
     * @param minSectionCoord 世界最低段坐标（{@code level.getMinSection()}）
     */
    public static int sectionIndexFor(int blockY, int minSectionCoord) {
        return (blockY >> 4) - minSectionCoord;
    }

    /** 冷却策略：连续空扫时指数退避（MM-105），上限由配置决定。 */
    private void startCooldown() {
        emptyPasses = Math.min(emptyPasses + 1, 16);
        int base = MiningConfig.scanCooldownTicks();
        int ceiling = MiningConfig.emptyBackoffMaxTicks();
        int scaled = base << (emptyPasses - 1);
        // 左移溢出时 scaled 会变成负数或 0，这时直接用上限
        cooldown = (scaled <= 0 || scaled > ceiling) ? ceiling : scaled;
    }

    /** 因未加载而跳过的段数（MM-805 计数器；>0 说明前置检查确实在起作用）。 */
    public int skippedUnloadedSegments() {
        return skippedUnloadedSegments;
    }

    /** 连续空扫轮数（诊断用：长期居高不下说明该换搜索半径或等玩家挖矿脉了）。 */
    public int emptyPasses() {
        return emptyPasses;
    }

    /** 搜索半径可能在配置里被改过，偏移表需要重建。 */
    private void rebuildOffsetsIfNeeded() {
        int radius = MiningConfig.searchRadiusBlocks();
        if (order == null || order.radius() != radius) {
            order = orderFor(radius);
            cursor = 0;
        }
    }

    private static synchronized SearchOrder orderFor(int radius) {
        if (sharedOrder != null && sharedOrder.radius() == radius) {
            return sharedOrder;
        }
        int width = 2 * radius + 1;
        List<Offset> offsets = new ArrayList<>(width * width);
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                offsets.add(new Offset(dx, dz));
            }
        }
        offsets.sort(Comparator.comparingInt(Offset::distanceSquared));
        sharedOrder = new SearchOrder(radius, List.copyOf(offsets));
        return sharedOrder;
    }
}
