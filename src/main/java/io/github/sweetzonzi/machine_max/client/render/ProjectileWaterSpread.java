package io.github.sweetzonzi.machine_max.client.render;

import cn.solarmoon.spark_core.particle.client.ParticleArray;
import cn.solarmoon.spark_core.particle.client.ParticleMolangEnvironment;
import cn.solarmoon.spark_core.particle.common.data.IParticleComponent;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;

/**
 * 客户端主线程在世界空间处理一次命中的水花。空中水滴按竖直速率伸展，
 * 落到水面后转为水平泡沫，沿触水前的水平运动方向滑行。位置、速度与结束时间随粒子槽位一起迁移。
 *
 * @param surfaceY 服务端命中点的水位，格
 */
record ProjectileWaterSpread(float surfaceY) implements IParticleComponent {
    // 避开量化水位与渲染水面之间的高度误差。
    private static final float LIFT = 0.035f;
    private static final float DRAG = 2.1f;

    /**
     * 客户端主线程在 Spark 的积分步骤前限制穿过水面的末段位移。
     * 达到水位且竖直速度为零表示正在贴水滑行，负值表示首次接触。
     *
     * @param buf 世界空间粒子缓冲区
     * @param i 当前粒子序号
     * @param dt 逻辑步长，秒，非正值跳过
     * @param env 当前发射器环境，提供客户端世界
     */
    @Override
    public void tick(ParticleArray buf, int i, float dt, ParticleMolangEnvironment env) {
        if (dt <= 0) return;
        float plane = surfaceY + LIFT;
        float gap = buf.getPosY(i) - plane;
        float vy = buf.getVelY(i);
        if (gap > 0.0001f || vy > 0 || buf.getAge(i) == 0) {
            // 公告板组件每刻从贴图重算基础高度。正俯视时竖直运动在画面上的投影为零。
            float projection = 1;
            if (env.getLevel() != null) {
                float y = Minecraft.getInstance().gameRenderer.getMainCamera().getLookVector().y();
                projection = Mth.sqrt(Math.max(0, 1 - y * y));
            }
            float stretch = 1 + projection * Math.min(2.2f, 0.128f * Math.abs(vy));
            buf.setHeight(i, buf.getHeight(i) * stretch);
            if (vy >= 0) return;
            // CollisionResolver 先加速度再乘阻力。末步恰好飞到液面，保留这一帧的下落插值。
            float drag = Math.max(0, 1 - buf.getDragCoeff(i) * dt);
            if (gap + (vy + buf.getAccelY(i) * dt) * drag * dt > 0) return;
            buf.setAccelY(i, 0);
            buf.setDragCoeff(i, 0);
            buf.setVel(i, buf.getVelX(i) * drag, -gap / dt, buf.getVelZ(i) * drag);
            return;
        }

        float x = buf.getPosX(i), z = buf.getPosZ(i);
        float vx = buf.getVelX(i), vz = buf.getVelZ(i);
        float duration = (0.52f + 0.30f * buf.getRandom3(i)) * buf.getSizeScale(i);
        var level = env.getLevel();
        if (vy < 0) {
            if (level != null && !hasSurface(level, x, z)) {
                buf.markDead(i);
                return;
            }
            // 水柱中心近乎竖直的水滴也向外铺开，外围水花保留部分水平速率。
            float speed = Mth.sqrt(vx * vx + vz * vz);
            float initial = (1.7f + buf.getRandom2(i)) * buf.getSizeScale(i) + 0.26f * speed;
            if (speed > 0.0001f) {
                vx *= initial / speed;
                vz *= initial / speed;
            } else {
                float angle = buf.getRandom1(i) * Mth.TWO_PI;
                vx = Mth.cos(angle) * initial;
                vz = Mth.sin(angle) * initial;
            }
            buf.setMaxLifetime(i, buf.getAge(i) + duration);
        }

        // 只在落点和跨格时查水，岸边和台阶处终止这片泡沫。
        float step = dt * Math.max(0, 1 - DRAG * dt);
        float nx = x + vx * step, nz = z + vz * step;
        if (level != null && (Mth.floor(x) != Mth.floor(nx) || Mth.floor(z) != Mth.floor(nz))
                && !hasSurface(level, nx, nz)) {
            buf.markDead(i);
            return;
        }
        buf.setPos(i, x, plane, z);
        buf.setVel(i, vx, 0, vz);
        buf.setAccel(i, 0, 0, 0);
        buf.setDragCoeff(i, DRAG);
        // direction_z 的法线指向世界上方。图集首行的白色水花铺在水平面上。
        buf.setDirection(i, 0, 1, 0);
        buf.setV1(i, buf.getV1(i) - buf.getV0(i));
        buf.setV0(i, 0);
        float remaining = Mth.clamp((buf.getMaxLifetime(i) - buf.getAge(i)) / duration, 0, 1);
        float diameter = buf.getWidth(i) * (1.78f - 0.68f * remaining);
        buf.setWidth(i, diameter);
        buf.setHeight(i, diameter);
        buf.setA(i, buf.getA(i) * 0.82f * remaining);
    }

    /**
     * 客户端主线程检查候选位置是否有同一高度的暴露水面。
     *
     * @param level 当前客户端世界
     * @param x 候选世界横坐标，格
     * @param z 候选世界纵坐标，格
     * @return 水位在采样误差范围内且上方无覆盖时为真，未知区块返回假
     */
    private boolean hasSurface(Level level, float x, float z) {
        var pos = BlockPos.containing(x, surfaceY - 0.04f, z);
        if (!level.hasChunkAt(pos)) return false;
        var fluid = level.getFluidState(pos);
        return fluid.is(FluidTags.WATER) && Math.abs(pos.getY() + fluid.getHeight(level, pos) - surfaceY) < 0.08f
                && level.getBlockState(pos.above()).isAir();
    }
}
