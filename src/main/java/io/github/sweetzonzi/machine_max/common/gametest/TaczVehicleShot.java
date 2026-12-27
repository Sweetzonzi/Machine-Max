package io.github.sweetzonzi.machine_max.common.gametest;

import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.util.TacHitResult;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.data.MMDamageExtensions;
import io.github.sweetzonzi.machine_max.common.mech.part.event.subpart.SubPartDamageEvent;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 仅在 TaCZ 专项服务端加载。用可控输入走实际的枪击事件、伤害拆分和 Mixin。 */
final class TaczVehicleShot extends EntityKineticBullet {
    /**
     * 主线程合成一颗穿甲比例为 25% 的子弹，避免依赖枪包、配件和玩家登录。
     *
     * @param level 测试维度
     */
    private TaczVehicleShot(Level level) {
        super(EntityKineticBullet.TYPE, level);
        try {
            // TaCZ 从玩家的配件缓存初始化该字段，测试使用无玩家的实体构造器。
            var ratio = EntityKineticBullet.class.getDeclaredField("armorIgnore");
            ratio.setAccessible(true);
            ratio.setFloat(this, 0.25f);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("无法设置 TaCZ 测试弹的穿甲比例", e);
        }
    }

    /**
     * 主线程提供距离结算后的单颗伤害，枪击事件会修改这个值。
     *
     * @param position 命中点，世界坐标（格）
     * @return 事件前的伤害（生命值）
     */
    @Override
    public float getDamage(Vec3 position) {
        return 12f;
    }

    /**
     * 主线程验证同一颗子弹逐目标投递，载具走一次 BF，普通实体按 TaCZ 拆分。
     *
     * @param helper 游戏测试环境
     * @param actor 已激活的载具代理
     * @param plate 代理内固定的水平靶板
     */
    static void verify(GameTestHelper helper, Entity actor, SubPart plate) {
        var bullet = new TaczVehicleShot(helper.getLevel());
        Vec3 center = plate.getPresentationPosition();
        Vec3 start = center.add(0, 1, 0);
        Vec3 end = center.add(0, -1, 0);
        bullet.setPos(start);
        bullet.setDeltaMovement(end.subtract(start));
        var hits = new ArrayList<BFDamageContext>();
        var amounts = new ArrayList<Float>();
        Consumer<EntityHurtByGunEvent.Pre> adjust = event -> {
            if (event.getBullet() == bullet) event.setBaseAmount(9f);
        };
        Consumer<SubPartDamageEvent.Pre> collect = event -> {
            if (event.getSubPart() == plate) hits.add(event.getCtx());
        };
        var other = new ArmorStand(helper.getLevel(), center.x, center.y, center.z) {
            /**
             * 主线程记录普通实体实际收到的每段枪击。
             *
             * @param source TaCZ 选用的伤害源
             * @param amount 该段基础伤害（生命值）
             * @return 接受本段伤害
             */
            @Override
            public boolean hurt(DamageSource source, float amount) {
                amounts.add(amount);
                return true;
            }
        };
        NeoForge.EVENT_BUS.addListener(adjust);
        NeoForge.EVENT_BUS.addListener(collect);
        try {
            var contact = new TacHitResult(new EntityResult(actor, center, false));
            bullet.onHitEntity(contact, start, end);
            helper.assertTrue(hits.size() == 1, "一次载具直击应只进入一次部件结算，实际 " + hits.size());
            var ctx = hits.getFirst();
            helper.assertTrue(ctx.baseDamage() == 9f && Math.abs(ctx.penetration() - 6.764502) < 1e-5,
                    "应使用枪击事件调整后的完整伤害，实际 " + ctx.baseDamage() + " / " + ctx.penetration());
            helper.assertTrue(ctx.source().getDirectEntity() == bullet && !ctx.source().is(DamageTypeTags.BYPASSES_ARMOR),
                    "应由普通子弹伤害源记录直接命中");
            helper.assertTrue(ctx.extensions().get(MMDamageExtensions.HIT_BOX).subPart == plate
                            && ctx.hitNormal().y > 0.99 && Math.abs(ctx.hitVelocity().y + 40) < 0.01,
                    "应使用靶板的实际命中箱、法线和相对速度");
            bullet.onHitEntity(contact, start.add(12, 0, 0), end.add(12, 0, 0));
            helper.assertTrue(hits.size() == 1, "射线落空不能复用前一次部件命中");
            bullet.onHitEntity(new TacHitResult(new EntityResult(other, center, false)), start, end);
            helper.assertTrue(amounts.equals(List.of(6.75f, 2.25f)), "普通实体应保留两段伤害，实际 " + amounts);
        } finally {
            NeoForge.EVENT_BUS.unregister(collect);
            NeoForge.EVENT_BUS.unregister(adjust);
            bullet.discard();
            other.discard();
        }
    }
}
