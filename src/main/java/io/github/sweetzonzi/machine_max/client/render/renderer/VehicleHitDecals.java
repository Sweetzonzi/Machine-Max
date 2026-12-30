package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.ODecal;
import cn.solarmoon.spark_core.animation.model.surface.*;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.MachineMax;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4d;

import java.lang.ref.WeakReference;
import java.util.*;

/**
 * 客户端渲染线程将刚体局部接触投到当前外观。每张图案只裁剪一次，逐帧变换由 Spark 的骨骼绑定负责。
 * 弱键和弱模型引用避免任务持有离开世界的部件，普通部件未中弹时不分配投影状态。
 */
public final class VehicleHitDecals {
    private static final int PER_FRAME = 8;
    private static final int PER_MARK_TRIANGLES = 512;
    private static final int PER_PART_TRIANGLES = 4096;
    private static final Map<SubPart, VehicleHitDecals> ACTIVE = new WeakHashMap<>();
    private static int remaining;
    private static boolean warned;

    private WeakReference<ModelInstance> instance = new WeakReference<>(null);
    private List<HitDecal> records = List.of();
    private final List<UUID> bindings = new ArrayList<>();
    private int triangles;

    private VehicleHitDecals() {}

    /** 主画面开始时重置投影预算，阴影与离屏绘制不消费预算。 */
    static void beginFrame() {
        remaining = PER_FRAME;
    }

    /**
     * 渲染线程先核对各子件队列，再按整件剩余面数和本帧预算投影。
     * @param part 当前已挂入的实车部件。
     * @param model 正在提交的底模实例。
     * @param partialTick 与底模相同的插值时刻。
     */
    static void prepare(RegularPart part, ModelInstance model, float partialTick) {
        int total = 0;
        boolean pending = false;
        for (var sub : part.subParts.values()) {
            var hits = sub.getHitDecals();
            var state = ACTIVE.get(sub);
            if (state == null) {
                if (hits.isEmpty()) continue;
                state = new VehicleHitDecals();
                ACTIVE.put(sub, state);
            }
            if (state.records != hits || state.instance.get() != model) state.reconcile(model, hits);
            if (hits.isEmpty()) ACTIVE.remove(sub);
            total += state.triangles;
            pending |= state.bindings.size() < hits.size();
        }
        if (!pending || remaining == 0 || total >= PER_PART_TRIANGLES || model.getOrigin().getBones().isEmpty()) return;
        for (var sub : part.subParts.values()) {
            var state = ACTIVE.get(sub);
            if (state == null) continue;
            while (state.bindings.size() < state.records.size()) {
                if (remaining == 0 || total >= PER_PART_TRIANGLES) return;
                var hit = state.records.get(state.bindings.size());
                state.bindings.add(null);
                if (!(hit instanceof HitDecal.Pose pose)) continue;
                remaining--;
                try {
                    var decal = project(sub, model, pose, partialTick);
                    if (decal == null) continue;
                    int count = triangleCount(decal);
                    if (count > PER_MARK_TRIANGLES || total + count > PER_PART_TRIANGLES) continue;
                    UUID id = UUID.randomUUID();
                    model.addDecal(id, decal);
                    state.bindings.set(state.bindings.size() - 1, id);
                    state.triangles += count;
                    total += count;
                } catch (IllegalArgumentException ex) {
                    if (!warned) {
                        warned = true;
                        MachineMax.LOGGER.warn("跳过无效的载具弹痕投影 {}", sub.name, ex);
                    }
                }
            }
        }
    }

    /** 渲染线程按记录实例保留队首出队后的绑定。迟到弹种填入中间位置时重投后缀以保持覆盖次序。
     * @param model 当前模型，资源重载时可能带有重建后的网格
     * @param hits 子件当前的不可变队列
     */
    private void reconcile(ModelInstance model, List<HitDecal> hits) {
        boolean same = instance.get() == model;
        int keep = 0;
        triangles = 0;
        for (int i = 0; i < bindings.size(); i++) {
            var id = bindings.get(i);
            var bound = id == null ? null : model.getDecal(id);
            if (keep < hits.size() && records.get(i) == hits.get(keep) && (same || bound != null)) {
                bindings.set(keep++, id);
                if (bound != null) triangles += triangleCount(bound);
            } else if (bound != null) {
                model.removeDecal(id);
            }
        }
        bindings.subList(keep, bindings.size()).clear();
        records = hits;
        if (!same) instance = new WeakReference<>(model);
    }

    /** 统计一个图案在所有接收骨骼上生成的三角形总数。 */
    private static int triangleCount(ModelDecal decal) {
        int count = 0;
        for (var bone : decal.getBones()) {
            if (bone.getMesh() != null) count += bone.getMesh().getTriangleIndices().size() / 3;
        }
        return count;
    }

    /**
     * 渲染线程以参考刚体为公共空间，沿入射方向找本部件最先接触的可见正面。各子件使用各自绘制时的模型根，
     * 通过同一个投影盒裁剪，模型空隙不吸附到附近骨骼。此方法不登记实例或修改存档。
     * @param reference 持有弹痕的子件。
     * @param model 该部件的当前模型。
     * @param hit 相对参考刚体的局部位姿及尺寸。
     * @param partialTick 与绘制匹配的插值时刻。
     * @return 合并后的单张贴花，无有效接收面时返回 null。
     */
    public static @Nullable ModelDecal project(SubPart reference, ModelInstance model, HitDecal.Pose hit, float partialTick) {
        if (reference.isRemoved || !hit.valid()) return null;
        var part = reference.part;
        var worldToBody = new Matrix4d(reference.getWorldPositionMatrix(partialTick)).invertAffine();
        if (!worldToBody.isFinite()) return null;

        var roots = new LinkedHashMap<SubPart, Matrix4d>();
        var excluded = new HashSet<String>();
        double reach = 1;
        for (var sub : part.subParts.values()) {
            if (sub.isRemoved) continue;
            excluded.addAll(sub.attr.hitBoxes.keySet());
            var root = new Matrix4d(sub.attr.getRenderModelToBodyLocal(part.variant, model, partialTick));
            if (sub != reference) {
                root = new Matrix4d(worldToBody).mul(new Matrix4d(sub.getWorldPositionMatrix(partialTick))).mul(root);
            }
            if (!root.isFinite() || Math.abs(root.determinant3x3()) < 1e-12) continue;
            roots.put(sub, root);
            var box = sub.getRenderBoundingBox();
            if (box != null) {
                reach = Math.max(reach, box.getCenter().distanceTo(reference.getPresentationPosition())
                        + box.getXsize() + box.getYsize() + box.getZsize());
            }
            for (var bone : sub.getBones().values()) if (bone.getShouldGlow()) excluded.add(bone.getName());
        }

        var d = hit.incomingLocal().normalize();
        var span = d.scale(reach + hit.pointLocal().length());
        var from = hit.pointLocal().subtract(span);
        var to = hit.pointLocal().add(span);
        SurfaceHit closest = null;
        for (var entry : roots.entrySet()) {
            var surface = ModelSurfaceQuery.raycast(model, entry.getValue(), from, to, partialTick,
                    excluded, entry.getKey().getBones().keySet());
            if (surface != null && (closest == null || surface.getSegmentFraction() < closest.getSegmentFraction())) {
                closest = surface;
            }
        }
        if (closest == null) return null;

        var normal = closest.getGeometricNormalR();
        var tangent = d.subtract(normal.scale(d.dot(normal)));
        double tilt = Math.min(1, tangent.length());
        var origin = new ODecal(hit.texture(), hit.width(), hit.height(), .04);
        var projector = ModelDecalProjection.projectorAtHit(closest);
        if (tilt < .01) {
            projector.rotateZ(hit.roll());
        } else {
            // 将贴图长轴 +Y 对齐表面切向，避免用相机方向决定跳弹划痕。
            var y = tangent.normalize();
            var x = y.cross(normal);
            projector.m00(x.x).m01(x.y).m02(x.z).m10(y.x).m11(y.y).m12(y.z);
        }

        List<BoneDecal> pieces = new ArrayList<>();
        for (var entry : roots.entrySet()) {
            var local = entry.getValue().invertAffine().mul(projector);
            var segment = ModelDecalProjection.project(origin, model, local, partialTick,
                    excluded, entry.getKey().getBones().keySet());
            if (segment != null) pieces.addAll(segment.getBones());
        }
        return pieces.isEmpty() ? null : new ModelDecal(origin, pieces);
    }
}
