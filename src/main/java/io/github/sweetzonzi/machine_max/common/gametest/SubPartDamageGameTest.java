package io.github.sweetzonzi.machine_max.common.gametest;

import cn.solarmoon.spark_core.util.PPhase;
import com.google.gson.JsonParser;
import com.jme3.math.Vector3f;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageApi;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageExtensions;
import io.github.sweetzonzi.ballistics_framework.api.PenetrationResult;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.MMServerConfig;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr;
import io.github.sweetzonzi.machine_max.common.mech.part.damage.HitImpulseModel;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.concurrent.CompletableFuture;

/** 用真实命中箱和刚体验证装甲判定、主线程结算与物理冲量的衔接。 */
@GameTestHolder(MachineMax.MOD_ID)
@PrefixGameTestTemplate(false)
public final class SubPartDamageGameTest {
    /**
     * 主线程用实际伤害标签和材料解码器核对穿深。缺省、显式空表均透传输入，
     * 显式规则只执行表内的运算并保持书写顺序。
     *
     * @param helper 服务端游戏测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmSubPartDamage")
    public static void materialPenetrationUsesOnlyDeclaredModifiers(GameTestHelper helper) {
        var sources = helper.getLevel().damageSources();
        for (var json : new String[]{"{}", "{\"armor\":{}}", "{\"armor\":{\"penetration_modifiers\":[]}}"}) {
            var material = MaterialAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow();
            var modifiers = material.armor().piercingModifiers();
            helper.assertTrue(modifiers.apply(sources.generic(), 37f) == 37f
                            && modifiers.apply(sources.cactus(), 37f) == 37f,
                    "缺省或空表时两类伤害的穿深均应原样保留 " + json);
        }
        var custom = MaterialAttr.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("""
                {"armor":{"penetration_modifiers":[
                  {"operation":"add","value":-5,"condition":{"type":"always"}},
                  {"operation":"multiply","value":0.5,"condition":{"type":"damage_tag","id":"minecraft:bypasses_armor"}}
                ]}}
                """)).getOrThrow().armor().piercingModifiers();
        helper.assertTrue(custom.apply(sources.generic(), 37f) == 16f, "标签匹配时应先扣 5 再减半");
        helper.assertTrue(custom.apply(sources.cactus(), 37f) == 32f, "无标签时只扣 5");
        helper.succeed();
    }

    /**
     * 物理线程沿三个正交方向发起未击穿的命中，主线程统一结算后再读刚体速度。
     * 显式零冲量、由伤害推导的冲量和指定冲量应各自生效，三次命中均不扣耐久。
     *
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmSubPartDamage")
    public static void blockedHitsRespectExplicitImpulse(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var cargo = PartFactory.createRegular(type, "default", helper.getLevel());
        var host = cargo.rootSubPart;
        float durability = host.getDurability();
        var x = incoming(host, new Vec3(1, 0, 0));
        var y = incoming(host, new Vec3(0, 1, 0));
        var z = incoming(host, new Vec3(0, 0, 1));
        float mass = host.body.getMass();
        float expectedY = HitImpulseModel.impulse(y.baseDamage(), host.getMaxDurability(), mass,
                MMServerConfig.impactImpulsePerDamageRatio(), MMServerConfig.impactMaxSpeed()) / mass;
        x.extensions().set(BFDamageExtensions.IMPULSE, 0f);
        z.extensions().set(BFDamageExtensions.IMPULSE, mass);
        var submitted = new CompletableFuture<Void>();
        var measured = new CompletableFuture<Vector3f>();
        host.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
            try {
                host.body.setPhysicsLocation(new Vector3f(0, 280, 0));
                host.attachToWorld();
                host.body.setGravity(Vector3f.ZERO);
                host.body.setDamping(0f, 0f);
                host.body.setLinearVelocity(Vector3f.ZERO);
                BFDamageApi.hurt(host, x);
                BFDamageApi.hurt(host, y);
                BFDamageApi.hurt(host, z);
                submitted.complete(null);
            } catch (Throwable error) {
                submitted.completeExceptionally(error);
            }
            return null;
        });

        // 测试件独立于载具 tick，手动结算一次，越过本维度发布冲量的 LevelTickEvent.Post 后采样。
        helper.startSequence().thenWaitUntil(() -> helper.assertTrue(submitted.isDone(), "等待物理线程提交命中"))
                .thenExecute(host::postTick)
                .thenIdle(1)
                .thenExecute(() -> host.getPhysicsLevel().submitImmediateTask(PPhase.PRE, () -> {
                    try {
                        var velocity = host.body.getLinearVelocity(null);
                        if (host.body.isInWorld()) host.detachFromWorld();
                        measured.complete(velocity);
                    } catch (Throwable error) {
                        measured.completeExceptionally(error);
                    }
                    return null;
                }))
                .thenWaitUntil(() -> helper.assertTrue(measured.isDone(), "等待刚体速度采样"))
                .thenExecute(() -> {
                    try {
                        submitted.join();
                        var velocity = measured.join();
                        helper.assertTrue(host.getDurability() == durability, "零穿深命中不应扣耐久");
                        helper.assertTrue(Math.abs(velocity.x) < 1e-5f, "显式零冲量应禁止推导击退，实际 " + velocity);
                        helper.assertTrue(Math.abs(velocity.y - expectedY) < 1e-5f,
                                "未指定冲量时应按原始伤害推导击退，预期 Y 速度 " + expectedY + "，实际 " + velocity);
                        helper.assertTrue(Math.abs(velocity.z - 1f) < 1e-5f, "指定冲量应只施加一次，实际 " + velocity);
                    } finally {
                        cargo.discardUnattached();
                    }
                }).thenSucceed();
    }

    /**
     * 主线程比较零穿深命中与普通碰撞。碰撞已经按防护分配过伤害，阻挡结果只触发材质减伤。
     *
     * @param helper 服务端测试环境
     */
    @GameTest(template = "part_foundation", batch = "mmSubPartDamage")
    public static void collisionUsesMaterialWithoutPenetrationLoss(GameTestHelper helper) {
        var type = PartDefinitions.regular(false).get(ResourceLocation.parse("machine_max:container_16x16x8"));
        var cargo = PartFactory.createRegular(type, "default", helper.getLevel());
        try {
            var host = cargo.rootSubPart;
            var ctx = incoming(host, new Vec3(0, 0, 1));
            var box = ctx.extensions().get(MMDamageExtensions.HIT_BOX);
            helper.assertTrue(host.resolvePenetration(ctx) == PenetrationResult.BLOCKED, "零穿深正撞应被装甲阻挡");
            helper.assertTrue(host.calculateFinalDamage(ctx, PenetrationResult.BLOCKED) == 0f, "零穿深弹道命中无钝伤");
            // 两份上下文共享扩展。先确认对照命中可以击穿，再给两者标记普通碰撞。
            var piercing = ctx.childContext(ctx.baseDamage(), host.getRHA(ctx) * 2f + 1f);
            helper.assertTrue(host.resolvePenetration(piercing) == PenetrationResult.PENETRATED, "对照命中应能击穿");
            ctx.extensions().set(MMDamageExtensions.COLLISION_IMPACT, true);
            helper.assertTrue(host.resolvePenetration(piercing) == PenetrationResult.BLOCKED, "普通碰撞应忽略穿深");
            float expected = host.modifyArmorDamage(box, ctx.source(), ctx.baseDamage());
            helper.assertTrue(expected > 0f, "夹具的碰撞伤害应足以超过材料减伤");
            var result = host.resolvePenetration(ctx);
            helper.assertTrue(result == PenetrationResult.BLOCKED, "普通碰撞应跳过穿甲和跳弹判定");
            helper.assertTrue(host.calculateFinalDamage(ctx, result) == expected, "普通碰撞应保留材料修正后的伤害");
        } finally {
            cargo.discardUnattached();
        }
        helper.succeed();
    }

    /**
     * 主线程创建指向货箱质心的零穿深命中，法线与速度反向。
     *
     * @param host 受击子零件
     * @param velocity 世界坐标系的入射速度，单位为 m/s
     * @return 携带实际命中箱的弹道上下文，冲量由各测试按需指定
     */
    private static BFDamageContext incoming(SubPart host, Vec3 velocity) {
        var ctx = BFDamageContext.builder().source(host.level.damageSources().generic())
                .baseDamage(10f).penetration(0f).hitPoint(new Vec3(0, 280, 0))
                .hitVelocity(velocity).hitNormal(velocity.scale(-1)).build();
        ctx.extensions().set(MMDamageExtensions.HIT_BOX, host.findStrongestHitBox());
        return ctx;
    }
}
