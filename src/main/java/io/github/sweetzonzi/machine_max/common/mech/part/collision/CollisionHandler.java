package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.physics.PhysicsHost;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.CollisionObjectEntity;
import cn.solarmoon.spark_core.physics.body.ManifoldPoint;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.terrain.PhysicsChunkSection;
import cn.solarmoon.spark_core.physics.terrain.SectionSnapshot;
import cn.solarmoon.spark_core.util.BlockCollisionUtil;
import cn.solarmoon.spark_core.util.PPhase;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.collision.*;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.compat.create.CreateCollisionResolver;
import io.github.sweetzonzi.machine_max.compat.create.CreateCompat;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.registry.MMTags;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import cn.solarmoon.spark_core.physics.terrain.climb.ClimbWall;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.util.MMMath;
import io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil.WheelContactMotion;
import io.github.sweetzonzi.machine_max.util.mechanic.KnockbackUtil;
import io.github.sweetzonzi.machine_max.util.mechanic.MassUtil;
import cn.solarmoon.spark_core.physics.terrain.climb.LocalHeightField;
import jme3utilities.math.MyQuaternion;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

import static io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil.calculateLateralSlipScale;
import static io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil.calculateSlipScale;
import static io.github.sweetzonzi.machine_max.util.mechanic.DynamicUtil.projectWheelContactMotion;

/**
 * 碰撞处理器
 * <p>管理 SubPart 的碰撞物理逻辑，包括预碰撞判定、摩擦系数计算、
 * 方块破坏、部件伤害、实体击退等。与 CollisionEffectManager 平级协作，
 * 碰撞物理计算完成后将效果数据通过 effectManager 记录，供主线程消费。</p>
 *
 * <p>线程模型：所有方法均在物理线程调用。</p>
 */
public class CollisionHandler {

    private final SubPart subPart;
    public final CollisionEffectManager effectManager;
    private final Map<Long, WheelFrictionSample> wheelFrictionTelemetry = new HashMap<>();
    private Map<HitBox, WheelGrip> grips;
    private boolean captureWheelFrictionTelemetry;

    /**
     * 单个轮胎接触点实际送入滑移曲线与摩擦椭圆的读数。
     *
     * @param slipAngleDeg 侧偏曲线收到的轮心有符号侧偏角（度）
     * @param slipRatio 纵滑曲线收到的非负滑移率
     * @param slipSpeedMps 接触点切平面内滑移速度的大小（m/s）
     * @param slipForwardMps 滑移速度沿轮胎前向基的投影（m/s）
     * @param slipSideMps 滑移速度沿轮胎侧向基的投影（m/s）
     * @param muLongitudinal 纵向曲线缩放后的摩擦项
     * @param muLateral 侧向曲线缩放后的摩擦项
     * @param muEffective 摩擦椭圆合成后的摩擦项
     * @param bodyFriction 刚体当前摩擦系数
     * @param blockFriction 接触地形提供的摩擦系数
     * @param wetFactor 湿滑状态对本接触摩擦的缩放值
     * @param centerForwardMps 轮心相对路面沿轮胎前向的分速（m/s）
     * @param rollingForwardMps 胎面转动对应的带符号纵向滚动速度（m/s）
     */
    public record WheelFrictionSample(float slipAngleDeg, float slipRatio, float slipSpeedMps,
                                      float slipForwardMps, float slipSideMps,
                                      float muLongitudinal, float muLateral, float muEffective,
                                      float bodyFriction, float blockFriction, float wetFactor,
                                      float centerForwardMps, float rollingForwardMps) { }

    /**
     * 地面撞击判据：接触法线的竖直分量不低于该值（约 18°）时，撞击接近速度改取**刚体原点**的
     * 竖直分速，而不是接触点速度。见 {@link CollisionImpactModel#verticalApproachSpeed}。
     *
     * <p>实测依据：地形 section 交界与合并盒棱边上的接触拿到的是棱边角平分线，倾斜 5.2°–9.6°，
     * 上面挂着的轮子刚体是平动的（竖直分速 0.00–0.02 m/s），但接触点速度的竖直分量有 1.5–2.5 m/s
     * ——全部由轮胎滚动 {@code ω × r} 贡献。按接触点速度判，这些点会被读成 2–3 m/s 的撞击；
     * 按刚体分速判则是 0。整车真落地的点刚体竖直分速在 4 m/s 以上，两种口径都给过门。
     * 等高接缝上的斜法线在进入本判据前归轴（见 {@link #resolveInternalEdge}），
     * 未被平滑面接管的真实棱边可能带有倾斜法线。</p>
     *
     * <p>改口径还不够：悬挂对轮子的下压加速度（K17 合计约 260 m/s²）在一个 10 ms 子步里就是 2.6 m/s，
     * 轮子丢掉一个子步支撑再回来时，刚体竖直分速本身就压着这个量级。所以轮胎材质的
     * {@code impact_min_speed} 取 5.0 m/s 以留出悬架瞬时下压余量。</p>
     *
     * <p>上限压到 18° 而不是 45°：30°–45° 的坡面按接触点速度判才对——车是斜着撞上去的，
     * 竖直分速本来就接近 0。</p>
     */
    private static final float GROUND_IMPACT_NORMAL_Y = 0.95f;

    /**
     * 承载面判据：地形指向零件的法线竖直分量不低于该值（约 45°）时，接触面能承担重量。
     * 见 {@link #isSupportingTerrainContact(Vector3f)}。
     */
    private static final float CLIMB_SUPPORT_NORMAL_Y = 0.7f;
    /** 轮面支撑进入与保持阈值，均取有符号的世界法线 Y 分量。 */
    private static final float WHEEL_SUPPORT_ENTER_Y = 0.25f;
    private static final float WHEEL_SUPPORT_EXIT_Y = 0.15f;
    /** 支撑接触允许的最大分离距离（米）。 */
    private static final float WHEEL_SUPPORT_DISTANCE = 0.01f;

    /**
     * 内部棱判据：地形给的法线水平倾斜不小于该值时才处理。
     * 更小的倾斜视为竖直法线，见 {@link #resolveInternalEdge}。
     */
    private static final float EDGE_DIAGONAL_MIN = 0.02f;

    /**
     * 内部棱判据的边界容差（米）：接触点离最近的方块边界超过它就判这个接触不落在接缝上。
     * 接缝上的接触点本来就落在边界上，台架实测偏 0–3 cm。
     */
    private static final float EDGE_BOUNDARY_TOLERANCE = 0.05f;

    /**
     * 内部棱判据的等高容差（米）：边界两侧柱顶高度差在这以内算同高。
     */
    private static final float EDGE_EQUAL_TOP_TOLERANCE = 1e-3f;
    /** 两侧地表高差至多一个方块像素时，轮面可沿高度场法线承载。单位为米。 */
    private static final float LOW_EDGE_HEIGHT = 1f / 16f;

    /**
     * 攀爬垫的固定侵入深度（米），也是可攀爬方块上任何一条接触的深度上限。
     *
     * <p>立面接触把法线换成竖直方向后，这个深度就是求解器每步要消掉的量，抬升速度约
     * {@code CLIMB_LIFT_PENETRATION × ERP / 子步时长}（ERP 0.2、子步 10 ms、垫高 0.049 m 时
     * 约 0.98 m/s）。承载接触与高度场接触的深度超过它时同样钳到它：轮子被台阶立面托进方块内部、
     * 或者压进台阶边那张平滑面时，报出的侵入是几何量（0.2 m 以上很常见），越过求解器分速度/
     * 位置修正的深度阈值后不再产生速度、只把位置每步挪 {@code ERP × 深度}，部件被弹射出去；
     * 钳到一个垫高以后，这条接触退化成和立面一样“每步抬一个垫”的速度约束，支撑与贴合都不受
     * 影响。</p>
     *
     * <p>取值不得大于 {@code splitImpulsePenetrationThreshold}：超过它时穿透修正改走位置修正、
     * 不再产生速度。本工程在世界初始化时把该阈值设为 0.05 m（见
     * {@code ObjectManager#loadVehicleData}），Bullet 默认 0.04 m。</p>
     *
     * <p>取常数而不沿用方块给出的侵入深度：后者随车速与接触角在一个数量级内浮动，抬升速度跟着抖；
     * 取小值而不取整段侧面侵入：一次消掉几十厘米会把部件弹飞。</p>
     */
    private static final float CLIMB_LIFT_PENETRATION = 0.049f;

    /**
     * 轮面接触交给攀爬辅助前允许的最大平滑面侵入量。
     * 单位为米；实际交接还要求法向速度足以满足高度场分离速度。
     */
    private static final float WHEEL_HANDOFF_DEPTH = 0.01f;

    /**
     * 抬升接触点从轮底（球心正下方一个半径）插值到 Bullet 报的真实接触点的比例。
     *
     * <p>0 表示冲量作用在轮底：球心与质心重合时竖直方向没有力臂，偏心轮保留实际偏心力矩；1 表示用
     * Bullet 报的侧面接触点：力臂等于半径，竖直冲量主要被自转吃掉，抬升趋近 0（实测侧面点时
     * 轮心几乎不动、自转恒定）。取中间值，轮子沿立面往上时保留一段力臂——轮子仍在立面上打滑、
     * 有拖拽阻力矩，但抬升不会被自转吃掉。</p>
     */
    private static final float CLIMB_LIFT_CONTACT_BLEND = 0.3f;

    //方向向量缓存，避免每 tick 分配
    private final Vector3f tmpFront = new Vector3f();
    private final Vec3d tmpGround = new Vec3d();
    private final Vector3f tmpSide = new Vector3f();
    private final Vector3f tmpTangent = new Vector3f();
    private final Quaternion tmpWheelRotation = new Quaternion();

    public CollisionHandler(SubPart subPart) {
        this.subPart = subPart;
        this.effectManager = new CollisionEffectManager(subPart);
    }

    /**
     * 物理线程：为当前物理步开启或关闭轮胎摩擦遥测，并清除上一物理步的接触样本。
     * 未录制时关闭采集，避免碰撞热路径创建遥测对象。
     *
     * @param enabled 本步是否正在录制逐轮遥测
     */
    public void beginWheelFrictionTelemetryStep(boolean enabled) {
        captureWheelFrictionTelemetry = enabled;
        wheelFrictionTelemetry.clear();
    }

    /**
     * 物理线程：读取指定接触点本步实际使用的轮胎摩擦输入与中间结果。
     *
     * @param manifoldPointId 接触点原生 ID，须与碰撞回调收到的 ID 相同
     * @return 本步该接触点的轮胎摩擦样本；未采集到时返回 {@code null}
     */
    public WheelFrictionSample getWheelFrictionTelemetry(long manifoldPointId) {
        return wheelFrictionTelemetry.get(manifoldPointId);
    }

    // ==================== 公共入口 ====================

    /**
     * 物理线程在接触产生时检查命中框，原版地形接触按需读取落点并预判攀爬。
     *
     * @param o1 本零件的碰撞体
     * @param o2 对方碰撞体
     * @param point1 本零件侧接触点
     * @param point2 对方侧接触点
     * @param manifoldPointId Bullet 原生接触点标识
     * @return 允许求解时返回 true，客户端零件未激活或接触无效时返回 false
     */
    public boolean onPreContact(PhysicsCollisionObject o1, PhysicsCollisionObject o2,
                                ManifoldPoint point1, ManifoldPoint point2,
                                long manifoldPointId) {
        Level level = subPart.getLevel();
        if (level.isClientSide() && !subPart.isActive()) return false;
        int hitBoxIndex = point1.getTriangleIndex();
        if (!subPart.isEffectiveContact(hitBoxIndex)) {
            disableContact(manifoldPointId);
            return false;
        }
        if (o2.getCollisionGroup() == CollisionGroups.TERRAIN) {
            return preProcessBlockCollision((PhysicsRigidBody) o2, point1, hitBoxIndex, manifoldPointId);
        }
        return true;
    }

    /** 物理线程复用的支撑接触法线缓冲。 */
    private final Vector3f wheelSupportNormal = new Vector3f();

    /**
     * 物理线程判断碰撞处理后的接触是否为轮面提供向上支撑。判据使用接触几何，与求解冲量无关。
     *
     * @param other 接触对方的物理宿主
     * @param wheelPoint 轮侧接触点
     * @param otherPoint 对方接触点，供读取指向轮面的世界法线
     * @param previouslySupported 上个完成物理步的支撑状态，用于选择迟滞阈值
     * @return 有效轮面与外部支撑面的距离、法线均满足支撑条件时返回 true
     */
    public boolean isWheelSupport(Object other, ManifoldPoint wheelPoint, ManifoldPoint otherPoint,
                                  boolean previouslySupported) {
        if (other instanceof SubPart part) {
            if (subPart.part.assembly != null && subPart.part.assembly == part.part.assembly) return false;
        } else if (!(other instanceof PhysicsChunkSection)
                && !(other instanceof PhysicsHost host && CreateCompat.isLoaded()
                && CreateCollisionResolver.isCreateOwner(host))) {
            return false;
        }
        // 被碰撞处理丢弃的点带大正距离，同样被分离距离上限排除。
        float distance = wheelPoint.getDistance();
        if (!Float.isFinite(distance) || distance > WHEEL_SUPPORT_DISTANCE) return false;
        int shape = wheelPoint.getTriangleIndex();
        if (!subPart.isWheelSurface(shape)) return false;
        // 取对方指向轮面的法线，保留正负以排除顶面接触。
        float up = otherPoint.getNormalWorld(wheelSupportNormal).y;
        if (!Float.isFinite(up) || up < (previouslySupported ? WHEEL_SUPPORT_EXIT_Y : WHEEL_SUPPORT_ENTER_Y)) {
            return false;
        }
        return subPart.isEffectiveContact(shape);
    }

    /**
     * 物理线程处理有效接触，计算相对速度与碰撞角，设置摩擦并按对方类型分派。
     * <p>静态地形没有接触点速度，只有运动的对方刚体需要读取局部力臂。</p>
     *
     * @param o1 本零件的碰撞体
     * @param o2 对方刚体
     * @param point1 本零件侧接触点
     * @param point2 对方侧接触点
     * @param manifoldPointId Bullet 原生接触点标识
     */
    public void onContactProcessed(PhysicsCollisionObject o1, PhysicsCollisionObject o2,
                                   ManifoldPoint point1, ManifoldPoint point2,
                                   long manifoldPointId) {
        Level level = subPart.getLevel();
        if (level.isClientSide() && !subPart.isActive()) return;
        int hitBoxIndex = point1.getTriangleIndex();
        if (!subPart.isEffectiveContact(hitBoxIndex)) {
            disableContact(manifoldPointId);
            return;
        }
        PhysicsRigidBody other = (PhysicsRigidBody) o2;
        var otherOwner = PhysicsBodyExtensionKt.getOwner(other);
        Vector3f worldContactPoint = point1.getPositionWorld(new Vector3f());
        Vector3f localContactPoint = point1.getLocalPoint(new Vector3f());
        // Spark 按事件接收者重排参数，point1 是本零件，point2 是对方，原生索引仍为 A=0、B=1。
        // Bullet 的 normalWorldOnB 总是 B → A。读地形侧 point2 时，若零件是 A 则直接取值，
        // 若零件是 B 则 getNormalWorld 已取反。两种顺序得到的都是地形 → 零件。
        Vector3f normal = point2.getNormalWorld(new Vector3f());

        //计算接触点相对速度
        Vector3f contactVel = MMMath.relPointWorldVel(
                localContactPoint,
                subPart.body.getPhysicsRotation(null),
                subPart.body.getLinearVelocity(null),
                subPart.body.getAngularVelocity(null));
        if (!other.isStatic()) {
            contactVel.subtractLocal(MMMath.relPointWorldVel(point2.getLocalPoint(new Vector3f()), other));
        }

        //计算碰撞角（法线与速度的夹角）
        float impactAngle = (float) Math.toDegrees(Math.acos(normal.dot(contactVel.normalize())));
        if (Float.isNaN(impactAngle)) impactAngle = 0;

        HitBox hitBox = subPart.getHitBox(hitBoxIndex);
        //根据实际接触部位重设摩擦系数
        setupFriction(hitBox, hitBoxIndex);

        //按碰撞对象类型分发
        int group = other.getCollisionGroup();
        if (group == CollisionGroups.TERRAIN) {
            processBlockCollision(other, otherOwner, normal, worldContactPoint,
                    localContactPoint, contactVel, hitBoxIndex, impactAngle, point1, point2, manifoldPointId);
        } else if (group == CollisionGroups.PHYSICS_BODY) {
            processPartCollision(other, otherOwner, normal, worldContactPoint,
                    contactVel, hitBoxIndex, point2.getTriangleIndex(), impactAngle, manifoldPointId);
        } else if (group == CollisionGroups.PAWN) {
            if (otherOwner instanceof net.minecraft.world.entity.Entity contactEntity
                    && !(contactEntity instanceof CollisionObjectEntity)) {
                processEntityCollision(other, normal, worldContactPoint, contactVel,
                        hitBoxIndex, impactAngle, manifoldPointId);
            }
        }
    }

    // ==================== 摩擦设定 ====================

    /**
     * 根据碰撞箱属性重设刚体的摩擦系数。
     *
     * <p>履带轮面用履带材料的物理参数；非轮胎部位采用各向异性摩擦，轮胎部位另有滑移曲线逻辑。</p>
     */
    private void setupFriction(HitBox hitBox, int hitBoxIndex) {
        // 履带成员轮面：以履带材料替换 HitBox 材质参数（同一条履带下所有接触一致）
        if (subPart.isTrackContact(hitBoxIndex)) {
            MaterialAttr.PhysicsAttr physics = subPart.trackLink.attr().physics();
            applyFriction(true, PhysicsHelperKt.toBVector3f(physics.friction()), physics.rollingFriction(),
                    physics.spinningFriction(), physics.restitution());
            return;
        }
        Vector3f friction = PhysicsHelperKt.toBVector3f(hitBox.attr.friction());
        //轮胎（轮类碰撞箱）的方向性由滑移曲线的摩擦椭圆承担：applyWheelFriction 同时写入合成摩擦与摩擦方向。
        //刚体的各向异性缩放按部件局部轴逐分量计算，轮子转动时它既改变大小（0°~90° 在 1.0 与 1.5 之间）
        //又让摩擦方向偏离滑移方向（45° 时约 11°），会凭空产生侧向力，所以轮胎必须保持各向同性。
        boolean tyre = subPart.isWheel(hitBoxIndex);
        applyFriction(!tyre, friction, hitBox.attr.rollingFriction(),
                hitBox.attr.spinningFriction(), hitBox.attr.restitution());
    }

    /** 方块破坏能量系数：履带轮面用履带材料，其余用碰撞箱材质。 */
    private float contactBlockDamageFactor(int hitBoxIndex, HitBox hitBox) {
        return subPart.contactMaterial(hitBoxIndex, hitBox).physics().blockDamageFactor();
    }

    /**
     * 把接触材质对应的摩擦参数写进刚体。
     *
     * @param anisotropic 自动选轴时是否使用刚体的各向异性。履带的地形接触显式写入双轴，绕过刚体缩放；
     *                    轮胎由摩擦椭圆表达方向，必须保持各向同性——逐分量缩放按部件局部轴计算，
     *                    轮子一转，缩放系数与摩擦方向都跟着变，见 {@link #setupFriction}
     */
    private void applyFriction(boolean anisotropic, Vector3f friction, float rolling, float spinning,
                               float restitution) {
        //履带与其它部件用各向异性摩擦表达方向性；轮胎不设，保持各向同性
        //(1,1,1) 表示各向同性，需关闭各向异性模式；否则仅在值变化时才更新逐轴摩擦缩放，
        //避免连续相同材质接触时每 tick 在"各向异性/各向同性"间翻转
        if (!anisotropic || friction.equals(Vector3f.UNIT_XYZ)) {
            if (!Vector3f.UNIT_XYZ.equals(subPart.body.getAnisotropicFriction(null)))
                subPart.body.setAnisotropicFriction(Vector3f.UNIT_XYZ, AfMode.none);
        } else if (!friction.equals(subPart.body.getAnisotropicFriction(null))) {
            subPart.body.setAnisotropicFriction(friction, AfMode.basic);
        }
        if (rolling != subPart.body.getRollingFriction())
            subPart.body.setRollingFriction(rolling);
        if (spinning != subPart.body.getSpinningFriction())
            subPart.body.setSpinningFriction(spinning);
        if (restitution != subPart.body.getRestitution())
            subPart.body.setRestitution(restitution);
    }

    // ==================== 预碰撞-方块处理 ====================

    /**
     * 方块碰撞预处理，主要用于攀爬辅助的碰撞法线修正预判。
     * 若接触方块已在攀爬辅助列表中，使用局部高度场计算虚拟碰撞面；
     * 开启 {@code climb_assist} 的部件，接触全部由 {@link #handleTerrainCollision} 改写，
     * 这里一律保留——把接触跳掉等于把立面从求解器里拿掉。
     * <p>调用线程：物理线程。</p>
     *
     * @param other 接触对中的另一刚体
     * @param point 零件侧接触点，仅原版地形的有效接触需要读取其世界坐标
     * @param hitBoxIndex 子零件侧的接触子形状索引
     * @param manifoldPointId Bullet 原生接触点标识
     * @return true 表示保留本次碰撞，false 表示跳过
     */
    private boolean preProcessBlockCollision(PhysicsRigidBody other, ManifoldPoint point,
                                             int hitBoxIndex, long manifoldPointId) {
        var otherOwner = PhysicsBodyExtensionKt.getOwner(other);
        if (otherOwner instanceof PhysicsChunkSection terrain) {
            //轮胎的圆柱是拾取/命中判定用的辅助形状：它整颗都在同一 hitbox 的球体内，只在侧壁
            //突出约 1 cm。地形接触由球体负责，圆柱的地形接触只会给出侧壁方向的额外法线，直接跳过。
            if (subPart.isWheel(hitBoxIndex) && !subPart.isWheelSurface(hitBoxIndex)) return false;
            other.shouldShowDebugBoxWhenNonColldeWith = true;
            // 预判的法向偏移为零，直接对零件侧落点向下取整。
            Vector3f worldContactPoint = point.getPositionWorld(new Vector3f());
            BlockPos blockPos = BlockPos.containing(worldContactPoint.x, worldContactPoint.y, worldContactPoint.z);
            //已逻辑移除的方块：section 的碰撞形状要等异步重建才换新，这段时间里 Bullet 仍会为它
            //造新接触点并按满刚性求解。这里在落点真正侵入时不建这个点，免得它在本步被 Processed
            //禁用前先顶零件一次。非负距离点可能落在空气格，留给地形接触回调判定支撑。
            if (ManifoldPoints.getDistance1(manifoldPointId) < 0f && terrain.isRemoved(blockPos)) return false;
            //若该方块属于可爬平滑范围，使用高度场进行碰撞修正
            LocalHeightField groundField = subPart.groundHeightFieldFor(blockPos);
            if (groundField != null) {
                //开启攀爬辅助时接触一条都不放行：平滑面与“抬零件”两级改写都在
                //handleTerrainCollision 里分派，跳掉接触等于把这条面从求解器里拿掉。
                if (subPart.attr.climbAssist) return true;
                boolean wheel = subPart.isWheelSurface(hitBoxIndex);
                var result = groundField.solveContact(
                        wheel ? subPart.terrainContactCenter(hitBoxIndex) : worldContactPoint,
                        wheel ? subPart.getWheelRadius(hitBoxIndex) : 0f, worldContactPoint);
                //只按高度场的侵入量判定，避免原始接触法线（台阶立面水平、承载面竖直）
                //把同一个台阶判成相反结论。
                return !Float.isFinite(result.penetration()) || result.penetration() > 0;
            } else return true;
        } else if (CreateCompat.isLoaded() && CreateCollisionResolver.isCreateOwner(otherOwner)) {
            return true;
        } else return false;
    }

    /** 地形接触经过高度场与攀爬辅助判定后的处理路径。 */
    enum GroundResponse {
        /** 作用点和法线取自高度场，低棱支撑可保留真实接触距离。 */
        HEIGHT_FIELD,
        /** 接触法线和深度已改写为向上的固定抬升垫。 */
        PAD,
        /** 保留支撑接触并由攀爬辅助接管后续处理。 */
        SUPPORT,
        /** 接触已禁用，不再交给求解器处理。 */
        IGNORE,
        /** 保留 Bullet 原始接触，继续常规碰撞处理。 */
        ORIGINAL
    }

    /**
     * 判断垫高后的轮面速度能否满足高度场表面的分离速度。
     * <p>地形静止，计算时保持轮心水平速度不变。迎坡速度足够时保留坡面法线，让求解器把部分水平动量
     * 转为抬升冲量；承载面使用实际接触深度，立面与底面使用固定抬升深度。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param field 高度场求得的接触几何与侵入深度
     * @param rawNormal Bullet 原始法线，方向为地形指向零件
     * @param distance Bullet 原始接触距离，负值表示侵入，单位为米
     * @param body 轮面所属的零件刚体
     * @param center 轮面球心的世界坐标，单位为米
     * @param erpRate 接触 ERP 与物理频率的乘积，单位为每秒
     * @return 抬升后的速度满足高度场分离约束时返回 {@code true}
     */
    private static boolean canLiftWheel(LocalHeightField.ContactResult field, Vector3f rawNormal, float distance,
                                        PhysicsRigidBody body, Vector3f center, float erpRate) {
        if (!(distance < 0f)) return false;
        float liftDepth = isSupportingTerrainContact(rawNormal)
                ? Math.min(-distance, CLIMB_LIFT_PENETRATION) : CLIMB_LIFT_PENETRATION;
        Vector3f n = field.normal();
        // 平地上等深的支撑仍由高度场处理，允许浮点计算轮底高度时的舍入误差。
        if (n.x == 0f && n.z == 0f) return liftDepth > field.penetration() + Math.ulp(center.y);
        Vector3f v = MMMath.worldPointWorldVel(center, body);
        return n.x * v.x + n.z * v.z + n.y * liftDepth * erpRate >= field.penetration() * erpRate;
    }

    /**
     * 按高度场判定结果改写地形接触，并选择后续的碰撞处理路径。
     * <p>浅侵入且抬升能跟上坡面时允许攀爬辅助接管。低棱的承载接触若比平滑面陡，
     * 即使处于移交阶段或尚未压到平滑面，也沿平滑法线支撑，保留带符号的实际间距。
     * 写入 Bullet 的 {@code normalWorldOnB} 时，
     * 会根据零件在接触对中的 A/B 顺序调整方向。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param id Bullet 原生接触点标识
     * @param partIsA 零件是否为接触对中的 A 刚体
     * @param rawNormal Bullet 原始法线，方向为地形指向零件
     * @param field 高度场求得的接触点、法线及侵入深度
     * @param assist 是否启用攀爬辅助
     * @param lowEdge 当前接触是否为已确认两侧地表高差不超过一个方块像素的非等高承载棱
     * @param center 轮面球心或非轮面接触参考点的世界坐标，单位为米
     * @param radius 轮面半径；非轮面接触传入 {@code 0}，单位为米
     * @param body 零件刚体，用于计算轮面接触点速度
     * @param erpRate 接触 ERP 与物理频率的乘积，单位为每秒
     * @return 描述接触是否由高度场、抬升垫或攀爬支撑接管，供调用方继续分派
     */
    static GroundResponse applyGroundContact(long id, boolean partIsA, Vector3f rawNormal,
                                             LocalHeightField.ContactResult field, boolean assist, boolean lowEdge,
                                             Vector3f center, float radius, PhysicsRigidBody body, float erpRate) {
        boolean valid = Float.isFinite(field.penetration());
        boolean inField = valid && field.penetration() > 0f;
        float distance = ManifoldPoints.getDistance1(id);
        boolean handoff = inField && assist && radius > 0f && field.penetration() < WHEEL_HANDOFF_DEPTH
                && canLiftWheel(field, rawNormal, distance, body, center, erpRate);
        boolean useFieldDepth = inField && !handoff;
        boolean smoothSupport = lowEdge && assist && radius > 0f && valid && field.normal().y > rawNormal.y;
        if (useFieldDepth || smoothSupport) {
            // 换向后旧冲量失效，平地同向的点保留热启动。
            if (field.normal().y < 0.999f || rawNormal.y < 0f || Math.abs(rawNormal.x) + Math.abs(rawNormal.z) > 0.01f) {
                clearGroundImpulses(id);
            }
            ManifoldPoints.setNormalWorldOnB(id, partIsA ? field.normal() : field.normal().negate());
            // 正间距在求解器中抵扣接近速度。平滑面的高度不能替代这段真实间距。
            float signedDistance = useFieldDepth ? -field.penetration() : distance;
            ManifoldPoints.setDistance1(id, Math.max(signedDistance, -CLIMB_LIFT_PENETRATION));
            // 地形采样点可能远高于深陷的轮心。作用点取球面沿法线的支撑点，使自转不贡献法向速度。
            Vector3f point = radius > 0f ? field.normal().mult(-radius).addLocal(center) : field.contact();
            ManifoldPoints.setPositionWorldOnA(id, point);
            ManifoldPoints.setPositionWorldOnB(id, point);
            ManifoldPoints.setCombinedRestitution(id, 0f);
            return GroundResponse.HEIGHT_FIELD;
        }
        if (!assist) {
            if (!valid) return GroundResponse.ORIGINAL;
            // 真实方块高于平滑面，底盘尚未压到平滑面。
            clearGroundImpulses(id);
            ManifoldPoints.setDistance1(id, 5000f);
            ManifoldPoints.setCombinedRestitution(id, 0f);
            ManifoldPoints.setCombinedFriction(id, 0f);
            return GroundResponse.IGNORE;
        }
        if (distance < 0f && !isSupportingTerrainContact(rawNormal)) {
            // 小轮深入可爬台阶时，最近退出面可能是底面。立面和底面都向上抬。
            clearGroundImpulses(id);
            ManifoldPoints.setNormalWorldOnB(id, partIsA ? Vector3f.UNIT_Y : Vector3f.UNIT_Y.negate());
            ManifoldPoints.setDistance1(id, -CLIMB_LIFT_PENETRATION);
            ManifoldPoints.setCombinedRestitution(id, 0f);
            return GroundResponse.PAD;
        }
        // 保留真实承载面的支撑，只限制过深侵入，避免越过分离冲量阈值。
        if (distance < -CLIMB_LIFT_PENETRATION) {
            clearGroundImpulses(id);
            ManifoldPoints.setDistance1(id, -CLIMB_LIFT_PENETRATION);
        } else if (handoff && field.normal().dot(rawNormal) < 0.999f) {
            clearGroundImpulses(id);
        }
        if (handoff) {
            // 平滑面内的支撑仍属于爬坡，避免走普通撞击、弹性与方块破坏处理。
            ManifoldPoints.setCombinedRestitution(id, 0f);
            return GroundResponse.SUPPORT;
        }
        return GroundResponse.ORIGINAL;
    }

    /**
     * 清除接触点缓存的法向与切向冲量。
     * <p>接触几何或法线发生改写时，旧冲量不再适用于当前约束。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param id Bullet 原生接触点标识
     */
    private static void clearGroundImpulses(long id) {
        ManifoldPoints.setAppliedImpulse(id, 0f);
        ManifoldPoints.setAppliedImpulseLateral1(id, 0f);
        ManifoldPoints.setAppliedImpulseLateral2(id, 0f);
    }

    // ==================== 方块碰撞处理（合并Terrain+CreateTerrain） ====================

    /**
     * 物理线程分派原版区块和 Create 装置碰撞。只有 Create 装置需要对方子形状索引来解析方块。
     *
     * @param other 对方刚体
     * @param otherOwner 对方刚体的物理宿主
     * @param normal 地形指向零件的世界法线
     * @param worldContactPoint 零件侧世界接触点，单位为米
     * @param localContactPoint 零件侧局部接触点，单位为米
     * @param contactVel 接触点相对速度，单位为米每秒
     * @param hitBoxIndex 零件侧子形状索引
     * @param impactAngle 撞击角度，单位为度
     * @param point1 零件侧接触点
     * @param point2 地形侧接触点
     * @param manifoldPointId Bullet 原生接触点标识
     */
    private void processBlockCollision(PhysicsRigidBody other, PhysicsHost otherOwner,
                                       Vector3f normal, Vector3f worldContactPoint,
                                       Vector3f localContactPoint, Vector3f contactVel, int hitBoxIndex,
                                       float impactAngle, ManifoldPoint point1, ManifoldPoint point2,
                                       long manifoldPointId) {
        if (otherOwner instanceof PhysicsChunkSection terrain) {
            handleTerrainCollision(other, terrain, normal, worldContactPoint, localContactPoint,
                    contactVel, hitBoxIndex, impactAngle, point1, point2, manifoldPointId);
        } else if (CreateCompat.isLoaded() && CreateCollisionResolver.isCreateOwner(otherOwner)) {
            handleCreateTerrainCollision(other, otherOwner, normal, worldContactPoint, localContactPoint,
                    contactVel, hitBoxIndex, point2.getTriangleIndex(), impactAngle, manifoldPointId);
        }
    }

    /**
     * 与原版区块方块碰撞处理。
     * <p>处理地形接触法线、内部棱、局部高度场与攀爬辅助，并执行摩擦、方块破坏、伤害和效果记录。</p>
     * <p>输入法线统一为地形指向零件；函数会在改写接触几何时同步更新 Bullet 接触点。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param other 地形区块对应的物理刚体
     * @param terrain 提供接触方块快照与移除状态的物理区块
     * @param normal 当前接触世界法线，可能被内部棱判据修正
     * @param worldContactPoint Bullet 报告的世界接触点，单位为米
     * @param localContactPoint 零件侧局部接触点，单位为米
     * @param contactVel 接触点相对速度，单位为米每秒
     * @param hitBoxIndex 零件侧接触子形状索引
     * @param impactAngle 碰撞回调提供的撞击角度，单位为度
     * @param point1 接触回调中的第一个接触点视图
     * @param point2 接触回调中的第二个接触点视图
     * @param manifoldPointId Bullet 原生接触点标识
     */
    private void handleTerrainCollision(PhysicsRigidBody other, PhysicsChunkSection terrain,
                                        Vector3f normal, Vector3f worldContactPoint,
                                        Vector3f localContactPoint, Vector3f contactVel, int hitBoxIndex,
                                        float impactAngle, ManifoldPoint point1, ManifoldPoint point2,
                                        long manifoldPointId) {
        Level level = subPart.getLevel();
        other.shouldShowDebugBoxWhenNonColldeWith = true;

        // 地形 → 零件的法线写回 Bullet 的 B → A 时，仅在零件为 B 时取反。
        boolean partIsA = point1.getIndex() == 0;
        // 等高接缝就是平面。所有后续判据都使用竖直法线，分离点的力臂也要消除自转分量。
        float edgeHeight = resolveInternalEdge(point2, normal);
        if (edgeHeight < EDGE_EQUAL_TOP_TOLERANCE) {
            if (ManifoldPoints.getDistance1(manifoldPointId) >= 0f) {
                Vector3f projected = subPart.terrainContactCenter(hitBoxIndex);
                projected.y = (float) point2.getPositionWorldDp(tmpGround).y;
                ManifoldPoints.setPositionWorldOnA(manifoldPointId, projected);
                ManifoldPoints.setPositionWorldOnB(manifoldPointId, projected);
            }
            normal.set(Vector3f.UNIT_Y);
            ManifoldPoints.setNormalWorldOnB(manifoldPointId,
                    partIsA ? Vector3f.UNIT_Y : Vector3f.UNIT_Y.negate());
        }

        var hitBox = subPart.getHitBox(hitBoxIndex);
        boolean lowEdge = edgeHeight >= EDGE_EQUAL_TOP_TOLERANCE && edgeHeight <= LOW_EDGE_HEIGHT
                && subPart.attr.climbAssist && subPart.isWheelSurface(hitBoxIndex);
        BlockPos blockPos = resolveContactBlock(terrain, worldContactPoint, normal);
        if ((lowEdge && ManifoldPoints.getDistance1(manifoldPointId) >= 0f)
                || (blockPos == null && isSupportingTerrainContact(normal))) {
            // 分离时轮侧落点可能在空气格。远坐标处单精度也可能把一排接点舍入到相邻区段。
            // 用地形侧双精度落点向内偏 1 mm，仅接受本区段内有快照的实块。
            Vec3d p = point2.getPositionWorldDp(tmpGround);
            BlockPos solid = supportBlock(terrain.getSectionPos(),
                    p.x - normal.x * 0.001, p.y - normal.y * 0.001, p.z - normal.z * 0.001);
            if (terrain.getSectionPos().equals(SectionPos.of(solid))
                    && terrain.getBlockSnapshot(solid) != null) blockPos = solid;
        }
        SectionSnapshot.BlockSnapshot block = blockPos == null ? null : terrain.getBlockSnapshot(blockPos);
        if (block == null) {
            // 本节内已侵入空格说明方块已移除、碰撞形状尚待重建。节外接触和表面外侧的点保留。
            // 正间距的点在本步内也可能承重。缺少方块材质时沿用地形刚体的摩擦系数，指定履带双轴。
            if (blockPos != null && ManifoldPoints.getDistance1(manifoldPointId) < 0f) {
                disableContact(manifoldPointId);
            } else if (!level.isClientSide() && subPart.isTrackContact(hitBoxIndex)) {
                writeTrackFriction(manifoldPointId, normal, subPart.body.getPhysicsRotation(tmpWheelRotation),
                        subPart.trackLink.attr().physics(), other.getFriction(), 1f);
            }
            return;
        }
        //获取方块物理属性
        BlockState blockState = block.getState();
        float blockFriction = block.getFriction();
        float blockRollingFriction = block.getRollingFriction();
        float blockRestitution = block.getRestitution();
        float blockSlip = block.getSlip(); // 湿滑系数，0~1

        // rawNormal 与高度场法线均按地形 → 零件表示。
        Vector3f rawNormal = new Vector3f(normal);

        ClimbWall wall = subPart.findClimbWall(blockPos, hitBoxIndex, CLIMB_LIFT_PENETRATION);
        if (wall != null) {
            Vector3f center = subPart.terrainContactCenter(hitBoxIndex);
            float radius = subPart.getWheelRadius(hitBoxIndex);
            SectionSnapshot.BlockSnapshot obstacle = subPart.getPhysicsLevel().terrainManager
                    .getBlockSnapshotAt(wall.obstacle());
            float wallFriction = obstacle == null ? blockFriction : obstacle.getFriction();
            float wallRollingFriction = obstacle == null ? blockRollingFriction : obstacle.getRollingFriction();
            float wallSlip = obstacle == null ? blockSlip : obstacle.getSlip();
            Vector3f wallNormal = wall.normal();
            Vector3f contactPoint = center.subtract(wallNormal.mult(radius));

            // 用虚拟立面替换合并碰撞形状给出的旧接触点。下一物理步会按当前轮面几何重新计算立面，
            // 原接触点的地面或侧面冲量已不再适用于新约束。
            clearGroundImpulses(manifoldPointId);
            ManifoldPoints.setNormalWorldOnB(manifoldPointId,
                    partIsA ? wallNormal : wallNormal.negate());
            ManifoldPoints.setDistance1(manifoldPointId, -wall.penetration());
            ManifoldPoints.setPositionWorldOnA(manifoldPointId, contactPoint);
            ManifoldPoints.setPositionWorldOnB(manifoldPointId, contactPoint);
            ManifoldPoints.setCombinedRestitution(manifoldPointId, 0f);

            localContactPoint = MMMath.worldPointLocalPos(contactPoint, subPart.body);
            contactVel = MMMath.relPointWorldVel(localContactPoint, subPart.body);
            setupContactFriction(manifoldPointId, wallNormal, contactVel, localContactPoint,
                    hitBox, hitBoxIndex, wallFriction, wallRollingFriction, wallSlip);

            return;
        }

        // 在高度场写入虚拟作用点前取真实地形落点。履带正常行驶也可能产生压纹。
        Vec3d ground = !level.isClientSide() && isSupportingTerrainContact(rawNormal)
                && blockState.is(MMTags.RUTTABLE) && MMServerConfig.shouldDestroyBlocks()
                && contactBlockDamageFactor(hitBoxIndex, hitBox) > 0f
                ? point2.getPositionWorldDp(tmpGround) : null;

        //攀爬辅助／底盘地面平滑处理
        LocalHeightField groundField = subPart.groundHeightFieldFor(blockPos);
        if (groundField != null) {
            boolean wheel = subPart.isWheelSurface(hitBoxIndex);
            Vector3f center = wheel ? subPart.terrainContactCenter(hitBoxIndex) : worldContactPoint;
            float radius = wheel ? subPart.getWheelRadius(hitBoxIndex) : 0f;
            var field = groundField.solveContact(center, radius, worldContactPoint);
            var physics = subPart.getPhysicsLevel();
            float erpRate = wheel && subPart.attr.climbAssist
                    ? physics.getWorld().getSolverInfo().contactErp() * physics.getTps() : 0f;
            GroundResponse response = applyGroundContact(manifoldPointId, partIsA, rawNormal, field,
                    subPart.attr.climbAssist, lowEdge, center, radius, subPart.body, erpRate);
            if (response == GroundResponse.IGNORE) return;
            // 接管的干燥履带接触不消费滑移率，湿滑倍率恒为 1。
            // 轮胎、湿滑面、客户端效果与普通撞击均走完整路径。
            if ((response == GroundResponse.HEIGHT_FIELD || response == GroundResponse.SUPPORT)
                    && !level.isClientSide()
                    && blockSlip == 0f && subPart.isTrackContact(hitBoxIndex)) {
                Vector3f planeNormal = response == GroundResponse.HEIGHT_FIELD ? field.normal() : rawNormal;
                writeTrackFriction(manifoldPointId, planeNormal, subPart.body.getPhysicsRotation(tmpWheelRotation),
                        subPart.trackLink.attr().physics(), blockFriction, 1f);
                writeRollingFriction(manifoldPointId, blockRollingFriction, radius);
                if (ground != null) registerRut(terrain, blockPos, blockState, ground, rawNormal,
                        contactVel, hitBoxIndex, manifoldPointId);
                return;
            }
            if (response == GroundResponse.SUPPORT) {
                setupContactFriction(manifoldPointId, rawNormal, contactVel, localContactPoint,
                        hitBox, hitBoxIndex, blockFriction, blockRollingFriction, blockSlip);
                if (ground != null) registerRut(terrain, blockPos, blockState, ground, rawNormal, contactVel,
                        hitBoxIndex, manifoldPointId);
                return;
            }
            if (response == GroundResponse.HEIGHT_FIELD) {
                Vector3f actionPoint = field.contact();
                if (wheel) {
                    actionPoint = new Vector3f();
                    ManifoldPoints.getPositionWorldOnA(manifoldPointId, actionPoint);
                    // 轮胎摩擦与求解器使用同一个球面作用点。区块地形速度为零。
                    localContactPoint = MMMath.worldPointLocalPos(actionPoint, subPart.body);
                    contactVel = MMMath.relPointWorldVel(localContactPoint, subPart.body);
                }
                setupContactFriction(manifoldPointId, field.normal(), contactVel, localContactPoint,
                        hitBox, hitBoxIndex, blockFriction, blockRollingFriction, blockSlip);
                if (ground != null) registerRut(terrain, blockPos, blockState, ground, field.normal(),
                        wheel ? contactVel : MMMath.worldPointWorldVel(actionPoint, subPart.body),
                        hitBoxIndex, manifoldPointId);
                return;
            }
            if (response == GroundResponse.PAD) {
                //作用点从实际球心正下方的轮底向真实接触点插值，保留球心相对质心的偏移。
                //真实接触点在轮子侧面，力臂等于半径，竖直冲量主要被自转吃掉。插值以后
                //轮子仍有一点拖拽阻力矩，抬升却不被自转吃掉。非轮面碰撞箱没有“轮底”，
                //保持 Bullet 给的作用点。
                if (wheel) {
                    Vector3f point = center;
                    point.y -= radius;
                    point.x += (worldContactPoint.x - point.x) * CLIMB_LIFT_CONTACT_BLEND;
                    point.y += (worldContactPoint.y - point.y) * CLIMB_LIFT_CONTACT_BLEND;
                    point.z += (worldContactPoint.z - point.z) * CLIMB_LIFT_CONTACT_BLEND;
                    ManifoldPoints.setPositionWorldOnA(manifoldPointId, point);
                    ManifoldPoints.setPositionWorldOnB(manifoldPointId, point);
                    localContactPoint = MMMath.worldPointLocalPos(point, subPart.body);
                    contactVel = MMMath.relPointWorldVel(localContactPoint, subPart.body);
                }
                setupContactFriction(manifoldPointId, Vector3f.UNIT_Y, contactVel, localContactPoint,
                        hitBox, hitBoxIndex, blockFriction, blockRollingFriction, blockSlip);
                return;
            }
        }

        //普通路径：用接触法线计算并写入摩擦（滑移率供效果/伤害记录使用）
        float slipRatio = setupContactFriction(manifoldPointId, rawNormal, contactVel, localContactPoint,
                hitBox, hitBoxIndex, blockFriction, blockRollingFriction, blockSlip);

        //调用子系统碰撞回调
        if (hitBox.subsystem != null) {
            hitBox.subsystem.onCollideWithBlock(
                    subPart.body, other, blockPos, blockState, contactVel, normal,
                    worldContactPoint, impactAngle, hitBox, manifoldPointId);
            if (terrain.isRemoved(blockPos)) {
                disableContact(manifoldPointId);
                effectManager.recordLatestEffect(hitBoxIndex, blockState, contactVel, normal, worldContactPoint, slipRatio, blockPos);
                return;
            }
        }

        //撞击判定用的法线口径："由对方指向零件"。这是 approachSpeed、resolveVanillaBlockPos
        //与 supportedDurabilityAt 的共同入参约定，也与 Post 阶段（collectTerrainPoint）同源。
        //point1 恒为零件侧，其 getNormalWorld() 是外法线（零件→对方），方向相反。
        Vector3f normalOnPart = resolveNormalOnPart(manifoldPointId, point1.getIndex(), new Vector3f());

        // 求解前恢复系数只在允许破坏的接触上写入方块弹性。
        boolean destructible = MMServerConfig.shouldDestroyBlocks()
                && contactBlockDamageFactor(hitBoxIndex, hitBox) > 0
                && blockState.getDestroySpeed(EmptyBlockGetter.INSTANCE, BlockPos.ZERO) >= 0;
        boolean instantBroken = false;
        //撞击判定只认够深的侵入：section 棱边上的擦碰会在 0.1 mm 侵入上把横向车速读成接近速度。
        boolean penetrating = isImpactContact(manifoldPointId);
        if (destructible) {
            float restitution = Math.clamp(subPart.body.getRestitution() * blockRestitution, 0f, 1f);
            ManifoldPoints.setCombinedRestitution(manifoldPointId, restitution);
            //单点即时撞碎：预测足以破坏目标时本步禁用接触并让方块失效
            instantBroken = penetrating && tryInstantBreak(terrain, hitBox, hitBoxIndex, normalOnPart, worldContactPoint,
                    contactVel, restitution, manifoldPointId);
        }

        //撞击资格登记（材质门），由 Post 阶段统一聚合与投递
        if (!instantBroken && penetrating) {
            registerTerrainImpact(other, terrain, hitBox, hitBoxIndex, normalOnPart, worldContactPoint, contactVel);
        }

        if (ground != null && !instantBroken) registerRut(terrain, blockPos, blockState, ground, normalOnPart,
                contactVel, hitBoxIndex, manifoldPointId);

        //记录碰撞效果供主线程 EffectManager 消费
        effectManager.recordLatestEffect(hitBoxIndex, blockState, contactVel, normal, worldContactPoint, slipRatio, blockPos);
    }

    /**
     * 物理线程登记真实支撑点。轮胎和托底需要滑动，履带允许纯滚动。承载冲量由本子步 Post 读取。
     *
     * @param terrain 地形所在物理区段
     * @param pos 接触方块位置
     * @param state 物理快照中的预期状态
     * @param ground 地形侧原始世界落点，单位 m，仅在本次回调有效
     * @param normal 求解器采用的地面法线
     * @param velocity 接触点相对速度，单位 m/s
     * @param child 碰撞子形状索引
     * @param pointId 本子步的原生接触点标识
     */
    private void registerRut(PhysicsChunkSection terrain, BlockPos pos, BlockState state, Vec3d ground,
                             Vector3f normal, Vector3f velocity, int child, long pointId) {
        if (!isSupportingTerrainContact(normal)) return;
        float slip = RutTrail.slipSpeed(velocity, normal);
        if (slip < RutTrail.EXIT_SPEED && !subPart.isTrackContact(child)) return;
        var shape = subPart.attr.getContactShape(child);
        if (shape == null || shape.name() == null || (shape.wheel() && !shape.surface())) return;
        float width = shape.wheel() ? 2 * subPart.attr.getWheelHalfWidths().getOrDefault(shape.id(), 0f) : .15f;
        if (!(width > 0) || !Float.isFinite(width)) return;
        ObjectManager.collisionSettlement(subPart.getLevel()).registerRut(
                subPart, terrain, child, shape.name(), pos, state, ground, slip, Math.min(2f, width), pointId);
    }

    /**
     * 按纵滑率和轮心侧偏角查轮胎曲线，用上一子步的合冲量与当前滑移选择两条切向约束。
     * <p>调用线程：物理线程。</p>
     *
     * @param hitBox 本接触点命中的轮胎碰撞箱，供读取材质曲线
     * @param slipAngleDeg 轮心相对路面的有符号侧偏角（度，范围 [−90, 90]）
     * @param slipRatio 纵向曲线使用的非负滑移率
     * @param slipVel 接触点在接触平面内的相对滑动速度（世界坐标，m/s）
     * @param normal 指向轮面一侧的单位接触法线
     * @param manifoldPointId 原生接触点 ID，用于写入求解器并关联遥测
     * @param blockFriction 方块提供的摩擦系数
     * @param wetFactor 湿滑对摩擦系数的缩放值
     * @param motion 曲线使用的接触运动分速；无法定义轮轴时为 {@code null}
     */
    private void applyWheelFriction(HitBox hitBox, float slipAngleDeg, float slipRatio,
                                    Vector3f slipVel, Vector3f normal,
                                    long manifoldPointId, float blockFriction, float wetFactor,
                                    WheelContactMotion motion) {
        var slipCurve = hitBox.attr.getEffectiveMaterial().physics().slipCurve();
        var longitudinalCurve = slipCurve.longitudinal();
        var lateralCurve = slipCurve.lateral();
        //纵向摩擦：基于滑移率查曲线
        double muFront = hitBox.getMuFront()
                * calculateSlipScale(
                Math.abs(slipRatio),
                longitudinalCurve.peakSlipRatio(),
                longitudinalCurve.baseScale(),
                longitudinalCurve.peakScale(),
                longitudinalCurve.kineticScale()
        );
        //侧向摩擦：基于滑移角查曲线
        double muSide = hitBox.getMuSide()
                * calculateLateralSlipScale(
                slipAngleDeg,
                lateralCurve.peakAngleDeg(),
                lateralCurve.kineticAngleDeg(),
                lateralCurve.baseScale(),
                lateralCurve.peakScale(),
                lateralCurve.kineticScale()
        );
        // 轮轴接近平行于法线时轮胎前向退化，交给求解器自动构造切平面。
        if (tmpFront.lengthSquared() < 1e-8f || tmpSide.lengthSquared() < 1e-8f) {
            writeScalarFriction(manifoldPointId, blockFriction * (float) Math.min(muFront, muSide), wetFactor);
            return;
        }
        tmpFront.multLocal(1f / tmpFront.length());
        tmpSide.multLocal(1f / tmpSide.length());
        var vz = slipVel.dot(tmpFront);
        var vx = slipVel.dot(tmpSide);
        if (grips == null) grips = new IdentityHashMap<>();
        var grip = grips.computeIfAbsent(hitBox, ignored -> new WheelGrip());
        var settlement = ObjectManager.collisionSettlement(subPart.getLevel());
        float scale = subPart.body.getFriction() * blockFriction * wetFactor;
        boolean support = isSupportingTerrainContact(normal);
        var contact = grip.resolve(support ? settlement.substep() : 0, vz, vx,
                motion == null ? 0 : motion.centerForwardMps(), (float) muFront, (float) muSide, scale);
        float muEff = contact.mu();
        if (captureWheelFrictionTelemetry) {
            wheelFrictionTelemetry.put(manifoldPointId, new WheelFrictionSample(
                    slipAngleDeg, Math.abs(slipRatio), slipVel.length(),
                    vz, vx, (float) muFront, (float) muSide, muEff,
                    subPart.body.getFriction(), blockFriction, wetFactor,
                    motion == null ? Float.NaN : motion.centerForwardMps(),
                    motion == null ? Float.NaN : motion.rollingForwardMps()));
        }
        // 缓存路径直接使用两个向量。第二轴长度控制实际施加的冲量，零长度也必须显式写回。
        tmpTangent.set(tmpFront).multLocal(contact.x()).addLocal(
                tmpSide.x * contact.y(), tmpSide.y * contact.y(), tmpSide.z * contact.y());
        ManifoldPoints.setLateralFrictionDir1(manifoldPointId, tmpTangent);
        tmpTangent.set(tmpSide).multLocal(contact.x()).addLocal(
                -tmpFront.x * contact.y(), -tmpFront.y * contact.y(), -tmpFront.z * contact.y());
        ManifoldPoints.setLateralFrictionDir2(manifoldPointId, tmpTangent.multLocal(contact.secondary()));
        ManifoldPoints.setFlags(manifoldPointId,
                ManifoldPoints.getFlags(manifoldPointId) | ContactPointFlag.LATERAL_FRICTION);
        ManifoldPoints.setCombinedFriction(manifoldPointId, Math.max(.001f, scale * muEff));
        if (support) settlement.registerWheel(subPart.body.nativeId(), manifoldPointId, contact);
    }

    /**
     * 将履带纵横摩擦上限编码为接触平面内的两条切向。Bullet 两行共用较大的摩擦系数，
     * 第一轴为单位向量，第二轴的长度给出较小上限与较大上限之比。两轴由轮轴与法线确定，
     * 零速、倒车和斜向滑动使用同一组方向。物理线程复用输出向量。
     *
     * @param normal 本接触点修正后的世界空间单位法线
     * @param axle 当前轮轴在世界空间的单位方向
     * @param longitudinal 履带材质的非负纵向摩擦倍率
     * @param lateral 履带材质的非负侧向摩擦倍率
     * @param first 较强方向的输出，倍率相等时写入纵向
     * @param second 较弱方向的输出，不能与第一轴共用对象
     * @return 两行共用的材质倍率；轮轴平行法线或无法构造切向时返回 0，调用方清除缓存方向
     */
    static float trackFrictionAxes(Vector3f normal, Vector3f axle, float longitudinal, float lateral,
                                   Vector3f first, Vector3f second) {
        float peak = Math.max(longitudinal, lateral);
        if (!(peak > 0f) || !Float.isFinite(peak)) return 0f;
        Vector3f front = longitudinal >= lateral ? first : second;
        Vector3f side = longitudinal >= lateral ? second : first;
        normal.cross(axle, front);
        float lengthSquared = front.lengthSquared();
        if (!(lengthSquared > 1e-8f) || !Float.isFinite(lengthSquared)) return 0f;
        front.multLocal(1f / (float) Math.sqrt(lengthSquared));
        front.cross(normal, side);
        second.multLocal(Math.max(0f, Math.min(longitudinal, lateral)) / peak);
        return peak;
    }

    /**
     * 物理线程按当前轮轴和接触法线指定两条摩擦约束。干燥支撑面与完整碰撞路径共用。
     *
     * @param pointId 本次接触点标识
     * @param normal 修正后的接触平面单位法线
     * @param rotation 当前轮面刚体的世界旋转
     * @param material 履带材质的物理参数
     * @param blockFriction 地面摩擦系数
     * @param wetFactor 湿滑倍率，干燥时为 1
     */
    private void writeTrackFriction(long pointId, Vector3f normal, Quaternion rotation,
                                    MaterialAttr.PhysicsAttr material, float blockFriction, float wetFactor) {
        var friction = material.friction();
        MyQuaternion.rotate(rotation, Vector3f.UNIT_X, tmpTangent);
        float peak = trackFrictionAxes(normal, tmpTangent,
                (float) friction.y(), (float) friction.x(), tmpFront, tmpSide);
        if (peak == 0f) {
            writeScalarFriction(pointId, blockFriction, wetFactor);
            return;
        }
        ManifoldPoints.setLateralFrictionDir1(pointId, tmpFront);
        ManifoldPoints.setLateralFrictionDir2(pointId, tmpSide);
        ManifoldPoints.setFlags(pointId, ManifoldPoints.getFlags(pointId) | ContactPointFlag.LATERAL_FRICTION);
        ManifoldPoints.setCombinedFriction(pointId, subPart.body.getFriction() * blockFriction * wetFactor * peak);
    }

    /**
     * 计算并写入某接触点的滑移摩擦与滚动摩擦（服务端执行）。
     * <p>平地、高度场坡面、Create 地形三路共用：法线不同时传各自切平面法线
     * （高度场路径传高度场法线，其余传接触法线），滑移/椭圆/方向均以该法线为准。</p>
     * <p>调用线程：物理线程。</p>
     *
     * @param manifoldPointId      接触点ID
     * @param normal               接触平面的单位法线（世界坐标）
     * @param contactVel           两刚体在接触点的相对速度（世界坐标，m/s）
     * @param localContactPoint    轮面接触点相对部件质心的位置（部件本地坐标，m）
     * @param hitBox               当前碰撞箱
     * @param hitBoxIndex          接触点对应的子形状索引
     * @param blockFriction        方块摩擦系数
     * @param blockRollingFriction 方块滚动摩擦
     * @param blockSlip            方块湿滑系数 0~1
     * @return 滑移率（供调用方记录效果/方块破坏使用）
     */
    private float setupContactFriction(long manifoldPointId, Vector3f normal,
                                       Vector3f contactVel, Vector3f localContactPoint,
                                       HitBox hitBox, int hitBoxIndex,
                                       float blockFriction, float blockRollingFriction, float blockSlip) {
        //切向滑移速度（相对传入的接触平面法线）
        float normalContactVel = contactVel.dot(normal);
        Vector3f slipVel = contactVel.subtract(normal.mult(normalContactVel));
        //轮面旋转引起的表面速度（仅角速度贡献）
        var wheelRotation = subPart.body.getPhysicsRotation(null);
        Vector3f wheelVel = MMMath.relPointExtraVelFromAngularVel(localContactPoint,
                wheelRotation, subPart.body.getAngularVelocity(null));
        //纵滑率和摩擦椭圆所用的切平面前向/侧向基
        normal.cross(subPart.getRightVector(), tmpFront);
        tmpFront.cross(normal, tmpSide);
        boolean trackContact = subPart.isTrackContact(hitBoxIndex);
        boolean tireContact = !trackContact && subPart.isWheel(hitBoxIndex) && subPart.isWheelSurface(hitBoxIndex);
        var motion = tireContact ? projectWheelContactMotion(contactVel.subtract(wheelVel), wheelVel, normal,
                MMMath.localVectorToWorldVector(Vector3f.UNIT_X, wheelRotation)) : null;
        float slipRatio;
        if (tireContact) {
            // 仅比较轮胎纵轴上的轮心速度与胎面滚动速度，横滑不影响纵向曲线。
            slipRatio = motion == null ? 0f : motion.longitudinalSlipRatio();
        } else {
            // 履带和非轮面接触的湿滑与效果读数独立于轮胎曲线。
            float moveVelLen = subPart.body.getLinearVelocity(null).length();
            float wheelVelLen = Math.abs(wheelVel.dot(tmpFront));
            slipRatio = Math.abs(moveVelLen - wheelVelLen) / (Math.max(moveVelLen, wheelVelLen) + 0.1f);
        }

        //滚阻力臂：轮面半径；非轮面为 0，表示该接触不产生滚阻
        float rollingLever = subPart.getWheelRadius(hitBoxIndex);

        //服务端才写入摩擦（客户端物理仅供表现）
        if (!subPart.getLevel().isClientSide()) {
            //湿滑衰减：履带轮面读履带材料的 slip_adaptation，其余读碰撞箱材质
            MaterialAttr.PhysicsAttr contactPhysics =
                    subPart.contactMaterial(hitBoxIndex, hitBox).physics();
            float effectiveSlip = blockSlip * (1f - contactPhysics.slipAdaptation());
            float wetFactor = (1f - effectiveSlip) * (1f - effectiveSlip * Math.abs(slipRatio) * 0.7f);
            if (tireContact) {
                // 侧偏曲线读实时轮轴与轮心的相对平动。求解方向结合接触点滑移与轮面冲量。
                float slipAngleDeg = motion == null ? 0f : motion.slipAngleDegrees();
                applyWheelFriction(hitBox, slipAngleDeg, slipRatio, slipVel, normal,
                        manifoldPointId, blockFriction, wetFactor, motion);
            } else if (trackContact) {
                writeTrackFriction(manifoldPointId, normal, wheelRotation, contactPhysics, blockFriction, wetFactor);
            } else {
                writeScalarFriction(manifoldPointId, blockFriction, wetFactor);
            }
            writeRollingFriction(manifoldPointId, blockRollingFriction, rollingLever);
        }
        return slipRatio;
    }

    /**
     * 物理线程写入普通接触或切向退化时的标量摩擦。清除方向缓存标志，使求解器自动选轴。
     *
     * @param manifoldPointId 本次接触点标识
     * @param blockFriction 方块摩擦系数
     * @param wetFactor 湿滑倍率，干燥时为 1
     */
    private void writeScalarFriction(long manifoldPointId, float blockFriction, float wetFactor) {
        ManifoldPoints.setCombinedFriction(manifoldPointId,
                Math.max(0.001f, subPart.body.getFriction() * blockFriction * wetFactor));
        ManifoldPoints.setFlags(manifoldPointId,
                ManifoldPoints.getFlags(manifoldPointId) & ~ContactPointFlag.LATERAL_FRICTION);
    }

    /**
     * 物理线程按当前接触的支撑冲量和轮面半径写入滚动摩擦。
     *
     * @param manifoldPointId 本次接触点标识
     * @param blockRollingFriction 方块滚阻系数
     * @param rollingLever 滚阻力臂，单位为米，无轮面时为 0
     */
    private void writeRollingFriction(long manifoldPointId, float blockRollingFriction, float rollingLever) {
        //滚动摩擦的求解器上限是角冲量（N·m·s），而材质里的 rolling_friction 是常规滚阻系数 C_rr。
        //按 τ = C_rr·N·r 反推每步的角冲量上限：J = C_rr·J_n·r，J_n 取同一接触点本步的法向冲量。
        //求解器把上限钳成 min(J·J_n, J)，载具的 J_n 远大于 1，第二项恒成立，于是
        //τ = J/Δt = C_rr·(J_n/Δt)·r = C_rr·N·r —— 与载荷成正比、与步长无关，即常规定义。
        //力臂取轮面半径；非轮面没有滚动半径，不产生滚阻（车体蹭地由摩擦系数负责）。
        if (rollingLever > 0f) {
            ManifoldPoints.setCombinedRollingFriction(manifoldPointId,
                    Math.max(0f, subPart.body.getRollingFriction() * blockRollingFriction)
                            * ManifoldPoints.getAppliedImpulse(manifoldPointId)
                            * rollingLever);
        } else {
            ManifoldPoints.setCombinedRollingFriction(manifoldPointId, 0f);
        }
    }

    /**
     * 取“由对方指向零件”的接触法线，供撞击判定使用。
     *
     * <p>Bullet 的 {@code m_normalWorldOnB} 由 B 指向 A（{@code addContactPoint} 把 A 侧点算成
     * {@code pointB + n·depth}，depth 为负表示侵入），而事件里的 {@code o1Point} 恒为零件侧：
     * 零件是 A 时它已经是本方向，零件是 B 时需要取反。{@link ManifoldPoint#getNormalWorld()}
     * 返回的是外法线（零件→对方），与本方向相反，只能用于需要外法线的场合。</p>
     *
     * <p>调用线程：物理线程。</p>
     */
    private static Vector3f resolveNormalOnPart(long manifoldPointId, int partIndex, Vector3f store) {
        ManifoldPoints.getNormalWorldOnB(manifoldPointId, store);
        return CollisionImpactModel.normalOnPart(partIndex == 0, store, store);
    }

    /**
     * 按材质门登记本步的地形撞击组。
     *
     * <p>只有侵入够深（{@code distance1 <= -0.002}）的点才会走到本方法，判据见 {@link #isImpactContact(long)}。
     * 接近速度分两套口径：近竖直的地面接触取刚体原点的竖直分速
     * （{@link CollisionImpactModel#verticalApproachSpeed}，理由见 {@link #GROUND_IMPACT_NORMAL_Y}），
     * 立面接触取含 {@code ω × r} 的接触点相对速度投射到“由对方指向零件”的法线上。
     * 门为 {@code max(approachEpsilon, 材质 impact_min_speed)}。同组后续点不再重复判门，
     * 由 Post 阶段一次性收集本步冲量。</p>
     *
     * <p>调用线程：物理线程。</p>
     */
    private void registerTerrainImpact(PhysicsRigidBody other, PhysicsChunkSection terrain, HitBox hitBox,
                                       int hitBoxIndex, Vector3f normalOnPart, Vector3f worldContactPoint,
                                       Vector3f contactVel) {
        Level level = subPart.getLevel();
        if (level.isClientSide()) return;
        float gate = CollisionImpactModel.impactGate(
                MMServerConfig.collisionApproachEpsilon(),
                subPart.contactMaterial(hitBoxIndex, hitBox).physics().impactMinSpeed());
        float pointApproach = CollisionImpactModel.approachSpeed(contactVel, normalOnPart);
        Vector3f bodyVel = subPart.body.getLinearVelocity(null);
        // 地面接触按刚体原点的竖直分速判（口径见 GROUND_IMPACT_NORMAL_Y）；立面接触仍按接触点
        // 速度判——那里的横向分量就是真实迎击速度，不能丢。
        float approach = isGroundImpactContact(normalOnPart)
                ? CollisionImpactModel.verticalApproachSpeed(bodyVel, normalOnPart)
                : pointApproach;
        if (!CollisionImpactModel.reachesGate(approach, gate)) {
            return;
        }
        CollisionPostSettlement.TargetBlockKey target = CollisionPostSettlement.resolveVanillaTarget(
                other.nativeId(), terrain, worldContactPoint, normalOnPart);
        if (target == null) return;
        ObjectManager.collisionSettlement(level)
                .registerTerrainImpact(subPart.body.nativeId(), hitBoxIndex, target);
    }

    /**
     * 单点即时撞碎：求解前按方向有效质量预测冲量，够破坏目标就本步禁用接触。
     *
     * <p>本分支不受材质门限制，只要求 {@code u > approachEpsilon}；预测不足时保留正常求解，
     * 由 Post 按实际冲量聚合判定。破坏成功时对部件默认零伤害：约束已被禁用，
     * 不能拿“假如没碎会承受的冲量”伤害自身。</p>
     *
     * <p>{@code normalOnPart} 必须是“由对方指向零件”，破块目标与背撑都靠它反向压入几何。
     * 调用线程：物理线程。</p>
     */
    private boolean tryInstantBreak(PhysicsChunkSection terrain, HitBox hitBox, int hitBoxIndex,
                                    Vector3f normalOnPart, Vector3f worldContactPoint, Vector3f contactVel,
                                    float restitution, long manifoldPointId) {
        Level level = subPart.getLevel();
        float approach = CollisionImpactModel.approachSpeed(contactVel, normalOnPart);
        if (!CollisionImpactModel.exceedsEpsilon(approach, MMServerConfig.collisionApproachEpsilon())) {
            return false;
        }
        BlockPos blockPos = CollisionPostSettlement.resolveVanillaBlockPos(terrain, worldContactPoint, normalOnPart);
        if (blockPos == null) return false;
        SectionSnapshot.BlockSnapshot snapshot = terrain.getBlockSnapshot(blockPos);
        if (snapshot == null) return false;
        BlockState blockState = snapshot.getState();

        Vector3f lever = worldContactPoint.subtract(subPart.body.getPhysicsLocation(null));
        float effectiveMass = CollisionImpactModel.normalEffectiveMass(
                subPart.body.getMass(), lever, normalOnPart,
                subPart.body.getInverseInertiaWorld(new Matrix3f()));
        float predicted = CollisionImpactModel.predictedImpulse(effectiveMass, approach, restitution);
        float share = CollisionImpactModel.blockShare(subPart.getRHA(hitBox),
                CollisionPostSettlement.blockArmorOf(blockState));
        float blockImpulse = CollisionImpactModel.blockContribution(
                contactBlockDamageFactor(hitBoxIndex, hitBox), share, predicted);
        float durability = CollisionPostSettlement.supportedDurabilityAt(
                level, blockPos, normalOnPart, CollisionPostSettlement.blockDurabilityOf(blockState));
        float threshold = CollisionImpactModel.breakImpulse(
                MMServerConfig.collisionImpulsePerDurability(), durability);
        if (!CollisionImpactModel.meetsBreakThreshold(blockImpulse, threshold)) return false;

        // 目标在本步求解中立即失效，并同步禁用本点；后续同块回调在入口处按已移除处理
        terrain.markRemoved(blockPos);
        disableContact(manifoldPointId);
        CollisionPostSettlement.scheduleBlockRemoval(level, blockPos, blockState,
                CollisionPostSettlement.dropChance(blockImpulse, threshold));
        return true;
    }

    /**
     * 只有朝上的地形接触能够承载零件。向下的台阶底面即使完全竖直也不承载。
     *
     * @param normal 由地形指向零件的世界法线，已按接触点索引统一方向
     * @return 法线向上的分量达到支撑阈值时返回 {@code true}
     */
    private static boolean isSupportingTerrainContact(Vector3f normal) {
        return normal != null && normal.y >= CLIMB_SUPPORT_NORMAL_Y;
    }

    /**
     * 查询承载棱两侧地表的高差，供等高接缝归轴和低棱高度场支撑使用。
     *
     * <p>内部棱指两侧柱顶等高的方块接缝：地形 section 之间的拼接，以及同一平面上相邻的同高方块。
     * 这种接缝在几何上不是棱边——两侧是同一个平面，法线本应竖直。Bullet 把每个方块当成独立凸体，
     * 接缝上球面最近的几何特征不是脚下那张面，而是邻块的顶棱线：报出来的接触点落在棱线上，离
     * 轮心 5–12 cm，法线是棱线指向球心的方向（台架与线上实测倾斜 2.8°–16°），接触距离常常为正
     * ——球面根本没碰到那个盒子，它只是还落在成对接触阈值的缓存窗口里。</p>
     *
     * <p>两种情形都要处置，方式不同：</p>
     * <ul>
     *   <li><b>穿透</b>（{@code distance1 < 0}）：斜法线把水平车速投成竖直分速，轮子被抬起。
     *       归轴成竖直方向即可——两侧等高，脚下确实是那张平面，这条接触仍是承载面，只是不该带
     *       水平分量。</li>
     *   <li><b>分离</b>（{@code distance1 ≥ 0}）：保留这条约束，但把作用点挪到轮心正下方的竖轴上。
     *       求解器对正距离点并不跳过，只是打折——{@code btSequentialImpulseConstraintSolver} 的
     *       {@code convertContact} 按 {@code distance1 ≤ contactProcessingThreshold} 收点，
     *       {@code setupContactConstraint} 里 {@code penetration = distance1 + linearSlop > 0} 时
     *       把位置误差置零、只从目标速度里扣掉 {@code distance1 / dt}，因此它仍会消掉任何快过
     *       {@code distance1 / dt} 的接近速度（8 mm 距离、10 ms 子步时门槛仅 0.8 m/s）。这个折扣
     *       正是 native 补丁保住的东西：支撑靠「差点接触」传递，禁用整条会让轮子丢一个子步的支撑、
     *       掉一个预载子步的距离（台架实测 26 mm）。问题出在作用点：它落在邻块的棱线上，离轮心
     *       5–12 cm 的水平力臂，而轮子自转在它上面的速度 {@code ω × r} 有竖直分量
     *       {@code avz·rx − avx·rz}——实测自转 176 rad/s、力臂 0.12 m 时为 21 m/s，与线上单子步
     *       竖直速度突增 +4…+16 m/s 逐个对应（{@code Δv_y ≈ −ω·r_x}，相关系数 −0.875；36 次突增
     *       全部落在 {@code 16k} 边界 0.7 m 内）。两侧等高时这个点描述的就是脚下那张平面，把作用点
     *       挪到轮心正下方的竖轴上等价于把该平面当成一张无限平面取接触点：法向约束与承载都保留，
     *       力臂归零，{@code ω × r} 不再有竖直分量。</li>
     * </ul>
     *
     * <p>非等高棱保留真实高差。只有两侧都有地表且高差不超过 {@link #LOW_EDGE_HEIGHT} 的轮面支撑，
     * 才允许在攀爬移交或分离时用有效高度场校正陡斜法线。大台阶和缺少邻列的悬崖不参与这项校正。</p>
     *
     * <p>只处理朝上的承载面：地形指向零件的法线竖直分量不低于 {@link #CLIMB_SUPPORT_NORMAL_Y}，
     * 且水平倾斜不低于 {@link #EDGE_DIAGONAL_MIN}。判据带符号——天花板、洞顶的接触法线朝下，
     * 归到 +Y 会把法线指反。法线本来就竖直的点（正下方那张面的真接触）不受影响。</p>
     *
     * <p>归轴后不清法向缓存冲量：倾斜只有几度到十几度，旧方向上的冲量在新方向上仍是很好的初值，
     * 清零反而让这条接触丢一个子步的支撑。攀爬辅助的立面分支改法线时会清零，那里的倾斜可以到 90°，
     * 两者不是一回事。</p>
     *
     * <p>调用线程：物理线程。</p>
     *
     * @param terrainPoint    地形侧的接触点
     * @param normal          地形指向零件的世界单位法线
     * @return 两侧柱顶高度差的绝对值（米），不在承载棱上或缺少任一地表时返回正无穷
     */
    private float resolveInternalEdge(ManifoldPoint terrainPoint, Vector3f normal) {
        //只处理朝上的承载面（地形指向零件的法线竖直向上）：天花板、洞顶的接触法线朝下，
        //归到 +Y 会把法线指反，判据必须是带符号的。
        if (!isSupportingTerrainContact(normal)) return Float.POSITIVE_INFINITY;
        float horizontalX = Math.abs(normal.x);
        float horizontalZ = Math.abs(normal.z);
        if (horizontalX + horizontalZ < EDGE_DIAGONAL_MIN) return Float.POSITIVE_INFINITY;
        Vector3f point = new Vector3f();
        terrainPoint.getPositionWorld(point);
        //倾斜的主轴决定接缝朝哪个方向：边界在接触点所在坐标的最近整数处，两侧各一格
        boolean xDominant = horizontalX >= horizontalZ;
        float coordinate = xDominant ? point.x : point.z;
        int boundary = Math.round(coordinate);
        if (Math.abs(coordinate - boundary) > EDGE_BOUNDARY_TOLERANCE) {
            return Float.POSITIVE_INFINITY;
        }
        int referenceY = (int) Math.floor(point.y);
        int planeX = (int) Math.floor(point.x);
        int planeZ = (int) Math.floor(point.z);
        float lowerTop = nearbyColumnTop(xDominant ? boundary - 1 : planeX, referenceY,
                xDominant ? planeZ : boundary - 1);
        float upperTop = nearbyColumnTop(xDominant ? boundary : planeX, referenceY,
                xDominant ? planeZ : boundary);
        if (!Float.isFinite(lowerTop) || !Float.isFinite(upperTop)) return Float.POSITIVE_INFINITY;
        return Math.abs(lowerTop - upperTop);
    }

    /**
     * 某一列在接触点高度附近的最高点（顶面世界高度）；附近取不到实心方块时返回 {@link Float#NaN}。
     *
     * <p>只扫接触点所在层的上、本、下三层：接触点与地表的距离不超过一个接触阈值，这一列的地表
     * 方块必然落在这三层里。取这三层里最高的顶面，而不是"从上往下第一个实心方块"——两者的值
     * 在方块高度都不超过 1 格时相同，但方块形状可以比一格高（栅栏 1.5 格），取最高不必依赖
     * 那条前提。</p>
     *
     * <p>一个方块都取不到说明这列的地表比接触点低两层以上，那它一定比另一侧矮，与"取到但更低"
     * 结论相同，所以返回 NaN，由调用方一并判成不等高。取方块走 {@code terrainManager}，不用当前
     * section：接缝另一侧的柱子就是相邻 section，而 {@link PhysicsChunkSection#getBlockSnapshot}
     * 对越界坐标是夹取语义，会静默读到本侧的方块。空气与未加载的 section 都取不到快照
     * （快照只存实心方块），一律继续往下找。</p>
     *
     * <p>调用线程：物理线程。</p>
     */
    private float nearbyColumnTop(int x, int referenceY, int z) {
        float top = Float.NaN;
        for (int dy = 1; dy >= -1; dy--) {
            BlockPos pos = new BlockPos(x, referenceY + dy, z);
            SectionSnapshot.BlockSnapshot snapshot =
                    subPart.getPhysicsLevel().getTerrainManager().getBlockSnapshotAt(pos);
            if (snapshot == null) continue;
            float height = (float) snapshot.getState()
                    .getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO)
                    .max(Direction.Axis.Y);
            float worldTop = pos.getY() + height;
            if (Float.isNaN(top) || worldTop > top) top = worldTop;
        }
        return top;
    }

    /**
     * 这个接触算不算“地面接触”（法线接近竖直），判据见 {@link #GROUND_IMPACT_NORMAL_Y}。
     *
     * @param normal 接触法线，方向可以是“地形→零件”或反向
     */
    private static boolean isGroundImpactContact(Vector3f normal) {
        return normal != null && Math.abs(normal.y) >= GROUND_IMPACT_NORMAL_Y;
    }

    /**
     * 把接触点解析成方块位置，必要时沿法线反方向退入地形后再取一次。
     *
     * <p>接触点位于零件表面上：轮子略微离开地面（接触距离为正）时，它的 y 会高于地形顶面，
     * 直接取整会落到上方相邻 section，令接触被判成本 section 之外。这里先按原位置取，
     * 落到 section 外就朝地形内部退 2 cm、6 cm 再取；仍取不到时返回 null，
     * 调用方跳过与方块有关的统计，但保留接触本身。</p>
     *
     * <p>调用线程：物理线程。</p>
     */
    private static BlockPos resolveContactBlock(PhysicsChunkSection terrain, Vector3f point, Vector3f normal) {
        for (float depth : new float[]{0f, -0.02f, -0.06f}) {
            BlockPos pos = terrain.getBlockPosFromContactPoint(point, normal, depth);
            BlockPos rel = pos.subtract(terrain.getSectionPos().origin());
            if (rel.getX() >= 0 && rel.getY() >= 0 && rel.getZ() >= 0
                    && rel.getX() <= 15 && rel.getY() <= 15 && rel.getZ() <= 15) {
                return pos;
            }
        }
        return null;
    }

    /**
     * 物理线程按提供碰撞面的区段确定地形侧支点归属。两个相邻面共用的上界恰落在下一格，
     * 只对该边界取本区段内侧的格子。实际越界的点交由调用方拒绝。
     *
     * @param section 提供接触的地形区段
     * @param x 双精度支点世界 X，单位 m
     * @param y 略低于支撑面的世界 Y，单位 m
     * @param z 双精度支点世界 Z，单位 m
     * @return 支点所在的方块坐标
     */
    static BlockPos supportBlock(SectionPos section, double x, double y, double z) {
        return BlockPos.containing(x == section.maxBlockX() + 1 ? Math.nextDown(x) : x, y,
                z == section.maxBlockZ() + 1 ? Math.nextDown(z) : z);
    }

    /**
     * 统一禁用接触点：写入距离哨兵并清零法向与两个切向缓存冲量。
     *
     * <p>调用线程：物理线程。</p>
     */
    private static void disableContact(long manifoldPointId) {
        ManifoldPoints.setDistance1(manifoldPointId, CollisionPostSettlement.DISABLED_DISTANCE);
        ManifoldPoints.setAppliedImpulse(manifoldPointId, 0f);
        ManifoldPoints.setAppliedImpulseLateral1(manifoldPointId, 0f);
        ManifoldPoints.setAppliedImpulseLateral2(manifoldPointId, 0f);
    }

    /**
     * 这个 manifold 点算不算一次撞击：委托 {@link CollisionImpactModel#reachesImpactDepth(float)}。
     *
     * <p>深度门槛与"为什么是 2 mm"的实测依据都在 {@link CollisionImpactModel} 里——同一条判据
     * 还有零件弹头的触发在用，定义只能有一处。本方法只负责从原生接触点读出深度。</p>
     *
     * <p>调用线程：物理线程。</p>
     */
    private static boolean isImpactContact(long manifoldPointId) {
        return CollisionImpactModel.reachesImpactDepth(ManifoldPoints.getDistance1(manifoldPointId));
    }

    /**
     * Create 模组装置方块碰撞处理。
     * 与原版方块碰撞的逻辑基本相同，但通过 CreateCollisionResolver 获取方块属性。
     */
    private void handleCreateTerrainCollision(PhysicsRigidBody other, PhysicsHost otherOwner,
                                              Vector3f normal, Vector3f worldContactPoint,
                                              Vector3f localContactPoint, Vector3f contactVel,
                                              int hitBoxIndex, int otherHitBoxIndex, float impactAngle,
                                              long manifoldPointId) {
        Level level = subPart.getLevel();
        var info = CreateCollisionResolver.resolve(otherOwner, otherHitBoxIndex);
        BlockState blockState = info.blockState();
        if (!info.create() || blockState == null) return;

        other.shouldShowDebugBoxWhenNonColldeWith = true;
        var hitBox = subPart.getHitBox(hitBoxIndex);
        BlockPos worldBlockPos = BlockPos.containing(worldContactPoint.x, worldContactPoint.y, worldContactPoint.z);
        float blockFriction = BlockCollisionUtil.getBlockFriction(blockState);
        float blockRollingFriction = BlockCollisionUtil.getBlockRollingFriction(blockState);
        ChunkAccess chunk = level.getChunkAt(worldBlockPos);
        float blockSlip = BlockCollisionUtil.getSlip(chunk, blockState, worldBlockPos);

        //摩擦计算（与 handleTerrainCollision 共用同一方法）
        float slipRatio = setupContactFriction(manifoldPointId, normal, contactVel, localContactPoint,
                hitBox, hitBoxIndex, blockFriction, blockRollingFriction, blockSlip);

        //子系统碰撞回调
        if (hitBox.subsystem != null) {
            hitBox.subsystem.onCollideWithBlock(
                    subPart.body, other, worldBlockPos, blockState, contactVel, normal,
                    worldContactPoint, impactAngle, hitBox, manifoldPointId);
        }

        //记录碰撞效果
        effectManager.recordLatestEffect(hitBoxIndex, blockState, contactVel, normal, worldContactPoint, slipRatio);
    }

    // ==================== 零件间碰撞处理 ====================

    /**
     * 两个 SubPart 之间的碰撞处理。
     * <p>调用子系统回调，计算恢复系数，基于碰撞能量对对方部件造成伤害。</p>
     */
    private void processPartCollision(PhysicsRigidBody other, PhysicsHost otherOwner,
                                      Vector3f normal, Vector3f worldContactPoint,
                                      Vector3f contactVel, int hitBoxIndex, int otherHitBoxIndex,
                                      float impactAngle, long manifoldPointId) {
        Level level = subPart.getLevel();
        if (!(otherOwner instanceof SubPart otherSubPart)) return;

        var hitBox = subPart.getHitBox(hitBoxIndex);
        HitBox otherHitBox = otherSubPart.getHitBox(otherHitBoxIndex);

        //调用子系统碰撞回调
        if (hitBox.subsystem != null) {
            hitBox.subsystem.onCollideWithPart(
                    subPart.body, other, contactVel, normal, worldContactPoint,
                    impactAngle, hitBox, otherHitBox, manifoldPointId);
        }

        if (contactVel.length() < 2f) return;

        //计算恢复系数和速度变化
        float contactNormalVel = contactVel.dot(normal);
        float restitution = (float) Math.sqrt(
                subPart.body.getRestitution() * other.getRestitution());
        ManifoldPoints.setCombinedRestitution(manifoldPointId, restitution);

        //未达到侵入深度的点不结算伤害（口径见 isImpactContact）
        if (!isImpactContact(manifoldPointId)) return;

        float deltaVel = (1 + restitution) * contactNormalVel * subPart.getEquivalentMass()
                / (subPart.getEquivalentMass() + otherSubPart.getEquivalentMass());
        //基于能量对对方部件造成伤害，伤害仅作用于对方
        float partDamage = 0.0005f * deltaVel * deltaVel * subPart.body.getMass();
        DamageSource source = createImpactSource(level, MMDamageTypes.PART_COLLISION);
        if (otherHitBox.modifyDamage(source, partDamage) > CollisionImpactModel.MIN_DELIVERED_DAMAGE) {
            BFDamageContext ctx = BFDamageContext.builder()
                    .source(source)
                    .baseDamage(partDamage)
                    .hitVelocity(SparkMathKt.toVec3(contactVel))
                    .hitPoint(SparkMathKt.toVec3(worldContactPoint))
                    .hitNormal(SparkMathKt.toVec3(normal))
                    // 伤害落在 otherSubPart 上，命中框必须是对方的：装甲、材质修正与子系统路由都以它为准
                    .penetration(partDamage)
                    .build();
            ctx.extensions().set(MMDamageExtensions.HIT_BOX, otherHitBox);
            BFDamageApi.hurt(otherSubPart, ctx);
        }
    }

    /** 直接来源取本零件的载具代理；责任实体取车控读数，读不到才回退到代理。 */
    private DamageSource createImpactSource(Level level, ResourceKey<DamageType> type) {
        if (level.isClientSide() || !(subPart.part.assembly instanceof VehicleCore vehicle)) {
            return level.damageSources().source(type);
        }
        MMVehicleEntity actor = vehicle.getActorEntity();
        if (actor != null && actor.isRemoved()) actor = null;
        LivingEntity controller = vehicle.getDrivingController();
        return level.damageSources().source(type, actor, controller != null ? controller : actor);
    }

    // ==================== 实体碰撞处理 ====================

    /**
     * 物理线程处理与生物实体的碰撞。
     * <p>计算碰撞能量在实体和部件之间的分配，造成伤害和击退（含多段连接质量影响）。</p>
     *
     * @param other 实体刚体
     * @param normal 实体指向零件的世界法线
     * @param worldContactPoint 零件侧世界接触点，单位为米
     * @param contactVel 接触点相对速度，单位为米每秒
     * @param hitBoxIndex 零件侧子形状索引
     * @param impactAngle 撞击角度，单位为度
     * @param manifoldPointId Bullet 原生接触点标识
     */
    private void processEntityCollision(PhysicsRigidBody other, Vector3f normal,
                                        Vector3f worldContactPoint, Vector3f contactVel,
                                        int hitBoxIndex, float impactAngle, long manifoldPointId) {
        Level level = subPart.getLevel();
        var otherOwner = PhysicsBodyExtensionKt.getOwner(other);
        //过滤无效实体（已死亡、载具乘客、已有冲量等）
        if (!(otherOwner instanceof LivingEntity livingEntity)
                || livingEntity.isRemoved()
                || livingEntity.isDeadOrDying()
                || livingEntity.hasImpulse
                || (livingEntity.getVehicle() instanceof MMVehicleEntity)) return;

        var hitBox = subPart.getHitBox(hitBoxIndex);
        var vel = subPart.getLinearVelocity();

        //子系统碰撞回调
        if (hitBox.subsystem != null) {
            hitBox.subsystem.onCollideWithEntity(
                    subPart.body, other, contactVel, normal, worldContactPoint,
                    impactAngle, hitBox, manifoldPointId);
        }

        //忽略相对速度过小的碰撞
        if (contactVel.subtract(PhysicsHelperKt.toBVector3f(livingEntity.getDeltaMovement().scale(20)))
                .length() < 2f) return;

        //未达到侵入深度的点不结算撞击（口径见 isImpactContact）
        if (!isImpactContact(manifoldPointId)) return;

        float contactNormalSpeed = vel.dot(normal);
        //计算等效质量（含连接部件影响）
        double entityMass = MassUtil.getEntityMass(livingEntity);
        double partMass = subPart.body.getMass();
        for (var connector : subPart.orderedConnectors()) {
            if (connector.hasPart())
                partMass += 0.3 * connector.attachedConnector.subPart.body.getMass();
        }
        partMass += 0.05 * (subPart.part.assembly.getTotalMass() - subPart.body.getMass());
        float restitution = (float) Math.sqrt(subPart.body.getRestitution());
        double miu = (entityMass * partMass / (partMass + entityMass));
        double contactEnergy = 0.5 * miu * contactNormalSpeed * contactNormalSpeed
                * (1 - restitution * restitution);
        float impulse = (float) miu * (1 + restitution) * contactNormalSpeed;
        Vector3f impulseVec = normal.mult(impulse);

        //对部件造成伤害
        float partDamage = (float) (0.2 * contactEnergy * miu / (250 * partMass));
        DamageSource source = level.damageSources().flyIntoWall();
        if (hitBox.modifyDamage(source, partDamage) > CollisionImpactModel.MIN_DELIVERED_DAMAGE) {
            BFDamageContext ctx = BFDamageContext.builder()
                    .source(level.damageSources().source(DamageTypes.FLY_INTO_WALL, livingEntity))
                    .baseDamage(partDamage)
                    .hitVelocity(SparkMathKt.toVec3(vel))
                    .hitPoint(SparkMathKt.toVec3(worldContactPoint))
                    .hitNormal(SparkMathKt.toVec3(normal))
                    .penetration(partDamage)
                    .build();
            ctx.extensions().set(MMDamageExtensions.HIT_BOX, hitBox);
            BFDamageApi.hurt(subPart, ctx);
        }

        //部件减速反冲
        subPart.getPhysicsLevel().submitDeduplicatedTask(
                subPart.part.uuid + "_" + subPart.name + "_entity_impulse", PPhase.PRE, () -> {
                    subPart.body.applyImpulse(impulseVec.mult(-0.3f),
                            worldContactPoint.subtract(subPart.body.getPhysicsLocation(null)));
                    return null;
                });

        //实体击退与伤害
        other.setLinearVelocity(other.getLinearVelocity(null)
                .add(impulseVec.mult((float) (1f / entityMass))));
        float damage = (float) (contactEnergy * miu / (250 * entityMass));
        // 在接触时确定归属，交给主线程后不再按新的乘员或载具归属重算。
        DamageSource impactSource = !level.isClientSide() && damage > 1
                ? createImpactSource(level, DamageTypes.FLY_INTO_WALL) : null;
        SparkLevel.submitDeduplicatedTask(level,
                livingEntity.getUUID() + "_entity_knockback", PPhase.PRE, () -> {
                    if (damage > 1) {
                        if (impactSource != null) livingEntity.hurt(impactSource, damage);
                        level.playSound(null, worldContactPoint.x, worldContactPoint.y, worldContactPoint.z,
                                net.minecraft.sounds.SoundEvents.PLAYER_ATTACK_KNOCKBACK,
                                net.minecraft.sounds.SoundSource.AMBIENT, 1f, 1f);
                    }
                    // 沿接触法线把实体推离部件（与上面给实体刚体的冲量同向）：
                    // 质量折算、m/s → 方块/tick 换算与击退抗性都在 KnockbackUtil 内
                    KnockbackUtil.applyImpulse(livingEntity, impulse, SparkMathKt.toVec3(normal));
                });
    }

}
