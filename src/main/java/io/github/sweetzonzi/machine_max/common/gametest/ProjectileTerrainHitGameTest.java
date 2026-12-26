package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.api.SparkLevel;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.voxel_carve.api.TerrainVoxelDamage;
import io.github.sweetzonzi.voxel_carve.api.VoxelCarveProfile;
import io.github.sweetzonzi.voxel_carve.api.VoxelSurfaceStyle;
import io.github.sweetzonzi.voxel_carve.api.async.VoxelCarveCollector;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionInstance;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionLightParams;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionManager;
import io.github.sweetzonzi.machine_max.common.mech.explosion.ExplosionParams;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit;
import io.github.sweetzonzi.machine_max.common.mech.projectile.type.BallisticProjectileType;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import io.github.sweetzonzi.machine_max.external.MMDynamicRes;
import io.github.sweetzonzi.machine_max.util.mechanic.ArmorUtil;
import io.github.sweetzonzi.machine_max.util.NonFiniteDiagnostics;
import kotlin.ranges.IntRange;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProjectileTerrainHitGameTest {
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void bedrockStopsProjectilesWithoutPoisoningVelocity(GameTestHelper helper) {
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        float armor = ArmorUtil.getProjectileBlockArmor(helper.getLevel(), Blocks.BEDROCK.defaultBlockState(), pos);
        helper.assertTrue(Float.isFinite(armor) && armor > 0f, "Bedrock armor must be positive and finite");
        for (String id : List.of("50mm_pzgr39_apcbc", "30mm_3ubr6_ap")) {
            var type = type(helper, id);
            float speed = type.getBaseVelocity();
            var velocity = new Vector3f(0, 0, speed);
            var projectile = new BallisticProjectile(helper.getLevel(), type,
                    new Vector3f(), velocity, null);
            var result = projectile.onTerrainHit(helper.getLevel(), pos, Blocks.BEDROCK.defaultBlockState(),
                    velocity);
            helper.assertTrue(result.destroyed(), "Bedrock must stop " + id + "; result=" + result);
        }
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void breakableTerrainKeepsFinitePenetrationSpeed(GameTestHelper helper) {
        var type = type(helper, "50mm_pzgr39_apcbc");
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        float speed = type.getBaseVelocity();
        float penetration = type.getBasePenetration();
        float coefficient = type.getPenetrationVelocityCoefficient();
        var velocity = new Vector3f(0, 0, speed);
        var projectile = new BallisticProjectile(helper.getLevel(), type, new Vector3f(), velocity, null);
        for (var block : List.of(Blocks.GLASS, Blocks.DIRT, Blocks.STONE, Blocks.OBSIDIAN)) {
            var state = block.defaultBlockState();
            float armor = ArmorUtil.getProjectileBlockArmor(helper.getLevel(), state, pos);
            var result = projectile.onTerrainHit(helper.getLevel(), pos, state, velocity);
            if (penetration > armor) {
                helper.assertTrue(!result.destroyed(), "Penetrable terrain must allow continued flight: " + block);
                float expected = (float) (speed * Math.pow(1.0 - armor / penetration, 1.0 / coefficient));
                helper.assertTrue(NonFiniteDiagnostics.finite(result.newVelocity())
                                && Math.abs(result.newVelocity().length() - expected) < 0.01f,
                        "穿透后应按剩余穿深反算速率");
            } else {
                helper.assertTrue(result.destroyed(), "Insufficient penetration must stop the projectile");
            }
        }
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void consecutiveDirtHitsSpendTheSamePenetrationBudget(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = type(helper, "30mm_3ubr6_ap");
        var dirt = Blocks.DIRT.defaultBlockState();
        var firstPos = helper.absolutePos(new BlockPos(1, 1, 1));
        float armor = ArmorUtil.getProjectileBlockArmor(level, dirt, firstPos);
        // 取能穿过两格半的初始速率，连续碰撞使用实际入射速度，不读取展示快照。
        float k = type.getPenetrationVelocityCoefficient();
        double pen = 2.5 * armor;
        float speed = (float) (type.getBaseVelocity() * Math.pow(pen / type.getBasePenetration(), 1.0 / k));
        int passCount = 2;
        var projectile = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(speed, 0, 0), null);
        var incoming = new Vector3f(0, 0, speed);
        for (int i = 0; i < passCount; i++) {
            var result = projectile.onTerrainHit(level, firstPos.offset(0, 0, i), dirt, incoming);
            helper.assertTrue(!result.destroyed(), "未穿过第 " + (i + 1) + " 格泥土");
            pen -= armor;
            var outgoing = result.newVelocity();
            double expected = type.getBaseVelocity() * Math.pow(pen / type.getBasePenetration(), 1.0 / k);
            helper.assertTrue(Math.abs(outgoing.z - expected) < 0.01 && outgoing.x == 0f && outgoing.y == 0f,
                    "余额反推的速度应与飞行方向一致，实际 " + outgoing);
            incoming = outgoing;
        }
        var stopped = projectile.onTerrainHit(level, firstPos.offset(0, 0, passCount), dirt, incoming);
        helper.assertTrue(stopped.destroyed(), "半格余额不足以再穿一格泥土");
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void protocolHitSpendsOneLayerAndPublishesItsEnergy(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = type(helper, "30mm_3ubr6_ap");
        float speed = type.getBaseVelocity();
        float armor = type.getBasePenetration() * 0.5f;
        var projectile = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(0, 0, speed), null);
        var target = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(), null) {
            @Override public float getRHA(BFDamageContext ctx) { return armor; }
        };
        Vec3 normal = new Vec3(0, 0, -1);
        var extensions = type.getBaseExtensions();
        var ctx = projectile.buildHurtContext(level, 10f, new Vec3(0, 0, speed), Vec3.ZERO, normal, extensions);
        projectile.dealDamage(target, ctx);
        var hit = projectile.consumePendingHitResult();
        double exit = speed * Math.pow(0.5, 1.0 / type.getPenetrationVelocityCoefficient());
        helper.assertTrue(hit != null && !hit.destroyed() && Math.abs(hit.newVelocity().z - exit) < 0.01,
                "协议穿透应扣掉一层防护");
        // 飞行用世界速度。独立按内容包名义初速和剩余穿深推导应写入伤害扩展的物理量。
        double nominal = type.getExternal().baseVelocity();
        double nominalExit = nominal * Math.pow(0.5, 1.0 / type.getPenetrationVelocityCoefficient());
        double loss = 0.5 * type.getMass() * (nominal * nominal - nominalExit * nominalExit);
        helper.assertTrue(Math.abs(extensions.get(MMDamageExtensions.IMPACT_ENERGY_LOSS) - loss) < loss * 1e-5
                        && Math.abs(extensions.get(BFDamageExtensions.IMPULSE) - type.getMass() * (nominal - nominalExit)) < 0.01,
                "等效冲量、动能损失与同一穿深残量下的名义速度应一致");
        var stopped = projectile.onPartHit(target, new Vec3(0, 0, hit.newVelocity().z), Vec3.ZERO, normal, null);
        helper.assertTrue(stopped != null && stopped.destroyed(), "第二层等值防护应耗尽余额");
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void sharedHurtContextDebitsBothLayers(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = type(helper, "30mm_3ubr6_ap");
        float speed = type.getBaseVelocity();
        var projectile = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(0, 0, speed), null);
        var layer = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(), null) {
            @Override public float getRHA(BFDamageContext ctx) { return type.getBasePenetration() * 0.25f; }
        };
        var ctx = projectile.buildHurtContext(level, 10f, new Vec3(0, 0, speed), Vec3.ZERO,
                new Vec3(0, 0, -1), type.getBaseExtensions());
        projectile.beforePenetrated(layer, ctx);
        projectile.onPenetrated(layer, ctx);
        var body = ctx.childContext(5f, ctx.penetration());
        projectile.beforePenetrated(layer, body);
        projectile.onPenetrated(layer, body);
        var hit = projectile.consumePendingHitResult();
        double expected = speed * Math.pow(0.5, 1.0 / type.getPenetrationVelocityCoefficient());
        helper.assertTrue(hit != null && !hit.destroyed() && Math.abs(hit.newVelocity().z - expected) < 0.01,
                "护甲和本体共享扩展表时各支出一次");
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void asyncLivingHitPublishesFinalVelocity(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = type(helper, "30mm_3ubr6_ap");
        float speed = type.getBaseVelocity();
        var projectile = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(0, 0, speed), null);
        var target = helper.spawn(net.minecraft.world.entity.EntityType.PIG, new BlockPos(2, 2, 2));
        double left = 1 - target.getMaxHealth() / type.getBasePenetration();
        double expected = speed * Math.pow(left, 1.0 / type.getPenetrationVelocityCoefficient());
        var result = projectile.onEntityHit(level, target, new Vec3(0, 0, speed), target.position(), new Vec3(0, 0, -1));
        helper.assertTrue(result == null && projectile.isHitPending(), "普通实体命中应等待主线程结算");
        helper.succeedWhen(() -> {
            var hit = projectile.consumePendingHitResult();
            helper.assertTrue(hit != null && !hit.destroyed() && Math.abs(hit.newVelocity().z - expected) < 0.01,
                    "普通实体穿透后应发布最终速度");
            helper.assertTrue(projectile.consumePendingHitResult() == null, "结果只能消费一次");
        });
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void constantPenetrationSharesBalanceAcrossBlockAndTarget(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = type(helper, "30mm_3ubr6_ap");
        var velocity = new Vector3f(0, 0, type.getBaseVelocity());
        var pos = helper.absolutePos(new BlockPos(1, 1, 1));
        var state = Blocks.DIRT.defaultBlockState();
        float left = type.getBasePenetration() - ArmorUtil.getProjectileBlockArmor(level, state, pos);
        var projectile = new BallisticProjectile(level, type, new Vector3f(), velocity, null) {
            @Override public float getPenetrationVelocityCoefficient() { return 0f; }
        };
        var target = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(), null) {
            @Override public float getRHA(BFDamageContext ctx) { return left; }
        };
        var through = projectile.onTerrainHit(level, pos, state, velocity);
        helper.assertTrue(!through.destroyed() && through.newVelocity().equals(velocity), "零指数在穿透时保速");
        var stopped = projectile.onPartHit(target, new Vec3(0, 0, velocity.z), Vec3.ZERO, new Vec3(0, 0, -1), null);
        helper.assertTrue(stopped != null && stopped.destroyed(), "跨目标续飞必须继承零指数余额");
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void hurtContextAndRicochetUseImpactVelocity(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = type(helper, "7_62x51_m61_ap");
        float speed = type.getBaseVelocity();
        var projectile = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(speed, 0, 0), null);
        var target = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(), null);
        var extensions = new io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions();
        Vec3 impact = new Vec3(0, 0, speed * 0.5);
        var context = projectile.buildHurtContext(level, 10f, impact, Vec3.ZERO, new Vec3(0, 0, -1), extensions);
        double expectedPen = type.getBasePenetration() * Math.pow(0.5, type.getPenetrationVelocityCoefficient());
        helper.assertTrue(Math.abs(extensions.get(MMDamageExtensions.ORIGINAL_PENETRATION) - expectedPen) < 0.01,
                "Damage context must derive penetration from impact velocity");

        projectile.onRicochet(target, context);
        var result = projectile.consumePendingHitResult();
        helper.assertTrue(result != null && !result.destroyed(), "Ricochet must continue flight");
        var reflected = result.newVelocity();
        helper.assertTrue(reflected.x == 0f && reflected.y == 0f && reflected.z < 0f && -reflected.z < impact.z,
                "Ricochet must reverse and slow the impact velocity; actual " + reflected);
        helper.succeed();
    }

    /**
     * 归属落点：伤害源的 causing entity 是弹丸 owner，direct entity 是没有代理实体时的 {@code null}。
     *
     * <p>三条：有 owner 时 {@code getEntity()} 返回射手；没有实体投影时 {@code getDirectEntity()} 为
     * {@code null}（不把射手冒充成直接载体）；无 owner 的弹丸两个位置都是 {@code null}，与归属落地前的
     * 行为一致。</p>
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void damageSourceCarriesTheShooterAsCausingEntity(GameTestHelper helper) {
        var type = type(helper, "50mm_pzgr39_apcbc");
        var shooter = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var victim = helper.makeMockPlayer(net.minecraft.world.level.GameType.SURVIVAL);
        var velocity = new Vector3f(0, 0, type.getBaseVelocity());
        var exts = new io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions();

        var owned = new BallisticProjectile(helper.getLevel(), type, new Vector3f(), velocity, shooter);
        var ctx = owned.buildHurtContext(helper.getLevel(), 10f, Vec3.ZERO, Vec3.ZERO, new Vec3(0, 1, 0), exts);
        helper.assertTrue(owned.getOwner() == shooter, "弹丸应记住发射时写入的归属");
        helper.assertTrue(ctx.source().getEntity() == shooter, "伤害源的 causing entity 应为射手");
        helper.assertTrue(ctx.source().getDirectEntity() == null, "没有实体投影时 direct entity 应为 null");
        helper.assertTrue(MMLanguageRegistry.DEATH_ATTACK_PROJECTILE_PLAYER.tag.equals(
                        deathMessageKey(ctx.source(), victim)),
                "有归属的击杀消息应走带施加者的键，实际 " + deathMessageKey(ctx.source(), victim));

        var ownerless = new BallisticProjectile(helper.getLevel(), type, new Vector3f(), velocity, null);
        var ownerlessCtx = ownerless.buildHurtContext(helper.getLevel(), 10f, Vec3.ZERO, Vec3.ZERO,
                new Vec3(0, 1, 0), exts);
        helper.assertTrue(ownerlessCtx.source().getEntity() == null, "无归属的弹丸不得凭空产生起因实体");
        helper.assertTrue(ownerlessCtx.source().getDirectEntity() == null, "无归属的弹丸同样没有直接载体");
        helper.assertTrue(MMLanguageRegistry.DEATH_ATTACK_PROJECTILE.tag.equals(
                        deathMessageKey(ownerlessCtx.source(), victim)),
                "无归属时交回原版基础键，实际 " + deathMessageKey(ownerlessCtx.source(), victim));

        // 只接管本项目三类伤害：其它类型即使带起因实体也保持原版措辞
        helper.assertTrue("death.attack.generic".equals(
                        deathMessageKey(helper.getLevel().damageSources().source(
                                net.minecraft.world.damagesource.DamageTypes.GENERIC, shooter), victim)),
                "其它伤害类型不得被接管");
        helper.succeed();
    }

    /**
     * 微体素穿透与盲孔续钻：半穿深步枪弹在石块内钻出盲孔并停弹；
     * 第二发同样穿深的弹丸借由已挖出的盲孔穿通剩余厚度，且物理侧挖掘成功排空回主线程权威表。
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 60)
    public static void contiguousWallHasOneEntryAndOneExitAcrossSteps(GameTestHelper helper) {
        var level = helper.getLevel();
        var rel = new BlockPos(1, 2, 2);
        var pos = helper.absolutePos(rel);
        helper.setBlock(rel, Blocks.DIRT);
        helper.setBlock(rel.east(), Blocks.STONE);
        var physics = SparkLevel.getPhysicsLevel(level);
        int sy = pos.getY() >> 4;
        physics.getTerrainManager().scheduleTerrain(new ChunkPos(pos), new IntRange(sy - 1, sy + 1), 120);
        physics.getTerrainManager().scheduleTerrain(new ChunkPos(pos.east()), new IntRange(sy - 1, sy + 1), 120);
        helper.runAfterDelay(6, () -> {
            var type = type(helper, "30mm_3ubr6_ap");
            var start = Vec3.atCenterOf(pos).add(-1, 0, 0);
            var boundary = start.add(1.5, 0, 0);
            var back = boundary.add(1, 0, 0);
            var velocity = new Vector3f(type.getBaseVelocity() * 2, 0, 0);
            var shot = new BallisticProjectile(level, type, new Vector3f(), velocity, null);
            List<ProjectileSurfaceHit> hits = new ArrayList<>();
            var first = shot.traceFlightSegment(physics, start, boundary, velocity, type.getMass(), 7, true, hits::add);
            helper.assertTrue(first.hitTerrain() && !first.stopped() && hits.size() == 1
                            && hits.getFirst().kind() == ProjectileSurfaceHit.Kind.BLOCK_ENTRY
                            && hits.getFirst().state().is(Blocks.DIRT) && hits.getFirst().normal().x == -1,
                    "应只有泥土入口，实际 " + hits);
            var second = shot.traceFlightSegment(physics, boundary, back, first.newVelocity(),
                    type.getMass(), 8, true, hits::add);
            helper.assertTrue(second.hitTerrain() && !second.stopped() && hits.size() == 1,
                    "连续墙面没有内部出入口，实际 " + hits);
            shot.traceFlightSegment(physics, back, back.add(0.5, 0, 0), second.newVelocity(),
                    type.getMass(), 9, false, hits::add);
            helper.assertTrue(hits.size() == 2 && hits.getLast().kind() == ProjectileSurfaceHit.Kind.BLOCK_EXIT
                            && hits.getLast().normal().x == 1 && hits.getLast().state().is(Blocks.STONE)
                            && hits.getLast().point().distanceTo(back) < 1e-5,
                    "空中续段应确认石墙背面的唯一出口，实际 " + hits);
            float k = type.getPenetrationVelocityCoefficient();
            double cost = ArmorUtil.getProjectileBlockArmor(level, Blocks.DIRT.defaultBlockState(), pos)
                    + ArmorUtil.getProjectileBlockArmor(level, Blocks.STONE.defaultBlockState(), pos.east());
            double expected = type.getBasePenetration() * Math.pow(2, k) - cost;
            double actual = type.getBasePenetration() * Math.pow(second.newVelocity().length() / type.getBaseVelocity(), k);
            helper.assertTrue(Math.abs(expected - actual) < 0.001, "跨步应完整扣除两层，余额 " + actual);
            hits.clear();
            var follow = new BallisticProjectile(level, type, new Vector3f(), velocity, null);
            var hole = follow.traceFlightSegment(physics, start, back.add(0.5, 0, 0), velocity,
                    type.getMass(), 12, true, hits::add);
            helper.assertTrue(!hole.hitTerrain() && hits.isEmpty(), "跨步接缝处不应残留实心体素 " + hits);
            helper.succeed();
        });
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 60)
    public static void grazingSlabUsesItsTopAndStopsBeforeWater(GameTestHelper helper) {
        var level = helper.getLevel();
        var rel = new BlockPos(2, 2, 2);
        var pos = helper.absolutePos(rel);
        helper.setBlock(rel, Blocks.STONE_SLAB);
        helper.setBlock(rel.east().below(), Blocks.WATER);
        helper.setBlock(rel.east(2).below(), Blocks.WATER);
        var physics = SparkLevel.getPhysicsLevel(level);
        int sy = pos.getY() >> 4;
        physics.getTerrainManager().scheduleTerrain(new ChunkPos(pos), new IntRange(sy - 1, sy + 1), 120);
        helper.runAfterDelay(6, () -> {
            var type = type(helper, "7_62x51_m61_ap");
            var top = Vec3.atCenterOf(pos);
            var velocity = new Vector3f(2, -1, 0).multLocal(type.getBaseVelocity() * 0.5f / (float) Math.sqrt(5));
            var shot = new BallisticProjectile(level, type, new Vector3f(), velocity, null);
            List<ProjectileSurfaceHit> hits = new ArrayList<>();
            var result = shot.traceFlightSegment(physics, top.add(-0.4, 0.2, 0), top.add(2, -1, 0),
                    velocity, type.getMass(), 10, true, hits::add);
            helper.assertTrue(result.stopped() && hits.size() == 1 && hits.getFirst().normal().y == 1
                            && hits.getFirst().point().distanceTo(top) < 0.08,
                    "擦射半砖应在顶面溅射一次，实际 " + hits);
            helper.succeed();
        });
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 60)
    public static void projectileDrillsBlindHoleThenSecondShotBreaksThrough(GameTestHelper helper) {
        var level = helper.getLevel();
        var relPos = new BlockPos(2, 2, 2);
        helper.setBlock(relPos, Blocks.STONE);
        var absPos = helper.absolutePos(relPos);

        PhysicsLevel pl = SparkLevel.getPhysicsLevel(level);
        int secY = absPos.getY() >> 4;
        pl.getTerrainManager().scheduleTerrain(new ChunkPos(absPos), new IntRange(secY - 1, secY + 1), 120);

        helper.runAfterDelay(6, () -> {
            var type = type(helper, "7_62x51_m61_ap");
            float stoneArmor = ArmorUtil.getProjectileBlockArmor(level, Blocks.STONE.defaultBlockState(), absPos);
            // 穿深恰好对应 0.60 格无损石头。
            float halfPenSpeed = (float) (type.getBaseVelocity() * Math.pow(
                    0.60 * stoneArmor / type.getBasePenetration(),
                    1.0 / type.getPenetrationVelocityCoefficient()));

            Vec3 start = new Vec3(absPos.getX() - 0.5, absPos.getY() + 0.53125, absPos.getZ() + 0.53125);
            Vec3 end = new Vec3(absPos.getX() + 1.5, absPos.getY() + 0.53125, absPos.getZ() + 0.53125);
            Vector3f vel = new Vector3f(halfPenSpeed, 0f, 0f);

            var p1 = new BallisticProjectile(level, type, new Vector3f(), vel, null);
            List<ProjectileSurfaceHit> hits = new ArrayList<>();
            var r1 = p1.traceFlightSegment(pl, start, end, vel, type.getMass(), 101, true, hits::add);
            helper.assertTrue(hits.size() == 1 && hits.getFirst().kind() == ProjectileSurfaceHit.Kind.BLOCK_ENTRY,
                    "盲孔只有入口");
            helper.assertTrue(r1.hitTerrain() && r1.stopped(),
                    "第一发半穿深弹丸应停在石块内部，实际: " + r1);
            helper.assertTrue(r1.stopPoint() != null
                            && r1.stopPoint().x > absPos.getX() + 0.59
                            && r1.stopPoint().x < absPos.getX() + 0.61,
                    "第一发应精确停在约 0.60m 钻深处，实际: " + r1.stopPoint());

            // 立刻用第二发同样穿深的弹丸走同一弹道（验证同物理步 pendingPhysicsHoles 立即可见并穿通）
            var p2 = new BallisticProjectile(level, type, new Vector3f(), vel, null);
            hits.clear();
            var r2 = p2.traceFlightSegment(pl, start, end, vel, type.getMass(), 102, true, hits::add);
            helper.assertTrue(hits.size() == 2 && hits.getFirst().point().x > absPos.getX() + 0.5
                            && hits.getLast().kind() == ProjectileSurfaceHit.Kind.BLOCK_EXIT,
                    "再次命中应从盲孔底部起算，实际 " + hits);
            helper.assertTrue(r2.hitTerrain() && !r2.stopped(),
                    "第二发应穿过第一发钻出的盲孔并击穿剩余 0.40m 石块，实际: " + r2);

            hits.clear();
            var p3 = new BallisticProjectile(level, type, new Vector3f(), vel, null);
            var r3 = p3.traceFlightSegment(pl, start, end, vel, type.getMass(), 103, true, hits::add);
            helper.assertTrue(!r3.hitTerrain() && hits.isEmpty(), "穿过现成通孔不产生扬尘");

            // 排空物理侧挖掘至主线程权威表，核实方块存在微体素损伤
            VoxelCarveCollector.drainPending(level);
            helper.assertTrue(TerrainVoxelDamage.hasDamage(level, absPos),
                    "物理线程挖掘结果应排空同步至主线程微体素权威表");
            helper.assertTrue(TerrainVoxelDamage.getRemainingSolidRatio(level, absPos) < 1.0f,
                    "受损石块的剩余实心比例应严格小于 1.0");
            helper.succeed();
        });
    }

    /**
     * 自建爆炸外圈半损方块削切：爆心旁一定距离的石墙在未达整块摧毁阈值时，
     * 应由 ExplosionInstance.execute() 在朝向爆心的边缘削出微体素缺口。
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 80)
    public static void explosionCarvesRimBlocksWithVoxelDamage(GameTestHelper helper) {
        var level = helper.getLevel();
        // 在模板内立一面 3×3 石墙 (rel z = 3)
        for (int rx = 1; rx <= 3; rx++) {
            for (int ry = 1; ry <= 3; ry++) {
                helper.setBlock(new BlockPos(rx, ry, 3), Blocks.STONE);
            }
        }
        // 在墙前 1.2m 起爆一枚中等装药：使外圈石块落在 [0.25, 1.0] 半损带
        Vec3 origin = Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 2, 1)));
        ExplosionParams params = new ExplosionParams(
                45f, 16f, 200f,
                1.5f, 4.5f, 40f,
                true, 0.85f, 1.0f,
                false, false, List.of(), 1.0f,
                ExplosionParams.DEFAULT_DAMAGE_TYPE, ExplosionLightParams.DEFAULT
        );
        ExplosionManager.get(level).detonate(origin, params, 2026L);

        helper.runAfterDelay(15, () -> {
            int chippedOrBroken = 0;
            int chippedOnly = 0;
            for (int rx = 1; rx <= 3; rx++) {
                for (int ry = 1; ry <= 3; ry++) {
                    BlockPos abs = helper.absolutePos(new BlockPos(rx, ry, 3));
                    if (level.getBlockState(abs).isAir()) {
                        chippedOrBroken++;
                    } else if (TerrainVoxelDamage.hasDamage(level, abs)) {
                        chippedOrBroken++;
                        chippedOnly++;
                    }
                }
            }
            helper.assertTrue(chippedOrBroken > 0, "爆炸应对石墙产生破坏或微体素削切");
            helper.assertTrue(chippedOnly > 0, "爆炸外圈半损石块应产生微体素边缘削切，实际 chippedOnly=" + chippedOnly);
            helper.succeed();
        });
    }

    /**
     * 双轴破坏门控与真实口径区分验证：
     * 1) 7.92mm 曳光弹打黑曜石（钻深与破坏比均低于门槛）不得白嫖啃掉体素；
     * 2) 125mm APFSDS（caliber=28mm 细长脱壳穿甲杆）击穿石块应留下紧致通孔，不崩塌整块 1m³ 石头；
     * 3) 100mm BR-412 全口径重型穿甲弹（caliber=100mm）击穿石块的开孔面积应显著大于 125mm APFSDS。
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 60)
    public static void twoAxisDamageGateProtectsObsidianAndCollapsesStoneUnderHeavyAp(GameTestHelper helper) {
        var level = helper.getLevel();
        var obsRel = new BlockPos(1, 1, 2);
        var stoneDartRel = new BlockPos(3, 1, 2);
        var stoneFullBoreRel = new BlockPos(2, 3, 2);
        helper.setBlock(obsRel, Blocks.OBSIDIAN);
        helper.setBlock(stoneDartRel, Blocks.STONE);
        helper.setBlock(stoneFullBoreRel, Blocks.STONE);

        var obsAbs = helper.absolutePos(obsRel);
        var stoneDartAbs = helper.absolutePos(stoneDartRel);
        var stoneFullBoreAbs = helper.absolutePos(stoneFullBoreRel);

        PhysicsLevel pl = SparkLevel.getPhysicsLevel(level);
        int secY = obsAbs.getY() >> 4;
        IntRange yRange = new IntRange(secY - 1, secY + 1);
        pl.getTerrainManager().scheduleTerrain(new ChunkPos(obsAbs), yRange, 120);
        pl.getTerrainManager().scheduleTerrain(new ChunkPos(stoneDartAbs), yRange, 120);
        pl.getTerrainManager().scheduleTerrain(new ChunkPos(stoneFullBoreAbs), yRange, 120);

        helper.runAfterDelay(6, () -> {
            // 1) 7.92mm 曳光弹打黑曜石：应被挡停且零微体素损伤
            var rifle = type(helper, "7_92x57_spur_t");
            Vector3f rifleVel = new Vector3f(0f, 0f, rifle.getBaseVelocity());
            var pRifle = new BallisticProjectile(level, rifle, new Vector3f(), rifleVel, null);
            Vec3 obsStart = new Vec3(obsAbs.getX() + 0.5, obsAbs.getY() + 0.5, obsAbs.getZ() - 0.5);
            Vec3 obsEnd = new Vec3(obsAbs.getX() + 0.5, obsAbs.getY() + 0.5, obsAbs.getZ() + 1.5);
            var obsRes = pRifle.traverseTerrainSegment(level, pl.getTerrainVoxels(), obsStart, obsEnd, rifleVel, 301);
            helper.assertTrue(obsRes.hitTerrain() && obsRes.stopped(), "7.92mm 打黑曜石必须停弹");

            // 2) 125mm APFSDS（caliber=28mm 细杆）打石头：直接击穿并留下紧致穿孔，不整块崩塌
            var apfsds = type(helper, "125mm_3bm42_ap");
            Vector3f apfsdsVel = new Vector3f(0f, 0f, apfsds.getBaseVelocity());
            var pDart = new BallisticProjectile(level, apfsds, new Vector3f(), apfsdsVel, null);
            Vec3 dartStart = new Vec3(stoneDartAbs.getX() + 0.5, stoneDartAbs.getY() + 0.5, stoneDartAbs.getZ() - 0.5);
            Vec3 dartEnd = new Vec3(stoneDartAbs.getX() + 0.5, stoneDartAbs.getY() + 0.5, stoneDartAbs.getZ() + 1.5);
            var dartRes = pDart.traverseTerrainSegment(level, pl.getTerrainVoxels(), dartStart, dartEnd, apfsdsVel, 302);
            helper.assertTrue(dartRes.hitTerrain() && !dartRes.stopped(),
                    "125mm APFSDS 应直接击穿石块; res=" + dartRes);

            // 3) 100mm 全口径 APCBC（caliber=100mm）打石头：直接击穿且孔径明显粗于 APFSDS
            var fullBore = type(helper, "100mm_br412_ap");
            Vector3f fullVel = new Vector3f(0f, 0f, fullBore.getBaseVelocity());
            var pFull = new BallisticProjectile(level, fullBore, new Vector3f(), fullVel, null);
            Vec3 fullStart = new Vec3(stoneFullBoreAbs.getX() + 0.5, stoneFullBoreAbs.getY() + 0.5, stoneFullBoreAbs.getZ() - 0.5);
            Vec3 fullEnd = new Vec3(stoneFullBoreAbs.getX() + 0.5, stoneFullBoreAbs.getY() + 0.5, stoneFullBoreAbs.getZ() + 1.5);
            var fullRes = pFull.traverseTerrainSegment(level, pl.getTerrainVoxels(), fullStart, fullEnd, fullVel, 303);
            helper.assertTrue(fullRes.hitTerrain() && !fullRes.stopped(),
                    "100mm 全口径 AP 应直接击穿石块; res=" + fullRes);

            VoxelCarveCollector.drainPending(level);
            helper.assertFalse(TerrainVoxelDamage.hasDamage(level, obsAbs),
                    "7.92mm 打黑曜石低于啃噬门槛，不得留下微体素损伤");
            helper.assertFalse(level.getBlockState(stoneDartAbs).isAir(),
                    "125mm APFSDS 细杆穿石不应像高爆弹一样令整块 1m³ 石头崩塌");
            float dartRatio = TerrainVoxelDamage.getRemainingSolidRatio(level, stoneDartAbs);
            float fullRatio = level.getBlockState(stoneFullBoreAbs).isAir()
                    ? 0f
                    : TerrainVoxelDamage.getRemainingSolidRatio(level, stoneFullBoreAbs);
            helper.assertTrue(dartRatio > 0.70f && dartRatio < 0.98f,
                    "125mm APFSDS 穿石剩余实心比例应落在紧致穿孔区间，实际=" + dartRatio);
            helper.assertTrue(fullRatio < dartRatio - 0.15f,
                    "100mm 全口径 AP 穿孔应显著粗于 125mm APFSDS（fullRatio=" + fullRatio + ", dartRatio=" + dartRatio + "）");
            helper.succeed();
        });
    }

    /**
     * 原版射线与原版箭矢微体素穿孔兼容验证：
     * 1) 在石块上挖出 0.25m 通孔后，COLLIDER 与 VISUAL 模式的 level.clip 应直接穿透通孔命中后方挡墙；
     * 2) OUTLINE 模式保持整块轮廓，确保玩家仍能选中并挖掘受损方块；
     * 3) 真实原版慢速 Arrow 飞经通孔（中途落点在空洞内部）不得半空定格，应顺利穿过通孔击中后墙。
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 60)
    public static void vanillaArrowAndClipPassThroughCarvedVoxelHole(GameTestHelper helper) {
        var level = helper.getLevel();
        var frontRel = new BlockPos(2, 2, 1);
        var backRel = new BlockPos(2, 2, 3);
        helper.setBlock(frontRel, Blocks.STONE);
        helper.setBlock(backRel, Blocks.STONE);

        var frontAbs = helper.absolutePos(frontRel);
        var backAbs = helper.absolutePos(backRel);

        Vec3 holeStart = new Vec3(frontAbs.getX() + 0.5, frontAbs.getY() + 0.5, frontAbs.getZ());
        Vec3 holeEnd = new Vec3(frontAbs.getX() + 0.5, frontAbs.getY() + 0.5, frontAbs.getZ() + 1.0);
        TerrainVoxelDamage.carveTunnel(level, holeStart, holeEnd, 0.25f,
                VoxelCarveProfile.CLEAN);
        helper.assertTrue(TerrainVoxelDamage.hasDamage(level, frontAbs), "前墙应存在微体素通孔损伤");

        Vec3 rayFrom = new Vec3(frontAbs.getX() + 0.5, frontAbs.getY() + 0.5, frontAbs.getZ() - 0.5);
        Vec3 rayTo = new Vec3(backAbs.getX() + 0.5, backAbs.getY() + 0.5, backAbs.getZ() + 0.5);

        var colliderHit = level.clip(new net.minecraft.world.level.ClipContext(
                rayFrom, rayTo,
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty()));
        helper.assertTrue(colliderHit.getBlockPos().equals(backAbs),
                "COLLIDER 射线应穿透微体素通孔命中后墙 " + backAbs + "，实际命中=" + colliderHit.getBlockPos());

        var visualHit = level.clip(new net.minecraft.world.level.ClipContext(
                rayFrom, rayTo,
                net.minecraft.world.level.ClipContext.Block.VISUAL,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty()));
        helper.assertTrue(visualHit.getBlockPos().equals(backAbs),
                "VISUAL 射线应穿透微体素通孔命中后墙 " + backAbs + "，实际命中=" + visualHit.getBlockPos());

        var outlineHit = level.clip(new net.minecraft.world.level.ClipContext(
                rayFrom, rayTo,
                net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty()));
        helper.assertTrue(outlineHit.getBlockPos().equals(frontAbs),
                "OUTLINE 选块轮廓应仍命中受损前墙 " + frontAbs + "，实际命中=" + outlineHit.getBlockPos());

        // 模拟 TaCZ / SuperbWarfare 自建 DDA 循环的调用路径：绕开 level.clip，直接调 getBlockShape + clipWithInteractionOverride
        var customCtx = new net.minecraft.world.level.ClipContext(
                rayFrom, rayTo,
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty());
        var frontState = level.getBlockState(frontAbs);
        var customShape = customCtx.getBlockShape(frontState, level, frontAbs);
        var customPass = level.clipWithInteractionOverride(rayFrom, rayTo, frontAbs, customShape, frontState);
        helper.assertTrue(customPass == null,
                "TaCZ/SBW 路径直接调 getBlockShape + clipWithInteractionOverride 穿孔应返回 null，实际=" + customPass);

        Vec3 rimFrom = new Vec3(frontAbs.getX() + 0.1, frontAbs.getY() + 0.1, frontAbs.getZ() - 0.5);
        Vec3 rimTo = new Vec3(frontAbs.getX() + 0.1, frontAbs.getY() + 0.1, frontAbs.getZ() + 1.5);
        var rimCtx = new net.minecraft.world.level.ClipContext(
                rimFrom, rimTo,
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                net.minecraft.world.phys.shapes.CollisionContext.empty());
        var rimShape = rimCtx.getBlockShape(frontState, level, frontAbs);
        var customRimHit = level.clipWithInteractionOverride(rimFrom, rimTo, frontAbs, rimShape, frontState);
        helper.assertTrue(customRimHit != null && customRimHit.getBlockPos().equals(frontAbs),
                "TaCZ/SBW 路径击中未损边缘应正常返回命中");

        // 发射一支慢速原版无重力箭矢（每 tick 仅前进 0.45 格，确保中途位置必落入通孔内部）
        var arrow = new net.minecraft.world.entity.projectile.Arrow(
                net.minecraft.world.entity.EntityType.ARROW, level);
        arrow.setNoGravity(true);
        arrow.setPos(frontAbs.getX() + 0.5, frontAbs.getY() + 0.5, frontAbs.getZ() - 0.3);
        arrow.setDeltaMovement(0.0, 0.0, 0.45);
        level.addFreshEntity(arrow);

        helper.runAfterDelay(12, () -> {
            double arrowZ = arrow.getZ();
            arrow.discard();
            helper.assertTrue(arrowZ > frontAbs.getZ() + 1.1,
                    "原版箭矢应顺利穿过微体素通孔（frontZ+1=" + (frontAbs.getZ() + 1.0)
                            + "），实际停在 z=" + arrowZ);
            helper.succeed();
        });
    }

    /**
     * VoxelCarve 1.1.0 共享角点场与材质切面适配验证：
     * 1) 校验爆炸材质切面分桶（金属 STANDARD / 木土 CHIPPED / 砖石 BLOCKY）与冷材质识别；
     * 2) 混合材质墙（砖 + 土）在爆炸后由 VoxelFieldCarve 产生微体素削切，且黑曜石掩体后方的泥土受遮挡保持完好。
     */
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 80)
    public static void explosionFieldCarvesMixedWallAndPreservesShieldedBlocks(GameTestHelper helper) {
        helper.assertTrue(ExplosionInstance.resolveExplosionSurfaceStyle(Blocks.IRON_BLOCK.defaultBlockState())
                == VoxelSurfaceStyle.STANDARD, "金属材质应走 STANDARD");
        helper.assertTrue(ExplosionInstance.resolveExplosionSurfaceStyle(Blocks.OAK_PLANKS.defaultBlockState())
                == VoxelSurfaceStyle.CHIPPED, "木材材质应走 CHIPPED");
        helper.assertTrue(ExplosionInstance.resolveExplosionSurfaceStyle(Blocks.DIRT.defaultBlockState())
                == VoxelSurfaceStyle.CHIPPED, "泥土材质应走 CHIPPED");
        helper.assertTrue(ExplosionInstance.resolveExplosionSurfaceStyle(Blocks.BRICKS.defaultBlockState())
                == VoxelSurfaceStyle.BLOCKY, "砖石材质应走 BLOCKY");
        helper.assertTrue(ExplosionInstance.isColdSurfaceBlock(Blocks.ICE.defaultBlockState())
                && ExplosionInstance.isColdSurfaceBlock(Blocks.SNOW_BLOCK.defaultBlockState())
                && ExplosionInstance.isColdSurfaceBlock(Blocks.OAK_LEAVES.defaultBlockState()),
                "冰雪与树叶应识别为冷材质表面");

        var level = helper.getLevel();
        // 混合墙（z = 3）：左侧砖块（x=1..2），右侧泥土（x=3）
        for (int ry = 1; ry <= 3; ry++) {
            helper.setBlock(new BlockPos(1, ry, 3), Blocks.BRICKS);
            helper.setBlock(new BlockPos(2, ry, 3), Blocks.BRICKS);
            helper.setBlock(new BlockPos(3, ry, 3), Blocks.DIRT);
        }
        // 在 x=3 前方放一块 1×3 黑曜石掩体（z = 2）与后方受庇护泥土（z = 4）
        for (int ry = 1; ry <= 3; ry++) {
            helper.setBlock(new BlockPos(3, ry, 2), Blocks.OBSIDIAN);
            helper.setBlock(new BlockPos(3, ry, 4), Blocks.DIRT);
        }

        Vec3 origin = Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 2, 1)));
        ExplosionParams params = new ExplosionParams(
                45f, 18f, 220f,
                1.6f, 5.0f, 40f,
                true, 0.85f, 1.0f,
                false, false, List.of(), 1.0f,
                ExplosionParams.DEFAULT_DAMAGE_TYPE, ExplosionLightParams.DEFAULT
        );
        ExplosionManager.get(level).detonate(origin, params, 2027L);

        helper.runAfterDelay(15, () -> {
            int exposedDamaged = 0;
            for (int rx = 1; rx <= 2; rx++) {
                for (int ry = 1; ry <= 3; ry++) {
                    BlockPos abs = helper.absolutePos(new BlockPos(rx, ry, 3));
                    if (level.getBlockState(abs).isAir() || TerrainVoxelDamage.hasDamage(level, abs)) {
                        exposedDamaged++;
                    }
                }
            }
            helper.assertTrue(exposedDamaged > 0, "暴露混合墙应受到爆炸场雕刻或摧毁");

            BlockPos shieldedCenter = helper.absolutePos(new BlockPos(3, 2, 4));
            helper.assertFalse(level.getBlockState(shieldedCenter).isAir(),
                    "黑曜石掩体正后方的泥土不应被炸空");
            helper.assertFalse(TerrainVoxelDamage.hasDamage(level, shieldedCenter),
                    "黑曜石掩体正后方的泥土不应被场雕刻越界误伤");
            helper.succeed();
        });
    }

    /** 死亡消息的翻译键；不是可翻译组件时返回 {@code null}。 */
    @Nullable
    private static String deathMessageKey(net.minecraft.world.damagesource.DamageSource source,
                                          net.minecraft.world.entity.LivingEntity victim) {
        return source.getLocalizedDeathMessage(victim).getContents()
                instanceof net.minecraft.network.chat.contents.TranslatableContents contents
                ? contents.getKey() : null;
    }

    private static BallisticProjectileType type(GameTestHelper helper, String id) {
        var type = (BallisticProjectileType) MMDynamicRes.SERVER_PROJECTILE_TYPES.get(
                ResourceLocation.parse("machine_max:" + id));
        helper.assertTrue(type != null, id + " must be loaded");
        return type;
    }
}
