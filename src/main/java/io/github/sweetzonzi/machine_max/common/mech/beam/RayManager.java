package io.github.sweetzonzi.machine_max.common.mech.beam;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.event.PhysicsSnapshotReadyEvent;
import cn.solarmoon.spark_core.physics.PenetrationKey;
import cn.solarmoon.spark_core.physics.body.CollisionGroups;
import cn.solarmoon.spark_core.physics.body.PhysicsBodyExtensionKt;
import cn.solarmoon.spark_core.physics.level.WorldSnapshot;
import com.jme3.bullet.collision.PhysicsCollisionObject;
import com.jme3.bullet.collision.PhysicsRayTestResult;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import io.github.sweetzonzi.machine_max.common.registry.MMDamageTypes;
import io.github.sweetzonzi.machine_max.network.payload.projectile.BeamVisualPayload;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 每 {@link Level} 单例的主线程光束管理器（与 {@code ExplosionManager} 同构）。
 *
 * <p>挂在 {@link PhysicsSnapshotReadyEvent} 上驱动活跃光束，统一执行：</p>
 * <ul>
 *   <li>OU 平滑漂移与高速扫掠子采样去重；</li>
 *   <li>{@link WorldSnapshot#rayTestDp} 载具 {@link SubPart} 命中箱与 PAWN 实体射线；</li>
 *   <li>粗光束实体包围盒补检；</li>
 *   <li>{@link TerrainVoxelDamage} 微体素热熔烧蚀与等效距离穿深衰减；</li>
 *   <li>{@link BeamVisualPayload} 广播给同维度客户端渲染与线光源。</li>
 * </ul>
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID)
public final class RayManager {

    private static final int TARGET_GROUPS = CollisionGroups.PHYSICS_BODY | CollisionGroups.PAWN;
    private static final float TICK_DT_SECONDS = 0.05f;
    private static final double HIT_VELOCITY_SCALE = 1000.0;
    private static final double MIN_CARVE_RADIUS = 0.05;
    private static final double MAX_CARVE_RADIUS = 0.45;

    private static final Map<Level, RayManager> INSTANCES = new ConcurrentHashMap<>();

    private final Level level;
    private final BeamSlotTable slots = new BeamSlotTable();
    private final List<PhysicsRayTestResult> rayResults = new ArrayList<>();
    private final Vector3f dirScratch = new Vector3f();

    private RayManager(Level level) {
        this.level = level;
    }

    public static RayManager get(Level level) {
        return INSTANCES.computeIfAbsent(level, RayManager::new);
    }

    public int activeCount() {
        return slots.count();
    }

    public boolean isActive(int beamId) {
        return slots.findIndexById(beamId) >= 0;
    }

    /**
     * 瞬时脉冲扫描（不占活跃槽位）。
     */
    public void scanPulse(BeamSlotTable.BeamPose pose, BeamPreset preset,
                          @Nullable Entity shooter, @Nullable Set<PenetrationKey> ignoredKeys) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return;
        }
        Vec3 dir = normalizeOrDefault(pose.direction(), new Vec3(0.0, 0.0, 1.0));
        Vec3 up = normalizeOrDefault(pose.up(), new Vec3(0.0, 1.0, 0.0));
        Set<PenetrationKey> dedupParts = new HashSet<>();
        Set<Integer> dedupEntities = new HashSet<>();
        ScanResult result = scanSingleRay(serverLevel, pose.rayOrigin(), dir, preset,
                preset.ablationEnergy(), shooter, ignoredKeys, dedupParts, dedupEntities);
        Vec3 endPos = pose.rayOrigin().add(dir.scale(result.length()));
        broadcastVisual(serverLevel, serverLevel.random.nextInt(), preset,
                pose.visualOrigin(), endPos, up, result.impacted(), false,
                result.scattered(), result.impactNormal());
    }

    /**
     * 启动一条持续托管的光束（{@code BURST} 或 {@code CONTINUOUS}），并立即执行第 0 tick 扫描。
     */
    public int startBeam(int ownerKey, BeamSlotTable.BeamPose initialPose, BeamPreset preset,
                         @Nullable Entity shooter,
                         @Nullable Supplier<BeamSlotTable.BeamPose> poseProvider,
                         @Nullable Set<PenetrationKey> ignoredKeys) {
        if (!(level instanceof ServerLevel serverLevel)) {
            return -1;
        }
        if (ownerKey != 0) {
            int existingId = slots.findIdByOwnerKey(ownerKey);
            if (existingId >= 0) {
                stopBeam(existingId);
            }
        }
        float initAzi = 0f;
        float initEle = 0f;
        if (preset.baseAccuracyMil() > 0f) {
            initAzi = (serverLevel.random.nextFloat() * 2f - 1f) * preset.baseAccuracyMil();
            initEle = (serverLevel.random.nextFloat() * 2f - 1f) * preset.baseAccuracyMil();
        }
        int id = slots.add(ownerKey, initialPose, preset, initAzi, initEle, shooter, poseProvider, ignoredKeys);
        int idx = slots.findIndexById(id);
        if (idx >= 0) {
            Vec3 refDir = new Vec3(slots.refDirX[idx], slots.refDirY[idx], slots.refDirZ[idx]);
            Vec3 up = new Vec3(slots.upX[idx], slots.upY[idx], slots.upZ[idx]);
            Vec3 drifted = BeamMath.applyDrift(refDir, up, initAzi, initEle);
            slots.prevDirX[idx] = drifted.x;
            slots.prevDirY[idx] = drifted.y;
            slots.prevDirZ[idx] = drifted.z;

            Set<PenetrationKey> dedupParts = new HashSet<>();
            Set<Integer> dedupEntities = new HashSet<>();
            ScanResult result = scanSingleRay(serverLevel, initialPose.rayOrigin(), drifted, preset,
                    preset.ablationEnergy(), shooter, ignoredKeys, dedupParts, dedupEntities);
            slots.currentLength[idx] = result.length();
            Vec3 endPos = initialPose.rayOrigin().add(drifted.scale(result.length()));
            broadcastVisual(serverLevel, id, preset,
                    initialPose.visualOrigin(), endPos, up, result.impacted(), false,
                    result.scattered(), result.impactNormal());
        }
        return id;
    }

    /**
     * 按 {@code ownerKey} 启动或刷新持续光束（用于按住扳机续传）。
     */
    public int startOrUpdateContinuous(int ownerKey, BeamSlotTable.BeamPose pose, BeamPreset preset,
                                       @Nullable Entity shooter, @Nullable Set<PenetrationKey> ignoredKeys) {
        if (!(level instanceof ServerLevel)) {
            return -1;
        }
        int existingId = slots.findIdByOwnerKey(ownerKey);
        if (existingId >= 0) {
            int idx = slots.findIndexById(existingId);
            if (idx >= 0 && slots.preset[idx] == preset) {
                slots.updateSource(idx, pose);
                return existingId;
            }
            stopBeam(existingId);
        }
        return startBeam(ownerKey, pose, preset, shooter, null, ignoredKeys);
    }

    public boolean updateBeamSource(int beamId, BeamSlotTable.BeamPose pose) {
        int idx = slots.findIndexById(beamId);
        if (idx < 0) {
            return false;
        }
        slots.updateSource(idx, pose);
        return true;
    }

    public void stopBeam(int beamId) {
        int idx = slots.findIndexById(beamId);
        if (idx < 0) {
            return;
        }
        stopSlot(idx);
    }

    public void stopByOwnerKey(int ownerKey) {
        int id = slots.findIdByOwnerKey(ownerKey);
        if (id >= 0) {
            stopBeam(id);
        }
    }

    private void stopSlot(int idx) {
        if (level instanceof ServerLevel serverLevel) {
            Vec3 vis = new Vec3(slots.visSrcX[idx], slots.visSrcY[idx], slots.visSrcZ[idx]);
            Vec3 up = new Vec3(slots.upX[idx], slots.upY[idx], slots.upZ[idx]);
            broadcastVisual(serverLevel, slots.beamId[idx], slots.preset[idx], vis, vis, up, false, true, false, Vec3.ZERO);
        }
        slots.swapRemove(idx);
    }

    @SubscribeEvent
    public static void onSnapshotReady(PhysicsSnapshotReadyEvent event) {
        if (!(event.getPhysicsLevel().getMcLevel() instanceof ServerLevel serverLevel)) {
            return;
        }
        RayManager manager = INSTANCES.get(serverLevel);
        if (manager != null) {
            manager.tick(serverLevel);
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof Level unloaded) {
            RayManager manager = INSTANCES.remove(unloaded);
            if (manager != null) {
                manager.slots.clear();
            }
        }
    }

    private void tick(ServerLevel serverLevel) {
        if (slots.count() == 0) {
            return;
        }
        Set<PenetrationKey> dedupParts = new HashSet<>();
        Set<Integer> dedupEntities = new HashSet<>();

        for (int i = slots.count() - 1; i >= 0; i--) {
            BeamPreset preset = slots.preset[i];
            int id = slots.beamId[i];

            Supplier<BeamSlotTable.BeamPose> provider = slots.poseProvider[i];
            if (provider != null) {
                BeamSlotTable.BeamPose nextPose = provider.get();
                if (nextPose == null) {
                    stopSlot(i);
                    continue;
                }
                slots.updateSource(i, nextPose);
            } else if (preset.isContinuous()) {
                if (!slots.updatedThisTick[i]) {
                    slots.staleTicks[i]++;
                    if (slots.staleTicks[i] >= BeamSlotTable.STALE_LIMIT_TICKS) {
                        stopSlot(i);
                        continue;
                    }
                }
                slots.updatedThisTick[i] = false;
            }

            if (preset.baseAccuracyMil() > 0f) {
                slots.driftAziMil[i] = BeamMath.nextDriftMil(
                        slots.driftAziMil[i], TICK_DT_SECONDS,
                        preset.baseAccuracyMil(), preset.accuracyDriftTime(),
                        serverLevel.random.nextGaussian());
                slots.driftEleMil[i] = BeamMath.nextDriftMil(
                        slots.driftEleMil[i], TICK_DT_SECONDS,
                        preset.baseAccuracyMil(), preset.accuracyDriftTime(),
                        serverLevel.random.nextGaussian());
            }

            Vec3 rayOrigin = new Vec3(slots.srcX[i], slots.srcY[i], slots.srcZ[i]);
            Vec3 visOrigin = new Vec3(slots.visSrcX[i], slots.visSrcY[i], slots.visSrcZ[i]);
            Vec3 refDir = new Vec3(slots.refDirX[i], slots.refDirY[i], slots.refDirZ[i]);
            Vec3 prevDir = new Vec3(slots.prevDirX[i], slots.prevDirY[i], slots.prevDirZ[i]);
            Vec3 up = new Vec3(slots.upX[i], slots.upY[i], slots.upZ[i]);
            Entity shooter = slots.shooter[i] instanceof Entity e ? e : null;
            Set<PenetrationKey> ignored = slots.ignoredKeys[i];

            Vec3 currDir = BeamMath.applyDrift(refDir, up, slots.driftAziMil[i], slots.driftEleMil[i]);
            double sweepDeg = BeamMath.angleDegrees(prevDir, currDir);
            int subSamples = BeamMath.calcSubSamples(
                    sweepDeg, preset.range(), Math.max(preset.width(), preset.height()));

            dedupParts.clear();
            dedupEntities.clear();
            ScanResult lastResult = new ScanResult(preset.range(), false, false, Vec3.ZERO);
            double subBudget = preset.ablationEnergy() / subSamples;

            for (int s = 0; s < subSamples; s++) {
                double t = subSamples == 1 ? 1.0 : (double) s / (subSamples - 1);
                Vec3 sampleDir = BeamMath.slerpDirection(prevDir, currDir, t);
                lastResult = scanSingleRay(serverLevel, rayOrigin, sampleDir, preset,
                        subBudget, shooter, ignored, dedupParts, dedupEntities);
            }

            slots.prevDirX[i] = currDir.x;
            slots.prevDirY[i] = currDir.y;
            slots.prevDirZ[i] = currDir.z;
            slots.currentLength[i] = lastResult.length();

            Vec3 endPos = rayOrigin.add(currDir.scale(lastResult.length()));
            broadcastVisual(serverLevel, id, preset, visOrigin, endPos, up, lastResult.impacted(), false,
                    lastResult.scattered(), lastResult.impactNormal());

            if (preset.isBurst()) {
                slots.remainingTicks[i]--;
                if (slots.remainingTicks[i] <= 0) {
                    stopSlot(i);
                }
            }
        }
    }

    private record ScanResult(double length, boolean impacted, boolean scattered, Vec3 impactNormal) {
    }

    private static final class HitEntry {
        static final int KIND_SUBPART = 0;
        static final int KIND_ENTITY = 1;
        static final int KIND_TERRAIN = 2;

        final int kind;
        final double distance;
        final double endDistance;
        final Vec3 point;
        final Vec3 normal;
        @Nullable final SubPart subPart;
        @Nullable final HitBox hitBox;
        @Nullable final PenetrationKey key;
        @Nullable final Entity entity;
        final boolean carvable;
        final float destroySpeed;
        final float blockRha;
        final float fillRatio;

        private HitEntry(int kind, double distance, double endDistance, Vec3 point, Vec3 normal,
                         @Nullable SubPart subPart, @Nullable HitBox hitBox, @Nullable PenetrationKey key,
                         @Nullable Entity entity, boolean carvable, float destroySpeed,
                         float blockRha, float fillRatio) {
            this.kind = kind;
            this.distance = distance;
            this.endDistance = endDistance;
            this.point = point;
            this.normal = normal;
            this.subPart = subPart;
            this.hitBox = hitBox;
            this.key = key;
            this.entity = entity;
            this.carvable = carvable;
            this.destroySpeed = destroySpeed;
            this.blockRha = blockRha;
            this.fillRatio = fillRatio;
        }

        static HitEntry subPart(double dist, Vec3 point, Vec3 normal,
                                SubPart subPart, HitBox hitBox, PenetrationKey key) {
            return new HitEntry(KIND_SUBPART, dist, dist, point, normal,
                    subPart, hitBox, key, null, false, 0f, 0f, 0f);
        }

        static HitEntry entity(double dist, Vec3 point, Vec3 normal, Entity entity) {
            return new HitEntry(KIND_ENTITY, dist, dist, point, normal,
                    null, null, null, entity, false, 0f, 0f, 0f);
        }

        static HitEntry terrain(double startDist, double endDist, Vec3 point, Vec3 normal,
                                boolean carvable, float destroySpeed, float blockRha, float fillRatio) {
            return new HitEntry(KIND_TERRAIN, startDist, endDist, point, normal,
                    null, null, null, null, carvable, destroySpeed, blockRha, fillRatio);
        }
    }

    private ScanResult scanSingleRay(
            ServerLevel serverLevel,
            Vec3 origin,
            Vec3 dir,
            BeamPreset preset,
            double rayAblationBudget,
            @Nullable Entity shooter,
            @Nullable Set<PenetrationKey> ignoredKeys,
            Set<PenetrationKey> dedupParts,
            Set<Integer> dedupEntities
    ) {
        double maxRange = preset.range();
        Vec3 maxEnd = origin.add(dir.scale(maxRange));
        float carveRadius = (float) Math.clamp(preset.ablationRadius(), MIN_CARVE_RADIUS, MAX_CARVE_RADIUS);
        List<HitEntry> hits = new ArrayList<>();
        Set<Integer> rayEntitiesSeen = new HashSet<>();
        Vec3 invDir = dir.scale(-1.0);

        // ① 物理快照：载具 SubPart 命中箱 + PAWN 实体代理
        WorldSnapshot snapshot = resolveSnapshot(serverLevel);
        if (snapshot != null) {
            rayResults.clear();
            Vec3d fromDp = new Vec3d(origin.x, origin.y, origin.z);
            Vec3d toDp = new Vec3d(maxEnd.x, maxEnd.y, maxEnd.z);
            snapshot.rayTestDp(fromDp, toDp, rayResults);
            for (PhysicsRayTestResult r : rayResults) {
                PhysicsCollisionObject pco = r.getCollisionObject();
                if ((pco.getCollisionGroup() & TARGET_GROUPS) == 0) continue;
                if (!(pco instanceof PhysicsRigidBody body)) continue;
                Object owner = PhysicsBodyExtensionKt.getOwner(body);
                double frac = r.getHitFraction();
                double dist = frac * maxRange;
                Vec3 point = origin.add(dir.scale(dist));

                if (owner instanceof Entity entity) {
                    if (!canHitEntity(entity, shooter)) continue;
                    if (rayEntitiesSeen.add(entity.getId())) {
                        hits.add(HitEntry.entity(dist, point, invDir, entity));
                    }
                    continue;
                }
                if (!(owner instanceof SubPart subPart)) continue;
                int tri = r.triangleIndex();
                PenetrationKey key = PenetrationKey.fromCollision(pco, tri);
                if (key == null || (ignoredKeys != null && ignoredKeys.contains(key))) continue;
                HitBox hitBox = subPart.findPickableHitBox(tri);
                if (hitBox == null) continue;
                Vector3f n = r.getHitNormalLocal(null);
                if (n.dot(dirScratch.set((float) dir.x, (float) dir.y, (float) dir.z)) > 0f) {
                    n.negateLocal();
                }
                hits.add(HitEntry.subPart(dist, point, new Vec3(n.x, n.y, n.z), subPart, hitBox, key));
            }
        }

        // ② 粗光束实体包围盒补检（保证宽截面波能脉冲与无 PAWN 代理的实体不会漏判）
        AABB searchBox = new AABB(origin, maxEnd).inflate(preset.hitRadius() + 1.0);
        List<Entity> candidates = serverLevel.getEntities(shooter, searchBox, e -> canHitEntity(e, shooter));
        for (Entity entity : candidates) {
            if (rayEntitiesSeen.contains(entity.getId())) continue;
            AABB box = entity.getBoundingBox().inflate(preset.hitRadius());
            Vec3 hitPoint;
            if (box.contains(origin)) {
                hitPoint = origin;
            } else {
                Optional<Vec3> clipped = box.clip(origin, maxEnd);
                if (clipped.isEmpty()) continue;
                hitPoint = clipped.get();
            }
            rayEntitiesSeen.add(entity.getId());
            hits.add(HitEntry.entity(origin.distanceTo(hitPoint), hitPoint, invDir, entity));
        }

        // ③ 地形微体素切片（禁用时回退原版 collision clip）
        if (TerrainVoxelDamage.isEnabled() && preset.ablationEnergy() > 0.0) {
            TerrainVoxelDamage.walkSolidSlices(serverLevel, origin, maxEnd, carveRadius, slice -> {
                int entryCount = slice.entryCount();
                double weightedSpeed = 0.0;
                double weightedRha = 0.0;
                int totalSolid = 0;
                boolean carvable = true;
                for (int k = 0; k < entryCount; k++) {
                    BlockPos pos = slice.blockPos(k);
                    BlockState state = slice.blockState(k);
                    float destroySpeed = state.getDestroySpeed(serverLevel, pos);
                    if (destroySpeed < 0f || !TerrainVoxelDamage.isBlockCarvable(serverLevel, pos, state)) {
                        carvable = false;
                        break;
                    }
                    int count = slice.solidVoxelCount(k);
                    float rha = ArmorUtil.getBlockArmor(serverLevel, state, pos);
                    if (!Float.isFinite(rha) || rha >= Float.MAX_VALUE * 0.5f) {
                        carvable = false;
                        break;
                    }
                    weightedSpeed += (double) destroySpeed * count;
                    weightedRha += (double) rha * count;
                    totalSolid += count;
                }
                float avgSpeed = totalSolid > 0 ? (float) (weightedSpeed / totalSolid) : -1f;
                float avgRha = totalSolid > 0 ? (float) (weightedRha / totalSolid) : Float.MAX_VALUE;
                hits.add(HitEntry.terrain(
                        slice.startDistance(),
                        slice.endDistance(),
                        slice.entryPoint(),
                        invDir,
                        carvable,
                        avgSpeed,
                        avgRha,
                        slice.solidFillRatio()
                ));
                return true;
            });
            PlatformRayHit platformHit = PlatformRayHit.clip(serverLevel, origin, maxEnd, false);
            if (platformHit != null) {
                double dist = origin.distanceTo(platformHit.point());
                hits.add(HitEntry.terrain(dist, dist, platformHit.point(), platformHit.normal(),
                        false, -1f, Float.MAX_VALUE, 1f));
            }
        } else {
            RayHit terrainHit = PlatformRayHit.clipTerrain(serverLevel, null, origin, maxEnd,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, false);
            if (terrainHit != null) {
                double dist = origin.distanceTo(terrainHit.point());
                hits.add(HitEntry.terrain(dist, dist, terrainHit.point(), terrainHit.normal(),
                        false, -1f, Float.MAX_VALUE, 1f));
            }
        }

        if (hits.isEmpty()) {
            return new ScanResult(maxRange, false, false, Vec3.ZERO);
        }

        hits.sort(Comparator.comparingDouble(h -> h.distance));

        DamageSource source = serverLevel.damageSources().source(MMDamageTypes.PROJECTILE, null, shooter);
        Vec3 hitVelocity = dir.scale(HIT_VELOCITY_SCALE);
        float consumedRha = 0f;
        double ablationRemaining = rayAblationBudget;
        double finalLen = maxRange;
        boolean impacted = false;
        boolean scattered = false;
        Vec3 scatterNormal = Vec3.ZERO;
        int entityHits = 0;
        List<BeamAblation.Segment> carveSegments = new ArrayList<>(4);

        for (HitEntry entry : hits) {
            if (entry.distance >= finalLen) {
                break;
            }
            float effDist = BeamMath.effectiveDistance((float) entry.distance, consumedRha, preset.rhaToDistanceRatio());
            if (effDist >= maxRange) {
                finalLen = entry.distance;
                impacted = true;
                if (entry.kind == HitEntry.KIND_SUBPART) {
                    scattered = true;
                    scatterNormal = entry.normal;
                } else if (entry.kind == HitEntry.KIND_TERRAIN) {
                    scattered = true;
                    scatterNormal = resolveTerrainNormal(serverLevel, origin, dir, entry.distance);
                }
                break;
            }

            float penNow = preset.penetrationAt(effDist);
            float dmgNow = preset.damageAt(effDist);

            switch (entry.kind) {
                case HitEntry.KIND_SUBPART -> {
                    if (entry.subPart == null || entry.hitBox == null || entry.key == null) break;
                    if (!dedupParts.add(entry.key)) break;
                    BFDamageContext ctx = BFDamageContext.builder()
                            .source(source)
                            .baseDamage(dmgNow)
                            .penetration(penNow)
                            .hitVelocity(hitVelocity)
                            .hitNormal(entry.normal)
                            .hitPoint(entry.point)
                            .build();
                    ctx.extensions().set(MMDamageExtensions.HIT_BOX, entry.hitBox);
                    ctx.extensions().set(BFDamageExtensions.IMPULSE, 0f);
                    PenetrationResult penRes = entry.subPart.resolvePenetration(ctx);
                    float rha = entry.subPart.getRHA(ctx);
                    BFDamageApi.hurt(entry.subPart, ctx);
                    impacted = true;
                    if (penRes == PenetrationResult.PENETRATED) {
                        consumedRha += Math.max(0f, rha);
                    } else {
                        finalLen = entry.distance;
                        scattered = true;
                        scatterNormal = entry.normal;
                    }
                }
                case HitEntry.KIND_ENTITY -> {
                    if (entry.entity == null) break;
                    if (!dedupEntities.add(entry.entity.getId())) break;
                    BFDamageContext ctx = BFDamageContext.builder()
                            .source(source)
                            .baseDamage(dmgNow)
                            .penetration(penNow)
                            .hitVelocity(hitVelocity)
                            .hitNormal(entry.normal)
                            .hitPoint(entry.point)
                            .build();
                    BFDamageApi.hurt(entry.entity, ctx);
                    if (preset.igniteSeconds() > 0f && entry.entity.isAlive()) {
                        entry.entity.igniteForSeconds(preset.igniteSeconds());
                    }
                    impacted = true;
                    entityHits++;
                    if (!preset.piercing() || entityHits >= preset.maxEntityHits()) {
                        finalLen = entry.distance;
                    }
                }
                case HitEntry.KIND_TERRAIN -> {
                    if (!entry.carvable || entry.destroySpeed < 0f
                            || entry.blockRha >= Float.MAX_VALUE * 0.5f || penNow <= 0f) {
                        finalLen = entry.distance;
                        impacted = true;
                        scattered = true;
                        scatterNormal = resolveTerrainNormal(serverLevel, origin, dir, entry.distance);
                        break;
                    }
                    double thickness = Math.max(0.0, entry.endDistance - entry.distance);
                    double cost = BeamMath.terrainSliceRhaCost(entry.blockRha, penNow, thickness, entry.fillRatio);
                    float sliceRha = entry.blockRha * (float) (thickness * entry.fillRatio);
                    if (!Double.isFinite(cost)) {
                        finalLen = entry.distance;
                        impacted = true;
                        scattered = true;
                        scatterNormal = resolveTerrainNormal(serverLevel, origin, dir, entry.distance);
                        break;
                    }
                    if (cost <= ablationRemaining) {
                        ablationRemaining -= cost;
                        consumedRha += Math.max(0f, sliceRha);
                        BeamAblation.mergeSpan(carveSegments, entry.distance, entry.endDistance,
                                BeamAblation.DEFAULT_MERGE_GAP);
                    } else {
                        double drilled = cost > 0.0 ? thickness * (ablationRemaining / cost) : 0.0;
                        double carvedDepth = BeamMath.stochasticCarveDepth(
                                drilled, thickness, serverLevel.random.nextDouble());
                        if (carvedDepth > 0.0) {
                            BeamAblation.mergeSpan(carveSegments, entry.distance, entry.distance + carvedDepth,
                                    BeamAblation.DEFAULT_MERGE_GAP);
                            finalLen = entry.distance + carvedDepth;
                        } else {
                            finalLen = entry.distance;
                        }
                        if (penNow < entry.blockRha) {
                            scattered = true;
                            scatterNormal = resolveTerrainNormal(serverLevel, origin, dir, finalLen);
                        }
                        ablationRemaining = 0.0;
                        impacted = true;
                    }
                }
                default -> {
                }
            }
            if (finalLen <= entry.distance + 1e-6) {
                break;
            }
        }

        if (!carveSegments.isEmpty() && TerrainVoxelDamage.isEnabled()) {
            VoxelCarveProfile profile = VoxelCarveProfile.thermal(
                    preset.ablationRoughness(), serverLevel.random.nextInt());
            for (BeamAblation.Segment seg : carveSegments) {
                double s = Math.max(0.0, seg.start());
                double e = Math.min(finalLen, BeamMath.carveEndDistance(s, seg.end()));
                if (e <= s + 1e-5) continue;
                TerrainVoxelDamage.carveTunnel(
                        serverLevel,
                        origin.add(dir.scale(s)),
                        origin.add(dir.scale(e)),
                        carveRadius,
                        profile
                );
            }
        }

        return new ScanResult(finalLen, impacted, scattered, scatterNormal);
    }

    private static Vec3 resolveTerrainNormal(ServerLevel serverLevel, Vec3 origin, Vec3 dir, double hitDist) {
        Vec3 from = origin.add(dir.scale(Math.max(0.0, hitDist - 0.25)));
        Vec3 to = origin.add(dir.scale(hitDist + 0.35));
        RayHit terrainHit = PlatformRayHit.clipTerrain(serverLevel, null, from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, false);
        if (terrainHit != null) {
            Vec3 faceNormal = terrainHit.normal();
            if (faceNormal.dot(dir) < -1e-4) {
                return faceNormal;
            }
        }
        return dir.scale(-1.0);
    }

    private static boolean canHitEntity(Entity entity, @Nullable Entity shooter) {
        if (!entity.isAlive() || entity.isSpectator() || !entity.isPickable()) {
            return false;
        }
        if (entity instanceof MMVehicleEntity) {
            return false;
        }
        if (shooter != null && (entity == shooter || entity == shooter.getVehicle())) {
            return false;
        }
        return true;
    }

    @Nullable
    private static WorldSnapshot resolveSnapshot(ServerLevel serverLevel) {
        try {
            return SparkLevel.getPhysicsLevel(serverLevel).getWorld().getWorldSnapshot();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void broadcastVisual(ServerLevel serverLevel, int beamKey, BeamPreset preset,
                                        Vec3 start, Vec3 end, Vec3 up, boolean impacted, boolean stop,
                                        boolean scattered, Vec3 impactNormal) {
        PacketDistributor.sendToPlayersInDimension(serverLevel, new BeamVisualPayload(
                serverLevel.dimension(),
                beamKey,
                (byte) preset.ordinal(),
                impacted,
                stop,
                scattered,
                start.x, start.y, start.z,
                end.x, end.y, end.z,
                (float) up.x, (float) up.y, (float) up.z,
                (float) impactNormal.x, (float) impactNormal.y, (float) impactNormal.z
        ));
    }

    private static Vec3 normalizeOrDefault(Vec3 v, Vec3 fallback) {
        double lenSqr = v.lengthSqr();
        if (!Double.isFinite(lenSqr) || lenSqr < 1e-12) {
            return fallback;
        }
        return v.scale(1.0 / Math.sqrt(lenSqr));
    }
}
