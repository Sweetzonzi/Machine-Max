package io.github.sweetzonzi.machine_max.common.mech.part.damage;

import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.util.PPhase;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Quatd;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileManager;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ThreadLocalRandom;

/**
 * 装甲板后崩落（产片）的判定与生成。
 *
 * <p>{@link SubPartDamageHandler#hurt} 在入口事件获准后、履带扣除耐久前调用 {@link #judge}。
 * 按材质的 {@code armor.spall} 配置算出片数与出射速度，把命中几何冻结成零件局部坐标，
 * 再把生成交给物理线程的 {@code PPhase.PRE} 任务。判定本身不发射任何实体，也不重算穿甲。</p>
 *
 * <p>数量只用一条连续曲线：{@code N_full = full_fragments_per_10_mm × t / 10}、
 * {@code r = k × P_eff / A_eff}、{@code 比例 = clamp((r - start_ratio) / (full_ratio - start_ratio), 0, 1)}，
 * 取整后按 {@link #MAX_FRAGMENTS_PER_BURST} 截平。用哪种破片由材质给，厚箱可以通过命中箱的装甲覆写
 * 换成另一种（数据在内容里，代码不按厚度判档）。
 * 产片不要求实际击穿，也不按来源或代数豁免：破片自己命中下一层板时按那一次命中的 {@code r} 继续判定。</p>
 *
 * <p>本类不改动 BallisticsFramework：可用数据全部来自 {@link BFDamageContext} 与
 * {@link SubPart} 已有的护甲接口。</p>
 */
public final class ArmorSpall {

    /** 10 mm 片数计量单位（mm）。 */
    private static final float FRAGMENTS_PER_UNIT_MM = 10f;

    /** 所有材质共用的破片满速阈值，取入射有效穿深（mm RHA）。 */
    private static final float FULL_SPEED_PENETRATION = 80f;

    /**
     * 单束片数上限。
     *
     * <p>数量曲线对物理厚度是线性的，冷战中期的厚铸钢炮塔与重甲首下过穿时会给出几十片一束。
     * 上限把这一端截平，让一束的物理与渲染开销有固定天花板。二战前后的钢板落在 75 mm 以内，
     * 按 4 片/10 mm 仍远低于上限，薄板的片数不受影响。</p>
     */
    private static final int MAX_FRAGMENTS_PER_BURST = 30;

    /** 散布锥半角上限（rad）：留出余量，保证方向留在装甲背侧半空间。 */
    private static final float MAX_CONE_HALF_ANGLE = (float) (Math.PI / 2 - 1e-3);

    private ArmorSpall() {
    }

    /**
     * 判定一次已接受的命中是否产片，并把生成请求投递给物理线程。
     *
     * <p>只在命中入口之后调用一次：入口事件取消的命中不会走到这里，因此"取消即不产片"不在本方法内
     * 重复判定。零耐久伤害的命中照常参与——能否产片与金额无关。</p>
     *
     * <p><b>调用线程：</b>命中发生线程（主线程或物理线程）。本方法只读协议上下文与宿主位姿，
     * 不操作物理体。</p>
     *
     * @param host 被命中的子零件（产片方）
     * @param ctx  本次命中的最终上下文（已含事件订阅方的修改）
     */
    public static void judge(SubPart host, BFDamageContext ctx) {
        if (host.level.isClientSide()) return;
        // 没有接触几何的兜底伤害不产片：命中箱只从上下文取，不退到"最强碰撞箱"
        HitBox hitBox = ctx.extensions().get(MMDamageExtensions.HIT_BOX);
        if (hitBox == null) return;
        MaterialAttr.SpallAttr spall = host.armorMaterial(hitBox).armor().spall();
        if (!spall.usable()) return;
        ResourceLocation projectileKey = spall.projectileId();
        if (projectileKey == null) return;
        if (!(ProjectileType.get(host.level, projectileKey) instanceof BallisticProjectileType type)) return;

        float effectivePenetration = host.modifyPenetration(ctx);
        float effectiveArmor = host.getRHA(ctx);
        if (!Float.isFinite(effectivePenetration) || !Float.isFinite(effectiveArmor)) return;
        if (!(effectivePenetration > 0f) || !(effectiveArmor > 0f)) return;
        float multiplier = ctx.extensions().get(MMDamageExtensions.SPALL_PENETRATION_MULTIPLIER);
        if (!Float.isFinite(multiplier) || multiplier < 0f) return;

        float thicknessMm = host.armorThicknessMm(hitBox);
        if (!Float.isFinite(thicknessMm) || !(thicknessMm > 0f)) return;
        float relative = multiplier * effectivePenetration / effectiveArmor;
        int count = capBurst(rollFragments(expectedFragments(
                spall.fullFragmentsPer10Mm(), thicknessMm, relative, spall.startRatio(), spall.fullRatio())));
        if (count <= 0) return;

        Vector3f direction = launchDirection(ctx.hitVelocity(), ctx.hitNormal());
        if (direction == null) return;
        Pose pose = Pose.of(host.body);
        if (pose == null) return;
        Vector3f localPoint = pose.pointToLocal(ctx.hitPoint());
        Vector3f localDirection = pose.directionToLocal(direction);
        if (localPoint == null || localDirection == null) return;

        float speed = fragmentSpeed(type.getBaseVelocity(), effectivePenetration);
        if (!(speed > 0f) || !Float.isFinite(speed)) return;
        Burst burst = new Burst(
                (ServerLevel) host.level, host, projectileKey, count, speed,
                localPoint, localDirection, hitBox.getAttr().getId(), ctx.source().getEntity());
        host.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            create(burst);
            return null;
        });
    }

    /**
     * 期望片数：先用物理厚度把「每 10 mm 满额片数」换算成本层的满额片数，再按相对穿深在两条比值之间直线取比例。
     *
     * <p>{@code N_full = full_fragments_per_10_mm × t / 10}、
     * {@code 比例 = clamp((r - start_ratio) / (full_ratio - start_ratio), 0, 1)}、
     * {@code N_avg = N_full × 比例}。厚度与等效装甲是两个量：{@code t} 只进 {@code N_full}，
     * {@code A_eff} 只进 {@code r}，不能互相顶替。</p>
     *
     * @param fragmentsPer10Mm 每 10 mm 物理厚度的满额片数（非负）
     * @param thicknessMm      本装甲层物理厚度（mm）
     * @param relative         相对穿深 {@code r = k × P_eff / A_eff}（无量纲）
     * @param startRatio       起产比值
     * @param fullRatio        满额比值，必须大于 {@code startRatio}
     * @return 期望片数（含小数，未按单束上限截平）；输入不可用时为 0
     */
    static float expectedFragments(float fragmentsPer10Mm, float thicknessMm, float relative,
                                   float startRatio, float fullRatio) {
        if (!Float.isFinite(fragmentsPer10Mm) || fragmentsPer10Mm <= 0f) return 0f;
        if (!Float.isFinite(thicknessMm) || thicknessMm <= 0f) return 0f;
        if (!Float.isFinite(relative) || !Float.isFinite(startRatio) || !Float.isFinite(fullRatio)) return 0f;
        if (!(fullRatio > startRatio)) return 0f;
        float fullCount = fragmentsPer10Mm * (thicknessMm / FRAGMENTS_PER_UNIT_MM);
        float progress = Math.clamp((relative - startRatio) / (fullRatio - startRatio), 0f, 1f);
        return fullCount * progress;
    }

    /**
     * 出射速度：达到设定入射穿深给满速，不足按比例给。
     *
     * <p>{@code v = base_velocity × min(1, P_eff / P_full_speed)}。破片初速因此只看入射有效穿深，
     * 不看板厚、相对穿深或出片比例；崩落倍率也不抬初速。</p>
     *
     * @param baseVelocity       破片弹种的参考速度（m/s）
     * @param effectivePenetration 目标修正后的入射有效穿深（mm RHA）
     * @return 出射速度（m/s）；输入不可用时为 0
     */
    static float fragmentSpeed(float baseVelocity, float effectivePenetration) {
        if (!Float.isFinite(baseVelocity) || baseVelocity <= 0f) return 0f;
        if (!Float.isFinite(effectivePenetration) || effectivePenetration <= 0f) return 0f;
        return baseVelocity * Math.clamp(effectivePenetration / FULL_SPEED_PENETRATION, 0f, 1f);
    }

    /**
     * 把期望片数取整：整数部分固定给，小数部分抽一次决定是否多给一片。
     *
     * <p>没有保底一片、不累积小数、抽到零也不重抽，因此长期平均等于期望值。</p>
     *
     * @param expected 期望片数（非负，可含小数）
     * @return 本次这一束实际要生成的片数；输入非正或非有限时为 0
     */
    static int rollFragments(float expected) {
        if (!(expected > 0f) || !Float.isFinite(expected)) return 0;
        int whole = (int) Math.floor(expected);
        float fraction = expected - whole;
        if (fraction > 0f && ThreadLocalRandom.current().nextFloat() < fraction) whole++;
        return whole;
    }

    /**
     * 把取整后的片数收到单束上限以内。
     *
     * <p>上限只削掉曲线在厚板一端的取值，不改变曲线形状：不超过
     * {@link #MAX_FRAGMENTS_PER_BURST} 的片数原样返回，超过的按上限给。</p>
     *
     * @param count 取整后的片数
     * @return 落在 {@code [0, MAX_FRAGMENTS_PER_BURST]} 内的片数；非正输入为 0
     */
    static int capBurst(int count) {
        if (count <= 0) return 0;
        return Math.min(count, MAX_FRAGMENTS_PER_BURST);
    }

    /**
     * 出射基准方向：取入射方向（弹体继续前进的一侧），没有入射速度时退回命中法线的反面。
     *
     * @param travel 入射速度矢量（可为零向量）
     * @param normal 命中面法线，指向面外侧（可为零向量）
     * @return 单位方向；两项都不可用时为 {@code null}
     */
    @Nullable
    private static Vector3f launchDirection(Vec3 travel, Vec3 normal) {
        if (isUsable(travel)) {
            return new Vector3f((float) travel.x, (float) travel.y, (float) travel.z).normalize();
        }
        if (isUsable(normal)) {
            return new Vector3f((float) -normal.x, (float) -normal.y, (float) -normal.z).normalize();
        }
        return null;
    }

    /** 矢量是否可以定方向：有限且长度不为零。 */
    private static boolean isUsable(Vec3 vector) {
        return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z)
                && vector.lengthSqr() > 1e-8;
    }

    /**
     * 在物理线程创建并注册这一束破片。
     *
     * <p>执行时重新读一次宿主位姿，把冻结的局部几何还原到世界坐标；零件已移除、换了维度或已离开
     * 物理世界时丢弃请求，不改投其他零件。片数、速度与方向分布沿用判定时的结论，不重算穿甲、材质或片数。</p>
     *
     * <p>生成点就是命中点：破片生在装甲面上、朝材料内部前进，产生它的那个命中区由
     * {@link ProjectileManager#markPenetrated} 豁免，其余几何（同件内构、隔板、同车其他命中面）
     * 全部保留命中资格。</p>
     *
     * <p><b>调用线程：</b>物理线程（{@code PPhase.PRE} 任务）。</p>
     *
     * @param burst 判定阶段冻结的生成请求
     */
    private static void create(Burst burst) {
        SubPart host = burst.host();
        ServerLevel level = burst.level();
        if (host.isRemoved() || host.level != level || !host.body.isInWorld()) return;
        if (!(ProjectileType.get(level, burst.projectileKey()) instanceof BallisticProjectileType type)) return;
        Pose pose = Pose.of(host.body);
        if (pose == null) return;
        Vector3f origin = pose.pointToWorld(burst.localPoint());
        Vector3f direction = pose.directionToWorld(burst.localDirection());
        if (origin == null || direction == null) return;
        direction = direction.normalize();

        ProjectileManager manager = ObjectManager.getOrCreateProjectileManager(level);
        float coneHalfAngle = Math.min(type.getBaseAccuracyMil() / 1000f, MAX_CONE_HALF_ANGLE);
        Entity owner = burst.owner();
        // 起步自碰撞豁免：破片就在命中面上出生，这一发从此不再对产生它的那个命中区判定。
        // 键的两个分量与命中管线由碰撞结果构造的完全一致（刚体主人 + 命中箱 id），
        // 因此同件其他命中面、隔板与模块全部保留命中资格
        PenetrationKey originKey = new PenetrationKey(host, burst.zoneId());
        for (int i = 0; i < burst.count(); i++) {
            Vector3f aim = BallisticProjectileType.spreadDirection(direction, coneHalfAngle, coneHalfAngle);
            BallisticProjectile projectile = type.create(level, origin, aim.mult(burst.speed()), owner);
            projectile.markArmorSpall();
            manager.markPenetrated(projectile.getId(), originKey);
        }
    }

    /**
     * 判定阶段冻结的一次生成请求。
     *
     * <p>几何按零件局部坐标冻结：提交与执行之间载具自身的运动属于预期内，破片应跟随原命中层而不是
     * 停在冻结瞬间的世界坐标。命中法线只在判定时用于定背侧方向，冻结后没有读数，因此不进本记录。</p>
     *
     * @param level           命中时所在的服务端维度
     * @param host            产片的子零件
     * @param projectileKey   破片弹种 ID
     * @param count           本束片数（已取整）
     * @param speed           出射速度（m/s）
     * @param localPoint      命中点在零件局部坐标下的取值（相对刚体质心）
     * @param localDirection  出射基准方向在零件局部坐标下的取值（单位向量）
     * @param zoneId          命中箱的伤害分组键，用于起步自碰撞豁免
     * @param owner           责任方，继承自伤害来源
     */
    private record Burst(
            ServerLevel level,
            SubPart host,
            ResourceLocation projectileKey,
            int count,
            float speed,
            Vector3f localPoint,
            Vector3f localDirection,
            String zoneId,
            @Nullable Entity owner
    ) {
    }

    /**
     * 一次命中时刻的宿主刚体位姿，读写都走双精度入口。
     *
     * <p>用 {@code getPhysicsLocationDp} / {@code getPhysicsRotationDp}：世界坐标在远处时 float 间距
     * 远大于零件的局部尺寸，先在 double 域做减法再窄化，局部偏移才保得住精度。不使用
     * {@code stateOf(body)}（只在主线程 tick 更新）与逐 tick 缓存的 {@code transform}。</p>
     *
     * @param location 刚体质心世界坐标（双精度）
     * @param rotation 刚体姿态（局部到世界）
     */
    private record Pose(Vec3d location, Quatd rotation) {

        /**
         * 读取宿主刚体当前位姿。
         *
         * @param body 宿主刚体
         * @return 位姿；任一分量非有限时为 {@code null}
         */
        @Nullable
        static Pose of(PhysicsRigidBody body) {
            Vec3d location = new Vec3d();
            Quatd rotation = new Quatd();
            body.getPhysicsLocationDp(location);
            body.getPhysicsRotationDp(rotation);
            if (!isFinite(location) || !isFinite(rotation)) return null;
            return new Pose(location, rotation);
        }

        /** 世界点 → 零件局部点（相对刚体质心）。非有限输入返回 {@code null}。 */
        @Nullable
        Vector3f pointToLocal(Vec3 world) {
            if (!isFinite(world)) return null;
            Vec3d relative = new Vec3d(world.x - location.x, world.y - location.y, world.z - location.z);
            Vec3d local = rotation.inverse().mult(relative);
            return toJme(local);
        }

        /** 零件局部点 → 世界点。非有限输入返回 {@code null}。 */
        @Nullable
        Vector3f pointToWorld(Vector3f local) {
            if (!isFinite(local)) return null;
            Vec3d world = rotation.mult(new Vec3d(local.x, local.y, local.z));
            return toJme(world.add(location));
        }

        /** 世界方向 → 零件局部方向。非有限输入返回 {@code null}。 */
        @Nullable
        Vector3f directionToLocal(Vector3f world) {
            if (!isFinite(world)) return null;
            return toJme(rotation.inverse().mult(new Vec3d(world.x, world.y, world.z)));
        }

        /** 零件局部方向 → 世界方向。非有限输入返回 {@code null}。 */
        @Nullable
        Vector3f directionToWorld(Vector3f local) {
            if (!isFinite(local)) return null;
            return toJme(rotation.mult(new Vec3d(local.x, local.y, local.z)));
        }

        private static boolean isFinite(Vec3d vector) {
            return Double.isFinite(vector.x) && Double.isFinite(vector.y) && Double.isFinite(vector.z);
        }

        private static boolean isFinite(Quatd quaternion) {
            return Double.isFinite(quaternion.x) && Double.isFinite(quaternion.y)
                    && Double.isFinite(quaternion.z) && Double.isFinite(quaternion.w);
        }

        @Nullable
        private static Vector3f toJme(Vec3d vector) {
            if (!isFinite(vector)) return null;
            return new Vector3f((float) vector.x, (float) vector.y, (float) vector.z);
        }

        private static boolean isFinite(Vec3 world) {
            return Double.isFinite(world.x) && Double.isFinite(world.y) && Double.isFinite(world.z);
        }

        private static boolean isFinite(Vector3f vector) {
            return Float.isFinite(vector.x) && Float.isFinite(vector.y) && Float.isFinite(vector.z);
        }
    }
}








