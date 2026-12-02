package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.anim.KeyAnimData;
import cn.solarmoon.spark_core.animation.model.BonePose;
import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.visual.SubPartAnimatable;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.joml.Matrix4f;

import java.util.Arrays;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SubPartRenderGameTest {
    @GameTest(template = "part_foundation", batch = "mmSubPartRender", timeoutTicks = 100)
    public static void renderFollowsRigidBodyAndKeepsDescendantAnimation(GameTestHelper helper)
            throws ReflectiveOperationException {
        for (var type : PartDefinitions.regular(false).values()) {
            for (var variant : type.variants.entrySet()) {
                for (var entry : variant.getValue().subParts.entrySet()) {
                    var attr = entry.getValue();
                    var bones = attr.getBones(variant.getValue());
                    var anchor = bones.get(attr.startBone);
                    if (anchor == null || anchor.getParent() == null) continue;
                    var child = bones.values().stream().filter(bone -> bone.getParent() == anchor).findFirst().orElse(null);
                    if (child == null) continue;

                    var part = PartFactory.createRegular(type, variant.getKey(), helper.getLevel());
                    try {
                        var subPart = part.subParts.get(entry.getKey());
                        var pose = part.getModelController().getModel().getPose();
                        var preview = new SubPartAnimatable(subPart);
                        preview.updateTransform(new Transform(new Vector3f(1, 2, 3), new Quaternion().fromAngles(0.1f, 0.5f, 0f)));
                        var previewPose = preview.getModelController().getModel().getPose();
                        var parentMotion = new KeyAnimData(new Vec3(0.3, 0, 0), new Vec3(0.4, 0, 0), new Vec3(2, 1, 1));
                        var anchorMotion = new KeyAnimData(Vec3.ZERO, new Vec3(0.9, 0, 0), new Vec3(1, 1, 1));
                        var childMotion = new KeyAnimData(new Vec3(0, 0.2, 0), Vec3.ZERO, new Vec3(1, 1, 1));
                        for (var sampledPose : new ModelPose[]{pose, previewPose}) {
                            publish(sampledPose.getBonePose(anchor.getParent().getName()), parentMotion);
                            publish(sampledPose.getBonePose(anchor.getName()), anchorMotion);
                            publish(sampledPose.getBonePose(child.getName()), childMotion);
                        }

                        // 起始骨绑定空间 → 世界：刚体位姿 · 质心逆变换 · 变体倍率。与
                        // getRenderWorldPositionMatrix 用同一份换基，只差当前帧的动画父链。
                        var inverseMassCenter = new Matrix4f(
                                SparkMathKt.toMatrix4f(subPart.getLocalMassCenterTransform().invert().toTransformMatrix()))
                                .mul(subPart.getAttr().getScaleMatrix());
                        for (float partialTick : new float[]{0f, 0.5f, 1f}) {
                            assertAnchoredGeometry(helper, "rigid body", anchor, child, pose, partialTick,
                                    subPart.getWorldPositionMatrix(partialTick).mul(new Matrix4f(inverseMassCenter)),
                                    subPart.getRenderWorldPositionMatrix(partialTick));
                            assertAnchoredGeometry(helper, "preview", anchor, child, previewPose, partialTick,
                                    preview.getWorldPositionMatrix(partialTick).mul(new Matrix4f(inverseMassCenter)),
                                    preview.getRenderWorldPositionMatrix(partialTick));
                        }
                        helper.assertTrue(pose.getPhysicsLocalTransform(anchor.getName()) == anchorMotion,
                                "Rendering must not mutate the shared animation pose");
                        publish(pose.getBonePose(anchor.getParent().getName()), new KeyAnimData(Vec3.ZERO, Vec3.ZERO, Vec3.ZERO));
                        helper.assertTrue(subPart.getRenderWorldPositionMatrix(1f).isFinite(),
                                "Rendering basis must stay finite when the anchor chain has zero scale");
                    } finally {
                        part.destroy();
                    }
                    helper.succeed();
                    return;
                }
            }
        }
        helper.fail("Need a SubPart whose start bone has both a parent and a drawable subtree");
    }

    private static void assertAnchoredGeometry(GameTestHelper helper, String source, OBone anchor, OBone child,
                                               ModelPose pose, float partialTick, Matrix4f startToWorld, Matrix4f basis) {
        var expected = startToWorld.mul(anchor.applyTransformToLocal(new Matrix4f(), anchor));
        var renderedAnchor = anchor.applyTransformWithParents(pose, new Matrix4f(basis), partialTick);
        helper.assertTrue(renderedAnchor.equals(expected, 1e-5f),
                "Rendered anchor must follow the " + source + " at partial tick " + partialTick);
        var renderedChild = child.applyTransformWithParents(pose, new Matrix4f(basis), partialTick);
        var expectedChild = expected.translate(0, 0.2f * partialTick, 0)
                .mul(child.applyTransformToLocal(new Matrix4f(), child));
        helper.assertTrue(renderedChild.equals(expectedChild, 1e-5f),
                "Descendant animation must survive in the " + source + " at partial tick " + partialTick);
    }

    /** Seed Spark's render buffers without running a client frame. */
    private static void publish(BonePose pose, KeyAnimData data) throws ReflectiveOperationException {
        var methods = Arrays.asList(BonePose.class.getMethods());
        methods.stream().filter(method -> method.getName().startsWith("updateInternal$"))
                .findFirst().orElseThrow().invoke(pose, data);
        methods.stream().filter(method -> method.getName().startsWith("setChanged$"))
                .findFirst().orElseThrow().invoke(pose);
    }
}
