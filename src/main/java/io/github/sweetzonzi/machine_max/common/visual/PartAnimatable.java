package io.github.sweetzonzi.machine_max.common.visual;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Transform;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.PartPlacementCollision;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.SubPartAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.attr.VariantAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.RegularPartData;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import jme3utilities.math.MyMath;
import lombok.Getter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.HashMap;
import java.util.Map;

@Getter
public class PartAnimatable implements IAnimatable<PartAnimatable> {
    public final RegularPartType partType;
    public final Level level;
    public final Map<String, SubPartAnimatable> subParts = new HashMap<>();
    private final Map<String, PhysicsRigidBody> placementBodies = new HashMap<>();
    private boolean placementCheckEnabled;
    private boolean placementValid = true;
    public VariantAttr variantAttr;
    public SubPartAnimatable rootSubPart;
    public final ModelIndex modelIndex = new ModelIndex("part", ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "empty"));
    public final AnimController animController = new AnimController(this);
    public final ModelController modelController = new ModelController(this);

    public PartAnimatable(Level level, RegularPartType partType, String variant) {
        this.level = level;
        this.partType = partType;
        this.setVariant(variant);
    }

    public PartAnimatable(Level level, RegularPartData partData) {
        this(level,
                level.isClientSide() ?
                        MMDynamicRes.PART_TYPES.get(partData.getRegistryKey()) :
                        MMDynamicRes.SERVER_PART_TYPES.get(partData.getRegistryKey()),
                partData.getVariant());
    }

    /**
     * 在主线程切换预览变体，重建子零件并按模型定义布放到根刚体局部空间。
     *
     * @param variant 部件类型下的变体名称；变体不存在时保留当前预览
     */
    public void setVariant(String variant) {
        VariantAttr variantAttr = partType.getVariant(variant);
        if (variantAttr != null && this.variantAttr != variantAttr) {
            this.variantAttr = variantAttr;
            subParts.clear();
            placementBodies.clear();
            rootSubPart = null;
            // 与实体 RegularPart 共用同一根子部件判定（质量最大者），保证布放/预览锚点一致
            String rootName = variantAttr.getRootSubPartName();
            SubPartAttr rootAttr = rootName == null ? null : variantAttr.subParts.get(rootName);
            for (Map.Entry<String, SubPartAttr> entry : variantAttr.subParts.entrySet()) {
                String name = entry.getKey();
                SubPartAttr attr = entry.getValue();
                SubPartAnimatable subPart = new SubPartAnimatable(variantAttr, attr, level);
                if (name.equals(rootName)) {
                    // 根子部件保持单位变换，由 setTransform/updateTransform 赋予绝对位姿
                    rootSubPart = subPart;
                } else if (rootAttr != null) {
                    subPart.setTransform(attr.initialTransformRelativeTo(variantAttr, rootAttr));
                }
                subParts.put(name, subPart);
            }
            syncPlacementBodies();
        } else MachineMax.LOGGER.error("Variant {} not found for part {}", variant, partType.getRegistryKey());
    }

    /**
     * 以 {@link #rootSubPart} 为锚点设置整体位姿（不做插值）。
     *
     * @param transform 锚点子部件的目标质心位姿（世界坐标）
     */
    public void setTransform(Transform transform) {
        setTransform(transform, rootSubPart);
    }

    /**
     * 以指定子部件为锚点设置整体位姿（不做插值）。
     * <p>锚点的质心被放置到 {@code transform}，其余子部件施加同一刚性增量以保持相对关系。</p>
     *
     * @param transform 目标质心位姿（世界坐标）
     * @param anchor    锚点子部件，为 null 时回退到 {@link #rootSubPart}
     */
    public void setTransform(Transform transform, @Nullable SubPartAnimatable anchor) {
        if (anchor == null) anchor = rootSubPart;
        if (anchor == null) return;
        Transform anchorInverse = anchor.getTransform().invert();
        anchor.setTransform(transform);
        for (SubPartAnimatable subPart : subParts.values()) {
            if (subPart == anchor) continue;
            // 必须先克隆：combine 会就地修改，若直接传入 subPart.getTransform()，
            // 随后的 updateTransform 会把 oldTransform 指到已被改写的对象上，导致失去插值（抖动）
            Transform subPartTransform = subPart.getTransform().clone();
            MyMath.combine(subPartTransform, anchorInverse, subPartTransform);
            MyMath.combine(subPartTransform, transform, subPartTransform);
            subPart.setTransform(subPartTransform);
        }
        syncPlacementBodies();
    }

    /**
     * 以 {@link #rootSubPart} 为锚点更新整体位姿（支持插值）。
     *
     * @param transform 锚点子部件的目标质心位姿（世界坐标）
     */
    public void updateTransform(Transform transform) {
        updateTransformAnchored(transform, rootSubPart);
    }

    /**
     * 以指定名称的子部件为锚点更新整体位姿（支持插值）。
     * <p>用于连接点吸附预览：服务端 {@code AbstractConnector#adjustTransform} 锚定的是
     * 待安装连接点所属的 SubPart，因此预览也必须以该子部件为绝对锚点。</p>
     *
     * @param transform         目标质心位姿（世界坐标）
     * @param anchorSubPartName 锚点子部件名称；为空或不存在时回退到 {@link #rootSubPart}
     */
    public void updateTransform(Transform transform, @Nullable String anchorSubPartName) {
        SubPartAnimatable anchor = anchorSubPartName == null ? null : subParts.get(anchorSubPartName);
        updateTransformAnchored(transform, anchor == null ? rootSubPart : anchor);
    }

    /**
     * 以指定子部件为锚点更新整体位姿（支持插值）。
     * <p>锚点的质心被放置到 {@code transform}，其余子部件施加同一刚性增量以保持相对关系。</p>
     *
     * @param transform 目标质心位姿（世界坐标）
     * @param anchor    锚点子部件，为 null 时不做任何更新
     */
    private void updateTransformAnchored(Transform transform, @Nullable SubPartAnimatable anchor) {
        if (anchor == null) return;
        Transform anchorInverse = anchor.getTransform().invert();
        anchor.updateTransform(transform);
        for (SubPartAnimatable subPart : subParts.values()) {
            if (subPart == anchor) continue;
            // 必须先克隆：combine 会就地修改，若直接传入 subPart.getTransform()，
            // 随后的 updateTransform 会把 oldTransform 指到已被改写的对象上，导致失去插值（抖动）
            Transform subPartTransform = subPart.getTransform().clone();
            MyMath.combine(subPartTransform, anchorInverse, subPartTransform);
            MyMath.combine(subPartTransform, transform, subPartTransform);
            subPart.updateTransform(subPartTransform);
        }
        syncPlacementBodies();
    }

    public void setPlacementCheckEnabled(boolean enabled) {
        placementCheckEnabled = enabled;
        if (enabled) createPlacementBodies();
        else placementValid = true;
    }

    /** 在客户端线程根据当前变换刷新预览碰撞结果。 */
    public void updatePlacementValidity() {
        if (!placementCheckEnabled) return;
        syncPlacementBodies();
        placementValid = !PartPlacementCollision.isOccupied(level, placementBodies.values());
    }

    public boolean isPlacementCheckEnabled() {
        return placementCheckEnabled;
    }

    public boolean isPlacementValid() {
        return placementValid;
    }

    private void syncPlacementBodies() {
        if (placementBodies.isEmpty()) return;
        for (Map.Entry<String, SubPartAnimatable> entry : subParts.entrySet()) {
            PhysicsRigidBody body = placementBodies.get(entry.getKey());
            if (body != null) body.setPhysicsTransform(entry.getValue().getTransform());
        }
    }

    private void createPlacementBodies() {
        if (!placementBodies.isEmpty()) return;
        for (Map.Entry<String, SubPartAnimatable> entry : subParts.entrySet()) {
            PhysicsRigidBody body = new PhysicsRigidBody(entry.getValue().attr.getCollisionShape(variantAttr), 0f);
            body.setCollisionGroup(CollisionGroups.PHYSICS_BODY);
            body.setCollideWithGroups(CollisionGroups.PAWN | CollisionGroups.PHYSICS_BODY);
            placementBodies.put(entry.getKey(), body);
        }
        syncPlacementBodies();
    }

    @Override
    public PartAnimatable getAnimatable() {
        return this;
    }

    @Override
    public @Nullable Level getAnimLevel() {
        return level;
    }

    @Override
    public @NotNull ModelIndex getDefaultModelIndex() {
        return modelIndex;
    }

    @Override
    public @NotNull Map<String, Object> getVariables() {
        return Map.of();
    }

    @Override
    public @NotNull Matrix4f getWorldPositionMatrix(@NotNull Number number) {
        return rootSubPart == null ? new Matrix4f() : rootSubPart.getWorldPositionMatrix(number);
    }

    public @NotNull Matrix4f getRenderWorldPositionMatrix(@NotNull Number number) {
        return rootSubPart == null ? new Matrix4f() : rootSubPart.getRenderWorldPositionMatrix(number);
    }
}
