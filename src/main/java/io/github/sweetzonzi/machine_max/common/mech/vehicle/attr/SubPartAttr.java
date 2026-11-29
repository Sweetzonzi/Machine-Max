package io.github.sweetzonzi.machine_max.common.mech.vehicle.attr;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OCube;
import cn.solarmoon.spark_core.animation.model.origin.OLocator;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.pack.diagnostic.PackContentException;
import cn.solarmoon.spark_core.physics.PhysicsHelperKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.bullet.collision.shapes.*;
import com.jme3.bullet.collision.shapes.infos.ChildCollisionShape;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.connector.ConnectorAttr;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import jme3utilities.math.MyMath;
import jme3utilities.math.MyQuaternion;
import lombok.AccessLevel;
import lombok.Getter;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Getter
public class SubPartAttr {
    // 模型属性
    public final String startBone;
    public final List<String> endBones;
    // 物理属性
    public final float mass;
    public final String massCenterName;
    public final Vec3 projectedArea;
    public final BlockCollisionType blockCollision;
    public final float stepHeight;
    public final boolean climbAssist;
    /** 是否允许与同一装配体内、未通过连接点直接相连的其他子零件碰撞。 */
    public final boolean collideInAssembly;

    // 功能属性
    public final float durability;
    public final Map<String, HitBoxAttr> hitBoxes;
    public final Map<String, InteractBoxAttr> interactBoxes;
    public final Map<String, ConnectorAttr> connectors;
    public final Map<String, AbstractSubsystemAttr> subsystems;
    public final int hydroPriority;
    public final Map<String, HydrodynamicAttr> hydrodynamics;

    // 运行时缓存
    @Getter(value = AccessLevel.PRIVATE)
    private Map<String, OBone> bonesCache = null;
    /**
     * 运行时缓存：自动排除骨骼列表。
     * 由 VariantAttr 装配时根据模型骨骼层级计算，内容为本子部件所有"后代子部件"的 start_bone。
     * 用于在骨骼过滤时自动剔除，避免嵌套子部件的骨骼被子部件重复宣称。
     */
    @Getter(value = AccessLevel.PRIVATE)
    private List<String> autoEndBones = List.of();
    public CompoundCollisionShape hitBoxShape = null;
    public CompoundCollisionShape interactBoxShape = null;
    public final ConcurrentMap<Long, String> interactBoxNames = new ConcurrentHashMap<>();
    public final ConcurrentMap<Long, String> hitBoxNames = new ConcurrentHashMap<>();
    public final ConcurrentMap<Long, Float> wheelHalfWidths = new ConcurrentHashMap<>();
    public final ConcurrentMap<Long, Float> wheelRadius = new ConcurrentHashMap<>();
    public final ConcurrentMap<Long, Boolean> isWheelSurface = new ConcurrentHashMap<>();
    public final ConcurrentMap<String, Transform> locatorTransforms = new ConcurrentHashMap<>();
    public final ConcurrentMap<String, Set<String>> hydrodynamicLocators = new ConcurrentHashMap<>();
    public final Transform massCenterTransform = new Transform();

    /**
     * 运行时缓存：每个碰撞箱在<b>宿主刚体质心坐标系</b>中的几何代表中心（m）。
     * <p>
     * 由 {@link #getCollisionShape(VariantAttr)} 在模型几何构建阶段一次性算出，键是碰撞箱名
     * （即 HitBoxAttr 的骨骼名）。值已按完整质心逆变换（含旋转）换基，可在起爆定位时直接
     * 与宿主发布位姿相乘得到世界坐标。
     * <p>
     * 只通过 {@link #getHitBoxLocalCenter(String)} 对外返回副本，不把这里的可变向量引用暴露给调用方。
     */
    @Getter(AccessLevel.NONE)
    private final Map<String, Vector3f> hitBoxLocalCenters = new ConcurrentHashMap<>();

    /**
     * 运行时缓存：模型根空间 → start_bone 空间的换基矩阵，即 start_bone 父链静态变换的逆。
     * 因存在同名的带参方法 {@link #getModelToStartBone(VariantAttr)}，禁止 Lombok 生成无参 getter。
     */
    @Getter(value = AccessLevel.NONE)
    private Matrix4f modelToStartBone = null;

    public enum BlockCollisionType {
        TRUE, FALSE, GROUND;

        /**
         * 是否走“只与脚下地面碰撞”的链路：这类部件的接触由局部高度场接管，
         * 是否再对“侵入方块但没碰到平滑面”的接触做抬升改写由 {@code climb_assist} 决定。
         */
        public boolean collidesWithTerrain() {
            return this == GROUND;
        }
    }

    public static final Codec<SubPartAttr> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.optionalFieldOf("start_bone", "").forGetter(SubPartAttr::getStartBone),
            Codec.STRING.listOf().optionalFieldOf("end_bones", List.of()).forGetter(SubPartAttr::getEndBones),
            Codec.FLOAT.optionalFieldOf("durability", 20f).forGetter(SubPartAttr::getDurability),
            Codec.FLOAT.optionalFieldOf("mass", 25f).forGetter(SubPartAttr::getMass),
            Codec.STRING.optionalFieldOf("mass_center", "mass_center").forGetter(SubPartAttr::getMassCenterName),
            Vec3.CODEC.optionalFieldOf("projected_area", Vec3.ZERO).forGetter(SubPartAttr::getProjectedArea),
            Codec.STRING.optionalFieldOf("block_collision", "true").forGetter(SubPartAttr::getBlockCollision),
            Codec.FLOAT.optionalFieldOf("collision_height", -1.0f).forGetter(SubPartAttr::getStepHeight),
            Codec.BOOL.optionalFieldOf("climb_assist", false).forGetter(SubPartAttr::isClimbAssist),
            Codec.BOOL.optionalFieldOf("collide_in_assembly", false).forGetter(SubPartAttr::isCollideInAssembly),
            HitBoxAttr.MAP_CODEC.fieldOf("hit_boxes").forGetter(SubPartAttr::getHitBoxes),
            InteractBoxAttr.MAP_CODEC.optionalFieldOf("interact_boxes", Map.of()).forGetter(SubPartAttr::getInteractBoxes),
            ConnectorAttr.MAP_CODEC.optionalFieldOf("connectors", Map.of()).forGetter(SubPartAttr::getConnectors),
            AbstractSubsystemAttr.MAP_CODEC.optionalFieldOf("subsystems", Map.of()).forGetter(SubPartAttr::getSubsystems),
            Codec.INT.optionalFieldOf("hydro_priority", 0).forGetter(SubPartAttr::getHydroPriority),
            HydrodynamicAttr.MAP_CODEC.optionalFieldOf("hydrodynamics", Map.of("", HydrodynamicAttr.DEFAULT)).forGetter(SubPartAttr::getHydrodynamics)
    ).apply(instance, SubPartAttr::new));

    public static final Codec<Map<String, SubPartAttr>> MAP_CODEC = Codec.unboundedMap(
            Codec.STRING,
            SubPartAttr.CODEC
    );

    public SubPartAttr(
            String startBone,
            List<String> endBones,
            float durability,
            float mass,
            String massCenterName,
            Vec3 projectedArea,
            String blockCollision,
            float stepHeight,
            boolean climbAssist,
            boolean collideInAssembly,
            Map<String, HitBoxAttr> hitBoxes,
            Map<String, InteractBoxAttr> interactBoxes,
            Map<String, ConnectorAttr> connectors,
            Map<String, AbstractSubsystemAttr> subsystems,
            int hydroPriority,
            Map<String, HydrodynamicAttr> hydrodynamics
    ) {
        this.startBone = startBone;
        this.endBones = endBones;
        this.durability = durability;
        if (mass <= 0) throw new PackContentException(Component.translatableWithFallback(
                "error.machine_max.subpart.zero_mass", "Sub-part mass must be greater than zero"));
        this.mass = mass;
        this.massCenterName = massCenterName;
        this.projectedArea = projectedArea;
        this.blockCollision = BlockCollisionType.valueOf(blockCollision.replace('-', '_').toUpperCase());
        this.stepHeight = stepHeight;
        this.climbAssist = climbAssist;
        this.collideInAssembly = collideInAssembly;

        if (hitBoxes.isEmpty()) throw new PackContentException(Component.translatableWithFallback(
                "error.machine_max.subpart.empty_hit_boxes", "Sub-part must have at least one hit-box"));
        this.hitBoxes = hitBoxes;
        this.interactBoxes = interactBoxes;
        this.connectors = connectors;
        this.hydroPriority = hydroPriority;
        this.hydrodynamics = hydrodynamics;
        this.subsystems = subsystems;
    }

    /**
     * 获取子部件在指定状态的碰撞体积
     */
    public CompoundCollisionShape getCollisionShape(VariantAttr attr) {
        if (hitBoxShape == null){
            ResourceLocation modelLocation = attr.getModel();
            var shape = new CompoundCollisionShape(1);
            // 加载模型骨骼
            Map<String, OBone> bones = filterBones(
                    OModel.getORIGINS().get(new ModelIndex("part", modelLocation)).getBones(),
                    startBone, getEffectiveEndBones());
            if (bones.isEmpty()) throw new PackContentException(Component.translatableWithFallback(
                    "error.machine_max.subpart.empty_collision_shape", "Sub-part shape cannot be empty"));
            // 获取并储存定位器
            LinkedHashMap<String, OLocator> locators = LinkedHashMap.newLinkedHashMap(1);
            for (OBone bone : bones.values()) locators.putAll(bone.getLocators());
            addLocator(locators, bones.get(startBone));

            // 各碰撞箱在 start_bone 空间中的几何代表中心，等质心确定后统一换基到质心坐标系
            Map<String, Vector3f> centersInStartBone = LinkedHashMap.newLinkedHashMap(this.hitBoxes.size());

            for (Map.Entry<String, HitBoxAttr> hitBoxEntry : this.hitBoxes.entrySet()) {
                if (bones.get(hitBoxEntry.getKey()) != null) {
                    String hitBoxName = hitBoxEntry.getKey();
                    OBone bone = bones.get(hitBoxName);
                    Matrix4f pose = new Matrix4f();
                    bone.applyTransformToLocal(pose, bones.get(startBone));
                    centersInStartBone.put(hitBoxName, cubeCenterInStartBone(bone, pose, modelLocation, hitBoxName));
                    switch (hitBoxEntry.getValue().shapeType) {
                        case "box":
                            for (OCube cube : bone.getCubes()) {
                                org.joml.Vector3f size = cube.getSize().scale(0.5f).toVector3f();
                                BoxCollisionShape boxShape = new BoxCollisionShape(
                                        Math.max(Math.abs(size.x), 0.01f),
                                        Math.max(Math.abs(size.y), 0.01f),
                                        Math.max(Math.abs(size.z), 0.01f));
                                // 存储所有状态的子形状对应关系
                                hitBoxNames.put(boxShape.nativeId(), hitBoxName);
                                shape.addChildShape(
                                        boxShape,
                                        PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)),
                                        SparkMathKt.toBQuaternion(cube.getTransformedRotation(pose)).toRotationMatrix());
                            }
                            break;
                        case "sphere":
                            for (OCube cube : bone.getCubes()) {
                                MultiSphere ballShape = new MultiSphere((float) (cube.getSize().y / 2));
                                hitBoxNames.put(ballShape.nativeId(), hitBoxName);
                                shape.addChildShape(
                                        ballShape,
                                        PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)));
                            }
                            break;
                        case "cylinder":
                            for (OCube cube : bone.getCubes()) {
                                Vector3f size = PhysicsHelperKt.toBVector3f(cube.getSize().scale(0.5f));
                                CylinderCollisionShape cylinderShape = new CylinderCollisionShape(size, 0);
                                hitBoxNames.put(cylinderShape.nativeId(), hitBoxName);
                                shape.addChildShape(
                                        cylinderShape,
                                        PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)),
                                        SparkMathKt.toBQuaternion(cube.getTransformedRotation(pose)).toRotationMatrix());
                            }
                            break;
//                        case "cone":
//                            // TODO: 创建锥形碰撞体积
//                        break;
                        case "capsule":
                            for (OCube cube : bone.getCubes()) {
                                //TODO: 检查尺寸方向是否正确
                                Vector3f size = PhysicsHelperKt.toBVector3f(cube.getSize().scale(0.5f));
                                CapsuleCollisionShape cylinderShape = new CapsuleCollisionShape(
                                        Math.max(Math.abs(size.x), 0.01f),
                                        Math.max(Math.abs(size.y), 0.01f),
                                        0
                                );
                                hitBoxNames.put(cylinderShape.nativeId(), hitBoxName);
                                shape.addChildShape(
                                        cylinderShape,
                                        PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)),
                                        SparkMathKt.toBQuaternion(cube.getTransformedRotation(pose)).toRotationMatrix());
                            }
                            break;
                        case "wheel":
                            for (OCube cube : bone.getCubes()) {
                                float radius = (float) (Math.max(Math.abs(cube.getSize().y), 0.01f) / 2);
                                float halfWidth = (float) (Math.max(Math.abs(cube.getSize().x), 0.01f) / 2);
                                // 地形接触用的球体
                                SphereCollisionShape ballShape = new SphereCollisionShape(radius);
                                hitBoxNames.put(ballShape.nativeId(), hitBoxName);
                                wheelHalfWidths.put(ballShape.nativeId(), halfWidth);
                                wheelRadius.put(ballShape.nativeId(), radius);
                                isWheelSurface.put(ballShape.nativeId(), true);
                                shape.addChildShape(
                                        ballShape,
                                        PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)));
                                // 一般判定用的圆柱体
                                float cylinderRadius = (float) Math.sqrt(radius * radius - halfWidth * halfWidth);
                                Vector3f cylinderSize = new Vector3f(halfWidth + 0.01f, cylinderRadius, cylinderRadius);
                                CylinderCollisionShape cylinderShape = new CylinderCollisionShape(cylinderSize, 0);
                                hitBoxNames.put(cylinderShape.nativeId(), hitBoxName);
                                isWheelSurface.put(cylinderShape.nativeId(), false);
                                shape.addChildShape(
                                        cylinderShape,
                                        PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)),
                                        SparkMathKt.toBQuaternion(cube.getTransformedRotation(pose)).toRotationMatrix());
                            }
                            break;
                        default:
                            String error = hitBoxEntry.getKey() + "被指定为不支持的碰撞形状 " + hitBoxEntry.getValue();
                            error += "应为box, capsule, cylinder, wheel之一";
                            throw new IllegalArgumentException(error);
                    }
                } else {
                    throw new PackContentException(Component.translatableWithFallback(
                            "error.machine_max.part.hitbox_bone_not_found",
                            "Hit-box %2$s has no bone in this sub-part's interval of model %1$s",
                            modelLocation.toString(), hitBoxEntry.getKey()));
                }
            }
            if (shape.countChildren() <= 0)
                throw new PackContentException(Component.translatableWithFallback(
                        "error.machine_max.subpart.empty_collision_shape", "Sub-part shape cannot be empty"));
            // 调整零件质心
            Transform massCenter;
            OLocator locator = locators.get(this.massCenterName);
            if (locator != null) {
                org.joml.Vector3f rotation = locator.getRotation().toVector3f();
                massCenter = new Transform(
                        PhysicsHelperKt.toBVector3f(locator.getOffset()),
                        SparkMathKt.toBQuaternion(new Quaternionf().rotationZYX(rotation.x, rotation.y, rotation.z))
                );
            } else { // 未指定质心则取所有子形状的平均位置
                Vector3f center = new Vector3f();
                for (ChildCollisionShape child : shape.listChildren()) {
                    center.addLocal(child.copyOffset(null));
                }
                center.multLocal(1f / shape.countChildren());
                massCenter = new Transform(center, Quaternion.IDENTITY);
            }
            // 重新计算定位器相对质心的变换
            for (Map.Entry<String, Transform> locatorTransform : locatorTransforms.entrySet()) {
                String locatorName = locatorTransform.getKey();
                Transform transform = locatorTransform.getValue();
                MyMath.combine(transform, massCenter.invert(), transform);
                locatorTransforms.put(locatorName, transform);
            }
            shape.correctAxes(massCenter);
            // 缓存质心位置
            this.massCenterTransform.fromTransformMatrix(massCenter.toTransformMatrix());

            // 把 start_bone 空间的代表中心换基到刚体质心坐标系：完整逆变换，含旋转。
            // 物理体自身的局部原点就是质心（correctAxes 已把所有子形状按同一逆变换重定位），
            // 因此这里用 massCenter 的逆变换即可，不需要再叠加其他修正。
            Transform inverseMassCenter = massCenter.invert();
            for (Map.Entry<String, Vector3f> centerEntry : centersInStartBone.entrySet()) {
                Vector3f startBoneSpace = centerEntry.getValue();
                Vector3f localCenter = MyQuaternion.rotate(
                        inverseMassCenter.getRotation(), startBoneSpace, new Vector3f());
                localCenter.addLocal(inverseMassCenter.getTranslation());
                hitBoxLocalCenters.put(centerEntry.getKey(), localCenter);
            }

            // 构建气动计算点缓存
            buildHydrodynamicLocatorsCache(bones);
            
            hitBoxShape = shape;
        }
        return hitBoxShape;
    }

    /**
     * 取得某个碰撞箱在宿主刚体质心坐标系中的几何代表中心。
     * <p>
     * 缓存由 {@link #getCollisionShape(VariantAttr)} 在模型几何构建阶段写入；返回的是副本，
     * 调用方不得依赖修改它来影响缓存。撞箱名不存在或几何尚未构建时返回 {@code null}。
     *
     * @param hitBoxName 碰撞箱名（{@link #hitBoxes} 的键，即 HitBoxAttr 的骨骼名）
     * @return 质心坐标系中的代表中心（新实例），或 {@code null}
     */
    public Vector3f getHitBoxLocalCenter(String hitBoxName) {
        Vector3f center = hitBoxLocalCenters.get(hitBoxName);
        return center == null ? null : center.clone();
    }

    /**
     * 单个碰撞箱在 start_bone 空间中的几何代表中心：按模型 cube 的绝对体积加权。
     * <p>
     * 计算约定见设计文档 §4.1.2：
     * <ul>
     *   <li>单个 cube 直接取其中心；多个 cube 按绝对体积加权；体积权重全为零时退回算术平均；</li>
     *   <li>同一 cube 派生的多个物理代理（{@code wheel} 的球体 + 圆柱体）只计一次：
     *       本方法只遍历 {@link OBone#getCubes()}，不对碰撞形状子代理计数；</li>
     *   <li>该值用于起爆定位，不要求求解重叠实体的精确并集形心。</li>
     * </ul>
     *
     * @param bone        碰撞箱所在骨骼
     * @param pose        骨骼 → start_bone 空间的静态变换
     * @param modelLocation 所属模型（仅用于内容错误信息）
     * @param hitBoxName  碰撞箱名（仅用于内容错误信息）
     * @return start_bone 空间中的代表中心
     * @throws PackContentException 该骨骼没有任何模型 cube，无法给出代表中心
     */
    private static Vector3f cubeCenterInStartBone(OBone bone, Matrix4f pose, ResourceLocation modelLocation, String hitBoxName) {
        List<OCube> cubes = bone.getCubes();
        if (cubes.isEmpty()) {
            throw new PackContentException(Component.translatableWithFallback(
                    "error.machine_max.part.hitbox_bone_without_cube",
                    "Hit-box %2$s on model %1$s has a bone without any cube, cannot derive its representative center",
                    modelLocation.toString(), hitBoxName));
        }
        double totalWeight = 0.0;
        Vector3f weighted = new Vector3f();
        for (OCube cube : cubes) {
            Vec3 size = cube.getSize();
            double volume = Math.abs(size.x * size.y * size.z);
            Vector3f center = PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose));
            weighted.addLocal(center.mult((float) volume));
            totalWeight += volume;
        }
        if (totalWeight <= 1.0e-12) {
            // 体积权重全为零（含零尺寸 cube）：退回 cube 中心的算术平均
            Vector3f sum = new Vector3f();
            for (OCube cube : cubes) {
                sum.addLocal(PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)));
            }
            return sum.multLocal(1f / cubes.size());
        }
        return weighted.multLocal((float) (1.0 / totalWeight));
    }

    /**
     * 获取子部件在指定状态的交互体积，必须在getCollisionShape之后调用
     */
    public CompoundCollisionShape getInteractBoxShape(VariantAttr attr) {
        if (interactBoxShape == null) {
            ResourceLocation modelLocation = attr.getModel();
            var shape = new CompoundCollisionShape(1);
            // 加载模型骨骼
            Map<String, OBone> bones = filterBones(
                    OModel.getORIGINS().get(new ModelIndex("part", modelLocation)).getBones(),
                    startBone, getEffectiveEndBones());
            // 获取定位器
            LinkedHashMap<String, OLocator> locators = LinkedHashMap.newLinkedHashMap(0);
            for (OBone bone : bones.values()) locators.putAll(bone.getLocators());

            for (Map.Entry<String, InteractBoxAttr> interactBoxEntry : this.interactBoxes.entrySet()) {
                String boneName = interactBoxEntry.getValue().getBoneName();
                if (bones.get(boneName) != null) {
                    String interactBoxName = interactBoxEntry.getKey();
                    OBone bone = bones.get(boneName);
                    Matrix4f pose = new Matrix4f();
                    bone.applyTransformToLocal(pose, bones.get(startBone));
                    for (OCube cube : bone.getCubes()) {
                        org.joml.Vector3f size = cube.getSize().scale(0.5f).toVector3f();
                        BoxCollisionShape boxShape = new BoxCollisionShape(
                                Math.max(Math.abs(size.x), 0.01f),
                                Math.max(Math.abs(size.y), 0.01f),
                                Math.max(Math.abs(size.z), 0.01f));
                        // 存储所有状态的子形状对应关系
                        interactBoxNames.put(boxShape.nativeId(), interactBoxName);
                        shape.addChildShape(
                                boxShape,
                                PhysicsHelperKt.toBVector3f(cube.getTransformedCenter(pose)),
                                SparkMathKt.toBQuaternion(cube.getTransformedRotation(pose)).toRotationMatrix());
                    }
                } else {
                    MachineMax.LOGGER.error("未找到对应的交互形状骨骼{}。", interactBoxEntry.getValue().getBoneName());
                }
            }
            shape.correctAxes(this.massCenterTransform);
            interactBoxShape = shape;
        }
        return interactBoxShape;
    }

    /**
     * 获取零件所需渲染的骨骼列表
     *
     * @param variant 变体属性，存储模型路径
     * @return 骨骼列表
     */
    public Map<String, OBone> getBones(VariantAttr variant) {
        if (bonesCache == null) {
            bonesCache = filterBones(
                    OModel.getORIGINS().get(new ModelIndex("part", variant.getModel())).getBones(),
                    startBone, getEffectiveEndBones());
        }
        return bonesCache;
    }

    /**
     * 获取【模型根空间 → start_bone 空间】的换基矩阵，等于 start_bone 父链静态变换的逆。
     *
     * <p>本模组涉及三套坐标系，务必区分：</p>
     * <ul>
     *   <li><b>模型根空间</b>：模型文件（Blockbench）的原始坐标。渲染器
     *       {@code OBone.render} / {@code OBone.applyTransformWithParents} 是从模型根开始
     *       逐级累乘骨骼变换的，因此输入给渲染的骨骼矩阵都表达在模型根空间。</li>
     *   <li><b>start_bone 空间</b>：剥掉 start_bone 祖先链、只保留本子部件自身骨骼链后的坐标。
     *       碰撞子形状（{@link #getCollisionShape}）、{@link #massCenterTransform}、
     *       连接点 locator（{@link #locatorTransforms}）都表达在这个空间。</li>
     *   <li><b>刚体局部空间</b>：start_bone 空间再减去质心，即物理刚体原点所在的坐标系。</li>
     * </ul>
     *
     * <p>用于绑定坐标换算或关节目标采样；绘制时用 {@link #getRenderModelToStartBone} 抵消当前帧的动画链。</p>
     *
     * <p>与 {@link #bonesCache} 相同，本缓存假定一个属性实例只对应一个模型（同变体内复用）。</p>
     *
     * @param variant 变体属性，存储模型路径
     * @return 模型根空间 → start_bone 空间的换基矩阵（无父骨骼时为单位阵）
     */
    public Matrix4f getModelToStartBone(VariantAttr variant) {
        if (modelToStartBone == null) {
            Matrix4f inv = new Matrix4f();
            OBone start = getBones(variant).get(startBone);
            OBone parent = start == null ? null : start.getParent();
            if (parent != null) {
                // applyTransformToLocal(..., null) 会沿父链累乘到模型根，得到 start_bone 父链的静态变换
                parent.applyTransformToLocal(inv.identity(), null);
                inv.invert();
            }
            modelToStartBone = inv;
        }
        return modelToStartBone;
    }

    /** 将当前帧的模型根空间映射到起始骨的绑定空间，供实体与预览共用。 */
    public Matrix4f getRenderModelToStartBone(VariantAttr variant, @Nullable ModelInstance model, float partialTick) {
        var anchor = model == null ? null : model.getOrigin().getBone(startBone);
        if (anchor != null) {
            var inverseChain = anchor.applyTransformWithParents(model.getPose(), new Matrix4f(), partialTick).invertAffine();
            if (inverseChain.isFinite()) {
                return anchor.applyTransformToLocal(new Matrix4f(), anchor).mul(inverseChain);
            }
        }
        // 模型未发布或父链缩放至不可逆时，返回有限的绑定换基。
        return getModelToStartBone(variant);
    }

    /**
     * 计算本子部件质心在模型空间（模型根骨骼坐标系）中的位置。
     *
     * <p>优先使用 mass_center locator 的模型空间位姿；若该 locator 不存在，则回退到
     * {@link #massCenterTransform}（start_bone 空间）与 start_bone 全局变换的合成。</p>
     *
     * <p>该方法同时被真实 {@link io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart} 的
     * 初始布放与预览用 {@link io.github.sweetzonzi.machine_max.common.visual.SubPartAnimatable} 使用，
     * 以保证预览与实体的相对位置一致。</p>
     *
     * @param model 部件模型
     * @return 质心在模型空间中的位置（JME 向量）
     */
    public Vector3f computeGlobalMassCenter(OModel model) {
        Map<String, OBone> bones = filterBones(model.getBones(), startBone, getEffectiveEndBones());

        // 优先：通过 mass_center locator 获取模型空间位置
        // 注意：只能在 start_bone~end_bones 区间内的骨骼里查找 locator，避免误用其他 subpart 的质心，
        // 同时规避多个骨骼同名 locator 时全模型 map 按遍历顺序覆盖导致的不确定性。
        LinkedHashMap<String, OLocator> locators = LinkedHashMap.newLinkedHashMap(0);
        for (OBone bone : bones.values()) locators.putAll(bone.getLocators());
        OLocator mcLocator = locators.get(massCenterName);
        if (mcLocator != null) {
            Matrix4f pose = new Matrix4f();
            pose.identity()
                    .setTranslation(mcLocator.getOffset().toVector3f())
                    .rotateZYX(mcLocator.getRotation().toVector3f());
            mcLocator.getBone().applyTransformToLocal(pose, null); // 追溯到模型根骨骼
            return PhysicsHelperKt.toBVector3f(pose.getTranslation(new org.joml.Vector3f()));
        } else if (model.getLocator(massCenterName) != null) {
            // 全模型存在同名质心 locator 但不在本 subpart 骨骼区间内，提示内容包配置可能有误
            MachineMax.LOGGER.warn(
                    "mass_center({}) 位于 start_bone({}) 到 end_bones({}) 区间之外，已回退到 massCenterTransform。",
                    massCenterName, startBone, getEffectiveEndBones());
        }

        // 回退：massCenterTransform（startBone 空间）合成 startBone 全局变换
        Matrix4f sbGlobalMat = new Matrix4f().identity();
        OBone start = bones.get(startBone);
        if (start != null) start.applyTransformToLocal(sbGlobalMat, null);
        org.joml.Vector3f jomlTrans = new org.joml.Vector3f();
        org.joml.Quaternionf jomlRot = new org.joml.Quaternionf();
        Transform sbGlobalTransform = new Transform(
                PhysicsHelperKt.toBVector3f(sbGlobalMat.getTranslation(jomlTrans)),
                SparkMathKt.toBQuaternion(sbGlobalMat.getNormalizedRotation(jomlRot))
        );
        Transform globalMc = MyMath.combine(massCenterTransform, sbGlobalTransform, null);
        return globalMc.getTranslation();
    }

    /**
     * 设置自动排除骨骼列表（由 VariantAttr 装配时调用）。
     * @param autoEndBones 本子部件所有后代子部件的 start_bone 列表
     */
    void setAutoEndBones(List<String> autoEndBones) {
        this.autoEndBones = autoEndBones == null ? List.of() : autoEndBones;
    }

    /**
     * 装载期检查：本子部件内的连接点、命中框、交互框与子系统，以及流体动力计算点。
     *
     * <p>连接点的定位器必须落在本子部件区间内，命中框引用的子系统、交互框的骨骼同理；
     * 这些引用在各自的属性类里由 {@code validate} 继续校验。</p>
     *
     * <p>流体动力计算点解析失败时运行时退回刚体原点（质心），不会报错，但气动作用点偏离作者意图，
     * 因此只记警告、不阻断装载。空键表示使用质心，属合法写法。</p>
     *
     * @param variant     本子部件所属变体
     * @param subPartName 本子部件名称，用于错误信息与告警
     * @throws PackContentException 任一引用解析失败时抛出
     */
    public void validate(VariantAttr variant, String subPartName) {
        for (Map.Entry<String, ConnectorAttr> connectorEntry : connectors.entrySet()) {
            String connectorName = connectorEntry.getKey();
            ConnectorAttr connector = connectorEntry.getValue();
            String locatorName = connector.getLocatorName();
            if (!locatorTransforms.containsKey(locatorName)) {
                throw new PackContentException(
                        MMLanguageRegistry.ERROR_PART_CONNECTOR_LOCATOR_NOT_FOUND.component(
                                variant.getModel().toString(), connectorName, locatorName));
            }
            connector.validate(variant, subPartName, connectorName);
        }
        for (Map.Entry<String, HitBoxAttr> hitBoxEntry : hitBoxes.entrySet()) {
            hitBoxEntry.getValue().validate(variant, subPartName, hitBoxEntry.getKey());
        }
        for (Map.Entry<String, InteractBoxAttr> interactBoxEntry : interactBoxes.entrySet()) {
            interactBoxEntry.getValue().validate(variant, subPartName, interactBoxEntry.getKey());
        }
        for (Map.Entry<String, AbstractSubsystemAttr> subsystemEntry : subsystems.entrySet()) {
            subsystemEntry.getValue().validate(variant, subPartName, subsystemEntry.getKey());
        }
        if (hydrodynamics.isEmpty()) return;
        Map<String, OBone> bones = getBones(variant);
        for (String key : hydrodynamics.keySet()) {
            if (key.isEmpty() || bones.containsKey(key) || locatorTransforms.containsKey(key)) continue;
            MachineMax.LOGGER.warn(
                    "子部件 {}（模型 {}）的 hydrodynamics 计算点 {} 既不是区间内的骨骼也不是定位器，运行时将退回刚体原点",
                    subPartName, variant.getModel(), key);
        }
    }

    /**
     * 获取真正用于骨骼过滤的结束骨骼列表：配置的 end_bones 与运行时自动排除骨骼（后代子部件 start_bone）的并集。
     * 在过滤骨骼时使用本方法，确保嵌套子部件的骨骼不会被多个子部件重复宣称。
     * @return 合并去重后的结束骨骼列表
     */
    public List<String> getEffectiveEndBones() {
        if (autoEndBones.isEmpty()) return endBones;
        if (endBones.isEmpty()) return autoEndBones;
        LinkedHashSet<String> merged = new LinkedHashSet<>(endBones);
        merged.addAll(autoEndBones);
        return List.copyOf(merged);
    }

    /**
     * 将骨骼列表过滤，只保留在指定骨骼之间的骨骼。
     * <p>规则：</p>
     * <ul>
     *   <li>起始骨骼本身无条件保留；</li>
     *   <li>起始骨骼范围（start_bone 为空表示整棵模型）内的骨骼，若落在任一 end_bones 骨骼的子树内则被排除；</li>
     *   <li>start_bone 为空时同样会递归排除 end_bones 的后代，而不是仅跳过结束骨骼本身。</li>
     * </ul>
     *
     * @param bones     骨骼列表
     * @param startBone 起始骨骼名称
     * @param endBones  结束骨骼名称列表
     * @return 过滤后的骨骼列表
     */
    public static Map<String, OBone> filterBones(LinkedHashMap<String, OBone> bones, String startBone, List<String> endBones) {
        if (startBone.isEmpty() && endBones.isEmpty()) return bones;
        LinkedHashMap<String, OBone> filteredBones = new LinkedHashMap<>();
        for (Map.Entry<String, OBone> entry : bones.entrySet()) {
            String boneName = entry.getKey();
            OBone bone = entry.getValue();
            if (endBones.contains(boneName)) continue; // 跳过结束骨骼本身
            // 判断是否落在起始范围之外（空 start_bone 表示整棵模型都算在内）
            if (!boneName.equals(startBone) && !startBone.isEmpty() && !bone.isChildOf(startBone)) continue;
            // 起始骨骼本身无条件保留；其余骨骼需排除落在结束骨骼子树内的部分
            if (!boneName.equals(startBone)) {
                boolean isExcluded = false;
                for (String excludedBone : endBones) {
                    if (bone.isChildOf(excludedBone)) {
                        isExcluded = true;
                        break;
                    }
                }
                if (isExcluded) continue;
            }
            filteredBones.put(boneName, bone);
        }
        return filteredBones;
    }

    /**
     * 根据子形状ID获取命中框名称
     */
    public String getHitBoxName(long shapeId) {
        return hitBoxNames.get(shapeId);
    }

    /**
     * 根据子形状ID获取交互框名称
     */
    public String getInteractBoxName(long shapeId) {
        return interactBoxNames.get(shapeId);
    }

    private String getBlockCollision() {
        return blockCollision.toString().toLowerCase();
    }

    /**
     * 构建气动计算点缓存
     * 将hydrodynamics配置中的定位器名称映射到实际的定位器名称集合
     */
    private void buildHydrodynamicLocatorsCache(Map<String, OBone> bones) {
        hydrodynamicLocators.clear();
        
        for (Map.Entry<String, HydrodynamicAttr> entry : hydrodynamics.entrySet()) {
            String hydrodynamicName = entry.getKey();
            Set<String> locatorNames = new HashSet<>();
            
            // 如果配置的定位器名称在骨骼中存在，则使用该骨骼下的所有定位器
            if (bones.containsKey(hydrodynamicName)) {
                OBone bone = bones.get(hydrodynamicName);
                locatorNames.addAll(bone.getLocators().keySet());
            } else {
                // 否则直接使用配置的定位器名称
                locatorNames.add(hydrodynamicName);
            }
            
            hydrodynamicLocators.put(hydrodynamicName, locatorNames);
        }
    }

    private void addLocator(Map<String, OLocator> locators, OBone startBone) {
        Matrix4f pose = new Matrix4f();
        Quaternionf quaternion = new Quaternionf();
        org.joml.Vector3f translation = new org.joml.Vector3f();
        for (Map.Entry<String, OLocator> entry : locators.entrySet()) {
            String locatorName = entry.getKey();
            OLocator locator = entry.getValue();

            pose.identity().setTranslation(locator.getOffset().toVector3f()).rotateZYX(locator.getRotation().toVector3f());

            locator.getBone().applyTransformToLocal(pose, startBone);

            Transform transform = new Transform(
                    PhysicsHelperKt.toBVector3f(pose.getTranslation(translation)),
                    SparkMathKt.toBQuaternion(pose.getNormalizedRotation(quaternion))
            );
            locatorTransforms.put(locatorName, transform);
        }
    }
}
