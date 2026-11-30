package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SubModule;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.WarheadSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.Map;

/**
 * 弹头子系统里<b>人工看不出来</b>的两条契约。
 *
 * <p>实机已经确认过"落地会炸""碾压会炸"，那两档是手感问题，归实机标定，本用例不重复。
 * 这里只固定玩家从画面上读不出来的部分：</p>
 *
 * <ol>
 *   <li>一次撞击只执行一次效果，并且<b>起爆即消耗</b>——弹头耐久与宿主零件耐久在同一个
 *       tick 内归零。爆炸本身玩家看得见，但"这次爆炸是效果还是自毁链路结算出来的"
 *       以及两者的耐久读数都看不见。</li>
 *   <li>消耗过的弹头<b>永不恢复</b>：修到满耐久、存档往返之后仍然不炸。
 *       {@link WarheadSubsystem#shouldRecover()} 返回 {@code false} 是唯一让这条成立的地方，
 *       把它改回默认行为不会让任何一局游戏立刻出问题，只会让"捡回来的旧地雷"重新可炸。</li>
 * </ol>
 *
 * <p>探针直接用 builtin 的 {@code machine_max:impact_test_warhead}，不注册测试专用型号：
 * 碰撞箱要先在 {@code SubPart.collisionShape} 里才有物理接触，用例内手工构造的
 * {@code HitBox} 不进形状，物理那一档只能落在真实零件上。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class WarheadImpactGameTest {
    private static final String BATCH = "mmWarhead";

    /** 弹头自毁后还要走倒计时与销毁链路，物理那一档给足 tick。 */
    private static final int IMPACT_TIMEOUT_TICKS = 400;

    private static final ResourceLocation IMPACT_PIECE = ResourceLocation.parse("machine_max:impact_test_warhead");

    /** 单个 {@code variants} 配置的解码键，见 {@code AbstractPartType#VARIANT_MAP_CODEC}。 */
    private static final String VARIANT = "default";

    /** 用例构造的撞击速度（m/s），远高于样件的 {@code min_impact_speed}。 */
    private static final float IMPACT_SPEED = 10f;

    private WarheadImpactGameTest() {
    }

    /**
     * 建一个碰炸测试件。它只有一个子零件，子系统在构造期就装好，因此不必先入世。
     *
     * @param level 用例所在的服务端 Level
     * @return 已建好子零件与 warhead 子系统的部件
     */
    private static RegularPart createPiece(Level level) {
        RegularPartType type = PartDefinitions.regular(false).get(IMPACT_PIECE);
        if (type == null) {
            throw new IllegalStateException("内容包缺少 " + IMPACT_PIECE + "，本用例需要它作为物理探针");
        }
        return PartFactory.createRegular(type, VARIANT, level);
    }

    /**
     * 取部件上的弹头子系统。
     *
     * @param part 探针部件
     * @return 唯一的 warhead 子系统实例
     */
    private static WarheadSubsystem warhead(RegularPart part) {
        for (SubPart subPart : part.subParts.values()) {
            for (AbstractSubsystem subsystem : subPart.ownSubsystems()) {
                if (subsystem instanceof WarheadSubsystem found) return found;
            }
        }
        throw new IllegalStateException("探针部件没有 warhead 子系统");
    }

    /** 以 10 m/s 撞地面：起爆一次，弹头与宿主零件在同一 tick 内归零。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = IMPACT_TIMEOUT_TICKS)
    public static void impactConsumesWarheadOnce(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level);
        WarheadSubsystem warhead = warhead(part);
        // 模板地板顶面就在 local y=5 附近；贴着它生成会让半个方块埋进地里，
        // 求解器的挤出速度会立刻越过撞击门，起爆点于是跑到用例开始观察之前
        BlockPos start = helper.absolutePos(new BlockPos(2, 8, 2));
        part.setTransform(new Transform().setTranslation(
                new Vector3f(start.getX() + .5f, start.getY(), start.getZ() + .5f)));
        VehicleCore vehicle = new VehicleCore(level, part);
        ObjectManager.addVehicle(vehicle);
        ExplosionManager manager = ExplosionManager.get(level);
        helper.runAtTickTime(IMPACT_TIMEOUT_TICKS, () -> {
            if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
        });

        helper.startSequence()
                // 部件入世由主线程任务排进来，等到刚体真的在物理世界里再给速度
                .thenWaitUntil(() -> helper.assertTrue(part.rootSubPart.body.isInWorld(),
                        "部件应已进入物理世界；当前 " + diagnostics(part, warhead)))
                // 高度不可靠（模板地板的位置由结构决定），直接用速度构造一次撞击：
                // 相对速度是碰撞回调唯一读的量，10 m/s 稳过 4 m/s 的撞击门
                .thenExecute(() -> part.rootSubPart.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    part.rootSubPart.body.setLinearVelocity(new Vector3f(0f, -IMPACT_SPEED, 0f));
                    part.rootSubPart.body.activate(true);
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(!manager.activeInstances().isEmpty(),
                        "以 " + IMPACT_SPEED + " m/s 撞地面必须起爆；当前 " + diagnostics(part, warhead)))
                .thenExecute(() -> {
                    helper.assertTrue(manager.activeInstances().size() == 1,
                            "一次撞击只执行一次效果，实际 " + manager.activeInstances().size() + " 次");
                    helper.assertTrue(warhead.getDurability() == 0f,
                            "起爆即消耗：弹头耐久应归零，实际 " + warhead.getDurability());
                    helper.assertTrue(part.rootSubPart.getDurability() == 0f,
                            "起爆同时自毁宿主零件，实际 " + part.rootSubPart.getDurability());
                })
                .thenWaitUntil(() -> helper.assertTrue(warhead.isDestroyed(),
                        "耐久归零的下一 tick 应进入摧毁状态"))
                .thenExecute(() -> {
                    helper.assertTrue(module(warhead, WarheadSubsystem.FUZE_MODULE).isDestroyed()
                                    && module(warhead, WarheadSubsystem.CHARGE_MODULE).isDestroyed(),
                            "引信与装药两个模块都应归零并摧毁");
                    if (!vehicle.isRemoved) ObjectManager.removeVehicle(vehicle);
                })
                .thenSucceed();
    }

    /** 消耗过的弹头修到满耐久、存档往返之后仍然不炸。 */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void consumedWarheadNeverRecovers(GameTestHelper helper) {
        Level level = helper.getLevel();
        RegularPart part = createPiece(level);
        RegularPart reloadTarget = null;
        try {
            WarheadSubsystem warhead = warhead(part);
            warhead.setDurability(0f);
            warhead.onTick();
            helper.assertTrue(warhead.isDestroyed(), "耐久归零后应进入摧毁状态");

            // 存档往返：模块化子系统的摧毁状态只由模块推导，存档里没有整机标志可读
            CompoundTag saved = warhead.saveData(new CompoundTag());
            reloadTarget = createPiece(level);
            WarheadSubsystem reloaded = warhead(reloadTarget);
            reloaded.loadData(saved);
            helper.assertTrue(reloaded.getDurability() == 0f,
                    "存档往返后弹头耐久应仍是 0，实际 " + reloaded.getDurability());
            helper.assertTrue(reloaded.isDestroyed(), "存档往返后应仍是已消耗状态");
            helper.assertTrue(module(reloaded, WarheadSubsystem.FUZE_MODULE).isDestroyed()
                            && module(reloaded, WarheadSubsystem.CHARGE_MODULE).isDestroyed(),
                    "存档往返后两个模块都应仍是摧毁状态");

            // 修到满：模块都能补回来，但弹头是消耗品，不该跟着恢复
            warhead.setDurability(warhead.getMaxDurability());
            helper.assertTrue(module(warhead, WarheadSubsystem.FUZE_MODULE).getDurability() > 0f,
                    "修理应把模块耐久补回来，否则这条用例测不到 shouldRecover");
            warhead.onTick();
            helper.assertTrue(warhead.isDestroyed(),
                    "修理只恢复零件与其它子系统，弹头本身不应恢复");
            helper.succeed();
        } finally {
            part.discardUnattached();
            if (reloadTarget != null) reloadTarget.discardUnattached();
        }
    }

    /**
     * 取一个模块。
     *
     * @param warhead 弹头子系统
     * @param name    模块名
     * @return 该模块实例，非空；子系统没有声明该模块时抛出异常（用例的夹具错误，不是被测行为）
     */
    private static SubModule module(WarheadSubsystem warhead, String name) {
        SubModule module = warhead.getModule(name);
        if (module == null) throw new IllegalStateException("弹头缺少模块 '" + name + "'");
        return module;
    }

    /**
     * 起爆没有发生时打印的现场：位置、速度、耐久与命中箱活性。
     *
     * <p>撞击用例失败只有两种形状——零件根本没进物理世界，或者进了但速度没到门槛、
     * 引信框已被 {@code condition} 关掉。这几组读数足以区分。</p>
     *
     * @param part    探针部件
     * @param warhead 弹头子系统
     * @return 一行可读的现场描述
     */
    private static String diagnostics(RegularPart part, WarheadSubsystem warhead) {
        SubPart host = part.rootSubPart;
        return "pos=" + host.getPresentationPosition()
                + " vel=" + host.getLinearVelocity()
                + " durability=" + warhead.getDurability()
                + " activeBoxes=" + host.hitBoxes.entrySet().stream()
                .filter(entry -> entry.getValue().isActive())
                .map(Map.Entry::getKey)
                .toList();
    }
}
