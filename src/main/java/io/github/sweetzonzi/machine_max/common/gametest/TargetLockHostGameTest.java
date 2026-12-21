package io.github.sweetzonzi.machine_max.common.gametest;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractViewpointSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.BasicSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ITargetLockHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.TargetLock;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.BasicSubsystemDynamicAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.SeatSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.ViewpointTargeting;
import io.github.sweetzonzi.machine_max.common.mech.target.EntityTarget;
import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.common.mech.target.TargetIdentity;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.jetbrains.annotations.Nullable;

/**
 * 在未装车的独立部件上验证宿主接入。探针直接继承基础子系统，使用操作者眼位，
 * 不装座椅、不发送视点输入，也不在内容包子系统类型表中登记。
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class TargetLockHostGameTest {
    private TargetLockHostGameTest() {
    }

    /**
     * 主线程选取不含座椅的普通部件，只构造子零件和子系统。
     *
     * @param helper 当前测试关卡
     * @return 未进入物理世界的完整部件，调用者负责释放构造资源
     */
    static RegularPart createPart(GameTestHelper helper) {
        for (var type : PartDefinitions.regular(false).values()) {
            for (var variant : type.variants.entrySet()) {
                if (variant.getValue().subParts.values().stream().flatMap(sub -> sub.getSubsystems().values().stream())
                        .noneMatch(SeatSubsystemAttr.class::isInstance)) {
                    return PartFactory.createRegular(type, variant.getKey(), helper.getLevel());
                }
            }
        }
        throw new IllegalStateException("测试需要一个无座椅的普通部件");
    }

    /**
     * 主线程为测试探针临时提供已登记的基础子系统型号，构造结束即释放临时条目。
     *
     * @return 已完成静态型号解析的安装属性
     */
    static BasicSubsystemDynamicAttr probeAttr() {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "gametest_lock_host");
        var definition = BasicSubsystemStaticAttr.CODEC.codec().parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow();
        if (MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.putIfAbsent(id, definition) != null) {
            throw new IllegalStateException("测试型号名冲突 " + id);
        }
        try {
            return new BasicSubsystemDynamicAttr(id);
        } finally {
            MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(id, definition);
        }
    }

    /**
     * 主线程按子零件声明顺序安装只有虚拟来源的宿主，供持锁和网络寻址测试共用。
     *
     * @param part 测试子零件
     * @param name 部件内唯一的宿主名
     * @param operator 当前操作者
     * @return 可按安装序号定位的探针
     */
    static ProbeHost install(SubPart part, String name, Player operator) {
        ProbeHost host = new ProbeHost(part, name, operator);
        part.installSubsystem(name, host);
        return host;
    }

    /** 由玩家直接控制的虚拟观察者，身份变化通过宿主回调记录。 */
    static final class ProbeHost extends BasicSubsystem implements ITargetLockHost {
        private final TargetLock lock = new TargetLock(this);
        private ViewpointTargeting targeting = new ViewpointTargeting(40f, 15f, 25f, 1f, 1f);
        @Nullable private Player operator;
        @Nullable private Entity companion;
        @Nullable private TargetIdentity published;
        private int publications;

        /**
         * 主线程组装基础子系统并绑定初始操作者。
         *
         * @param part 安装探针的独立子零件
         * @param name 部件内唯一的宿主名
         * @param operator 提供射线上下文与眼位的玩家
         */
        private ProbeHost(SubPart part, String name, Player operator) {
            super(part, name, probeAttr());
            this.operator = operator;
        }

        /** 主线程在子系统处理耐久和工作状态后校验锁定。 */
        @Override
        public void onTick() {
            super.onTick();
            lock.tick();
        }

        @Override
        public TargetLock targetLock() {
            return lock;
        }

        @Override
        public boolean canHoldTargetLock() {
            return operator != null && isActive() && !getSubPart().isRemoved;
        }

        @Override
        public boolean isControlledBy(Player player) {
            return operator == player && canHoldTargetLock();
        }

        @Override
        public @Nullable Entity targetSensorObserver() {
            return operator;
        }

        @Override
        public boolean isOwnTarget(Target target) {
            return target instanceof EntityTarget entity && (entity.entity() == operator || entity.entity() == companion);
        }

        @Override
        public ViewpointTargeting currentTargeting() {
            return targeting;
        }

        @Override
        public @Nullable AbstractViewpointSubsystem currentEntityViewpoint() {
            return null;
        }

        @Override
        public @Nullable Vec3 targetLockAnchor() {
            return operator == null ? null : operator.getEyePosition();
        }

        @Override
        public boolean isTargetLockOwnerValid(@Nullable AbstractViewpointSubsystem owner) {
            return owner == null && targeting.canLock();
        }

        @Override
        public void onTargetLockChanged(@Nullable TargetIdentity identity) {
            published = identity;
            publications++;
        }
    }

    /**
     * 服务端主线程用同一目标检查两个宿主的观测隔离、预览与保持。
     * 显式调用本地观测入口以验证客户端读数，服务端的锁定请求独立复核候选。
     *
     * @param helper 当前测试关卡及断言入口
     */
    @GameTest(template = "part_foundation", batch = "mmTargetLock", timeoutTicks = 100)
    public static void independentHostPublishesContactsAndTracksWorldPoint(GameTestHelper helper) {
        RegularPart part = createPart(helper);
        Mob cow = EntityType.COW.create(helper.getLevel());
        try {
            if (cow == null) throw new AssertionError("测试目标创建失败");
            Player player = helper.makeMockPlayer(GameType.SURVIVAL);
            Vec3 position = Vec3.atCenterOf(helper.absolutePos(new BlockPos(4, 20, 4)));
            player.moveTo(position.x, position.y, position.z, 0, 0);
            Vec3 eye = player.getEyePosition();
            cow.moveTo(eye.x + 6, eye.y, eye.z, 0, 0);
            helper.assertTrue(helper.getLevel().addFreshEntity(cow), "测试目标应进入世界");
            Target target = EntityTarget.of(cow);
            TargetIdentity identity = TargetIdentity.of(target);
            Vec3 direction = target.point(1).subtract(eye);

            ProbeHost host = install(part.rootSubPart, "probe_lock", player);
            ProbeHost other = install(part.rootSubPart, "probe_other", player);
            TargetLock lock = host.targetLock();
            lock.updateContacts(eye, direction);
            helper.assertTrue(lock.hasCurrentContacts() && lock.getContacts().contains(target)
                            && lock.getLockCandidates().contains(target) && lock.isIdentified(target)
                            && lock.getNextCandidate() == target && !lock.isOutOfLockRange(target),
                    "虚拟来源应能发现、识别和预览准星上的有效候选");
            other.targeting = new ViewpointTargeting(40f, 1f, 2f, 1f, 1f);
            other.lock.updateContacts(eye, direction);
            helper.assertTrue(other.lock.getNextCandidate() == target && other.lock.isOutOfLockRange(target)
                            && !other.lock.isIdentified(target) && !other.lock.getLockCandidates().contains(target)
                            && lock.isIdentified(target) && !lock.isOutOfLockRange(target),
                    "同一目标在两个宿主上的识别和锁定距离判定应独立，超距预览不能跳过首选");
            other.companion = cow;
            other.targeting = host.targeting;
            helper.assertTrue(!other.lock.hasCurrentContacts(), "观察能力改变后不能消费先前的预览");
            other.lock.updateContacts(eye, direction);
            other.lock.lockTarget(identity);
            helper.assertTrue(!other.lock.getContacts().contains(target) && other.lock.target() == null,
                    "宿主声明的己方目标在本地发现和服务端复核中都应排除");

            lock.invalidateContacts();
            helper.assertTrue(!lock.hasCurrentContacts() && lock.getContacts().isEmpty()
                            && lock.getLockCandidates().isEmpty() && !lock.isIdentified(target)
                            && lock.getNextCandidate() == null,
                    "撤销观测后不能读取失效候选或识别结果");
            lock.lockTarget(identity);
            helper.assertTrue(lock.target() == target && lock.getOwner() == null
                            && identity.equals(host.published) && host.publications == 1,
                    "即使本地观测已清空，服务端也应独立获取目标并发布一次身份");
            double hold = lock.getHoldRange();
            Vec3 initial = lock.point(1);
            helper.assertTrue(target.point(1).equals(initial), "获取成功即可采样目标的世界点");
            cow.setPos(cow.getX(), cow.getY(), cow.getZ() + 2);
            host.onTick();
            helper.assertTrue(!target.point(1).equals(initial) && target.point(1).equals(lock.point(1))
                            && target.point(0.5f).equals(lock.point(0.5f))
                            && hold > 0 && lock.getHoldRange() == hold && host.publications == 1,
                    "无视点输入时也按采样时刻跟踪世界点，保持半径不变且不重发身份");
            host.operator = null;
            host.onTick();
            helper.assertTrue(lock.target() == null && lock.point(1) == null && lock.getHoldRange() == 0
                            && host.published == null && host.publications == 2,
                    "交出控制权应清空目标、世界点和保持半径，并通知宿主");
            lock.clear();
            helper.assertTrue(host.publications == 2, "重复清锁不重复发布空身份");
        } finally {
            if (cow != null) cow.discard();
            part.discardUnattached();
        }
        helper.succeed();
    }
}
