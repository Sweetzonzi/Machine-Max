package io.github.sweetzonzi.machine_max.client.render;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.ray.BlockRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.PlatformRayHit;
import io.github.sweetzonzi.machine_max.common.mech.ray.RayHit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.ParticleStatus;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;

/**
 * 客户端主线程的地表冲刷效果。每个持续气流源或航迹各持有一个实例，每刻提交采样位置和方向。
 * 定向喷发与环形冲击分别由 {@link #burst} 和 {@link #blast} 管理。所有来源共用镜头距离、粒子档位与采样预算。
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public final class SurfaceWash {
    private static final ArrayList<SurfaceWash> ACTIVE = new ArrayList<>();
    private static final double GOLDEN_ANGLE = Math.PI * (3 - Math.sqrt(5));
    private static final int BURST_TICKS = 5;
    private static final Vec3 DOWN = new Vec3(0, -1, 0);
    private enum Mode { FLOW, BURST, BLAST, FLYBY }
    private final ArrayList<IdentityHashMap<Block, WashParticles>> sectors = new ArrayList<>(1);
    private final Vec3[] rays = new Vec3[4];
    private double phase = Math.random() * 2 * Math.PI;
    private ClientLevel level;
    private Vec3 origin, axis, previousPoint;
    private Block previousSurface;
    private double strength, radius, distanceSq;
    private int remaining;
    private Mode mode;

    /**
     * 客户端主线程提交本刻的持续气流。喷口取零半径，旋翼可指定桨盘半径。
     *
     * @param level 当前客户端世界
     * @param origin 喷口或桨盘中心的世界坐标，格
     * @param direction 空气流向，世界空间非零向量，指向受吹表面
     * @param strength 归一化强度 [0, 1]，零表示停喷
     * @param radius 源横截面半径，格，限制在 [0, 8]
     */
    public void flow(Level level, Vec3 origin, Vec3 direction, double strength, double radius) {
        submit(level, origin, direction, strength, Math.clamp(radius, 0, 8), Mode.FLOW);
    }

    /**
     * 客户端主线程在固定世界位姿产生一次向外扩散的短促冲刷，五刻内衰减至停喷。
     *
     * @param level 当前客户端世界
     * @param origin 冲击源的世界坐标，格
     * @param direction 冲击扩散的主方向，世界空间非零向量
     * @param strength 归一化峰值 [0, 1]，零表示无冲击
     */
    public static void burst(Level level, Vec3 origin, Vec3 direction, double strength) {
        new SurfaceWash().submit(level, origin, direction, strength, 0, Mode.BURST);
    }

    /**
     * 客户端主线程从冲击源向地表发出短促的扩张环，主方向一侧更强。
     *
     * @param level 当前客户端世界
     * @param origin 冲击源世界坐标，格
     * @param direction 冲击主方向，世界空间非零向量
     * @param strength 归一化峰值 [0, 1]，零表示无冲击
     */
    public static void blast(Level level, Vec3 origin, Vec3 direction, double strength) {
        new SurfaceWash().submit(level, origin, direction, strength, 0, Mode.BLAST);
    }

    /**
     * 客户端主线程提交装配体掠过水面或松散地表的航迹。以包围盒底面中心计算净空。
     *
     * @param level 当前客户端世界
     * @param bounds 本刻世界空间碰撞包围盒，格
     * @param velocity 世界速度，格每秒，取水平分量决定强度和航向
     */
    public void flyby(Level level, AABB bounds, Vec3 velocity) {
        Vec3 center = bounds.getCenter();
        flyby(level, new Vec3(center.x, bounds.minY, center.z), velocity, Math.sqrt(bounds.getXsize() * bounds.getZsize()));
    }

    /**
     * 客户端主线程用装配体物理世界盒确定净空，独立传入局部盒的水平投影尺度。
     * @param level 当前客户端世界
     * @param origin 世界盒底面中心（格）
     * @param velocity 世界速度（格每秒），只取水平分量
     * @param span 水平投影面积的平方根（格）
     */
    public void flyby(Level level, Vec3 origin, Vec3 velocity, double span) {
        double drive = flybyDrive(velocity.horizontalDistance()) * footprint(span);
        submit(level, origin,
                new Vec3(-velocity.x, 0, -velocity.z), drive, 0, Mode.FLYBY);
    }

    /**
     * 客户端主线程用水平投影面积的平方根表示尺度，控制航迹宽度、密度与感应距离。
     *
     * @param bounds 世界空间碰撞包围盒，格
     * @return 尺度系数 [0, 1]，零面积为零，等效边长十格时达到上限
     */
    static double footprint(AABB bounds) {
        return footprint(Math.sqrt(bounds.getXsize() * bounds.getZsize()));
    }

    /** 客户端主线程把投影等效边长（格）映射到 [0, 1]。 */
    private static double footprint(double span) {
        return Math.min(1, 1.3 * span / (span + 3));
    }

    /**
     * 客户端主线程登记当前世界的可见来源。同一实例一刻内提交多次时只取最后的有效样本。
     *
     * @param world 来源所在世界
     * @param origin 世界坐标，格
     * @param direction 气流方向或航向的反向
     * @param strength 归一化强度 [0, 1]
     * @param radius 横截面半径，格
     * @param mode 当前来源的采样方式
     */
    private void submit(Level world, Vec3 origin, Vec3 direction, double strength, double radius, Mode mode) {
        var mc = Minecraft.getInstance();
        if (world != mc.level || mc.level == null || !(strength > 0.04) || !(direction.lengthSqr() > 1e-8)
                || mc.options.particles().get() == ParticleStatus.MINIMAL) return;
        double distance = mc.gameRenderer.getMainCamera().getPosition().distanceToSqr(origin);
        if (!(distance < 64 * 64)) return;
        if (level == null) ACTIVE.add(this);
        this.level = mc.level;
        this.origin = origin;
        this.axis = direction.normalize();
        this.strength = Math.min(1, strength);
        this.radius = radius;
        this.distanceSq = distance;
        this.mode = mode;
        remaining = mode == Mode.BURST || mode == Mode.BLAST ? BURST_TICKS : 1;
    }

    /**
     * 客户端主线程在 Spark 模拟前按距离处理本刻的气流，未续报的来源自动停喷。
     *
     * @param event 客户端刻末事件
     */
    @SubscribeEvent(priority = EventPriority.HIGH)
    public static void tick(ClientTickEvent.Post event) {
        var mc = Minecraft.getInstance();
        if (mc.isPaused()) return;
        AssemblyEffects.tick(mc);
        if (ACTIVE.isEmpty()) return;
        ParticleStatus mode = mc.options.particles().get();
        int budget = switch (mode) {
            case ALL -> 16;
            case DECREASED -> 6;
            case MINIMAL -> 0;
        };
        ACTIVE.sort(Comparator.comparingDouble(source -> source.distanceSq));
        for (var it = ACTIVE.iterator(); it.hasNext();) {
            var source = it.next();
            if (source.level != mc.level || source.remaining == 0 || budget == 0) {
                source.release();
                it.remove();
                continue;
            }
            budget--;
            source.sample(mode == ParticleStatus.DECREASED || source.distanceSq > 32 * 32);
            source.remaining--;
        }
    }

    /** 客户端主线程主动停喷，允许已出生粒子在世界中自然消散。 */
    public void stop() {
        if (level == null) return;
        ACTIVE.remove(this);
        release();
    }

    /** 客户端主线程释放发射器与航迹历史。 */
    private void release() {
        for (var patches : sectors) patches.values().forEach(WashParticles::stop);
        sectors.clear();
        level = null;
        previousPoint = null;
        previousSurface = null;
    }

    /** 客户端主线程在资源重载时结束全部持续气流与瞬态冲击。 */
    public static void clear() {
        AssemblyEffects.clear();
        ACTIVE.forEach(SurfaceWash::release);
        ACTIVE.clear();
    }

    /**
     * 客户端主线程在世界卸载时断开地表效果对世界的引用。
     *
     * @param event 双端世界卸载事件
     */
    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel().isClientSide()) clear();
    }

    /**
     * 客户端主线程按气流形状采样地表。射空或遇墙的份额留空，掠地只取装配体下方。
     *
     * @param reduced 远处或减少粒子档降低发射速率
     */
    private void sample(boolean reduced) {
        double rate = reduced ? 0.45 : 1;
        Vec3 last = previousPoint;
        previousPoint = null;
        if (mode == Mode.FLYBY) {
            trace(origin, DOWN, rate, 0, last);
        } else if (mode == Mode.BLAST) {
            sampleBlast(rate);
        } else {
            phase = (phase + GOLDEN_ANGLE) % (2 * Math.PI);
            boolean burst = mode == Mode.BURST;
            int count = directions(axis, phase, burst ? 0.95 : 0.4, rays);
            if (burst) rate *= burstRate(remaining);
            for (int i = 0; i < count; i++) {
                Vec3 ray = rays[i];
                Vec3 start = origin;
                if (radius > 0 && ray != axis) {
                    Vec3 radial = ray.subtract(axis.scale(axis.dot(ray))).normalize();
                    start = origin.add(radial.scale(radius * (0.72 + 0.28 * Math.cos(phase + i))));
                }
                trace(start, ray, rate / count, 0, null);
            }
        }
        for (var patches : sectors) patches.values().removeIf(WashParticles::flush);
    }

    /**
     * 客户端主线程按剩余时间衰减冲击出生率，保持世界落点的采样范围稳定。
     *
     * @param ticks 剩余采样刻数，范围 [0, 5]
     * @return 发射率倍率，结束后为零
     */
    static double burstRate(int ticks) {
        double t = (double) ticks / BURST_TICKS;
        return 4 * t * t;
    }

    /**
     * 客户端主线程按水平速度计算掠地气流强度。
     *
     * @param speed 水平速度，格每秒，非负
     * @return 归一化强度，低速为零，高速饱和为一
     */
    static double flybyDrive(double speed) {
        return Math.clamp((speed - 22) / 58, 0, 1);
    }

    /**
     * 客户端主线程把圆周方向从水平面旋转到气流横截面，保留能打到地表顶面的方向。
     *
     * @param exhaust 排气方向的世界单位向量
     * @param angle 横截面方位角，弧度
     * @param spread 采样锥半径与轴向距离之比，正数
     * @param rays 接收单位射线方向的四元素工作区，外圈在前
     * @return 有效方向数量，范围 [0, 4]，朝上且锥体无法触地时为零
     */
    static int directions(Vec3 exhaust, double angle, double spread, Vec3[] rays) {
        if (exhaust.y >= spread) return 0;
        var rotation = new Quaternionf().rotationTo(0, -1, 0, (float) exhaust.x, (float) exhaust.y, (float) exhaust.z);
        var radial = new Vector3f();
        int count = 0;
        for (int i = 0; i < 3; i++) {
            double phi = angle + i * 2 * Math.PI / 3;
            rotation.transform((float) Math.cos(phi), 0, (float) Math.sin(phi), radial);
            Vec3 ray = exhaust.add(radial.x * spread, radial.y * spread, radial.z * spread).normalize();
            if (ray.y < -0.01) rays[count++] = ray;
        }
        if (exhaust.y < -0.01) rays[count++] = exhaust;
        return count;
    }

    /**
     * 客户端主线程用一条垂线估算地表高度，再从冲击源向三个扇区独立探测。
     * 每刻扩大半径并错开方位，使后方地面也能受扰，近处的墙会挡住同方向的冲刷。
     *
     * @param rate 粒子档位和距离确定的速率倍率，范围 (0, 1]
     */
    private void sampleBlast(double rate) {
        var below = surface(origin, DOWN);
        if (below == null) return;
        double drop = origin.y - below.point().y;
        int age = BURST_TICKS - remaining;
        double reach = 2 + 10 * strength;
        double radius = Math.sqrt(Math.max(0, reach * reach - drop * drop)) * (0.16 + 0.16 * age);
        double yaw = Math.atan2(axis.z, axis.x) + age * GOLDEN_ANGLE;
        for (int i = 0; i < 3; i++) {
            double angle = yaw + i * 2 * Math.PI / 3;
            Vec3 ray = new Vec3(radius * Math.cos(angle), -drop, radius * Math.sin(angle)).normalize();
            trace(origin, ray, rate * (1.55 - 0.12 * age), i, null);
        }
    }

    /**
     * 客户端主线程在已加载区块内查找首个暴露顶面（同时覆盖原版方块、水面与移动平台甲板）。
     *
     * @param start 世界空间采样起点，格
     * @param ray 朝下的单位射线
     * @return 首个可达顶面，浸没、侧面遮挡或射空时为空
     */
    @Nullable
    private RayHit surface(Vec3 start, Vec3 ray) {
        Vec3 end = start.add(ray.scale(2 + 10 * strength));
        BlockPos from = BlockPos.containing(start), to = BlockPos.containing(end);
        if (!level.hasChunksAt(BlockPos.min(from, to), BlockPos.max(from, to))) return null;
        var sourceFluid = level.getFluidState(from);
        if (!sourceFluid.isEmpty() && start.y - from.getY() <= sourceFluid.getHeight(level, from)) return null;
        RayHit hit = PlatformRayHit.clipTerrain(level, null, start, end,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, false);
        if (hit == null || hit.point().distanceToSqr(start) <= 1e-10) return null;
        if (hit instanceof BlockRayHit blockHit) {
            return blockHit.direction() == Direction.UP ? blockHit : null;
        }
        if (hit instanceof PlatformRayHit platformHit) {
            return platformHit.normal().y >= 0.5 ? platformHit : null;
        }
        return null;
    }

    /**
     * 客户端主线程按命中高度区分含水方块的固体与液面，按受吹材质分配粒子；移动平台直接读取命中方块快照。
     *
     * @param start 采样起点，世界坐标，格
     * @param ray 向下的单位采样方向
     * @param share 本射线的出生率倍率，非负
     * @param sector 独立出生的扇区序号，范围 [0, 2]
     * @param last 航迹上刻的落点，首次采样或非航迹时为空
     */
    private void trace(Vec3 start, Vec3 ray, double share, int sector, Vec3 last) {
        var hit = surface(start, ray);
        if (hit == null) return;
        Vec3 point = hit.point();
        boolean onPlatform = hit instanceof PlatformRayHit;
        net.minecraft.world.level.block.state.BlockState state;
        net.minecraft.world.level.material.FluidState fluid;
        boolean liquid;
        BlockPos rainCheckPos;
        BlockPos liquidCheckPos;
        if (hit instanceof PlatformRayHit platformHit) {
            state = platformHit.hit().getState();
            fluid = state.getFluidState();
            liquid = false;
            rainCheckPos = BlockPos.containing(point.x, point.y + 0.05, point.z);
            liquidCheckPos = rainCheckPos;
        } else {
            BlockPos pos = ((BlockRayHit) hit).pos();
            state = level.getBlockState(pos);
            fluid = state.getFluidState();
            liquid = !fluid.isEmpty() && point.y - pos.getY() <= fluid.getHeight(level, pos) + 1e-5;
            rainCheckPos = pos.above();
            liquidCheckPos = pos.above();
        }
        boolean flying = mode == Mode.FLYBY;
        double reach = 2 + 10 * strength;
        double ratioSq = start.distanceToSqr(point) / (reach * reach);
        Vec3 out;
        double amount;
        if (mode == Mode.BLAST) {
            out = new Vec3(ray.x, 0, ray.z).normalize();
            amount = blastIntensity(strength, ratioSq, axis.dot(out));
        } else {
            out = flying ? axis : outflow(axis, ray, phase);
            amount = intensity(strength, ray.y, ratioSq);
        }
        if (flying) amount *= Math.clamp((start.y - point.y - 0.4) / 0.8, 0, 1);
        if (liquid) {
            if (!fluid.is(FluidTags.WATER) || !level.getFluidState(liquidCheckPos).isEmpty()) return;
        } else {
            if (level.isRainingAt(rainCheckPos)) return;
            var material = VehicleDustEffects.classify(state);
            if (flying && material == DustTrail.Surface.PAVEMENT) return;
            amount *= dustFactor(material);
        }
        if (amount < 0.025) return;
        Block key = liquid ? Blocks.WATER : state.getBlock();
        while (sectors.size() <= sector) sectors.add(new IdentityHashMap<>(2));
        var patch = sectors.get(sector).computeIfAbsent(key, block -> new WashParticles(liquid, state));
        boolean connected = !onPlatform && last != null && key == previousSurface && continuousSurface(last, point, key);
        if (flying) {
            previousPoint = point;
            previousSurface = key;
        }
        patch.emit(level, point, out, amount, share * amount, flying, connected);
    }

    /**
     * 客户端主线程沿航迹逐格核对材质和遮挡，在岸线、断崖或跳跃位移之间切断出生插值。
     *
     * @param last 上刻地表落点，世界坐标，格
     * @param point 本刻地表落点，世界坐标，格
     * @param key 水面或当前扬尘材质
     * @return 两点之间连续露出同类表面时为真
     */
    private boolean continuousSurface(Vec3 last, Vec3 point, Block key) {
        if (last.distanceToSqr(point) > 12 * 12 || Math.abs(last.y - point.y) > 0.15) return false;
        // 顶面高度恰为整数时，沿表面下方取到承载方块。
        return BlockGetter.traverseBlocks(last.add(0, -0.01, 0), point.add(0, -0.01, 0), level, (world, pos) -> {
            if (!world.hasChunkAt(pos)) return false;
            var state = world.getBlockState(pos);
            BlockPos above = pos.above();
            if (key == Blocks.WATER) {
                if (!state.getFluidState().is(FluidTags.WATER)) return false;
            } else if (!state.is(key) || world.isRainingAt(above)) {
                return false;
            }
            var cover = world.getBlockState(above);
            if (!cover.getFluidState().isEmpty() || !cover.getCollisionShape(world, above).isEmpty()) return false;
            return null;
        }, world -> true);
    }

    /**
     * 客户端主线程按传播距离与水平朝向衰减冲击，侧后方保留较弱的扰动。
     *
     * @param strength 归一化冲击源强度 [0, 1]
     * @param ratioSq 传播距离和有效范围之比的平方，非负
     * @param alignment 径向与主方向的点积，范围 [-1, 1]
     * @return 归一化强度，超出范围时为零
     */
    static double blastIntensity(double strength, double ratioSq, double alignment) {
        return strength * Math.max(0, 1 - ratioSq) * (0.7 + 0.3 * alignment);
    }

    /**
     * 客户端主线程按入射角和射程衰减气流。
     *
     * @param drive 气流强度，范围 [0, 1]
     * @param vertical 采样方向的世界 Y 分量，范围 [-1, 1]
     * @param distanceRatioSq 命中距离与有效射程之比的平方
     * @return 归一化冲刷强度，朝上或超出射程时为零
     */
    static double intensity(double drive, double vertical, double distanceRatioSq) {
        return drive * Math.sqrt(Math.max(0, -vertical)) * Math.max(0, 1 - distanceRatioSq);
    }

    /**
     * 客户端主线程按地表松散程度控制尘量，硬地只出少量浮尘。
     *
     * @param surface 露出水面且未淋雨的地表
     * @return 尘量倍率 [0, 1]，湿泥与未知材质为零
     */
    static double dustFactor(DustTrail.Surface surface) {
        return switch (surface) {
            case SAND, RED_SAND -> 1;
            case SNOW -> 0.9;
            case SOIL -> 0.75;
            case GRAVEL -> 0.55;
            case GRASS -> 0.38;
            case PAVEMENT -> 0.13;
            case MUD, OTHER -> 0;
        };
    }

    /**
     * 客户端主线程把垂直气流摊向落点外侧，斜喷保留顺流分量。轴心命中沿本刻轮换的方位散开。
     *
     * @param exhaust 气流单位向量
     * @param ray 采样单位向量
     * @param phase 轴心散射方位角，弧度
     * @return 地表水平喷射方向，长度仅用于定向
     */
    static Vec3 outflow(Vec3 exhaust, Vec3 ray, double phase) {
        Vec3 offset = ray.subtract(exhaust.scale(ray.dot(exhaust)));
        Vec3 radial = offset.horizontalDistanceSqr() > 1e-8
                ? new Vec3(offset.x, 0, offset.z).normalize() : new Vec3(Math.cos(phase), 0, Math.sin(phase));
        return new Vec3(exhaust.x, 0, exhaust.z).add(radial.scale(Math.max(0, -exhaust.y)));
    }
}
