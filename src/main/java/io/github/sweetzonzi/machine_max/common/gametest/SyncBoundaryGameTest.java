package io.github.sweetzonzi.machine_max.common.gametest;

import com.jme3.math.Transform;
import com.mojang.serialization.MapCodec;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.DestroyableObject;
import io.github.sweetzonzi.machine_max.common.mech.ObjectManager;
import io.github.sweetzonzi.machine_max.common.mech.SyncedDataSnapshot;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.data.CustomConnectorData;
import io.github.sweetzonzi.machine_max.common.mech.part.data.SubPartData;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ISubsystemHost;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.attr.dynamic_attr.AbstractSubsystemAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.data.VehicleData;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackMemberRef;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.network.payload.SubsystemSyncPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleActivityPayload;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehicleAssemblySyncPayload;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 同步边界的服务端契约：一轮批次携带多个子系统条目并能原样往返；零件安装序经持久化往返后
 * 仍然决定控制器成员序。
 *
 * <p>比较用的是<b>持久成员身份</b>（子零件名 + 子系统名），不是运行时对象 ID：恢复会分配新的
 * 运行 ID，用 ID 比较会把"顺序没变"误报成"顺序变了"。</p>
 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SyncBoundaryGameTest {
    private static final String BATCH = "mmSyncBoundary";
    private static final String TURRET = "t90a:t90a_turret";

    private SyncBoundaryGameTest() {
    }

    private static RegularPart turret(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse(TURRET));
        return PartFactory.createRegular(type, type.variants.keySet().iterator().next(), helper.getLevel());
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void repeatPosePreservesDeltasAndRequiresMatchingMembers(GameTestHelper helper) {
        var level = helper.getLevel();
        var first = turret(helper);
        var vehicle = new VehicleCore(level, first);
        var root = first.rootSubPart;
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "测试载具应完成登记");
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            var initial = VehicleAssemblySyncPayload.collectChanges(vehicle);
            int count = initial.common().entries().size();
            helper.assertTrue(count > 0 && !initial.common().repeatPose(), "首次采样应建立位姿基线");
            for (int i = 1; i < 20; i++) {
                if (i == 10) {
                    var joined = VehicleAssemblySyncPayload.snapshot(vehicle);
                    helper.assertTrue(!joined.common().repeatPose() && joined.common().entries().size() == count,
                            "新观察者应直接取得全部成员，挂入不改变广播校正节拍");
                }
                var still = VehicleAssemblySyncPayload.collectChanges(vehicle);
                helper.assertTrue(still.common().repeatPose() && still.common().entries().isEmpty(),
                        "静止时只有重复标记");
                VehicleAssemblySyncPayload.STREAM_CODEC.encode(bytes, still);
                helper.assertTrue(bytes.readableBytes() == 19, "静止车辆只写 UUID、成员头、车况终结符与空弹痕段头");
                helper.assertTrue(still.equals(VehicleAssemblySyncPayload.STREAM_CODEC.decode(bytes)), "重复标记应完整往返");
            }
            var correction = VehicleAssemblySyncPayload.collectChanges(vehicle);
            helper.assertTrue(!correction.common().repeatPose() && correction.common().entries().size() == count,
                    "每 20 tick 发送完整位姿");
            root.setLinearVelocity(new com.jme3.math.Vector3f(1, 0, 0));
            VehicleAssemblySyncPayload.collectChanges(vehicle);
            root.setLinearVelocity(new com.jme3.math.Vector3f());
            float hp = vehicle.getHp();
            vehicle.setHp(hp / 2);
            root.setDurability(root.getDurability() / 2);
            var delta = VehicleAssemblySyncPayload.collectChanges(vehicle);
            helper.assertTrue(delta.common().repeatPose() && !delta.status().isEmpty(),
                    "车况变化随重复标记送达");
            var values = delta.common().entries().stream().filter(entry -> entry.id() == root.getId())
                    .findFirst().orElseThrow().values();
            helper.assertTrue(values.stream().anyMatch(value -> value.value().equals(new org.joml.Vector3f()))
                            && values.stream().anyMatch(value -> value.id() == DestroyableObject.DATA_DURABILITY_ID.id()
                            && value.value().equals(root.getDurability())),
                    "主子件必须携带零速和耐久");
            helper.assertTrue(delta.common().entries().stream().flatMap(entry -> entry.values().stream())
                    .noneMatch(value -> DestroyableObject.isPoseField(value.id())), "复用期间只写变化的非位姿字段");
            VehicleAssemblySyncPayload.STREAM_CODEC.encode(bytes, delta);
            var decoded = VehicleAssemblySyncPayload.STREAM_CODEC.decode(bytes);
            helper.assertTrue(delta.equals(decoded) && !bytes.isReadable(), "重复位姿与变化字段应完整往返");
            vehicle.setHp(hp);
            vehicle.getSyncPoses().invalidate();
            helper.assertTrue(!decoded.common().applyTo(vehicle, vehicle.getSyncedData(), decoded.status())
                    && vehicle.getHp() == hp, "缺少基线时整批拒收");
            helper.assertTrue(correction.common().applyTo(vehicle, vehicle.getSyncedData(), correction.status())
                    && decoded.common().applyTo(vehicle, vehicle.getSyncedData(), decoded.status())
                    && vehicle.getHp() == hp / 2, "有基线时接受携带增量的重复位姿");
            var invalid = new AssemblySync(vehicle.uuid, true, correction.common().entries());
            helper.assertTrue(!invalid.applyTo(vehicle, vehicle.getSyncedData(), List.of()),
                    "复用包不能同时携带子件位姿");
            VehicleAssemblySyncPayload.collectChanges(vehicle);
            root.setRotation(new com.jme3.math.Quaternion().fromAngles(0, 0.5f, 0));
            var turned = VehicleAssemblySyncPayload.collectChanges(vehicle);
            helper.assertTrue(!turned.common().repeatPose() && turned.common().entries().size() == count,
                    "单个关节旋转时整组恢复完整位姿");
            vehicle.addPart(turret(helper));
            helper.assertTrue(!decoded.common().applyTo(vehicle, vehicle.getSyncedData(), decoded.status()),
                    "已变化的成员集不能消费旧基线的重复包");
            var changed = VehicleAssemblySyncPayload.collectChanges(vehicle);
            helper.assertTrue(!changed.common().repeatPose() && changed.common().entries().size() > count,
                    "结构变化后发送完整位姿");
            helper.succeed();
        } finally {
            bytes.release();
            ObjectManager.removeVehicle(vehicle, false);
        }
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void assemblySyncCarriesEveryPoseAndRejectsForeignMembers(GameTestHelper helper) {
        var level = helper.getLevel();
        var first = turret(helper);
        var vehicle = new VehicleCore(level, first);
        vehicle.addPart(turret(helper));
        var other = new VehicleCore(level, turret(helper));
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "测试载具应完成登记");
        helper.assertTrue(ObjectManager.registerVehicle(other), "第二辆车应完成登记");
        var bytes = new RegistryFriendlyByteBuf(Unpooled.buffer(), level.registryAccess());
        try {
            var root = first.rootSubPart;
            var expected = new HashSet<Integer>();
            vehicle.partMap.values().forEach(part -> part.subParts.values().forEach(child -> {
                expected.add(child.getId());
                child.getSyncedData().packDirty();
            }));
            float initial = root.getDurability();
            float hp = vehicle.getHp();
            vehicle.setHp(hp * 0.5f);
            root.setDurability(initial * 0.5f);
            var snapshot = VehicleAssemblySyncPayload.snapshot(vehicle);
            var delta = VehicleAssemblySyncPayload.collectChanges(vehicle);
            helper.assertTrue(delta.common().assemblyId().equals(vehicle.getAssemblyId()), "装配体身份必须匹配");
            helper.assertTrue(delta.common().entries().size() == expected.size(), "每个子件恰好一个样本");
            for (var entry : delta.common().entries()) {
                helper.assertTrue(expected.remove(entry.id()), "子件不能重复或来自另一辆车");
                helper.assertTrue(entry.values().stream().anyMatch(v -> v.value() instanceof org.joml.Vector3f)
                        && entry.values().stream().anyMatch(v -> v.value() instanceof org.joml.Quaternionf),
                        "静止子件也必须携带位置和旋转");
                if (entry.id() == root.getId()) {
                    helper.assertTrue(entry.values().stream().anyMatch(v -> v.id() == DestroyableObject.DATA_DURABILITY_ID.id()
                            && v.value().equals(initial * 0.5f)), "全量采样不得消费后续增量");
                }
            }
            helper.assertTrue(expected.isEmpty(), "不得漏发子件");
            for (var payload : List.of(snapshot, delta)) {
                VehicleAssemblySyncPayload.STREAM_CODEC.encode(bytes, payload);
                var decoded = VehicleAssemblySyncPayload.STREAM_CODEC.decode(bytes);
                helper.assertTrue(payload.equals(decoded) && !bytes.isReadable(), "整车同步应完整往返");
            }
            helper.assertTrue(hp > 0f && !delta.status().isEmpty(), "车况变化应随子件一同发送");
            vehicle.setHp(hp);
            root.setDurability(initial);
            var mixed = new ArrayList<>(delta.common().entries());
            mixed.add(AssemblySync.snapshot(other).entries().getFirst());
            var invalid = new AssemblySync(vehicle.uuid, mixed);
            helper.assertTrue(!invalid.applyTo(vehicle, vehicle.getSyncedData(), delta.status())
                    && root.getDurability() == initial && vehicle.getHp() == hp, "跨装配体批次不得写入车况或子件");
            var foreignType = new SynchedEntityData.DataValue<>(DestroyableObject.DATA_DURABILITY_ID.id(),
                    net.minecraft.network.syncher.EntityDataSerializers.BOOLEAN, true);
            var wrongType = new AssemblySync(vehicle.uuid, List.of(new AssemblySync.Entry(root.getId(), List.of(foreignType))));
            helper.assertTrue(!wrongType.applyTo(vehicle, vehicle.getSyncedData(), delta.status())
                    && vehicle.getHp() == hp, "子件字段类型不符时不得写入车况");
            helper.assertTrue(delta.common().applyTo(vehicle, vehicle.getSyncedData(), delta.status())
                    && root.getDurability() == initial * 0.5f && vehicle.getHp() == hp * 0.5f, "正确批次应写回车况和子件");
            var member = delta.common().entries().getFirst();
            AssemblySync.STREAM_CODEC.encode(bytes, new AssemblySync(vehicle.uuid, List.of(member, member)));
            try {
                AssemblySync.STREAM_CODEC.decode(bytes);
                helper.fail("重复子件 ID 必须拒绝");
            } catch (DecoderException expectedFailure) {
                // 一次同步不能向同一呈现缓冲写入两个样本。
            }
            helper.succeed();
        } finally {
            bytes.release();
            ObjectManager.removeVehicle(vehicle, false);
            ObjectManager.removeVehicle(other, false);
        }
    }

    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void fullRuntimeValuesOverwriteOldDefaultsWithoutConsumingDirty(GameTestHelper helper) {
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), turret(helper));
        try {
            var root = vehicle.partMap.values().iterator().next().rootSubPart;
            var subPartData = root.getSyncedData();
            subPartData.packDirty();
            float initialDurability = root.getDurability();
            var partBaseline = SyncedDataSnapshot.allValues(subPartData);
            var nonDefaults = subPartData.getNonDefaultValues();
            helper.assertTrue(nonDefaults == null || partBaseline.size() > nonDefaults.size(), "快照必须包含默认值");
            root.setDurability(initialDurability * 0.5f);
            var dirty = SyncedDataSnapshot.allValues(subPartData);
            helper.assertTrue(subPartData.packDirty() != null, "快照不应消费脏标记");
            subPartData.assignValues(dirty);
            subPartData.assignValues(partBaseline);
            helper.assertTrue(root.getDurability() == initialDurability && !root.isDestroyed(), "全值补发必须覆盖旧耐久并保留未摧毁状态");

            var notice = new VehicleActivityPayload(helper.getLevel().dimension(), vehicle.uuid, true);
            var bytes = Unpooled.buffer();
            try {
                VehicleActivityPayload.STREAM_CODEC.encode(bytes, notice);
                helper.assertTrue(notice.equals(VehicleActivityPayload.STREAM_CODEC.decode(bytes)), "挂入通知应原样往返");
                helper.assertTrue(!bytes.isReadable(), "挂入通知不附带载具结构");
            } finally {
                bytes.release();
            }
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel(false);
        }
    }

    /** 控制器成员序的持久身份序列：子零件名 / 子系统名。 */
    private static List<String> memberOrder(VehicleCore vehicle) {
        List<String> order = new ArrayList<>();
        for (AbstractSubsystem subsystem : vehicle.getSubsystemController().getAllSubsystems()) {
            order.add(subsystem.getSubPart().name + "/" + subsystem.getName());
        }
        return order;
    }

    /**
     * 一轮批次把同一控制器的多个子系统收进一份包，装配体身份与每个条目的变化值都能原样往返。
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void batchCarriesEveryDirtyEntryAndRoundTrips(GameTestHelper helper) {
        RegularPart part = turret(helper);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), part);
        try {
            List<SubsystemSyncPayload.Entry> entries = new ArrayList<>();
            List<Object> expectedValues = new ArrayList<>();
            for (AbstractSubsystem subsystem : vehicle.getSubsystemController().getAllSubsystems()) {
                // 写一个与默认值不同的耐久，确保本子系统确实有脏字段
                subsystem.setDurability(subsystem.getMaxDurability() * 0.25f);
                List<SynchedEntityData.DataValue<?>> dirty = subsystem.packDirtyValues();
                if (dirty.isEmpty()) continue;
                entries.add(new SubsystemSyncPayload.Entry(subsystem.getSubPart().getId(),
                        subsystem.getSubPart().subsystemIndex(subsystem), dirty));
                expectedValues.add(dirty.getFirst().value());
            }
            helper.assertTrue(entries.size() > 1, "一份批次应能携带多个子系统的条目");
            helper.assertTrue(expectedValues.size() == entries.size(), "抽样值与条目必须一一对应");

            SubsystemSyncPayload batch = new SubsystemSyncPayload(vehicle.getAssemblyId(), entries);
            RegistryFriendlyByteBuf buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(),
                    helper.getLevel().registryAccess());
            try {
                SubsystemSyncPayload.STREAM_CODEC.encode(buffer, batch);
                buffer.readerIndex(0);
                SubsystemSyncPayload decoded = SubsystemSyncPayload.STREAM_CODEC.decode(buffer);
                helper.assertTrue(decoded.assemblyId().equals(vehicle.getAssemblyId()), "装配体身份必须往返");
                helper.assertTrue(decoded.entries().size() == entries.size(), "条目数必须往返");
                for (int i = 0; i < entries.size(); i++) {
                    SubsystemSyncPayload.Entry source = entries.get(i);
                    SubsystemSyncPayload.Entry copy = decoded.entries().get(i);
                    helper.assertTrue(copy.subPartId() == source.subPartId()
                                    && copy.subsystemIndex() == source.subsystemIndex(),
                            "条目寻址必须往返：" + source.subPartId() + ":" + source.subsystemIndex());
                    helper.assertTrue(copy.values().size() == source.values().size(), "条目的值个数必须往返");
                    helper.assertTrue(copy.values().getFirst().value().equals(expectedValues.get(i)),
                            "条目的值必须往返：" + expectedValues.get(i));
                }
                helper.assertTrue(buffer.readableBytes() == 0, "整包读完不应有剩余字节");
            } finally {
                buffer.release();
            }
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }

    /**
     * 合并自 PartAssemblyProgressGameTest：组装进度、材料、做旧、连接点增量（含填孔压缩序号）及非法条目整批拒收。
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void partProgressAndConnectorSyncContract(GameTestHelper helper) {
        var vehicle = new VehicleCore(helper.getLevel(), turret(helper));
        helper.assertTrue(ObjectManager.registerVehicle(vehicle), "炮塔应完成登记");
        try {
            var part = vehicle.partMap.values().iterator().next();
            var root = part.rootSubPart;
            var child = part.subParts.values().stream()
                    .filter(c -> c != root && c.getConnector(0) != null && c.getConnector(0).getIntegrity() > 0)
                    .findFirst().orElseThrow();
            var point = child.getConnector(0);
            float integrity = point.getIntegrity();
            AssemblySync.collectChanges(vehicle);
            var defaults = AssemblySync.snapshot(vehicle);
            for (var entry : defaults.entries()) {
                var target = part.subParts.values().stream().filter(c -> c.getId() == entry.id()).findFirst().orElseThrow();
                helper.assertTrue((entry.staleness() != null) == (target == root)
                        && (entry.progress() != null) == (target == root), "仅根子件携带部件状态");
                int index = 0;
                for (var ignored : target.orderedConnectors()) {
                    helper.assertTrue(entry.connectors().get(index).index() == index, "连接点序号与所属子件的顺序一致");
                    index++;
                }
                helper.assertTrue(entry.connectors().size() == index, "快照应覆盖所有连接点");
            }

            part.setStaleness(0.01f);
            point.changeIntegrity(-integrity);
            AssemblySync.snapshot(vehicle);
            var points = AssemblySync.collectChanges(vehicle);
            var change = points.entries().getFirst();
            helper.assertTrue(points.repeatPose() && points.entries().size() == 1 && change.id() == child.getId()
                    && change.values().isEmpty() && change.connectors().size() == 1 && change.connectors().getFirst().index() == 0,
                    "同档做旧无需发送，静止子件只发送变化的连接点");
            point.changeIntegrity(integrity);
            helper.assertTrue(points.applyTo(vehicle, vehicle.getSyncedData(), List.of()) && point.getIntegrity() == 0f,
                    "连接点的零值应能覆盖客户端缓存");
            AssemblySync.collectChanges(vehicle);
            part.setMaterialProgress(0);
            var material = AssemblySync.collectChanges(vehicle);
            helper.assertTrue(material.repeatPose() && material.entries().size() == 1
                    && material.entries().getFirst().id() == root.getId()
                    && material.entries().getFirst().progress().materialProgress() == 0, "仅材料变化也应同步");
            part.setAssembling(false);
            helper.assertTrue(!AssemblySync.collectChanges(vehicle).entries().getFirst().progress().assembling(),
                    "组装形态可单独关闭");

            part.setAssemblingProgress(0.5f);
            part.setAssemblingProgress(0.25f);
            part.setAssembling(true);
            part.setStaleness(0.5f);
            var joined = AssemblySync.snapshot(vehicle);
            var updates = AssemblySync.collectChanges(vehicle);
            var state = updates.entries().stream().filter(e -> e.id() == root.getId()).findFirst().orElseThrow();
            helper.assertTrue(state.staleness() == 0.5f && state.progress().equals(new AssemblySync.Progress(0.25f, 0, true))
                    && joined.entries().stream().anyMatch(e -> e.id() == root.getId() && e.progress().equals(state.progress())),
                    "挂入快照和共享增量都应包含本轮最终制造状态");
            helper.assertTrue(AssemblySync.collectChanges(vehicle).entries().isEmpty(), "已发送的字段不应重复");
            helper.assertTrue(defaults.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && part.getStaleness() == 0f && part.getAssemblingProgress() == 1f && point.getIntegrity() == integrity,
                    "挂入快照应覆盖缓存里的做旧、组装比例和连接点值");
            helper.assertTrue(updates.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && part.getStaleness() == 0.5f && part.getAssemblingProgress() == 0.25f
                    && part.getMaterialProgress() == 0 && part.isAssembling(), "根子件应写回完整部件状态");

            // 填孔压缩动态孔序号后按当前序号采样并写回
            int presetCount = root.connectors.size();
            var connId = ResourceLocation.parse("machine_max:fixed_up");
            var firstCustom = root.addCustomConnector(new CustomConnectorData(UUID.randomUUID(), connId, new PosRot(new Transform())));
            var secondCustom = root.addCustomConnector(new CustomConnectorData(UUID.randomUUID(), connId, new PosRot(new Transform())));
            AssemblySync.collectChanges(vehicle);
            float customInitial = secondCustom.getIntegrity();
            secondCustom.changeIntegrity(-customInitial);
            helper.assertTrue(root.fillCustomConnector(firstCustom.name), "应能填补第一个孔");
            var customSync = AssemblySync.collectChanges(vehicle);
            var row = customSync.entries().getFirst();
            helper.assertTrue(customSync.repeatPose() && customSync.entries().size() == 1 && row.id() == root.getId()
                    && row.connectors().size() == 1 && row.connectors().getFirst().index() == presetCount,
                    "动态孔按当前序号随根子件独立更新");
            secondCustom.changeIntegrity(customInitial);
            helper.assertTrue(customInitial > 0f && customSync.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && secondCustom.getIntegrity() == 0f, "变化应落在存活的动态孔上");

            // 末项地址或字段类型有误时整批拒收，前半批不得生效
            defaults.applyTo(vehicle, vehicle.getSyncedData(), List.of());
            var validRootState = new AssemblySync.Entry(root.getId(), List.of(), List.of(), 1f, new AssemblySync.Progress(0.25f, 0, true));
            var wrongType = new SynchedEntityData.DataValue<>(0, EntityDataSerializers.BOOLEAN, true);
            for (var invalid : List.of(
                    new AssemblySync.Entry(child.getId(), List.of(), List.of(), 0.75f, null),
                    new AssemblySync.Entry(child.getId(), List.of(), List.of(), null, validRootState.progress()),
                    new AssemblySync.Entry(child.getId(), List.of(),
                            List.of(new AssemblySync.Connector(Integer.MAX_VALUE, List.of(wrongType))), null, null),
                    new AssemblySync.Entry(child.getId(), List.of(),
                            List.of(new AssemblySync.Connector(0, List.of(wrongType))), null, null))) {
                var batch = new AssemblySync(vehicle.uuid, List.of(validRootState, invalid));
                helper.assertTrue(!batch.applyTo(vehicle, vehicle.getSyncedData(), List.of())
                        && part.getStaleness() == 0f && part.getAssemblingProgress() == 1f, "非法条目不得使前半批生效");
            }
            ObjectManager.removeDestroyableObject(root);
            helper.assertTrue(!new AssemblySync(vehicle.uuid, List.of(validRootState)).applyTo(vehicle, vehicle.getSyncedData(), List.of())
                    && part.getAssemblingProgress() == 1f, "已注销根子件不能写入");
            helper.succeed();
        } finally {
            ObjectManager.removeVehicle(vehicle, false);
        }
    }

    /** 一份模板反复放置和收纳后重放，所有引用应只落在当前实例中。 */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void placementRemapsInstalledPartsAndTracks(GameTestHelper helper) {
        var ids = new HashSet<UUID>();
        int connections = 0, tracks = 0;
        for (VehicleData template : MMDynamicRes.TEMPLATES.values()) {
            // 载具原 UUID 可以与首个部件相同，两者独立分配。
            var first = template.parts.values().iterator().next();
            var original = template.withNewUUID(UUID.fromString(first.uuid));
            for (int pass = 0; pass < 2; pass++) {
                var copy = original.instantiate(helper.getLevel());
                helper.assertTrue(!copy.uuid.equals(original.uuid) && ids.add(copy.uuid), "载具 UUID 未刷新");
                helper.assertTrue(copy.parts.size() == original.parts.size(), "部件数量改变");
                var remap = new LinkedHashMap<UUID, UUID>();
                var parts = copy.parts.entrySet().iterator();
                for (var old : original.parts.values()) {
                    var entry = parts.next();
                    var part = entry.getValue();
                    var key = UUID.fromString(part.uuid);
                    helper.assertTrue(entry.getKey().equals(part.uuid) && !part.uuid.equals(old.uuid) && ids.add(key),
                            "新实例部件身份重复或索引与部件不一致");
                    helper.assertTrue(part.registryKey.equals(old.registryKey) && part.variant.equals(old.variant),
                            "安装序或变体改变");
                    remap.put(UUID.fromString(old.uuid), key);
                }
                helper.assertTrue(copy.connections.size() == original.connections.size(), "连接丢失");
                for (int i = 0; i < copy.connections.size(); i++) {
                    var edge = copy.connections.get(i);
                    var old = original.connections.get(i);
                    helper.assertTrue(edge.partUuidA.equals(remap.get(old.partUuidA))
                                    && edge.partUuidS.equals(remap.get(old.partUuidS))
                                    && edge.subPartNameA.equals(old.subPartNameA)
                                    && edge.subPartNameS.equals(old.subPartNameS)
                                    && edge.advConnectorName.equals(old.advConnectorName)
                                    && edge.simpleConnectorName.equals(old.simpleConnectorName), "连接端点串车");
                    connections++;
                }
                helper.assertTrue(copy.trackLinks.size() == original.trackLinks.size(), "履带丢失");
                for (int i = 0; i < copy.trackLinks.size(); i++) {
                    var link = copy.trackLinks.get(i);
                    var old = original.trackLinks.get(i);
                    var members = old.members().stream().map(ref ->
                            new TrackMemberRef(remap.get(ref.partUuid()), ref.subPartName())).toList();
                    helper.assertTrue(link.sprocket().partUuid().equals(remap.get(old.sprocket().partUuid()))
                                    && link.sprocket().subPartName().equals(old.sprocket().subPartName())
                                    && link.members().equals(members) && link.torn().equals(old.torn())
                                    && link.sectionFill().equals(old.sectionFill()), "主动轮、铺设序或履带状态改变");
                    tracks++;
                }
                original = copy;
            }
        }
        helper.assertTrue(connections > 0 && tracks > 0, "模板应覆盖多部件和履带");
        helper.succeed();
    }

    /** 同一个 UUID 同时作为内部部件和外部所有者出现，只改写声明过的槽位和字段。 */
    @GameTest(template = "part_foundation", batch = BATCH)
    public static void onlyDeclaredPartReferencesAreRebound(GameTestHelper helper) {
        var original = MMDynamicRes.TEMPLATES.values().iterator().next();
        var part = original.parts.values().iterator().next();
        var sub = part.subParts.values().iterator().next();
        var old = UUID.fromString(part.uuid);
        var placed = UUID.randomUUID();
        var state = new CompoundTag();
        state.putUUID("part", old);
        state.putUUID("owner", old);
        var attr = new AbstractSubsystemAttr(ResourceLocation.parse("machine_max:reference_test")) {
            @Override public MapCodec<? extends AbstractSubsystemAttr> codec() { throw new AssertionError(); }
            @Override public AbstractSubsystem createSubsystem(ISubsystemHost host, String name) { throw new AssertionError(); }
            @Override public void remapPartReferences(CompoundTag data, Map<UUID, UUID> ids) {
                data.putUUID("part", ids.get(data.getUUID("part")));
            }
        };
        var data = new SubPartData(sub.id, sub.durabilityRatio, sub.posRotVelVel, sub.customConnectors,
                Map.of("hole", state), Map.of("known", state, "other", state));
        var copy = data.forPlacement(sub.posRotVelVel, Map.of("known", attr), Map.of(old, placed));
        var known = copy.subsystemData.get("known");
        helper.assertTrue(known.getUUID("part").equals(placed) && known.getUUID("owner").equals(old),
                "内部部件引用必须随新实例更新，外部身份必须保留");
        helper.assertTrue(state.getUUID("part").equals(old) && copy.subsystemData.get("other").equals(state)
                        && copy.subsystemData.get("other") != state && copy.connectorData.get("hole") != state,
                "放置不得修改源快照或共用其它槽的可变 NBT");
        helper.succeed();
    }

    /**
     * 两个零件的安装序由 {@code parts} 数组的位置承载；JSON 往返并恢复后，控制器成员序仍按该序展开。
     *
     * <p>映射故意按 UUID 字符串<b>降序</b>插入：若顺序回退到 UUID 升序或哈希序，断言必然失败。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void restoreExpandsMembersInPersistedInstallOrder(GameTestHelper helper) {
        RegularPart first = turret(helper);
        RegularPart second = turret(helper);
        VehicleCore restored = null;
        try {
            Map<String, RegularPartData> parts = new LinkedHashMap<>();
            String a = first.getUuid().toString();
            String b = second.getUuid().toString();
            boolean descending = a.compareTo(b) > 0;
            String head = descending ? a : b;
            String tail = descending ? b : a;
            RegularPart headPart = descending ? first : second;
            RegularPart tailPart = descending ? second : first;
            parts.put(head, new RegularPartData(headPart));
            parts.put(tail, new RegularPartData(tailPart));
            helper.assertTrue(head.compareTo(tail) > 0, "夹具的零件映射必须按 UUID 降序插入");

            VehicleData data = new VehicleData("ordered", UUID.randomUUID(),
                    net.minecraft.world.phys.Vec3.ZERO, net.minecraft.world.phys.Vec3.ZERO,
                    net.minecraft.world.phys.Vec3.ZERO, 1f, parts, List.of());
            VehicleData roundTripped = VehicleData.parseFromJson(VehicleData.serializeToJsonString(data))
                    .orElseThrow(() -> new IllegalStateException("载具数据 JSON 往返失败"));
            helper.assertTrue(new ArrayList<>(roundTripped.getParts().keySet()).equals(List.of(head, tail)),
                    "parts 数组的位置序必须让降序插入的零件序穿过 JSON 往返");

            restored = new VehicleCore(helper.getLevel(), roundTripped.normalized(), PartRestoreMode.FULL_STATE);
            List<String> order = memberOrder(restored);
            List<String> expected = new ArrayList<>(memberOrderOf(headPart));
            expected.addAll(memberOrderOf(tailPart));
            helper.assertTrue(order.equals(expected),
                    "恢复后的成员序应按安装序展开，实际 " + order + " / 期望 " + expected);
            helper.succeed();
        } finally {
            if (restored != null) restored.onRemoveFromLevel();
            first.discardUnattached();
            second.discardUnattached();
        }
    }

    /** 单个零件按声明序展开的成员身份序列。 */
    private static List<String> memberOrderOf(RegularPart part) {
        List<String> order = new ArrayList<>();
        for (AbstractSubsystem subsystem : part.getAllSubsystems()) {
            order.add(subsystem.getSubPart().name + "/" + subsystem.getName());
        }
        return order;
    }

    /**
     * 分裂判定的分量序与分量内节点序都按旧节点序展开。
     *
     * <p>两个同型号零件没有连接，因此是两个质量相同的分量：决胜依据只能是"最早成员在旧节点序中的
     * 位置"，不是哈希或质量。分量内节点序同样必须保持安装序——{@code addEdge} 会隐式加入缺失端点，
     * 先加边会把端点排到不该在的位置。</p>
     */
    @GameTest(template = "part_foundation", batch = BATCH, timeoutTicks = 100)
    public static void splitComponentsFollowInstallOrder(GameTestHelper helper) {
        RegularPart first = turret(helper);
        RegularPart second = turret(helper);
        VehicleCore vehicle = new VehicleCore(helper.getLevel(), first);
        try {
            vehicle.addPart(second);
            List<String> installed = new ArrayList<>();
            for (RegularPart part : vehicle.getTopology().nodes()) installed.add(part.getUuid().toString());
            helper.assertTrue(installed.equals(List.of(first.getUuid().toString(), second.getUuid().toString())),
                    "节点序应按安装序：" + installed);

            List<String> partOrder = new ArrayList<>(vehicle.getPartData().keySet());
            helper.assertTrue(partOrder.equals(installed), "getPartData 的键序应等于节点序：" + partOrder);

            var components = vehicle.getTopology().partComponents();
            helper.assertTrue(components.size() == 2, "两个未连接的零件应判成两个分量");
            var root = first.subParts.values().iterator().next();
            var other = second.subParts.values().iterator().next();
            var tree = vehicle.getTopology().joints().rootedAt(root);
            helper.assertTrue(tree.uniquePath(other).isEmpty() && tree.order().stream().allMatch(n -> n.part.part == first),
                    "有根关节树只能展开根所在的连通分量");
            List<String> componentHeads = new ArrayList<>();
            for (var component : components) {
                componentHeads.add(component.nodes().iterator().next().getUuid().toString());
            }
            helper.assertTrue(componentHeads.equals(List.of(first.getUuid().toString(), second.getUuid().toString())),
                    "同质量分量的决胜依据是最早成员位置：" + componentHeads);
            helper.succeed();
        } finally {
            vehicle.onRemoveFromLevel();
        }
    }
}
