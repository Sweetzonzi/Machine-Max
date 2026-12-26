package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import cn.solarmoon.spark_core.sound.ISoundSpreader;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.client.render.VehicleDustEffects;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import jme3utilities.math.MyQuaternion;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 地形接触的粒子与 FMOD 持续音效。
 *
 * <p>物理线程在 {@link #resetLatestStates()} 后收集接触，物理步完成时调用
 * {@link #publishLatestStates()} 发布快照。主线程 {@link #tick()} 只消费完成态，
 * 轮胎面和普通接触面分别维护声源。快照中的向量使用不可变的 {@link Vec3}，
 * 接触回调里的可变向量只在记录时读取。</p>
 *
 * <p>两类接触都使用 tire_noise；轮胎面以轮轴转速驱动 rpm，普通接触面的 rpm 为 0。
 * surface 按接触方块选择，contact 取滚动与滑动强度的较大值，轮胎材质纹理受独立上限约束。
 * 轮胎滑动另用 tire_screech。FMOD 不可用时静音。</p>
 *
 * <p>健康履带的轮面接触只向 {@link TrackLink} 上报，由履带维护自己的音效。
 * 断带或解散后，成员轮面由本类播放。</p>
 */
public class CollisionEffectManager {
    private static final ResourceLocation CONTACT_BANK = ResourceLocation.parse("machine_max:basic_vehicle_sounds");
    private static final String TIRE_NOISE = "event:/Default_Vehicles/Transmission/Tracks_and_Tires/tire_noise";
    private static final String TIRE_SCREECH = "event:/Default_Vehicles/Transmission/Tracks_and_Tires/tire_screech";

    /** 轮胎实际转速 1200 r/min 对应事件 rpm=100，超过此值钳位。 */
    private static final float FULL_WHEEL_RPM = 1200f;
    /** 速度均为 m/s：低于起声阈值静音，滚动与滑动强度分别归一化到 0～1。 */
    private static final float CONTACT_FLOOR = 0.5f;
    private static final float FULL_ROLL_SPEED = 20f;
    private static final float FULL_SLIP_SPEED = 8f;
    /** 轮胎材质纹理的 contact 上限；普通零件刮擦使用事件的完整强度范围。 */
    private static final float MAX_TIRE_CONTACT = 0.35f;
    /** 轮胎尖叫须有实际滑动，低速转向时的高滑移率不足以触发。 */
    private static final float SCREECH_FLOOR = 3f;
    /** 接触短暂中断保留两 tick；资源不可用时每秒至多尝试播放一次。 */
    private static final int QUIET_GRACE_TICKS = 2;
    private static final int RETRY_TICKS = 20;

    /**
     * 一个接触面的跨线程完成态，速度单位为 m/s，角速度单位为 rad/s。
     *
     * @param blockState        被接触的方块状态
     * @param contactVel        接触点相对对方的世界速度，包含轮面转动贡献
     * @param worldContactPoint 世界接触位置
     * @param sourceVelocity    零件平动速度，作为接触区域的多普勒速度
     * @param wheelAngularSpeed 轮轴角速度的绝对值；普通接触面为 0
     * @param wheelRadius       轮胎面半径；普通接触面为 0
     * @param slipSpeed         接触点相对速度在接触平面内的长度
     * @param slipRatio         轮胎纵向滑移率
     * @param impactSpeed       沿接触面法向的接近速度，米每秒，远离接触面时为零
     * @param terrainPos        地形的世界格坐标，移动结构等非地形接触为 null
     */
    public record CollisionSnapshot(
            BlockState blockState,
            Vec3 contactVel,
            Vec3 worldContactPoint,
            Vec3 sourceVelocity,
            float wheelAngularSpeed,
            float wheelRadius,
            float slipSpeed,
            float slipRatio,
            float impactSpeed,
            @Nullable BlockPos terrainPos
    ) {
        /**
         * 主线程或物理线程构造仅描述滑动与滚动的接触，法向撞击量默认为零。
         *
         * @param blockState 接触方块
         * @param contactVel 相对速度，米每秒
         * @param worldContactPoint 世界接触点，格
         * @param sourceVelocity 子零件平动速度，米每秒
         * @param wheelAngularSpeed 轮轴角速度绝对值，弧度每秒
         * @param wheelRadius 轮面半径，米，普通接触为零
         * @param slipSpeed 切向滑速，米每秒
         * @param slipRatio 纵向滑移率
         */
        public CollisionSnapshot(BlockState blockState, Vec3 contactVel, Vec3 worldContactPoint,
                                 Vec3 sourceVelocity, float wheelAngularSpeed, float wheelRadius,
                                 float slipSpeed, float slipRatio) {
            this(blockState, contactVel, worldContactPoint, sourceVelocity, wheelAngularSpeed, wheelRadius,
                    slipSpeed, slipRatio, 0, null);
        }

        /**
         * 主线程和物理线程比较滑动与撞击对地表的扰动。
         *
         * @return 切向滑速和法向撞速的较大值，米每秒
         */
        public float disturbance() {
            return Math.max(slipSpeed, impactSpeed);
        }

        /** 轮面绕轮轴旋转产生的线速度，普通接触面为 0。 */
        float rollingSpeed() {
            return wheelAngularSpeed * wheelRadius;
        }

        /** 实际转速按统一上限归一化至事件的 0～100。 */
        float rpm() {
            return Math.clamp(wheelAngularSpeed * (30f / (float) Math.PI) / FULL_WHEEL_RPM, 0f, 1f) * 100f;
        }

        /** 滚动与滑动共享材质纹理，取较大强度；轮胎面按独立上限钳位。 */
        float contact() {
            float roll = Math.clamp((rollingSpeed() - CONTACT_FLOOR) / (FULL_ROLL_SPEED - CONTACT_FLOOR), 0f, 1f);
            float slip = Math.clamp((slipSpeed - CONTACT_FLOOR) / (FULL_SLIP_SPEED - CONTACT_FLOOR), 0f, 1f);
            float strength = Math.max(roll, slip);
            return wheelRadius > 0f ? Math.min(strength, MAX_TIRE_CONTACT) : strength;
        }

        /** 尖叫强度由实际滑动速度归一化，低于阈值为 0。 */
        float screechAmount() {
            return Math.clamp((slipSpeed - SCREECH_FLOOR) / (FULL_SLIP_SPEED - SCREECH_FLOOR), 0f, 1f);
        }
    }

    private final SubPart subPart;
    private final ContactSound wheelSound = new ContactSound(TIRE_NOISE);
    private final ContactSound bodySound = new ContactSound(TIRE_NOISE);
    private final ContactSound slipSound = new ContactSound(TIRE_SCREECH);

    // 本步收集槽只由物理线程写；发布槽只在物理步完成时写，主线程不清空它们。
    private CollisionSnapshot wheelSnapshotThisStep;
    private CollisionSnapshot bodySnapshotThisStep;
    // 物理步快于客户端逻辑帧，短促撞击可能只持续一个物理步。声音继续使用各步末次接触。
    private int fallTicks;
    private volatile float recentFall;
    private CollisionSnapshot dustThisStep;
    private final AtomicReference<CollisionSnapshot> pendingDust = new AtomicReference<>();
    private volatile CollisionSnapshot latestWheelSnapshot;
    private volatile CollisionSnapshot latestBodySnapshot;
    private CollisionSnapshot consumedWheelSnapshot;
    private CollisionSnapshot consumedBodySnapshot;

    public CollisionEffectManager(SubPart subPart) {
        this.subPart = subPart;
    }

    /**
     * 物理线程开始收集本步接触。已发布且待消费的撞击跨物理步保留。
     */
    public void resetLatestStates() {
        wheelSnapshotThisStep = null;
        bodySnapshotThisStep = null;
        dustThisStep = null;
    }

    /**
     * 物理线程发布本步两类接触的完成态，空值表示本步没有这类接触。
     * 普通刮擦与各类撞击按客户端两帧之间最强的一次接触结算。
     */
    public void publishLatestStates() {
        latestWheelSnapshot = wheelSnapshotThisStep;
        latestBodySnapshot = bodySnapshotThisStep;
        if (dustThisStep != null) {
            pendingDust.accumulateAndGet(dustThisStep, CollisionEffectManager::strongerDisturbance);
        }
    }

    /**
     * 物理线程按接触速度选取撞击或拖行点，等速时取离当前时刻最近的接触。
     *
     * @param previous 当前待消费的接触，首次收集时为 null
     * @param next 完成态中的新接触
     * @return 两者中扰动速度较大的一项
     */
    static CollisionSnapshot strongerDisturbance(@Nullable CollisionSnapshot previous, CollisionSnapshot next) {
        return previous == null || next.disturbance() >= previous.disturbance() ? next : previous;
    }

    /**
     * 物理线程计算法向撞速。客户端可能先收到触地后的速度，再收到实际接触。
     * 仅当接触面向上且刚体明显减速时，用最近四个逻辑刻内的下落速度弥补这段时间差。
     *
     * @param normalSpeed 接触点有符号法向速度，米每秒，负值为接近
     * @param up 接触法线的竖直分量，范围 -1 到 1
     * @param verticalSpeed 当前刚体竖直速度，米每秒
     * @param recentFall 最近一次快速下落的速率，米每秒
     * @return 非负的撞击速度，米每秒
     */
    static float impactSpeed(float normalSpeed, float up, double verticalSpeed, float recentFall) {
        float approach = Math.max(0, -normalSpeed);
        if (up > 0.6f && recentFall >= 3 && recentFall + verticalSpeed >= 2.5) {
            return Math.max(approach, recentFall * up);
        }
        return approach;
    }

    /**
     * 物理线程：冻结一次接触，轮胎面和普通接触面各保留本步最后一次记录。
     * 轮轴沿零件局部 X 轴，与 {@link CollisionHandler} 的轮面摩擦计算口径一致。
     *
     * @param hitBoxIndex 接触子形状索引，供 SubPart 查询轮面与半径
     * @param blockState 接触方块
     * @param contactVel 接触点相对速度
     * @param normal 接触平面法线
     * @param worldContactPoint 世界接触点
     * @param slipRatio 轮胎滑移率
     */
    public void recordLatestEffect(int hitBoxIndex, BlockState blockState,
                                   Vector3f contactVel, Vector3f normal,
                                   Vector3f worldContactPoint, float slipRatio) {
        recordLatestEffect(hitBoxIndex, blockState, contactVel, normal, worldContactPoint, slipRatio, null);
    }

    /**
     * 物理线程在接触完成时冻结向量与地形格坐标。主线程据此读取当前可见的地表，
     * 避免异步物理快照与世界方块存在时间差时生成错误材质的粒子。
     *
     * @param hitBoxIndex 子形状索引
     * @param blockState 物理接触时的方块状态
     * @param contactVel 相对接触速度，米每秒
     * @param normal 地形指向刚体的单位法线
     * @param worldContactPoint 世界接触点，格
     * @param slipRatio 轮胎纵向滑移率
     * @param terrainPos 地形实际接触格，移动结构为 null
     */
    void recordLatestEffect(int hitBoxIndex, BlockState blockState, Vector3f contactVel, Vector3f normal,
                            Vector3f worldContactPoint, float slipRatio, @Nullable BlockPos terrainPos) {
        if (!subPart.getLevel().isClientSide()) return;
        boolean wheelSurface = subPart.isWheel(hitBoxIndex) && subPart.isWheelSurface(hitBoxIndex);
        float radius = wheelSurface ? subPart.getWheelRadius(hitBoxIndex) : 0f;
        float omega = 0f;
        if (wheelSurface) {
            Vector3f axis = new Vector3f();
            MyQuaternion.rotate(subPart.body.getPhysicsRotation(null), Vector3f.UNIT_X, axis);
            omega = Math.abs(subPart.body.getAngularVelocity(null).dot(axis));
        }
        float normalSpeed = contactVel.dot(normal);
        float slipSpeed = contactVel.subtract(normal.mult(normalSpeed)).length();
        Vec3 velocity = copy(contactVel);
        Vec3 point = copy(worldContactPoint);
        Vec3 sourceVelocity = copy(subPart.body.getLinearVelocity(null));
        // 接触来自 native 边界，非有限值不能进入粒子或原生音频参数。
        if (!finite(velocity) || !finite(point) || !finite(sourceVelocity)
                || !Float.isFinite(omega) || !Float.isFinite(radius) || !Float.isFinite(slipSpeed)) return;
        float impact = impactSpeed(normalSpeed, normal.y, sourceVelocity.y, recentFall);
        var snapshot = new CollisionSnapshot(blockState, velocity, point, sourceVelocity,
                omega, radius, slipSpeed, Float.isFinite(slipRatio) ? slipRatio : 0f, impact,
                terrainPos == null ? null : terrainPos.immutable());
        if (wheelSurface) wheelSnapshotThisStep = snapshot;
        else bodySnapshotThisStep = snapshot;
        if (impact >= 2 || (!wheelSurface && slipSpeed > 1)) {
            dustThisStep = strongerDisturbance(dustThisStep, snapshot);
        }
    }

    /**
     * 客户端主线程每轮只消费一次接触快照。轮面粒子按履带或车轮汇总，
     * 普通接触将最强扰动交给扬尘系统，各持续声源按子零件更新。
     */
    public void tick() {
        if (!subPart.getLevel().isClientSide()) return;
        CollisionSnapshot wheel = latestWheelSnapshot;
        CollisionSnapshot body = latestBodySnapshot;
        // 同一份物理完成态只消费一次，物理步暂停时由声源宽限计时释放循环音。
        CollisionSnapshot freshWheel = wheel == consumedWheelSnapshot ? null : wheel;
        CollisionSnapshot freshBody = body == consumedBodySnapshot ? null : body;
        consumedWheelSnapshot = wheel;
        consumedBodySnapshot = body;

        boolean tracked = isTrackOwned();
        var peak = pendingDust.get() == null ? null : pendingDust.getAndSet(null);
        float fall = subPart.isActive() ? Math.max(0f, -subPart.getLinearVelocity().y) : 0;
        // 快速着地可能恰好落在两份同步位姿之间。需要同时等到物理包围盒与接地状态就绪。
        boolean landed = peak != null && peak.impactSpeed() >= 2;
        if (!landed && recentFall >= 4 && fall < recentFall * 0.35f) {
            landed = VehicleDustEffects.reportLanding(subPart, tracked ? subPart.trackLink : null, recentFall);
        }
        if (!Float.isFinite(fall) || landed) {
            recentFall = 0;
            fallTicks = 0;
        } else if (fall >= 3) {
            recentFall = fall;
            fallTicks = 4;
        } else if (fallTicks > 0 && --fallTicks == 0) {
            recentFall = 0;
        }
        // 撞击可发生在轮胎、履带和其他表面。轮面在落地帧只提交一次。
        var rolling = freshWheel;
        if (peak != null) {
            if (peak.wheelRadius() > 0) rolling = peak;
            else VehicleDustEffects.reportBody(subPart, peak);
        }
        if (rolling != null) VehicleDustEffects.report(subPart, tracked ? subPart.trackLink : null, rolling);

        if (tracked) {
            if (freshWheel != null) {
                Vec3 velocity = freshWheel.sourceVelocity();
                subPart.trackLink.reportWheelContact((float) velocity.horizontalDistance(), toVector(freshWheel.worldContactPoint()));
            }
            wheelSound.stop();
            slipSound.stop();
        } else {
            wheelSound.tick(freshWheel);
            slipSound.tick(freshWheel);
        }
        bodySound.tick(freshBody);
    }

    /** 在位的履带的轮面音由 TrackLink 管理，普通刮擦由本管理器处理。 */
    private boolean isTrackOwned() {
        TrackLink track = subPart.trackLink;
        return track != null && !track.isDisposed() && track.isBuilt() && !track.isBroken();
    }

    /**
     * 客户端主线程在销毁或卸载区块时释放接触声源与积存的地表扰动。
     */
    public void stopAll() {
        if (!subPart.getLevel().isClientSide()) return;
        wheelSound.stop();
        bodySound.stop();
        slipSound.stop();
        consumedWheelSnapshot = latestWheelSnapshot;
        consumedBodySnapshot = latestBodySnapshot;
        pendingDust.set(null);
        recentFall = 0;
        fallTicks = 0;
    }

    /**
     * 将接触方块归入 Studio 的六种材质纹理，返回值可直接写入 surface。
     * 雪覆盖优先；泥浆按泥方块识别；木质按标签和斧采掘标签识别；
     * 土、草、沙、羊毛采用泥土纹理，石、金属及未知方块采用水泥纹理。
     */
    public static float getSurface(BlockState state) {
        if (state.is(BlockTags.SNOW) || state.hasProperty(BlockStateProperties.SNOWY)
                && state.getValue(BlockStateProperties.SNOWY)) return 0.4f;
        if (state.is(BlockTags.ICE)) return 1f;
        if (state.is(Blocks.MUD) || state.is(Blocks.MUDDY_MANGROVE_ROOTS)) return 0.6f;
        if (state.is(BlockTags.LOGS) || state.is(BlockTags.PLANKS) || state.is(BlockTags.MINEABLE_WITH_AXE)) return 0.8f;
        if (state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.WOOL)
                || state.is(BlockTags.MINEABLE_WITH_SHOVEL) || state.is(BlockTags.MINEABLE_WITH_HOE)) return 0.2f;
        return 0f;
    }

    /** 每个持续声源独立保存位置、速度和 UUID，播放首帧即可查询空间状态。 */
    private final class ContactSound implements ISoundSpreader {
        private final String event;
        private UUID voice;
        private UUID fadingVoice;
        private CollisionSnapshot snapshot;
        private int quietTicks;
        private int retryTicks;

        private ContactSound(String event) {
            this.event = event;
        }

        /** 主线程：持续接触更新同一实例，短暂中断保留实例，资源失效后限频重试。 */
        private void tick(@Nullable CollisionSnapshot contact) {
            if (retryTicks > 0) retryTicks--;
            boolean screech = event.equals(TIRE_SCREECH);
            float strength = contact == null ? 0f : screech ? contact.screechAmount() : contact.contact();
            if (contact != null) snapshot = contact;
            if (strength <= 0f) {
                if (++quietTicks > QUIET_GRACE_TICKS) fade();
                else if (voice != null) {
                    // 断触时立即压低参数；宽限只保留实例，防止接缝导致反复创建。
                    updateParameters(screech ? Map.of("amount", 0f) : Map.of("rpm", 0f, "contact", 0f));
                }
                return;
            }
            quietTicks = 0;
            Map<String, Float> parameters = screech ? Map.of("amount", strength)
                    : Map.of("rpm", contact.rpm(), "contact", strength, "surface", getSurface(contact.blockState()));
            if (voice == null) {
                if (retryTicks > 0) return;
                voice = tryPlayFmodSound(CONTACT_BANK, event, SoundSource.BLOCKS, parameters);
                if (voice == null) retryTicks = RETRY_TICKS;
            } else {
                updateParameters(parameters);
            }
        }

        /** 主线程：任一参数更新失败即释放失效实例，下一次播放按重试间隔进行。 */
        private void updateParameters(Map<String, Float> parameters) {
            for (var parameter : parameters.entrySet()) {
                if (!setFmodParameter(voice, parameter.getKey(), parameter.getValue())) {
                    stopFmodSound(voice);
                    voice = null;
                    retryTicks = RETRY_TICKS;
                    break;
                }
            }
        }

        /** 主线程：请求 Studio 停止过渡，播放器负责释放完成尾音的实例。 */
        private void fade() {
            if (voice != null) {
                if (fadingVoice != null) stopFmodSound(fadingVoice);
                if (fadeFmodSound(voice)) fadingVoice = voice;
                else stopFmodSound(voice);
                voice = null;
            }
        }

        /** 主线程：生命周期结束立即停止，避免离开区块后保留无限循环。 */
        private void stop() {
            if (voice != null) stopFmodSound(voice);
            if (fadingVoice != null) stopFmodSound(fadingVoice);
            voice = null;
            fadingVoice = null;
            quietTicks = 0;
            retryTicks = 0;
            // Studio 正在淡出的实例也会查询此声源，保留最后一次不可变空间状态。
        }

        @NotNull
        @Override
        public Level getLevel() {
            return subPart.getLevel();
        }

        /** 空间位置取最近接触点，音效启动前已由 tick 保存。 */
        @NotNull
        @Override
        public Vec3 getPosition(UUID uuid) {
            return snapshot.worldContactPoint();
        }

        /** 接触区域随零件平动，轮面自转只参与业务参数计算。 */
        @NotNull
        @Override
        public Vec3 getSpeed(UUID uuid) {
            return snapshot.sourceVelocity();
        }

        /**
         * 客户端在发射波面时读取会话音速。
         * @param uuid 声音实例标识
         * @return 声波传播速度，格每秒
         */
        @Override
        public float getSoundSpeed(UUID uuid) {
            return SimulationScale.current().soundSpeed();
        }

        /** 客户端实时听者判定与发动机、发射器共用同一规则。 */
        @Override
        public boolean shouldApplyInteriorEffect(@Nullable Entity listener, boolean firstPerson) {
            return AbstractSubsystem.isInteriorListener(listener, firstPerson);
        }
    }

    /** 在物理线程把可变的 native 接触向量冻结为不可变快照。 */
    private static Vec3 copy(Vector3f value) {
        return new Vec3(value.x, value.y, value.z);
    }

    /** 履带上报接口使用 jme 向量，转换时不暴露快照状态。 */
    private static Vector3f toVector(Vec3 value) {
        return new Vector3f((float) value.x, (float) value.y, (float) value.z);
    }

    /** native 接触边界的有限性校验。 */
    private static boolean finite(Vec3 value) {
        return Double.isFinite(value.x) && Double.isFinite(value.y) && Double.isFinite(value.z);
    }
}
