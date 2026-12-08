package io.github.sweetzonzi.machine_max.compat.tacz;

import com.tacz.guns.api.event.common.EntityKillByGunEvent;
import com.tacz.guns.entity.EntityKineticBullet;
import com.tacz.guns.init.ModDamageTypes;
import com.tacz.guns.network.NetworkHandler;
import com.tacz.guns.network.message.event.ServerMessageGunKill;
import io.github.sweetzonzi.ballistics_framework.api.BFDamageContext;
import io.github.sweetzonzi.machine_max.common.entity.MMVehicleEntity;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPartHitDamage;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.fml.LogicalSide;
import net.neoforged.neoforge.common.NeoForge;
import org.apache.commons.lang3.tuple.Pair;

/**
 * 载具被枪械子弹摧毁时，代替 TaCZ 派发击杀事件与客户端通知。
 *
 * <p>本类引用 TaCZ 类型，只能在 {@link TaczCompat#isLoaded()} 为真时被加载。调用点因此写成
 * {@code if (TaczCompat.isLoaded()) TaczGunKill.postVehicleKill(...)}：类加载会把整个类的方法一起校验，
 * 把带 TaCZ 类型的实现与判定拆成两个类，缺席环境下才能加载判定类而不碰实现类。</p>
 */
public final class TaczGunKill {

    private TaczGunKill() {
    }

    /**
     * 派发一次枪击击杀。
     *
     * <p><b>为什么由本模组代发。</b>TaCZ 在 {@code EntityKineticBullet#onHitEntity} 里用
     * {@code LivingEntity#isDeadOrDying()} 判断「这一发是否打死目标」，但本模组的伤害是入队结算的
     * （{@code SubPart#accumulatedHits} → {@code SubPart#settleAccumulatedDamage}）：受击调用返回时载具
     * 耐久与 HP 都还没变。于是致命那一发看不见死亡，之后补枪打残骸时却每一发都看见「已经死了」——
     * 判据在命中瞬间根本不成立。唯一知道「哪一笔是致命一击」的地方是结算侧的
     * {@link VehicleCore#onPartDamage}，所以事件从那里发，一次不多一次不少。</p>
     *
     * <p><b>只有枪击才发。</b>致命那一笔的 {@link BFDamageContext#source()} 直接实体必须是
     * {@link EntityKineticBullet}（TaCZ 的 {@code ModDamageTypes.Sources#bullet} 正是这么构造的）。
     * 其它死法（撞击、爆炸弹的爆炸伤害、本模组自己的投射物）不会走到这里，也就不会伪造枪击事件。</p>
     *
     * <p><b>字段来路。</b>枪 id 与本发伤害取子弹自己的公开数据；两个伤害源用 TaCZ 的公开构造器重建
     * （{@code ModDamageTypes.Sources#bullet}，非穿甲与穿甲各一），与 TaCZ 私有
     * {@code createDamageSources} 在普通生物分支上的取值一致。两项只能给固定值：载具恒判非爆头
     * （命中改写时 {@code EntityResult} 的 headshot 一直是 {@code false}），因此倍率取 1。</p>
     *
     * <p><b>客户端通知。</b>{@code EntityKillByGunEvent} 只在服务端总线上；射手的击杀准星、击杀计数与
     * 击杀音效由 TaCZ 的 {@code ServerMessageGunKill} 驱动，所以这里一并发出。子弹通常在命中那一 tick
     * 就被 {@code discard()}，结算时它多半已经离场：那时发 {@code -1} 而不是它的 id，避免客户端把这个 id
     * 解析成之后复用了同一 id 的别的实体。</p>
     *
     * <p><b>线程：</b>主线程（零件结算在 {@code postTick}）。</p>
     *
     * @param core     被摧毁的载具核心，用于取代理实体作为受击方
     * @param fatalHit 跨零的那一笔命中记录，携带其伤害来源与几何
     */
    public static void postVehicleKill(VehicleCore core, SubPartHitDamage fatalHit) {
        MMVehicleEntity killed = core.getActorEntity();
        if (killed == null || killed.isRemoved()) return;
        BFDamageContext ctx = fatalHit.ctx();
        DamageSource source = ctx.source();
        if (!(source.getDirectEntity() instanceof EntityKineticBullet bullet)) return;

        Entity shooter = source.getEntity();
        LivingEntity attacker = shooter instanceof LivingEntity living ? living : null;
        RegistryAccess registryAccess = killed.level().registryAccess();
        Pair<DamageSource, DamageSource> parts = Pair.of(
                ModDamageTypes.Sources.bullet(registryAccess, bullet, shooter, false),
                ModDamageTypes.Sources.bullet(registryAccess, bullet, shooter, true));
        float damage = ctx.baseDamage();
        // 载具恒非爆头：命中改写时 EntityResult 的 headshot 固定为 false
        NeoForge.EVENT_BUS.post(new EntityKillByGunEvent(bullet, killed, attacker,
                bullet.getGunId(), bullet.getGunDisplayId(), damage, parts, false, 1f, LogicalSide.SERVER));

        if (!(killed.level() instanceof ServerLevel)) return;
        int bulletId = bullet.isRemoved() ? -1 : bullet.getId();
        int attackerId = attacker == null ? 0 : attacker.getId();
        NetworkHandler.sendToDimension(new ServerMessageGunKill(bulletId, killed.getId(), attackerId,
                bullet.getGunId(), bullet.getGunDisplayId(), damage, false, 1f), killed);
    }
}
