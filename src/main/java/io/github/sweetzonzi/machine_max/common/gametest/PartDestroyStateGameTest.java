package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.netty.buffer.Unpooled;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Comparator;
import java.util.List;

/**
 * 部件级摧毁状态与重力的服务端验证；刚体保持在物理世界之外。
 *
 * <p>倒计时是部件状态：子零件只携带网络镜像，因此这里同时校验「只有一个权威值」「子零件不自毁」
 * 「剩余时间进存档」与「三种状态下每个子零件的重力」。这些用例不需要客户端即可复现残骸悬空的缺陷。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class PartDestroyStateGameTest {
    private static final String BATCH = "mmPartDestroyState";
    private static final float EPSILON = 1e-3f;

    private PartDestroyStateGameTest() {
    }

    private record Selection(RegularPartType type, String variant) {
    }

    /** 挑选一个具有多个子零件的普通部件，使「部分子零件死亡」可表达。 */
    /**
     * 挑选一个具有多个子零件的普通部件，使「部分子零件死亡」可表达。
     *
     * <p>候选按注册名与变体名排序后取第一个：定义表是哈希映射，遍历顺序随机，
     * 不排序会让用例在不同启动间校验到不同部件，断言随之抖动。</p>
     */
    private static Selection multiSubPart(GameTestHelper helper) {
        return PartDefinitions.regular(false).values().stream()
                .flatMap(type -> type.variants.entrySet().stream()
                        .filter(entry -> entry.getValue().subParts.size() > 1)
                        .map(entry -> new Selection(type, entry.getKey())))
                .sorted(Comparator.comparing((Selection selection) -> selection.type().getRegistryKey().toString())
                        .thenComparing(Selection::variant))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("需要具有多个子零件的普通部件定义"));
    }

    /** 按配置推导的倒计时初值，与实现口径一致。 */
    private static int initialDestroyTicks(RegularPart part) {
        int ticksByDurability = Math.round(part.getTotalMaxDurability()
                * MMServerConfig.getSubPartDestroyTicksPerDurability());
        return Math.max(ticksByDurability, MMServerConfig.getSubPartDestroyMinTicks());
    }

    private static void assertGravity(GameTestHelper helper, RegularPart part, float scale, String message) {
        float expectedY = SparkLevel.getPhysicsLevel(part.level).getWorld().getGravity(null).y * scale;
        for (SubPart subPart : part.subParts.values()) {
            float actualY = subPart.body.getGravity(null).y;
            helper.assertTrue(Math.abs(actualY - expectedY) <= 1e-2f,
                    message + "：期望 y=" + expectedY + "，实际 " + part.name + "/" + subPart.name + " y=" + actualY);
        }
    }

    /** 损坏配置：把存档里会影响摧毁/重力的字段改成指定值。 */
    private static RegularPartData variant(RegularPartData base, float progress, boolean assembling,
                                           boolean destroyed, int destroyTime, float durabilityRatio) {
        return new RegularPartData(base.registryKey, base.name, base.uuid, base.variant,
                progress, durabilityRatio, base.materialAssemblingProgress,
                assembling, destroyed, destroyTime, base.textureName, base.subParts, base.staleness);
    }

    /** 部件级摧毁倒计时契约：单子零件不触发、全毁启动并同步镜像、追加伤害受下限钳制、归零不自毁。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 200)
    public static void destroyCountdownAndMirrorContract(GameTestHelper helper) {
        Selection selected = multiSubPart(helper);
        RegularPart part = PartFactory.createRegular(selected.type(), selected.variant(), helper.getLevel());
        try {
            // 1. 单个子零件摧毁不构成部件摧毁
            SubPart first = part.subParts.values().stream()
                    .filter(child -> child != part.rootSubPart)
                    .findFirst().orElseThrow();
            first.setDestroyed();
            helper.assertTrue(first.isDestroyed() && !part.allSubPartsDestroyed() && !part.isDestroyed(),
                    "单个子零件摧毁不构成部件摧毁");
            part.tickDestroyState();
            helper.assertTrue(!part.isDestroyed() && part.getDestroyTime() == 0
                            && part.subParts.values().stream().noneMatch(SubPart::isRemoved),
                    "部件未全毁时 tick 不得启动倒计时或移除子零件");

            // 2. 全部子零件摧毁启动倒计时，镜像与权威值逐 tick 同步
            int expected = initialDestroyTicks(part);
            part.subParts.values().forEach(SubPart::setDestroyed);
            helper.assertTrue(part.isDestroyed() && part.getDestroyTime() == expected,
                    "最后一个子零件摧毁时应立即写入初值 " + expected + "，实际 " + part.getDestroyTime());
            for (int tick = 1; tick <= 3; tick++) {
                part.tickDestroyState();
                int authoritative = part.getDestroyTime();
                helper.assertTrue(authoritative == expected - tick, "每 tick 减一，实际 " + authoritative);
                List<Integer> mirrored = part.subParts.values().stream().map(SubPart::getDestroyTime).toList();
                helper.assertTrue(mirrored.stream().allMatch(value -> value == authoritative),
                        "子零件镜像应等于 " + authoritative + "，实际 " + mirrored);
            }

            // 3. 追加伤害推进倒计时且保留下限
            int beforeAdvance = part.getDestroyTime();
            int floor = MMServerConfig.getSubPartDestroyAdvanceFloorTicks();
            helper.assertTrue(beforeAdvance > floor + 50, "初值应足够大以验证推进，实际 " + beforeAdvance);
            part.advanceDestroyTimer(50);
            helper.assertTrue(part.getDestroyTime() == beforeAdvance - 50
                            && part.subParts.values().stream().allMatch(c -> c.getDestroyTime() == part.getDestroyTime()),
                    "追加伤害应推进 50 tick 并同步镜像");
            part.advanceDestroyTimer(1_000_000);
            helper.assertTrue(part.getDestroyTime() == floor, "倒计时应保留下限 " + floor);
            part.advanceDestroyTimer(50);
            helper.assertTrue(part.getDestroyTime() == floor, "已在下限时追加伤害不应改变倒计时");

            // 4. 倒计时归零不会让子零件自毁，仅 part.destroy() 移除
            for (int tick = 0; tick < floor + 5; tick++) part.tickDestroyState();
            helper.assertTrue(part.getDestroyTime() == 0
                            && part.subParts.values().stream().noneMatch(SubPart::isRemoved),
                    "归零后子零件仍须等待部件整体移除");
            part.destroy();
            helper.assertTrue(part.subParts.values().stream().allMatch(SubPart::isRemoved), "部件移除才销毁子零件");
            helper.succeed();
        } finally {
            part.discardUnattached();
        }
    }

    /** 摧毁状态往返持久化、完整/骨架恢复模式与三种状态下子零件重力。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void destroyStatePersistenceRestoreAndGravity(GameTestHelper helper) {
        Selection selected = multiSubPart(helper);
        RegularPart source = PartFactory.createRegular(selected.type(), selected.variant(), helper.getLevel());
        RegularPart full = null;
        RegularPart skeleton = null;
        RegularPart damaged = null;
        RegularPart wreck = null;
        RegularPart skeletonGravity = null;
        try {
            RegularPartData pristine = source.save();

            // 1. JSON 与网络线格式往返
            source.subParts.values().forEach(SubPart::setDestroyed);
            source.tickDestroyState();
            RegularPartData saved = source.save();
            helper.assertTrue(saved.destroyed && saved.destroyTime == source.getDestroyTime(),
                    "存档应记录摧毁标记与剩余 tick");
            var json = RegularPartData.CODEC.encodeStart(JsonOps.INSTANCE, saved).getOrThrow();
            RegularPartData fromJson = RegularPartData.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
            helper.assertTrue(fromJson.destroyed && fromJson.destroyTime == saved.destroyTime, "JSON 往返应保留摧毁状态");
            RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                    helper.getLevel().registryAccess());
            try {
                RegularPartData.STREAM_CODEC.encode(buffer, saved);
                RegularPartData fromBinary = RegularPartData.STREAM_CODEC.decode(buffer);
                helper.assertTrue(fromBinary.destroyed && fromBinary.destroyTime == saved.destroyTime
                        && !buffer.isReadable(), "线格式往返应完整保留摧毁状态");
            } finally {
                buffer.release();
            }

            // 2. FULL_STATE 延续并钳制倒计时，STRUCTURE_ONLY 清空摧毁状态
            int expected = Math.min(1000, initialDestroyTicks(source));
            RegularPartData wrecked = variant(saved, 0f, false, true, 1000, 0f);
            full = PartFactory.restoreRegular(wrecked, helper.getLevel(), PartRestoreMode.FULL_STATE);
            helper.assertTrue(full.isDestroyed() && full.getDestroyTime() == expected
                            && full.subParts.values().stream().allMatch(SubPart::isDestroyed)
                            && full.subParts.values().stream().allMatch(c -> c.getDestroyTime() == expected),
                    "完整恢复应还原摧毁标记、钳制倒计时并同步全部子零件镜像");
            skeleton = PartFactory.restoreRegular(wrecked, helper.getLevel(), PartRestoreMode.STRUCTURE_ONLY);
            helper.assertTrue(!skeleton.isDestroyed() && skeleton.getDestroyTime() == 0 && skeleton.assembling,
                    "骨架恢复应清空摧毁状态并进入组装形态");

            // 3. 受损、残骸、骨架三种状态的重力倍率
            damaged = PartFactory.restoreRegular(variant(pristine, 0.4f, false, false, 0, 0.4f),
                    helper.getLevel(), PartRestoreMode.FULL_STATE);
            assertGravity(helper, damaged, 1f, "受损未摧毁的部件使用世界重力");
            helper.assertTrue(!damaged.isDestroyed() && !damaged.assembling, "受损件既不处于组装形态也未摧毁");

            wreck = PartFactory.restoreRegular(variant(pristine, 0f, false, true, 500, 0f),
                    helper.getLevel(), PartRestoreMode.FULL_STATE);
            helper.assertTrue(wreck.isDestroyed(), "残骸应处于摧毁状态");
            assertGravity(helper, wreck, 1f, "已摧毁的部件使用世界重力");

            skeletonGravity = PartFactory.restoreRegular(variant(pristine, 0f, true, false, 0, 1f),
                    helper.getLevel(), PartRestoreMode.FULL_STATE);
            assertGravity(helper, skeletonGravity, 0.1f, "骨架使用 10% 世界重力");
            helper.succeed();
        } finally {
            source.discardUnattached();
            if (full != null) full.discardUnattached();
            if (skeleton != null) skeleton.discardUnattached();
            if (damaged != null) damaged.discardUnattached();
            if (wreck != null) wreck.discardUnattached();
            if (skeletonGravity != null) skeletonGravity.discardUnattached();
        }
    }
}
