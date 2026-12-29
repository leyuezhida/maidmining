package com.leyue.maidmining.gametest;

import com.leyue.maidmining.MaidMiningMod;
import com.github.tartaricacid.touhoulittlemaid.entity.passive.EntityMaid;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import net.minecraft.world.item.enchantment.Enchantment;


import com.leyue.maidmining.task.MiningTask;
import com.leyue.maidmining.act.DigExecutor;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import com.github.tartaricacid.touhoulittlemaid.entity.ai.brain.MaidSchedule;
import net.minecraft.world.InteractionHand;
import com.leyue.maidmining.inv.MaidInventory;

/** 仅布置场景并观察实体。由游戏调度大脑、导航、重力和挖掘。 */
@GameTestHolder(MaidMiningMod.MOD_ID)
@PrefixGameTestTemplate(false)
public class MiningLiveTests {
    private static void arena(GameTestHelper h) {
        for (int x = 0; x <= 10; x++) for (int z = 0; z <= 8; z++) {
            h.setBlock(x, 2, z, Blocks.STONE);
            if (x == 0 || z == 0 || x == 10 || z == 8) {
                for (int y = 3; y <= 6; y++) h.setBlock(x, y, z, Blocks.OBSIDIAN);
            }
        }
    }

    private static EntityMaid miner(GameTestHelper h, int x, int z, Item filter) {
        EntityMaid maid = EnchantmentGameTests.spawnMaid(h, x, 3, z);
        maid.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_PICKAXE));
        maid.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(filter));
        maid.setSchedule(MaidSchedule.ALL);
        maid.setTask(new MiningTask());
        return maid;
    }

    // TLM 的可写背包包含双手，掉落物会叠进副手。扣除初始过滤物。
    private static int collected(EntityMaid maid, Item item) {
        var hand = maid.getOffhandItem();
        return MaidInventory.countItem(maid, item) + (hand.is(item) ? hand.getCount() : 0) - 1;
    }

    private static boolean air(GameTestHelper h, int x, int y, int z) {
        return h.getLevel().getBlockState(h.absolutePos(new BlockPos(x, y, z))).isAir();
    }

    @GameTest(template = "minearena", batch = "live", timeoutTicks = 650)
    public static void liveDetour(GameTestHelper h) {
        arena(h);
        for (int z = 2; z <= 6; z++) {
            h.setBlock(4, 2, z, Blocks.AIR);
            h.setBlock(4, 1, z, Blocks.AIR);
            h.setBlock(4, 0, z, Blocks.LAVA);
        }
        h.setBlock(6, 3, 4, Blocks.BEDROCK);
        h.setBlock(8, 3, 4, Blocks.DIAMOND_ORE);
        h.setBlock(8, 3, 5, Blocks.DEEPSLATE_DIAMOND_ORE);
        var maid = miner(h, 2, 4, Items.DIAMOND);
        BlockPos origin = h.absolutePos(new BlockPos(2, 3, 4));
        for (int i = 1; i <= 600; i++) {
            int t = i;
            h.runAtTickTime(i, () -> {
                h.assertTrue(maid.isAlive() && !maid.isInLava() && maid.getY() >= origin.getY() - 0.1,
                        "fell during detour " + maid.position());
                if (t % 50 == 0) MaidMiningMod.LOGGER.info("LIVE detour t={} relative={} diamonds={}",
                        t, maid.blockPosition().subtract(origin), collected(maid, Items.DIAMOND));
                if (air(h, 8, 3, 4) && air(h, 8, 3, 5)) {
                    h.assertTrue(collected(maid, Items.DIAMOND) == 2, "diamond count");
                    MaidMiningMod.LOGGER.info("LIVE detour mined both t={} relative={}", t, maid.blockPosition().subtract(origin));
                    maid.discard();
                    h.succeed();
                }
                if (t == 600) h.fail("detour timed out " + maid.position());
            });
        }
    }

    @GameTest(template = "minearena", batch = "live", timeoutTicks = 650)
    public static void liveCooperation(GameTestHelper h) {
        arena(h);
        for (int z = 2; z <= 6; z++) h.setBlock(7, 3, z, Blocks.COAL_ORE);
        var a = miner(h, 2, 3, Items.COAL);
        var b = miner(h, 2, 5, Items.COAL);
        for (int i = 5; i <= 600; i += 5) {
            int t = i;
            h.runAtTickTime(i, () -> {
                int ca = collected(a, Items.COAL), cb = collected(b, Items.COAL);
                if (t % 50 == 0) MaidMiningMod.LOGGER.info("LIVE team t={} coal={}+{} pos={} {}", t, ca, cb, a.blockPosition(), b.blockPosition());
                boolean done = true;
                for (int z = 2; z <= 6; z++) done &= air(h, 7, 3, z);
                if (done) {
                    h.assertTrue(ca > 0 && cb > 0 && ca + cb == 5, "expected 5 coal split across miners: " + ca + "+" + cb);
                    MaidMiningMod.LOGGER.info("LIVE team done t={} coal={}+{}", t, ca, cb);
                    a.discard();
                    b.discard();
                    h.succeed();
                }
                if (t == 600) h.fail("team timed out");
            });
        }
    }

    @GameTest(template = "minearena", batch = "live", timeoutTicks = 650)
    public static void liveSafety(GameTestHelper h) {
        arena(h);
        h.setBlock(5, 1, 4, Blocks.LAVA);
        h.setBlock(5, 2, 4, Blocks.EMERALD_ORE);
        var maid = miner(h, 5, 4, Items.EMERALD);
        BlockPos floor = h.absolutePos(new BlockPos(5, 2, 4));
        for (int i = 1; i <= 600; i++) {
            int t = i;
            h.runAtTickTime(i, () -> {
                h.assertTrue(maid.isAlive() && h.getLevel().getBlockState(floor).is(Blocks.EMERALD_ORE), "unsafe mining");
                if (t == 100) {
                    h.setBlock(1, 3, 1, Blocks.LAVA);
                    BlockPos p = h.absolutePos(new BlockPos(1, 3, 1));
                    maid.setPos(p.getX()+0.5, p.getY(), p.getZ()+0.5);
                }
                if (t == 300) maid.setPos(maid.getX(), h.getLevel().getMinBuildHeight()-2, maid.getZ());
                if (t == 110 || t == 310 || t == 600) {
                    MaidMiningMod.LOGGER.info("LIVE safety t={} health={} pos={} ticks={}", t, maid.getHealth(), maid.blockPosition(), maid.tickCount);
                    h.assertTrue(!maid.isInLava() && maid.getY() >= floor.getY()+1 && maid.tickCount >= t-2, "rescue failed " + t);
                }
                if (t == 600) h.succeed();
            });
        }
    }

    @GameTest(template = "minearena", batch = "live", timeoutTicks = 220)
    public static void liveShaftEdge(GameTestHelper h) {
        arena(h);
        var maid = miner(h, 5, 4, Items.RAW_IRON);
        BlockPos feet = maid.blockPosition();
        h.setBlock(5, 0, 4, Blocks.STONE);
        h.setBlock(5, 1, 4, Blocks.IRON_ORE);
        h.setBlock(5, 2, 4, Blocks.AIR);
        maid.setPos(feet.getX() + 0.08, feet.getY(), feet.getZ() + 0.5);
        h.succeedWhen(() -> {
            h.assertTrue(maid.getY() < feet.getY() && air(h, 5, 1, 4), "must descend and mine the shaft");
            h.assertTrue(maid.isAlive(), "must survive descent");
        });
    }

    @GameTest(template = "minearena", batch = "live")
    public static void fullBackpackKeepsFilterEmpty(GameTestHelper h) {
        arena(h);
        var maid = miner(h, 5, 4, Items.AIR);
        var inv = maid.getAvailableBackpackInv();
        for (int slot = 0; slot < inv.getSlots(); slot++) {
            inv.insertItem(slot, new ItemStack(Items.STONE, 64), false);
        }
        var rest = MaidInventory.insert(maid, new ItemStack(Items.TUFF, 5));
        h.assertTrue(rest.getCount() == 5 && maid.getOffhandItem().isEmpty(), "满包不能把掉落物变成筛选器");
        var item = new net.minecraft.world.entity.item.ItemEntity(h.getLevel(), maid.getX(), maid.getY(), maid.getZ(), rest);
        item.setNoPickUpDelay();
        h.getLevel().addFreshEntity(item);
        h.assertTrue(!maid.pickupItem(item, false) && maid.getOffhandItem().isEmpty()
                && item.getItem().getCount() == 5, "自动拾取不得写入副手或丢失物品");
        h.succeed();
    }

    @GameTest(template = "minearena", batch = "live", timeoutTicks = 160)
    public static void liveBurial(GameTestHelper h) {
        arena(h);
        var maid = miner(h, 2, 4, Items.EMERALD);
        BlockPos start = maid.blockPosition();
        h.runAtTickTime(20, () -> {
            h.setBlock(2, 6, 4, Blocks.GRAVEL);
            h.setBlock(2, 5, 4, Blocks.STONE);
            h.assertTrue(!com.leyue.maidmining.act.MiningSafety.safeDig(h.getLevel(), maid, start.above(2)),
                    "do not undermine overhead gravel");
            h.setBlock(2, 5, 4, Blocks.AIR);
            h.setBlock(2, 4, 4, Blocks.GRAVEL);
            h.setBlock(2, 3, 4, Blocks.GRAVEL);
        });
        h.runAtTickTime(100, () -> {
            h.assertTrue(maid.isAlive() && !maid.isInWall() && !maid.blockPosition().equals(start),
                    "buried miner must escape");
            h.succeed();
        });
    }

    @GameTest(template = "minearena", batch = "live", timeoutTicks = 350)
    public static void liveUpstairs(GameTestHelper h) {
        arena(h);
        for (int x = 4; x <= 8; x++) {
            h.setBlock(x, 3, 4, Blocks.STONE);
            if (x >= 6) h.setBlock(x, 4, 4, Blocks.STONE);
        }
        h.setBlock(8, 5, 4, Blocks.GOLD_ORE);
        var maid = miner(h, 3, 4, Items.RAW_GOLD);
        maid.getMaidInv().setStackInSlot(0, new ItemStack(Items.COBBLESTONE, 16));
        h.succeedWhen(() -> h.assertTrue(air(h, 8, 5, 4) && collected(maid, Items.RAW_GOLD) == 1,
                "climb steps without repeated jumping"));
    }

    @GameTest(template = "minearena", batch = "live", timeoutTicks = 190)
    public static void liveFlowingLava(GameTestHelper h) {
        arena(h);
        var maid = miner(h, 4, 4, Items.AMETHYST_BLOCK);
        float health = maid.getHealth();
        h.runAtTickTime(15, () -> h.setBlock(6, 3, 4, Blocks.LAVA));
        h.runAtTickTime(150, () -> {
            h.assertTrue(maid.isAlive() && !maid.isInLava() && maid.getHealth() >= health,
                    "move away from advancing lava before contact");
            h.succeed();
        });
    }

    @GameTest(template = "minearena", batch = "live")
    public static void rubbleConservation(GameTestHelper h) {
        var maid = EnchantmentGameTests.spawnMaid(h, 2, 3, 4);
        var level = h.getLevel();
        BlockPos p = h.absolutePos(new BlockPos(4, 3, 4));
        ItemEntity unrelated = new ItemEntity(level, p.getX()+0.5, p.getY()+0.5, p.getZ()+0.5,
                new ItemStack(Items.COBBLED_DEEPSLATE, 7));
        level.addFreshEntity(unrelated);
        for (int i = 0; i < 65; i++) {
            DigExecutor.dropOverflow(level, maid, p.offset(i % 3, 0, 0), new ItemStack(Items.COBBLED_DEEPSLATE));
        }
        var piles = level.getEntitiesOfClass(ItemEntity.class, new AABB(p).inflate(3),
                e -> e.isAlive() && e.getItem().is(Items.COBBLED_DEEPSLATE));
        h.assertTrue(unrelated.getItem().getCount() == 7 && unrelated.isAlive(), "unrelated drop changed");
        h.assertTrue(piles.size() == 3 && piles.stream().mapToInt(e -> e.getItem().getCount()).sum() == 72
                && piles.stream().allMatch(e -> e.getItem().getCount() <= 64), "must conserve 65 + 7 items");
        h.succeed();
    }
}
