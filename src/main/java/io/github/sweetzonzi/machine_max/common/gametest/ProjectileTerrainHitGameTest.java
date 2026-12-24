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
import io.github.sweetzonzi.machine_max.common.mech.projectile.BallisticProjectile;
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
import java.util.List;

@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ProjectileTerrainHitGameTest {
    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void bedrockStopsProjectilesWithoutPoisoningVelocity(GameTestHelper helper) {
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        float armor = ArmorUtil.getBlockArmor(helper.getLevel(), Blocks.BEDROCK.defaultBlockState(), pos);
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
            float armor = ArmorUtil.getBlockArmor(helper.getLevel(), state, pos);
            var result = projectile.onTerrainHit(helper.getLevel(), pos, state, velocity);
            if (penetration > armor) {
                helper.assertTrue(!result.destroyed(), "Penetrable terrain must allow continued flight: " + block);
                float expected = (float) (speed * Math.sqrt(1 - Math.pow(armor / penetration, 2.0 / coefficient)));
                helper.assertTrue(NonFiniteDiagnostics.finite(result.newVelocity())
                                && Math.abs(result.newVelocity().length() - expected) < 0.01f,
                        "Penetration must retain the finite energy-law speed");
            } else {
                helper.assertTrue(result.destroyed(), "Insufficient penetration must stop the projectile");
            }
        }
        helper.succeed();
    }

    @GameTest(template = "part_foundation", batch = "mmProjectileTerrain", timeoutTicks = 40)
    public static void consecutiveDirtHitsSpendTheSameVelocityBudget(GameTestHelper helper) {
        var level = helper.getLevel();
        var type = type(helper, "7_62x51_m61_ap");
        var dirt = Blocks.DIRT.defaultBlockState();
        var firstPos = helper.absolutePos(new BlockPos(1, 1, 1));
        float speed = type.getBaseVelocity();
        float dirtArmor = ArmorUtil.getBlockArmor(level, dirt, firstPos);
        double threshold = speed * Math.pow(dirtArmor / type.getBasePenetration(),
                1.0 / type.getPenetrationVelocityCoefficient());
        double speedSquared = (double) speed * speed;
        double loss = threshold * threshold;
        int passCount = (int) Math.ceil(speedSquared / loss) - 1;
        helper.assertTrue(passCount >= 2 && passCount <= 16, "Fixture must exercise several consecutive dirt hits");

        // Leave the published velocity untouched, as it would be between hits in one physics step.
        var projectile = new BallisticProjectile(level, type, new Vector3f(), new Vector3f(speed, 0, 0), null);
        var incoming = new Vector3f(0, 0, speed);
        for (int i = 0; i < passCount; i++) {
            var result = projectile.onTerrainHit(level, firstPos.offset(0, 0, i), dirt, incoming);
            helper.assertTrue(!result.destroyed(), "Projectile must pass dirt block " + (i + 1));
            speedSquared -= loss;
            var outgoing = result.newVelocity();
            helper.assertTrue(Math.abs(outgoing.z - Math.sqrt(speedSquared)) < 0.01
                            && outgoing.x == 0f && outgoing.y == 0f,
                    "Block " + (i + 1) + " must subtract energy from the incoming velocity; actual " + outgoing);
            incoming = outgoing;
        }
        var stopped = projectile.onTerrainHit(level, firstPos.offset(0, 0, passCount), dirt, incoming);
        helper.assertTrue(stopped.destroyed(), "The next dirt block must stop the projectile when energy runs out");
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
            float stoneArmor = ArmorUtil.getBlockArmor(level, Blocks.STONE.defaultBlockState(), absPos);
            // 构造刚好够穿约 0.60m 石头的速度（v² = 0.60 * v_th²）
            double vTh = type.getBaseVelocity() * Math.pow(
                    stoneArmor / type.getBasePenetration(),
                    1.0 / type.getPenetrationVelocityCoefficient());
            float halfPenSpeed = (float) (vTh * Math.sqrt(0.60));

            Vec3 start = new Vec3(absPos.getX() - 0.5, absPos.getY() + 0.53125, absPos.getZ() + 0.53125);
            Vec3 end = new Vec3(absPos.getX() + 1.5, absPos.getY() + 0.53125, absPos.getZ() + 0.53125);
            Vector3f vel = new Vector3f(halfPenSpeed, 0f, 0f);

            var p1 = new BallisticProjectile(level, type, new Vector3f(), vel, null);
            var r1 = p1.traverseTerrainSegment(level, pl.getTerrainVoxels(), start, end, vel, 101);
            helper.assertTrue(r1.hitTerrain() && r1.stopped(),
                    "第一发半穿深弹丸应停在石块内部，实际: " + r1);
            helper.assertTrue(r1.stopPoint() != null
                            && r1.stopPoint().x > absPos.getX() + 0.45
                            && r1.stopPoint().x < absPos.getX() + 0.75,
                    "第一发应精确停在约 0.60m 钻深处，实际: " + r1.stopPoint());

            // 立刻用第二发同样穿深的弹丸走同一弹道（验证同物理步 pendingPhysicsHoles 立即可见并穿通）
            var p2 = new BallisticProjectile(level, type, new Vector3f(), vel, null);
            var r2 = p2.traverseTerrainSegment(level, pl.getTerrainVoxels(), start, end, vel, 102);
            helper.assertTrue(r2.hitTerrain() && !r2.stopped(),
                    "第二发应穿过第一发钻出的盲孔并击穿剩余 0.40m 石块，实际: " + r2);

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
