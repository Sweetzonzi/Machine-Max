package io.github.sweetzonzi.machine_max.common.item.prop;

import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.machine_max.common.mech.ray.*;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.network.payload.assembly.MountEditPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.MountEditRequest;
import io.github.sweetzonzi.machine_max.util.data.Axis;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;

import java.util.UUID;

/** 主手电钻只负责创建空孔，安装部件由普通装配流程处理。 */
public final class DrillItem extends Item {
    public DrillItem() {
        super(new Properties().durability(32));
    }

    /** 未命中时返回 null；命中后保留拒绝原因，只有可钻位置携带局部位姿。 */
    public record Target(SubPartRayHit surface, Status status, @Nullable PosRot pose,
                         @Nullable DrillSnap.Projection grid) {}

    /** 客户端提示与服务端提交共用的打孔判定结果。 */
    public enum Status { READY, MATERIAL, LOCKED, TOO_CLOSE, FULL, INVALID, COOLDOWN, NO_SURFACE, EMPTY }

    // 仅客户端渲染和主手输入读写；服务端（包括单人游戏）只使用请求携带的设置。
    private DrillSnap clientSnap = DrillSnap.DEFAULT;
    private @Nullable MountEditRequest previewRequest;

    /** 返回玩家选择的模式，曲面临时回退不改变该设置。 */
    public DrillSnap clientSnap() {
        return clientSnap;
    }

    /** 切换后旧预览失效，等待下一帧重新选点。 */
    public void setClientSnap(DrillSnap snap) {
        clientSnap = snap;
        previewRequest = null;
    }

    /** 从插值眼位选点，只保留可提交的局部坐标，不跨帧持有载具。 */
    @Nullable
    public Target preview(Player player, Vec3 eye) {
        var target = target(player, eye, clientSnap);
        previewRequest = target != null && target.status() == Status.READY
                ? new MountEditRequest(target.surface().subPart().getId(), "", clientSnap,
                coordinatesFromSubPartOrigin(target.surface())) : null;
        return target;
    }

    /** 只判定首个可见表面，禁止透过不可钻的前景选中后方零件。 */
    @Nullable
    public Target target(Player player) {
        return target(player, player.getEyePosition(), DrillSnap.DEFAULT);
    }

    /** 先检查准星表面，再用实际落点的材料、法线和孔距决定是否允许打孔。 */
    @Nullable
    public Target target(Player player, Vec3 eye, DrillSnap snap) {
        var source = DrillSnap.firstSurface(MountRay.hits(player, eye));
        if (source == null) return null;
        var host = source.subPart();
        var grid = snap.gridAt(source);
        var drill = player.getMainHandItem();
        if (!player.getAbilities().instabuild && drill.getDamageValue() >= drill.getMaxDamage())
            return new Target(source, Status.EMPTY, null, grid);
        if (player.isSpectator() || !MountRay.editable(player, host)) return new Target(source, Status.LOCKED, null, grid);
        if (!source.hitBox().attr.getEffectiveMaterial().mount().drillable().orElse(false))
            return new Target(source, Status.MATERIAL, null, grid);
        if (!(source.normal().lengthSqr() > 1e-10)) return new Target(source, Status.INVALID, null, grid);
        var surface = snap.resolve(player, eye, source, grid);
        if (surface == null) return new Target(source, Status.NO_SURFACE, null, grid);
        var mount = surface.hitBox().attr.getEffectiveMaterial().mount();
        if (!mount.drillable().orElse(false)) return new Target(surface, Status.MATERIAL, null, grid);
        var definition = mount.connector().map(MMDynamicRes.CONNECTORS::get).orElse(null);
        if (definition == null) return new Target(surface, Status.INVALID, null, grid);
        if (host.atDrillLimit()) return new Target(surface, Status.FULL, null, grid);
        var pose = localPose(host.transform, surface.point(), surface.normal(), definition.direction());
        if (!host.hasDrillClearance(pose.getPosition())) return new Target(surface, Status.TOO_CLOSE, null, grid);
        if (player.getCooldowns().isOnCooldown(this)) return new Target(surface, Status.COOLDOWN, null, grid);
        return new Target(surface, Status.READY, pose, grid);
    }

    /** HUD、请求和服务端复核共用相对 start_bone 原点的局部米制坐标。 */
    public static Vec3 coordinatesFromSubPartOrigin(SubPartRayHit surface) {
        return DrillSnap.Frame.of(surface).localPoint(surface.point());
    }

    /** 自由定位沿用当前眼位；吸附时提交上一帧显示的格点，避免移动时误钻邻格。 */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        if (hand != InteractionHand.MAIN_HAND || !level.isClientSide()) return InteractionResultHolder.pass(stack);
        if (clientSnap.mode() == DrillSnap.Mode.FREE) {
            var target = target(player);
            if (target == null) return InteractionResultHolder.pass(stack);
            if (target.status() != Status.READY) return InteractionResultHolder.fail(stack);
            PacketDistributor.sendToServer(new MountEditRequest(target.surface().subPart().getId(), ""));
        } else {
            if (previewRequest == null) return InteractionResultHolder.pass(stack);
            PacketDistributor.sendToServer(previewRequest);
            previewRequest = null;
        }
        return InteractionResultHolder.success(stack);
    }

    /** 服务端独立求交；客户端坐标仅用于拒绝错格请求，绝不用于创建孔位。 */
    public void drill(Player player, MountEditRequest request) {
        if (!(player.level() instanceof ServerLevel level)) return;
        var target = target(player, player.getEyePosition(), request.snap());
        if (target == null || target.status() != Status.READY) return;
        var surface = target.surface();
        var host = surface.subPart();
        if (host.getId() != request.host()) return;
        if (request.snap().mode() != DrillSnap.Mode.FREE
                && !(coordinatesFromSubPartOrigin(surface).distanceTo(request.expected()) < 0.01)) return;
        var id = surface.hitBox().attr.getEffectiveMaterial().mount().connector().orElseThrow();
        var data = new CustomConnectorData(UUID.randomUUID(), id, target.pose());
        host.addCustomConnector(data).addToLevel();
        PacketDistributor.sendToPlayersInDimension(level, new MountEditPayload(host.getId(), true, data));
        // 耐久条代表电量，最后一次钻孔后保留工具供换电。
        var stack = player.getMainHandItem();
        if (!player.getAbilities().instabuild && stack.isDamageableItem())
            stack.setDamageValue(stack.getDamageValue() + 1);
        player.getCooldowns().addCooldown(this, 5);
        var p = surface.point();
        level.playSound(null, p.x, p.y, p.z, SoundEvents.GRINDSTONE_USE, SoundSource.PLAYERS, 0.7f, 1.2f);
    }

    /** 将世界命中点和法线还原到质心局部系。切向基准固定在车身上，垂直于基准轴的面使用备用轴。 */
    static PosRot localPose(Transform body, Vec3 point, Vec3 normal, Axis direction) {
        var inverse = cn.solarmoon.spark_core.util.SparkMathKt.toQuaternionf(body.getRotation()).invert();
        var origin = body.getTranslation();
        var local = inverse.transform((float) (point.x - origin.x), (float) (point.y - origin.y),
                (float) (point.z - origin.z), new org.joml.Vector3f());
        var n = inverse.transform((float) normal.x, (float) normal.y, (float) normal.z, new org.joml.Vector3f()).normalize();
        var axis = Axis.axisToVector(direction);
        var up = Math.abs(n.y) < 0.999f ? Vector3f.UNIT_Y : Vector3f.UNIT_Z;
        var frame = new Quaternionf().lookAlong(-n.x, -n.y, -n.z, up.x, up.y, up.z).invert();
        frame.mul(new Quaternionf().rotationTo(axis.x, axis.y, axis.z, 0, 0, 1));
        return new PosRot(new Vector3f(local.x, local.y, local.z), frame.normalize());
    }
}
