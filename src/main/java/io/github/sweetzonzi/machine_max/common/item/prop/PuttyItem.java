package io.github.sweetzonzi.machine_max.common.item.prop;

import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.util.SparkMathKt;
import io.github.sweetzonzi.machine_max.common.attachment.LivingEntityEyesightAttachment;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import io.github.sweetzonzi.machine_max.common.mech.ray.*;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.network.payload.assembly.MountEditPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.MountEditRequest;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

/** 主手补土优先选中直接命中的空孔，其次吸附到可见零件上的最近空闲连接点。 */
public final class PuttyItem extends CanModelItem {
    public PuttyItem() {
        super(new Properties().durability(8), "putty");
    }

    /** 不可用的点也返回状态，供准星提示说明原因。 */
    public enum Status { READY, PRESET, LOCKED, COOLDOWN }

    /** 选中的连接点及其世界中心，HUD 使用相对 start_bone 的局部米制坐标。 */
    public record Target(AbstractConnector connector, Vec3 point, Status status) {
        /** 从连接点中心换基，不使用准星落点或选取框的交点。 */
        public Vec3 coordinates() {
            var mass = connector.subPart.attr.massCenterTransform;
            var offset = connector.offsetFromMassCenter.getTranslation();
            var center = mass.getTranslation();
            var rotated = SparkMathKt.toQuaternionf(mass.getRotation())
                    .transform(new org.joml.Vector3f(offset.x, offset.y, offset.z));
            return new Vec3(rotated).add(center.x, center.y, center.z);
        }
    }

    private static final double HALF = AbstractConnector.PICK_HALF_EXTENT;
    private static final AABB PICK_BOX = new AABB(-HALF, -HALF, -HALF, HALF, HALF, HALF);

    /**
     * 物理快照不包含 TRIGGER。用快照确定遮挡距离，再对可见面的连接点做局部盒相交。
     * 视线缓存补充伸出轮廓的选取框；缓存只提供候选，不能代替当前视线或授权填孔。
     */
    @Nullable
    public Target target(Player player) {
        if (!SeatSubsystem.canUseItems(player)) return null;
        Vec3 start = player.getEyePosition();
        Vec3 end = start.add(player.getViewVector(1).scale(player.entityInteractionRange()));
        var candidates = new java.util.LinkedHashSet<AbstractConnector>();
        SubPartRayHit aimed = null;
        for (var hit : MountRay.hits(player)) {
            if (hit instanceof InteractBoxRayHit || hit instanceof OtherRayHit) continue;
            if (hit instanceof ConnectorRayHit point) {
                candidates.add(point.connector());
                continue;
            }
            if (hit instanceof SubPartRayHit surface) {
                aimed = surface;
                surface.subPart().orderedConnectors().forEach(candidates::add);
            }
            end = hit.point();
            break;
        }
        var eyesight = player.getData(MMAttachments.getENTITY_EYESIGHT().get());
        for (var body : eyesight.getSortedTargetBodyCache()) {
            if (PhysicsBodyExtensionKt.getOwner(body) instanceof AbstractConnector point && point.body == body)
                candidates.add(point);
        }
        AbstractConnector nearest = null;
        for (var point : candidates) {
            if (point.internal || point.hasPart() || point.subPart.level != player.level()
                    || point.subPart.getConnector(point.name) != point) continue;
            Vec3 entry = intersect(point, start, end);
            if (entry == null) continue;
            end = entry;
            nearest = point;
        }
        if (nearest == null && aimed != null) {
            var hitPoint = aimed.point();
            nearest = LivingEntityEyesightAttachment.nearestEmptyConnector(aimed.subPart(),
                    point -> worldCenter(point).distanceToSqr(hitPoint));
        }
        if (nearest == null || !visible(player, start, nearest)) return null;
        return new Target(nearest, worldCenter(nearest), fillStatus(player, nearest));
    }

    /** 只复查最终选中的孔心，防止透过地形、其他零件或当前零件的正面填掉背面孔。 */
    private static boolean visible(Player player, Vec3 start, AbstractConnector point) {
        Vec3 center = worldCenter(point);
        Vec3 delta = center.subtract(start);
        if (delta.length() > player.entityInteractionRange()) return false;
        var end = center.add(delta.normalize().scale(0.01));
        for (var hit : RayQueryContext.begin(player.level(), player, start, end, null).withTerrain().hits()) {
            if (hit instanceof InteractBoxRayHit || hit instanceof OtherRayHit || hit instanceof ConnectorRayHit) continue;
            return hit instanceof SubPartRayHit surface && surface.subPart() == point.subPart
                    && hit.point().distanceTo(center) < 0.01;
        }
        return true;
    }

    /** 空闲连接点的填补条件，供判定框着色与实际选孔共用，不重复发射射线。 */
    public Status fillStatus(Player player, AbstractConnector point) {
        if (!point.subPart.isCustomConnector(point)) return Status.PRESET;
        if (player.isSpectator() || !MountRay.editable(player, point.subPart)) return Status.LOCKED;
        return player.getCooldowns().isOnCooldown(this) ? Status.COOLDOWN : Status.READY;
    }

    /** 由宿主和连接点偏移求世界中心，避免绝对世界坐标提前转为单精度。 */
    private static Vec3 worldCenter(AbstractConnector point) {
        var body = point.subPart.transform;
        var offset = point.offsetFromMassCenter;
        var origin = body.getTranslation();
        var rotation = SparkMathKt.toQuaternionf(body.getRotation());
        var shift = offset.getTranslation();
        var delta = rotation.transform(new org.joml.Vector3f(shift.x, shift.y, shift.z));
        return new Vec3(origin.x + (double) delta.x, origin.y + (double) delta.y, origin.z + (double) delta.z);
    }

    /** 直接命中判定优先于最近点吸附。 */
    @Nullable
    private static Vec3 intersect(AbstractConnector point, Vec3 start, Vec3 end) {
        Vec3 center = worldCenter(point);
        var inverse = SparkMathKt.toQuaternionf(point.subPart.transform.getRotation())
                .mul(SparkMathKt.toQuaternionf(point.offsetFromMassCenter.getRotation())).invert();
        Vec3 from = new Vec3(inverse.transform(start.subtract(center).toVector3f()));
        Vec3 to = new Vec3(inverse.transform(end.subtract(center).toVector3f()));
        if (PICK_BOX.contains(from)) return start;
        var entry = PICK_BOX.clip(from, to);
        if (entry.isEmpty()) return null;
        return start.lerp(end, from.distanceTo(entry.get()) / from.distanceTo(to));
    }

    /** 发送稳定孔名，避免相邻孔因序号变化被误填。 */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        if (hand != InteractionHand.MAIN_HAND || !level.isClientSide()) return InteractionResultHolder.pass(stack);
        var point = target(player);
        if (point == null) return InteractionResultHolder.pass(stack);
        if (point.status() != Status.READY) return InteractionResultHolder.fail(stack);
        PacketDistributor.sendToServer(new MountEditRequest(point.connector().subPart.getId(), point.connector().name));
        return InteractionResultHolder.success(stack);
    }

    /** 服务端再次确认宿主与孔名，填平成功才扣除主手补土罐的一点耐久。 */
    public void fill(Player player, int hostId, String name) {
        if (!(player.level() instanceof ServerLevel level)) return;
        var point = target(player);
        if (point == null || point.status() != Status.READY || !(point.connector() instanceof SimpleConnector hole)
                || hole.subPart.getId() != hostId || !hole.name.equals(name)) return;
        var data = CustomConnectorData.of(hole);
        if (!hole.subPart.fillCustomConnector(name)) return;
        PacketDistributor.sendToPlayersInDimension(level, new MountEditPayload(hostId, false, data));
        player.getMainHandItem().hurtAndBreak(1, player, EquipmentSlot.MAINHAND);
        player.getCooldowns().addCooldown(this, 5);
        var p = point.point();
        level.playSound(null, p.x, p.y, p.z, SoundEvents.SLIME_BLOCK_PLACE,
                SoundSource.PLAYERS, 0.7f, 1.2f);
    }
}
