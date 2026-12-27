package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.ODecal;
import cn.solarmoon.spark_core.animation.model.surface.*;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.HitDecal;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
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
    private static final ResourceLocation SMALL_HOLE = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/decals/penetration_8.png");
    private static final ResourceLocation LARGE_HOLE = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/decals/penetration_16.png");
    private static final ResourceLocation SMALL_SCUFF = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/decals/impact_8.png");
    private static final ResourceLocation LARGE_SCUFF = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "textures/decals/impact_16.png");
    private static final Map<RegularPart, VehicleHitDecals> ACTIVE = new WeakHashMap<>();
    private static int remaining;
    private static boolean warned;

    private WeakReference<ModelInstance> instance = new WeakReference<>(null);
    private List<HitDecal> records = List.of();
    private int processed;
    private int triangles;

    private VehicleHitDecals() {}

    /**
     * 渲染线程按投影短边选择 Builtin 的弹痕，跳弹沿长边拉伸并与挡停共用白痕。
     * @param result 服务端的穿甲判定。
     * @param width 投影短边，单位为方块。
     * @return 短边达到 0.25 方块时使用 16 像素图案，否则使用 8 像素图案。
     */
    static ResourceLocation textureFor(PenetrationResult result, double width) {
        if (result == PenetrationResult.PENETRATED) return width < .25 ? SMALL_HOLE : LARGE_HOLE;
        return width < .25 ? SMALL_SCUFF : LARGE_SCUFF;
    }

    /** 主画面开始时重置投影预算，阴影与离屏绘制不消费预算。 */
    static void beginFrame() {
        remaining = PER_FRAME;
    }

    /**
     * 在当前部件首次正常绘制前核对顺序，按剩余帧预算处理待投影记录。
     * @param part 当前已挂入的实车部件。
     * @param model 正在提交的底模实例。
     * @param partialTick 与底模相同的插值时刻。
     */
    static void prepare(RegularPart part, ModelInstance model, float partialTick) {
        var hits = part.getHitDecals();
        var state = ACTIVE.get(part);
        if (state == null) {
            if (hits.isEmpty()) return;
            state = new VehicleHitDecals();
            ACTIVE.put(part, state);
        }
        if (state.records != hits || state.instance.get() != model) state.reconcile(model, hits);
        if (hits.isEmpty()) {
            ACTIVE.remove(part);
            return;
        }
        if (state.processed >= hits.size() || remaining == 0 || model.getOrigin().getBones().isEmpty()) return;
        while (state.processed < hits.size() && remaining > 0) {
            var hit = hits.get(state.processed++);
            remaining--;
            try {
                var decal = project(part, model, hit, partialTick);
                if (decal == null) continue;
                int count = triangleCount(decal);
                if (count > PER_MARK_TRIANGLES || state.triangles + count > PER_PART_TRIANGLES) continue;
                model.addDecal(hit.id(), decal);
                state.triangles += count;
            } catch (IllegalArgumentException ex) {
                if (!warned) {
                    warned = true;
                    MachineMax.LOGGER.warn("跳过无效的载具弹痕投影 {}", hit.id(), ex);
                }
            }
        }
    }

    /**
     * 复用顺序正确的已处理记录。中间缺项或重排时只重新投影受影响的后缀，装饰贴花独立保留。
     * @param model 当前模型，资源重载时可能已携带重建后的骨骼网格。
     * @param hits 部件发布的有序只读列表。
     */
    private void reconcile(ModelInstance model, List<HitDecal> hits) {
        boolean same = instance.get() == model;
        int keep = 0;
        triangles = 0;
        for (int i = 0; i < processed; i++) {
            var previous = records.get(i);
            var bound = model.getDecal(previous.id());
            if (keep < hits.size() && previous.equals(hits.get(keep)) && (same || bound != null)) {
                keep++;
                if (bound != null) triangles += triangleCount(bound);
            } else {
                model.removeDecal(previous.id());
            }
        }
        processed = keep;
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
     * 以参考刚体为公共空间，沿入射方向找本部件最先接触的可见正面。各子件使用各自绘制时的模型根，
     * 通过同一个投影盒裁剪，模型空隙不吸附到附近骨骼。此方法不登记实例或修改存档。
     * @param part 命中部件。
     * @param model 该部件的当前模型。
     * @param hit 局部接触及口径。
     * @param partialTick 与绘制匹配的插值时刻。
     * @return 合并后的单张贴花，无有效接收面时返回 null。
     */
    public static @Nullable ModelDecal project(RegularPart part, ModelInstance model, HitDecal hit, float partialTick) {
        var reference = part.subParts.get(hit.subPart());
        if (reference == null || reference.isRemoved || !hit.valid()) return null;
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
        double width = Math.clamp(hit.caliberMm() * .004, .09, .52);
        double ratio = hit.result() == PenetrationResult.RICOCHET ? 2.2 + 1.6 * tilt : 1 + 1.2 * tilt * tilt;
        var origin = new ODecal(textureFor(hit.result(), width), width, Math.min(1.25, width * ratio), .04);
        var projector = ModelDecalProjection.projectorAtHit(closest);
        if (tilt < .01) {
            projector.rotateZ(hit.id().hashCode() * (Math.PI / Integer.MAX_VALUE));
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
