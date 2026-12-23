package io.github.sweetzonzi.machine_max.common.mech.nav;

import com.jme3.bounding.BoundingBox;
import com.jme3.bullet.collision.shapes.infos.ChildCollisionShape;
import com.jme3.math.Matrix3f;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.control.nav.VehicleFootprint;
import io.github.sweetzonzi.machine_max.common.mech.assembly.IPartAssembly;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.connector.JointAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AdvancedConnector;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.CarControllerSubsystem;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 从车控宿主子零件出发，沿刚性连接采集刚体簇并合成车控局部坐标系下的导航包络。
 *
 * <p>仅纳入与车控宿主通过 0 自由度刚性关节相连的子零件（排除炮塔回转环、俯仰炮管、
 * 铰链车门以及带悬挂/转向自由度的轮系），避免长炮管或开门动作把导航车身撑大；
 * 同时预留 {@value #DEFAULT_SAFETY_MARGIN} m 安全边距覆盖轮毂外扩与物理悬挂晃动。</p>
 *
 * <p>线程：服务端主线程读取同步位姿快照，随结构变化失效并懒重算。</p>
 */
public final class ChassisFootprintResolver {

    /** 给多圆包络预留的安全边距（m）：吸收轮子外扩、侧偏与物理接触余量。 */
    public static final double DEFAULT_SAFETY_MARGIN = 0.25;

    /** 判定关节轴锁定（无自由度）的限位容差。 */
    private static final float RIGID_LIMIT_EPSILON = 1.0e-4f;

    /** 车体净空高度下限（m）。 */
    private static final double MIN_CLEARANCE_HEIGHT = 1.0;

    /**
     * 缓存的底盘局部包络与净空信息。
     *
     * @param footprint 相对车控控制点的 2D 多圆包络
     * @param clearanceHeight 车体总高度（m），用于门洞与树冠净空检查
     * @param bottomOffsetY 底盘局部最低 Y 相对车控宿主原点的偏移（m，通常为负）
     * @param clusterSize 纳入计算的刚性刚体簇子零件数量
     */
    public record ChassisProfile(
            VehicleFootprint footprint,
            double clearanceHeight,
            double bottomOffsetY,
            int clusterSize) {
    }

    private ChassisFootprintResolver() {
    }

    /**
     * 计算指定车控所属刚性连接刚体簇在车控宿主局部坐标系下的 AABB 与多圆包络。
     *
     * @param controller 载具的车控子系统
     * @return 底盘导航档案
     */
    public static ChassisProfile resolve(CarControllerSubsystem controller) {
        SubPart host = controller.getSubPart();
        Set<SubPart> cluster = collectRigidCluster(host);

        Vector3f hostPos = host.getPosition();
        Quaternion hostRot = host.getRotation();
        Quaternion invHostRot = hostRot.inverse().normalizeLocal();
        Matrix3f invHostMat = invHostRot.toRotationMatrix();

        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        boolean found = false;

        Vector3f deltaPos = new Vector3f();
        Vector3f relBodyPos = new Vector3f();
        Vector3f childOffset = new Vector3f();
        Vector3f boxMin = new Vector3f();
        Vector3f boxMax = new Vector3f();
        Quaternion childRot = new Quaternion();
        BoundingBox box = new BoundingBox();

        for (SubPart sub : cluster) {
            if (sub.isRemoved || sub.collisionShape == null) {
                continue;
            }
            Vector3f subPos = sub.getPosition();
            Quaternion subRot = sub.getRotation();
            if (!isFinite(subPos) || !isFinite(subRot)) {
                continue;
            }
            Quaternion relBodyRot = invHostRot.mult(subRot);
            Matrix3f relBodyMat = relBodyRot.toRotationMatrix();
            deltaPos.set(subPos).subtractLocal(hostPos);
            invHostMat.mult(deltaPos, relBodyPos);

            for (ChildCollisionShape child : sub.collisionShape.listChildren()) {
                child.copyOffset(childOffset);
                relBodyMat.mult(childOffset, childOffset).addLocal(relBodyPos);
                child.copyRotation(childRot);
                Quaternion relChildRot = relBodyRot.mult(childRot);
                child.getShape().boundingBoxWithoutRecalculate(childOffset, relChildRot.toRotationMatrix(), box);
                box.getMin(boxMin);
                box.getMax(boxMax);
                if (!isFinite(boxMin) || !isFinite(boxMax)) {
                    continue;
                }
                minX = Math.min(minX, boxMin.x);
                minY = Math.min(minY, boxMin.y);
                minZ = Math.min(minZ, boxMin.z);
                maxX = Math.max(maxX, boxMax.x);
                maxY = Math.max(maxY, boxMax.y);
                maxZ = Math.max(maxZ, boxMax.z);
                found = true;
            }
        }

        Vec3 center = controller.getComputedSteeringCenter();
        if (!found || maxX <= minX || maxZ <= minZ) {
            VehicleFootprint fallback = new VehicleFootprint(1.2, 1.2, 0.8, DEFAULT_SAFETY_MARGIN);
            return new ChassisProfile(fallback, 1.8, -0.5, cluster.size());
        }
        VehicleFootprint footprint = VehicleFootprint.fromLocalBounds(
                minX, maxX, minZ, maxZ, center.x, center.z, DEFAULT_SAFETY_MARGIN);
        double height = Math.max(MIN_CLEARANCE_HEIGHT, (maxY - minY) + 0.35);
        return new ChassisProfile(footprint, height, minY, cluster.size());
    }

    /**
     * 从 {@code root} 出发做 BFS，收集与它刚性相连的整簇子零件。
     *
     * <p>相邻两个子零件之间必须至少存在一条已配对的 0 自由度刚性边，且不存在任何可动边
     * （例如铰链门即使被锁扣扣住也带有一条可动铰链边，因此不会被并入刚性底盘）。</p>
     *
     * @param root 起始子零件（车控宿主）
     * @return 包含 {@code root} 的刚性连通子零件集合
     */
    public static Set<SubPart> collectRigidCluster(SubPart root) {
        Set<SubPart> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        visited.add(root);
        IPartAssembly assembly = root.part == null ? null : root.part.assembly;
        ArrayDeque<SubPart> queue = new ArrayDeque<>();
        queue.add(root);

        while (!queue.isEmpty()) {
            SubPart current = queue.poll();
            // 按对侧 SubPart 聚合平行边：同时记录是否见到刚性边与是否见到可动边
            Map<SubPart, Boolean> rigidCandidate = new IdentityHashMap<>();
            for (AbstractConnector end : current.orderedConnectors()) {
                AbstractConnector other = end.attachedConnector;
                if (other == null || other.attachedConnector != end) {
                    continue;
                }
                SubPart neighbor = other.subPart;
                if (neighbor == null || neighbor == current || neighbor.isRemoved || visited.contains(neighbor)) {
                    continue;
                }
                if (assembly != null && (neighbor.part == null || neighbor.part.assembly != assembly)) {
                    continue;
                }
                boolean edgeRigid = isRigidEdge(end, other);
                if (!edgeRigid) {
                    rigidCandidate.put(neighbor, Boolean.FALSE);
                } else {
                    rigidCandidate.putIfAbsent(neighbor, Boolean.TRUE);
                }
            }
            for (Map.Entry<SubPart, Boolean> entry : rigidCandidate.entrySet()) {
                if (Boolean.TRUE.equals(entry.getValue()) && visited.add(entry.getKey())) {
                    queue.add(entry.getKey());
                }
            }
        }
        return visited;
    }

    /**
     * 判断一对已配对的连接点是否构成 0 自由度刚性关节。
     *
     * <p>与 {@code AbstractConnector#adjustJoint} 口径一致：无高级连接点时六轴默认全锁；
     * 有高级连接点时，若 {@code jointAttrs} 中任意轴被放开（{@code lower > upper} 或 {@code upper - lower > eps}）
     * 则视为可动关节。</p>
     */
    public static boolean isRigidEdge(AbstractConnector a, AbstractConnector b) {
        AdvancedConnector drive = a instanceof AdvancedConnector adv ? adv
                : (b instanceof AdvancedConnector adv ? adv : null);
        if (drive == null) {
            return true;
        }
        Map<String, JointAttr> jointAttrs = drive.attr.getJointAttrs();
        if (jointAttrs == null || jointAttrs.isEmpty()) {
            return true;
        }
        for (JointAttr preset : jointAttrs.values()) {
            if (preset == null) {
                continue;
            }
            Float lower = preset.lowerLimit();
            Float upper = preset.upperLimit();
            if (lower == null && upper == null) {
                continue;
            }
            float lo = lower == null ? 0.0f : lower;
            float hi = upper == null ? 0.0f : upper;
            // Bullet New6Dof 中 lo > hi 代表无限自由轴（如轮轴、无限回转炮塔），hi - lo > eps 代表有限行程轴
            if (lo > hi || Math.abs(hi - lo) > RIGID_LIMIT_EPSILON || Math.abs(lo) > RIGID_LIMIT_EPSILON) {
                return false;
            }
        }
        return true;
    }

    private static boolean isFinite(Vector3f v) {
        return Float.isFinite(v.x) && Float.isFinite(v.y) && Float.isFinite(v.z);
    }

    private static boolean isFinite(Quaternion q) {
        return Float.isFinite(q.getX()) && Float.isFinite(q.getY())
                && Float.isFinite(q.getZ()) && Float.isFinite(q.getW());
    }
}
