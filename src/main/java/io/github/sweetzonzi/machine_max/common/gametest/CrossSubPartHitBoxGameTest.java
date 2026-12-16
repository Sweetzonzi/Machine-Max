package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.animation.model.origin.OUVUnion;
import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.AbstractSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.static_attr.BasicSubsystemStaticAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.HitBoxAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.interact.HitBox;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 同一 Part 内跨 SubPart 的命中箱关联契约。
 *
 * <p>夹具是测试专属普通部件：运动子系统安装在腹部，头部命中箱引用腹部上的同一个实例；
 * 同时保留原地引用、空引用和腹部上的另一个普通命中箱。覆盖头在腹部之前/之后两种声明序、
 * 命中一次结算时各几何与安装实例的耐久归属、关联点按头部自身位姿移动、存档恢复后绑定到恢复实例、
 * 跨 Part/不存在的目标在装载期被拒绝，以及显式引用失效时不会误取安装处的同名箱。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CrossSubPartHitBoxGameTest {
    private static final String BATCH = "mmCrossHitBox";
    private static final ResourceLocation MODEL = ResourceLocation.parse("machine_max:gametest_cross_hitbox_model");
    private static final ResourceLocation PROBE_DEFINITION = ResourceLocation.parse("machine_max_test:cross_hitbox_probe");
    private static final String MOTION_NAME = "subsystem.machine_max_test.motion_probe";
    private static final String CHEST_NAME = "subsystem.machine_max_test.chest_probe";
    private static final float EPS = 1.0e-4f;

    private CrossSubPartHitBoxGameTest() {
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 200)
    public static void crossSubPartHitBoxContract(GameTestHelper helper) {
        Map<ResourceLocation, AbstractPartType> previousDefinitions = PartDefinitions.all(false);
        boolean modelRegistered = false;
        boolean subsystemRegistered = false;
        try {
            registerModel();
            modelRegistered = true;
            registerProbeSubsystem();
            subsystemRegistered = true;
            RegularPartType abdomenFirst = decodeType("cross_abdomen_first", true);
            RegularPartType headFirst = decodeType("cross_head_first", false);
            Map<ResourceLocation, AbstractPartType> candidates = new LinkedHashMap<>(previousDefinitions);
            candidates.put(abdomenFirst.getRegistryKey(), abdomenFirst);
            candidates.put(headFirst.getRegistryKey(), headFirst);
            var invalid = PartDefinitions.validateAndPublish(false, candidates);
            helper.assertTrue(invalid.isEmpty(), "合法的跨 SubPart 引用不应被剔除：" + invalid);

            RegularPart part = PartFactory.createRegular(abdomenFirst, "default", helper.getLevel());
            RegularPart reversed = null;
            try {
                verifyBinding(helper, part, "腹部在前");
                reversed = PartFactory.createRegular(headFirst, "default", helper.getLevel());
                verifyBinding(helper, reversed, "头部在前");
                verifySettlementMovingAndRestore(helper, part);
                verifySameKeyLookupFailsClosed(helper, part);
            } finally {
                if (reversed != null) reversed.discardUnattached();
                part.discardUnattached();
            }
            verifyInvalidTargetsRejected(helper, previousDefinitions);
            helper.succeed();
        } finally {
            PartDefinitions.validateAndPublish(false, previousDefinitions);
            if (modelRegistered) OModel.getORIGINS().remove(new ModelIndex("part", MODEL));
            if (subsystemRegistered) MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.remove(PROBE_DEFINITION);
        }
    }

    /** 模型为每个子零件提供起始骨与一个用于偏移质心的子骨，使命中箱局部形心非零。 */
    private static void registerModel() {
        var bones = new LinkedHashMap<String, OBone>();
        bones.put("abdomen_bone", bone("abdomen_bone", null, cubeAt(0f, 0f, 0f, 0.4f)));
        bones.put("abdomen_mass", bone("abdomen_mass", "abdomen_bone", cubeAt(0.8f, 0f, 0f, 0.4f)));
        bones.put("chest_bone", bone("chest_bone", null, cubeAt(0f, 0.5f, 0f, 0.3f)));
        bones.put("head_bone", bone("head_bone", null, cubeAt(0f, 1.0f, 0f, 0.25f)));
        bones.put("head_mass", bone("head_mass", "head_bone", cubeAt(0f, 1.8f, 0f, 0.25f)));
        OModel.getORIGINS().put(new ModelIndex("part", MODEL), new OModel(16, 16, bones));
    }

    private static OBone bone(String name, String parent, OCube cube) {
        return new OBone(name, parent, Vec3.ZERO, Vec3.ZERO, new LinkedHashMap<>(), List.of(cube), null);
    }

    private static OCube cubeAt(float x, float y, float z, float radius) {
        return new OCube(new Vec3(x - radius, y - radius, z - radius),
                new Vec3(2 * radius, 2 * radius, 2 * radius), Vec3.ZERO, Vec3.ZERO, 0.0,
                new OUVUnion(new Vec2(0, 0), null), false, 16, 16);
    }

    private static void registerProbeSubsystem() {
        AbstractSubsystemStaticAttr staticAttr = AbstractSubsystemStaticAttr.CODEC.parse(JsonOps.INSTANCE,
                JsonParser.parseString("{\"type\":\"machine_max:basic\",\"basic_durability\":100,"
                        + "\"pass_damage\":true,\"limit_damage\":false,\"hidden\":true}")).getOrThrow();
        MMDynamicRes.STATIC_SUBSYSTEM_ATTRS.put(PROBE_DEFINITION, staticAttr);
    }

    private static RegularPartType decodeType(String path, boolean abdomenFirst) {
        JsonObject variant = new JsonObject();
        variant.addProperty("model", MODEL.toString());
        JsonObject subParts = new JsonObject();
        if (abdomenFirst) {
            subParts.add("abdomen", abdomenSubPart());
            subParts.add("chest", chestSubPart());
            subParts.add("head", headSubPart());
        } else {
            subParts.add("head", headSubPart());
            subParts.add("chest", chestSubPart());
            subParts.add("abdomen", abdomenSubPart());
        }
        variant.add("sub_parts", subParts);
        JsonObject definition = new JsonObject();
        definition.addProperty("share_durability", false);
        definition.add("variants", variant);
        RegularPartType type = RegularPartType.CODEC.parse(JsonOps.INSTANCE, definition).getOrThrow();
        type.setRegistryKey(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "gametest_" + path));
        return type;
    }

    private static JsonObject abdomenSubPart() {
        return JsonParser.parseString("""
                {
                  "start_bone": "abdomen_bone",
                  "mass": 16,
                  "hit_boxes": {
                    "abdomen_bone": {"type": "box", "subsystem": "%s"},
                    "abdomen_mass": {"type": "box"}
                  },
                  "subsystems": {
                    "%s": {"type": "machine_max:basic", "definition": "%s"}
                  }
                }
                """.formatted(MOTION_NAME, MOTION_NAME, PROBE_DEFINITION)).getAsJsonObject();
    }

    private static JsonObject chestSubPart() {
        return JsonParser.parseString("""
                {
                  "start_bone": "chest_bone",
                  "mass": 12,
                  "hit_boxes": {"chest_bone": {"type": "box", "subsystem": "%s"}},
                  "subsystems": {
                    "%s": {"type": "machine_max:basic", "definition": "%s"}
                  }
                }
                """.formatted(CHEST_NAME, CHEST_NAME, PROBE_DEFINITION)).getAsJsonObject();
    }

    private static JsonObject headSubPart() {
        return JsonParser.parseString("""
                {
                  "start_bone": "head_bone",
                  "mass": 5,
                  "hit_boxes": {
                    "head_bone": {"type": "box", "subsystem": "%s"},
                    "head_mass": {"type": "box"}
                  }
                }
                """.formatted(MOTION_NAME)).getAsJsonObject();
    }

    /** 两种声明序下：跨 SubPart 引用、原地引用与空引用都指向预期实例，几何仍归各子零件。 */
    private static void verifyBinding(GameTestHelper helper, RegularPart part, String order) {
        SubPart abdomen = part.subParts.get("abdomen");
        SubPart head = part.subParts.get("head");
        SubPart chest = part.subParts.get("chest");
        AbstractSubsystem motion = abdomen.findOwnSubsystem(MOTION_NAME);
        AbstractSubsystem chestProbe = chest.findOwnSubsystem(CHEST_NAME);
        helper.assertTrue(motion != null && chestProbe != null && motion != chestProbe,
                order + "：探针子系统应各自安装在腹部与胸部");
        HitBox headBox = head.hitBoxes.get("head_bone");
        HitBox abdomenBox = abdomen.hitBoxes.get("abdomen_bone");
        HitBox structureBox = abdomen.hitBoxes.get("abdomen_mass");
        HitBox chestBox = chest.hitBoxes.get("chest_bone");
        helper.assertTrue(headBox != null && abdomenBox != null && structureBox != null && chestBox != null,
                order + "：全部声明命中箱都应构造完成");
        helper.assertTrue(headBox.getSubPart() == head, order + "：头部命中箱几何归头部");
        helper.assertTrue(headBox.getSubsystem() == motion, order + "：头部命中箱应解析到腹部安装的中枢");
        helper.assertTrue(motion.getSubPart() == abdomen, order + "：中枢安装宿主是腹部");
        helper.assertTrue(abdomenBox.getSubsystem() == motion && abdomenBox.getSubPart() == abdomen,
                order + "：腹部原地引用应指向同一实例");
        helper.assertTrue(structureBox.getSubsystem() == null, order + "：空 subsystem 保留普通命中箱语义");
        helper.assertTrue(chestBox.getSubsystem() == chestProbe && chestBox.getSubPart() == chest,
                order + "：胸部的原地引用只指向胸部实例");
        helper.assertTrue(headBox.getLocalCenter().lengthSquared() > 1e-6f,
                order + "：头部命中箱相对自身子零件质心应有非零局部形心，实际 " + headBox.getLocalCenter()
                        + " bones=" + head.getBones().keySet() + " children="
                        + ((com.jme3.bullet.collision.shapes.CompoundCollisionShape) head.collisionShape).listChildren().length);
        helper.assertTrue(abdomenBox.getLocalCenter().lengthSquared() > 1e-6f,
                order + "：腹部命中箱应有自己的非零局部形心，实际 " + abdomenBox.getLocalCenter()
                        + " bones=" + abdomen.getBones().keySet() + " children="
                        + ((com.jme3.bullet.collision.shapes.CompoundCollisionShape) abdomen.collisionShape).listChildren().length);
    }

    /** 命中头部一次：只有几何宿主与安装实例各扣一次，关联点按头部位姿移动，恢复后指向新实例。 */
    private static void verifySettlementMovingAndRestore(GameTestHelper helper, RegularPart part) {
        SubPart abdomen = part.subParts.get("abdomen");
        SubPart head = part.subParts.get("head");
        AbstractSubsystem motion = abdomen.findOwnSubsystem(MOTION_NAME);
        HitBox headBox = head.hitBoxes.get("head_bone");
        HitBox abdomenBox = abdomen.hitBoxes.get("abdomen_bone");

        float motionBefore = motion.getDurability();
        float headBefore = head.getDurability();
        float abdomenBefore = abdomen.getDurability();
        float dealt = hit(helper, head, headBox, 10f, 500f);
        float motionDelta = motionBefore - motion.getDurability();
        float headDelta = headBefore - head.getDurability();
        float abdomenDelta = abdomenBefore - abdomen.getDurability();
        helper.assertTrue(dealt > 0f && motionDelta > 0f,
                "命中头部应扣减腹部中枢耐久：dealt=" + dealt + ", delta=" + motionDelta);
        helper.assertTrue(Math.abs(motionDelta - headDelta) < EPS,
                "一笔命中只结算一次：中枢扣 " + motionDelta + "，头部几何扣 " + headDelta);
        helper.assertTrue(Math.abs(abdomenDelta) < EPS,
                "命中几何在头部，不应再扣腹部几何耐久，实际扣 " + abdomenDelta);
        helper.assertTrue(motion.getLastHitBox() == headBox,
                "中枢最近有效受击的命中箱应是头部的那个关联箱");

        Vec3 headPointBefore = headBox.point(1);
        Vec3 centerBefore = locatorCenter(motion);
        Transform moved = head.transform.clone();
        Vector3f shift = new Vector3f(0.75f, 0.25f, -0.5f);
        moved.getTranslation().addLocal(shift);
        head.transform = moved;
        head.oldTransform = moved.clone();
        Vec3 headPointAfter = headBox.point(1);
        helper.assertTrue(Math.abs(headPointAfter.x - headPointBefore.x - shift.x) < EPS
                        && Math.abs(headPointAfter.y - headPointBefore.y - shift.y) < EPS
                        && Math.abs(headPointAfter.z - headPointBefore.z - shift.z) < EPS,
                "头部命中箱的世界点应随几何所属头部整体平移：" + headPointBefore + " -> " + headPointAfter);
        Vec3 centerAfter = locatorCenter(motion);
        Vec3 abdomenPoint = abdomenBox.point(1);
        Vec3 expectedCenter = abdomenPoint.add(headPointAfter).scale(0.5);
        helper.assertTrue(centerAfter.subtract(expectedCenter).length() < EPS,
                "多块关联箱应按各自子零件位姿求点后平均：期望 " + expectedCenter + "，实际 " + centerAfter);
        helper.assertTrue(centerBefore.subtract(abdomenBox.point(1).add(headPointBefore).scale(0.5)).length() < EPS,
                "移动前的平均中心应等于两块箱各自世界点的均值");

        RegularPartData saved = part.save();
        RegularPart restored = PartFactory.restoreRegular(saved, helper.getLevel(), PartRestoreMode.FULL_STATE);
        try {
            SubPart restoredAbdomen = restored.subParts.get("abdomen");
            SubPart restoredHead = restored.subParts.get("head");
            AbstractSubsystem restoredMotion = restoredAbdomen.findOwnSubsystem(MOTION_NAME);
            HitBox restoredHeadBox = restoredHead.hitBoxes.get("head_bone");
            helper.assertTrue(restoredMotion != null && restoredMotion != motion, "恢复后应产生新的安装实例");
            helper.assertTrue(restoredHeadBox.getSubsystem() == restoredMotion,
                    "恢复后的头部命中箱应重新绑定到恢复实例");
            helper.assertTrue(restoredHeadBox.getSubPart() == restoredHead, "恢复后的几何仍归头部");
            helper.assertTrue(restoredAbdomen.hitBoxes.get("abdomen_bone").getSubsystem() == restoredMotion,
                    "恢复后的腹部原地引用也指向恢复实例");
            helper.assertTrue(restored.subParts.get("chest").hitBoxes.get("chest_bone").getSubsystem()
                            == restored.subParts.get("chest").findOwnSubsystem(CHEST_NAME),
                    "恢复后的胸部引用指向恢复的胸部实例");
        } finally {
            restored.discardUnattached();
        }
    }

    private static Vec3 locatorCenter(AbstractSubsystem subsystem) {
        Transform transform = subsystem.getLocatorTransform(UUID.randomUUID(), AbstractSubsystem.HITBOX_CENTER_LOCATOR);
        Vector3f translation = transform.getTranslation();
        return new Vec3(translation.x, translation.y, translation.z);
    }

    /** 两个子零件持有同名箱时，按实际命中子零件取箱；显式引用失效不得回落到安装处同名箱。 */
    private static void verifySameKeyLookupFailsClosed(GameTestHelper helper, RegularPart part) {
        SubPart abdomen = part.subParts.get("abdomen");
        SubPart head = part.subParts.get("head");
        AbstractSubsystem motion = abdomen.findOwnSubsystem(MOTION_NAME);
        HitBoxAttr centreAttr = new HitBoxAttr("synthetic_cross", "box", MOTION_NAME, "", MaterialAttr.DEFAULT_ID,
                10f, "true", false, null);
        HitBoxAttr chestAttr = new HitBoxAttr("synthetic_cross", "box", CHEST_NAME, "", MaterialAttr.DEFAULT_ID,
                10f, "true", false, null);
        HitBox syntheticHead = new HitBox(head, centreAttr, "shared_box", new Vector3f(1f, 2f, 3f));
        HitBox syntheticAbdomen = new HitBox(abdomen, centreAttr, "shared_box", new Vector3f(-4f, 0f, 0f));
        head.hitBoxes.put("shared_box", syntheticHead);
        abdomen.hitBoxes.put("shared_box", syntheticAbdomen);
        helper.assertTrue(syntheticHead.getSubsystem() == motion && syntheticAbdomen.getSubsystem() == motion,
                "同名箱各自构造后都应绑定到中枢");
        helper.assertTrue(syntheticHead.point(1).distanceTo(syntheticAbdomen.point(1)) > 0.5,
                "同名箱的中心应分别按头部位姿与腹部位姿计算，不能互相借用坐标");

        hit(helper, head, syntheticHead, 5f, 500f);
        helper.assertTrue(motion.getLastHitBox() == syntheticHead,
                "按实际命中子零件与箱名应解析出头部的同名箱实例");
        HitBox wrongHeadBox = new HitBox(head, chestAttr, "shared_box", new Vector3f(1f, 2f, 3f));
        head.hitBoxes.put("shared_box", wrongHeadBox);
        helper.assertTrue(motion.getLastHitBox() == null,
                "头部同名箱改为关联别的实例后，旧记录不能解析到安装处腹部的同名箱");
        head.hitBoxes.remove("shared_box");
        helper.assertTrue(motion.getLastHitBox() == null, "头部同名箱不存在时也不得回落到腹部同名箱");
    }

    /** 跨 Part、完全不存在的子系统名在发布期被拒绝；直接构造带上下文的异常。 */
    private static void verifyInvalidTargetsRejected(GameTestHelper helper,
                                                     Map<ResourceLocation, AbstractPartType> previous) {
        String template = """
                {"share_durability": false, "variants": {"model": "%s", "sub_parts": {
                  "abdomen": {"start_bone": "abdomen_bone", "mass": 10, "hit_boxes": {"abdomen_bone": {"type": "box"}}},
                  "head": {"start_bone": "head_bone", "mass": 5, "hit_boxes": {"head_bone": {"type": "box", "subsystem": "%s"}}}}}}
                """;
        RegularPartType crossPart = decodeBadType("cross_part_foreign", template.formatted(MODEL, MOTION_NAME));
        RegularPartType missing = decodeBadType("cross_part_missing", template.formatted(MODEL, "subsystem.machine_max_test.no_such_probe"));
        Map<ResourceLocation, AbstractPartType> candidates = new LinkedHashMap<>(previous);
        candidates.put(crossPart.getRegistryKey(), crossPart);
        candidates.put(missing.getRegistryKey(), missing);
        var invalid = PartDefinitions.validateAndPublish(false, candidates);
        helper.assertTrue(invalid.keySet().containsAll(List.of(crossPart.getRegistryKey(), missing.getRegistryKey())),
                "引用别的 Part 或不存在的子系统都必须在装载期拒绝：" + invalid);
        helper.assertTrue(invalid.get(crossPart.getRegistryKey()).getString().contains(MOTION_NAME),
                "跨 Part 拒绝消息应指出被引用的子系统名");
        helper.assertTrue(invalid.get(missing.getRegistryKey()).getString().contains("no_such_probe"),
                "缺失引用拒绝消息应指出被引用的名字");
        AbstractPartType published = null;
        for (var type : previous.values()) {
            if (type instanceof RegularPartType) { published = type; break; }
        }
        if (published != null) {
            helper.assertTrue(PartDefinitions.get(false, published.getRegistryKey()) == published,
                    "非法候选被剔除不应影响既有合法定义");
        }
    }

    private static RegularPartType decodeBadType(String path, String json) {
        RegularPartType type = RegularPartType.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
        type.setRegistryKey(ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "gametest_" + path));
        return type;
    }

    private static float hit(GameTestHelper helper, SubPart host, HitBox hitBox, float amount, float penetration) {
        DamageSource source = helper.getLevel().damageSources().generic();
        BFDamageContext ctx = BFDamageContext.builder()
                .source(source)
                .baseDamage(amount)
                .penetration(penetration)
                .hitVelocity(new Vec3(0, 0, 1))
                .hitNormal(new Vec3(0, 0, -1))
                .hitPoint(Vec3.ZERO)
                .build();
        ctx.extensions().set(MMDamageExtensions.HIT_BOX, hitBox);
        float dealt = BFDamageApi.hurt(host, ctx);
        host.postTick();
        return dealt;
    }
}