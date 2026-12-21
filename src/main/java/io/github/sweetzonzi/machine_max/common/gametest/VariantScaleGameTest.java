package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.SubPartAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.VariantAttr;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;
import org.joml.Matrix4f;

import java.util.List;
import java.util.Map;

/**
 * 变体缩放倍率 {@code scale} 的契约：Codec 往返与拒绝、几何按实际尺寸构建、
 * 相对布放与关节目标的尺寸换算。
 *
 * <p>用例不写死任何内容包的具体零件：夹具从已发布的第一方定义里挑一个满足形状要求的变体，
 * 再把它自己的编码结果改一个字（{@code scale}）重新解码，因此内容作者改零件不会让这里变红。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VariantScaleGameTest {
    private static final float SMALL_SCALE = 0.8f;
    private static final float LARGE_SCALE = 2.5f;
    private static final float EPS = 1.0e-4f;

    @GameTest(template = "part_foundation", batch = "mmVariantScale", timeoutTicks = 100)
    public static void scaleCodecDefaultsAndRejectsInvalidValues(GameTestHelper helper) {
        VariantAttr base = pickVariant();
        JsonObject canonical = encode(base);

        helper.assertTrue(base.getScale() == 1f, "未写 scale 的变体应按缺省 1.0 装载");
        helper.assertTrue(decode(canonical).getScale() == 1f, "重新编码再解码后倍率仍是 1.0");

        JsonObject omitted = canonical.deepCopy();
        omitted.remove("scale");
        helper.assertTrue(decode(omitted).getScale() == 1f, "省略 scale 与显式写 1.0 必须等价");

        for (float scale : new float[]{SMALL_SCALE, LARGE_SCALE}) {
            JsonObject json = canonical.deepCopy();
            json.addProperty("scale", scale);
            VariantAttr decoded = decode(json);
            helper.assertTrue(Math.abs(decoded.getScale() - scale) < EPS,
                    "倍率 " + scale + " 应原样往返，实际 " + decoded.getScale());
            helper.assertTrue(Math.abs(encode(decoded).get("scale").getAsFloat() - scale) < EPS,
                    "倍率 " + scale + " 重新编码后必须保持不变");
            // 单变体简写与具名映射是共用同一份 VariantAttr.CODEC 的两种外壳，倍率两者都要带上。
            helper.assertTrue(Math.abs(singleVariant(decoded).getScale() - scale) < EPS,
                    "单变体简写写法应保留倍率 " + scale);
            helper.assertTrue(Math.abs(namedVariant(decoded).getScale() - scale) < EPS,
                    "具名变体写法应保留倍率 " + scale);
        }

        for (float invalid : new float[]{0f, -1f}) {
            JsonObject json = canonical.deepCopy();
            json.addProperty("scale", invalid);
            helper.assertTrue(rejects(json), "倍率 " + invalid + " 不是缺省，必须拒绝");
        }
        // 非数没有合法 JSON 表示，但极小值下溢到 0 同样必须拒绝。
        JsonObject underflow = canonical.deepCopy();
        underflow.addProperty("scale", 1.0e-50);
        helper.assertTrue(rejects(underflow), "下溢到零的倍率必须拒绝");
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmVariantScale", timeoutTicks = 100)
    public static void scaledGeometryFollowsVariantScale(GameTestHelper helper) {
        VariantAttr base = pickVariant();
        JsonObject canonical = encode(base);
        // 先建大倍率再建小倍率，同时覆盖「同一 ModelIndex 的多个变体共存且构造顺序不影响结果」。
        VariantAttr small = decode(withScale(canonical, SMALL_SCALE));
        VariantAttr unit = decode(withScale(canonical, 1f));
        VariantAttr large = decode(withScale(canonical, LARGE_SCALE));

        for (Map.Entry<String, SubPartAttr> entry : unit.getSubParts().entrySet()) {
            String name = entry.getKey();
            SubPartAttr reference = entry.getValue();
            assertScaledGeometry(helper, name, reference, unit, small.getSubParts().get(name), small, SMALL_SCALE);
            assertScaledGeometry(helper, name, reference, unit, large.getSubParts().get(name), large, LARGE_SCALE);
        }
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmVariantScale", timeoutTicks = 100)
    public static void initialPlacementAndJointTargetUseActualSize(GameTestHelper helper) {
        JsonObject canonical = encode(pickVariant());
        VariantAttr unit = decode(withScale(canonical, 1f));
        VariantAttr small = decode(withScale(canonical, SMALL_SCALE));
        String rootName = unit.getRootSubPartName();
        SubPartAttr rootUnit = unit.getSubParts().get(rootName);
        SubPartAttr rootSmall = small.getSubParts().get(rootName);

        for (Map.Entry<String, SubPartAttr> entry : unit.getSubParts().entrySet()) {
            String name = entry.getKey();
            if (name.equals(rootName)) continue;
            Transform expected = entry.getValue().initialTransformRelativeTo(unit, rootUnit);
            Transform actual = small.getSubParts().get(name).initialTransformRelativeTo(small, rootSmall);
            assertVectorEquals(helper, "相对布放 " + name, expected.getTranslation().mult(SMALL_SCALE),
                    actual.getTranslation());
            helper.assertTrue(expected.getRotation().equals(actual.getRotation()),
                    "相对布放的旋转只由两条绑定父链决定，不随倍率改变：" + name);
        }

        // 关节目标：0.10 m 的模型空间平移动画在 0.8 变体里应给出 0.08 m 的目标，方向不变。
        SubPartAttr reference = unit.getSubParts().values().iterator().next();
        SubPartAttr scaled = small.getSubParts().values().iterator().next();
        Vector3f referenceDelta = locatorDelta(reference, unit);
        Vector3f scaledDelta = locatorDelta(scaled, small);
        assertVectorEquals(helper, "关节目标增量", referenceDelta.mult(SMALL_SCALE), scaledDelta);
        helper.assertTrue(Math.abs(referenceDelta.length() - 0.1f) < 1.0e-3f,
                "夹具的模型空间平移量应为 0.10 m，实际 " + referenceDelta.length());
        helper.assertTrue(Math.abs(scaledDelta.length() - 0.08f) < 1.0e-3f,
                "0.8 变体的关节目标平移量应为 0.08 m，实际 " + scaledDelta.length());
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmVariantScale", timeoutTicks = 100)
    public static void wheelInertiaUsesActualWheelShape(GameTestHelper helper) {
        // 只挑「一个子部件正好一个轮形碰撞箱」的零件：轮径与全宽此时无歧义，
        // 惯量必须等于按这两个实际尺寸算出的公式值。旧实现读原模型首个立方体，
        // 在轮形不是该骨骼首个立方体时会给出错误的滚动半径。
        for (Map.Entry<ResourceLocationKey, WheelFixture> entry : wheelFixtures().entrySet()) {
            WheelFixture fixture = entry.getValue();
            RegularPart part = PartFactory.createRegular(fixture.type(), fixture.variantName(), helper.getLevel());
            try {
                SubPart subPart = part.subParts.get(fixture.subPartName());
                SubPartAttr attr = subPart.getAttr();
                float mass = subPart.getBody().getMass();
                helper.assertTrue(Math.abs(mass - attr.getMass()) < EPS,
                        "倍率不改变显式写的质量：" + fixture.subPartName());
                long shapeId = fixture.wheelShapeId();
                float radius = attr.getWheelRadius().get(shapeId);
                float width = 2f * attr.getWheelHalfWidths().get(shapeId);
                float expectedX = 1f / (0.5f * mass * radius * radius);
                float expectedYZ = 1f / ((1f / 12f) * mass * (3 * radius * radius + width * width));
                Vector3f inertia = subPart.getBody().getInverseInertiaLocal(null);
                helper.assertTrue(Math.abs(inertia.x - expectedX) <= Math.max(1.0e-3f, Math.abs(expectedX) * 1.0e-3f),
                        "轮形惯量 X 应取实际轮径 " + radius + "，实际 " + inertia.x + " 期望 " + expectedX);
                helper.assertTrue(Math.abs(inertia.y - expectedYZ) <= Math.max(1.0e-3f, Math.abs(expectedYZ) * 1.0e-3f),
                        "轮形惯量 YZ 应取实际轮径与全宽 " + width + "，实际 " + inertia.y);
                helper.succeed();
                return;
            } finally {
                part.destroy();
            }
        }
        helper.fail("内容包需要至少一个「一个子部件正好一个轮形碰撞箱」的零件来固定轮惯量契约");
    }

    // ------------------------------------------------------------------ 断言

    private static void assertScaledGeometry(GameTestHelper helper, String name,
                                             SubPartAttr reference, VariantAttr referenceVariant,
                                             SubPartAttr scaled, VariantAttr scaledVariant, float scale) {
        String suffix = "（" + name + " @ " + scale + "）";
        assertVectorEquals(helper, "质心" + suffix,
                reference.getMassCenterTransform().getTranslation().mult(scale),
                scaled.getMassCenterTransform().getTranslation());
        helper.assertTrue(reference.getMassCenterTransform().getRotation()
                        .equals(scaled.getMassCenterTransform().getRotation()),
                "质心朝向不随倍率改变" + suffix);

        helper.assertTrue(reference.getLocatorTransforms().keySet().equals(scaled.getLocatorTransforms().keySet()),
                "定位器名字集合必须与倍率无关" + suffix);
        for (Map.Entry<String, Transform> entry : reference.getLocatorTransforms().entrySet()) {
            Transform other = scaled.getLocatorTransforms().get(entry.getKey());
            assertVectorEquals(helper, "定位器 " + entry.getKey() + suffix,
                    entry.getValue().getTranslation().mult(scale), other.getTranslation());
            helper.assertTrue(entry.getValue().getRotation().equals(other.getRotation()),
                    "定位器朝向不随倍率改变：" + entry.getKey() + suffix);
        }

        helper.assertTrue(reference.getHitBoxes().keySet().equals(scaled.getHitBoxes().keySet()),
                "碰撞箱名字集合必须与倍率无关" + suffix);
        for (String hitBox : reference.getHitBoxes().keySet()) {
            assertVectorEquals(helper, "碰撞箱代表中心 " + hitBox + suffix,
                    reference.getHitBoxLocalCenter(hitBox).mult(scale), scaled.getHitBoxLocalCenter(hitBox));
        }

        float referenceRadius = reference.getCollisionShape(referenceVariant).maxRadius();
        float scaledRadius = scaled.getCollisionShape(scaledVariant).maxRadius();
        helper.assertTrue(Math.abs(scaledRadius - referenceRadius * scale) <= Math.max(EPS, referenceRadius * 1.0e-4f),
                "碰撞体尺寸应按倍率换算" + suffix + "，实际 " + scaledRadius + " 期望 " + referenceRadius * scale);

        if (!reference.getInteractBoxes().isEmpty()) {
            float referenceInteract = reference.getInteractBoxShape(referenceVariant).maxRadius();
            float scaledInteract = scaled.getInteractBoxShape(scaledVariant).maxRadius();
            helper.assertTrue(Math.abs(scaledInteract - referenceInteract * scale) <= Math.max(EPS, referenceInteract * 1.0e-4f),
                    "交互盒尺寸应按倍率换算" + suffix + "，实际 " + scaledInteract + " 期望 " + referenceInteract * scale);
        }

        // 轮形子形状的 nativeId 每次构建都不同，因此按尺寸数值比对：集合大小一致，
        // 且升序后逐项成比例。等比缩放保序，逐项比对因此可以逐槽对齐。
        List<Float> referenceRadii = sorted(reference.getWheelRadius().values());
        List<Float> scaledRadii = sorted(scaled.getWheelRadius().values());
        helper.assertTrue(referenceRadii.size() == scaledRadii.size(),
                "轮形碰撞体数量应相同" + suffix);
        for (int i = 0; i < referenceRadii.size(); i++) {
            helper.assertTrue(Math.abs(scaledRadii.get(i) - referenceRadii.get(i) * scale) < EPS,
                    "轮径应按倍率换算" + suffix);
        }
        List<Float> referenceWidths = sorted(reference.getWheelHalfWidths().values());
        List<Float> scaledWidths = sorted(scaled.getWheelHalfWidths().values());
        for (int i = 0; i < referenceWidths.size(); i++) {
            helper.assertTrue(Math.abs(scaledWidths.get(i) - referenceWidths.get(i) * scale) < EPS,
                    "轮宽应按倍率换算" + suffix);
        }
    }

    private static List<Float> sorted(java.util.Collection<Float> values) {
        return values.stream().sorted().toList();
    }

    private static void assertVectorEquals(GameTestHelper helper, String what, Vector3f expected, Vector3f actual) {
        helper.assertTrue(Math.abs(expected.x - actual.x) < 1.0e-3f
                        && Math.abs(expected.y - actual.y) < 1.0e-3f
                        && Math.abs(expected.z - actual.z) < 1.0e-3f,
                what + " 期望 " + expected + " 实际 " + actual);
    }

    // ------------------------------------------------------------------ 夹具

    /**
     * 关节目标的尺寸契约：{@code M0} 乘上一个 0.10 m 的模型空间平移后，位移长度就是
     * 「0.10 m × 倍率」。{@code M0} 的线性部分含倍率，所以这同时固定了
     * 「换基只缩一次」——再乘一次就变成 0.0064 m 之类。
     */
    private static Vector3f locatorDelta(SubPartAttr attr, VariantAttr variant) {
        Matrix4f bodyFromModel = attr.getModelToBodyLocal(variant);
        org.joml.Vector3f origin = bodyFromModel.getTranslation(new org.joml.Vector3f());
        org.joml.Vector3f shifted = new Matrix4f(bodyFromModel).translate(0f, 0.1f, 0f)
                .getTranslation(new org.joml.Vector3f());
        return new Vector3f(shifted.x - origin.x, shifted.y - origin.y, shifted.z - origin.z);
    }

    private record ResourceLocationKey(String path) {
    }

    private record WheelFixture(RegularPartType type, String variantName, String subPartName, long wheelShapeId) {
    }

    /** 单轮零件的夹具表：键只用于去重，内容来自已发布定义自身。 */
    private static Map<ResourceLocationKey, WheelFixture> wheelFixtures() {
        Map<ResourceLocationKey, WheelFixture> found = new java.util.LinkedHashMap<>();
        for (RegularPartType type : PartDefinitions.regular(false).values()) {
            for (Map.Entry<String, VariantAttr> variant : type.getVariants().entrySet()) {
                for (Map.Entry<String, SubPartAttr> subPart : variant.getValue().getSubParts().entrySet()) {
                    SubPartAttr attr = subPart.getValue();
                    if (attr.getHitBoxes().size() != 1 || attr.getWheelRadius().isEmpty()) continue;
                    String hitBoxName = attr.getHitBoxes().keySet().iterator().next();
                    if (!"wheel".equals(attr.getHitBoxes().get(hitBoxName).getShapeType())) continue;
                    long shapeId = 0L;
                    float radius = 0f;
                    for (Map.Entry<Long, Float> entry : attr.getWheelRadius().entrySet()) {
                        if (!hitBoxName.equals(attr.getHitBoxName(entry.getKey()))) continue;
                        if (entry.getValue() > radius) {
                            radius = entry.getValue();
                            shapeId = entry.getKey();
                        }
                    }
                    if (radius <= 0f) continue;
                    found.putIfAbsent(new ResourceLocationKey(type.getRegistryKey() + "/" + variant.getKey()
                                    + "/" + subPart.getKey()),
                            new WheelFixture(type, variant.getKey(), subPart.getKey(), shapeId));
                }
            }
        }
        return found;
    }

    /** 取第一个「至少两个子部件」的变体：相对布放与部分几何断言都需要它。 */
    private static VariantAttr pickVariant() {
        for (RegularPartType type : PartDefinitions.regular(false).values()) {
            for (VariantAttr variant : type.getVariants().values()) {
                if (variant.getSubParts().size() >= 2) return variant;
            }
        }
        throw new IllegalStateException("内容包需要至少一个含两个子部件的变体来固定缩放契约");
    }

    private static JsonObject encode(VariantAttr variant) {
        return VariantAttr.CODEC.encodeStart(JsonOps.INSTANCE, variant).getOrThrow().getAsJsonObject();
    }

    private static JsonObject withScale(JsonObject canonical, float scale) {
        JsonObject json = canonical.deepCopy();
        json.addProperty("scale", scale);
        return json;
    }

    private static VariantAttr decode(JsonObject json) {
        return VariantAttr.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
    }

    private static boolean rejects(JsonObject json) {
        try {
            VariantAttr.CODEC.parse(JsonOps.INSTANCE, json).getOrThrow();
            return false;
        } catch (PackContentException | IllegalStateException expected) {
            return true;
        }
    }

    private static VariantAttr singleVariant(VariantAttr variant) {
        JsonElement encoded = AbstractPartType.VARIANT_MAP_CODEC
                .encodeStart(JsonOps.INSTANCE, Map.of("default", variant)).getOrThrow();
        return AbstractPartType.VARIANT_MAP_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow().get("default");
    }

    private static VariantAttr namedVariant(VariantAttr variant) {
        Map<String, VariantAttr> source = new java.util.LinkedHashMap<>();
        source.put("default", variant);
        source.put("scaled", variant);
        JsonElement encoded = AbstractPartType.VARIANT_MAP_CODEC.encodeStart(JsonOps.INSTANCE, source).getOrThrow();
        return AbstractPartType.VARIANT_MAP_CODEC.parse(JsonOps.INSTANCE, encoded).getOrThrow().get("default");
    }
}
