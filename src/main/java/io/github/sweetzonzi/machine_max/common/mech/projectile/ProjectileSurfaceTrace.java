package io.github.sweetzonzi.machine_max.common.mech.projectile;

import io.github.sweetzonzi.machine_max.common.physics.SimulationScale;

import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import io.github.sweetzonzi.machine_max.common.mech.projectile.ProjectileSurfaceHit.Kind;
import io.github.sweetzonzi.voxel_carve.api.VoxelMath;
import io.github.sweetzonzi.voxel_carve.api.VoxelRaySlice;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.function.Consumer;

/**
 * 物理线程每发一个追踪器。相邻实心切片共享一个入口。只有观察到后续空隙才确认出口，
 * 因此步末停在墙内、隔着区段边界或切换方块材质都不会提前喷出碎屑。
 * 空隙内查询水面，使用到达该段的速率，不追踪停弹点之后的射线。
 */
final class ProjectileSurfaceTrace implements ProjectileWaterCrossings.Visitor {
    private static final double EPS = 1e-6;
    private static final Vec3 UP = new Vec3(0, 1, 0);
    private final BallisticProjectile projectile;
    private Consumer<ProjectileSurfaceHit> sink;
    private PhysicsLevel physics;
    private Vec3 start, direction;
    private double length;
    private double cursor;
    private float speed, mass;
    // 上一片的末端。切片会被复用，只有方块位置、材质和末端参数可跨回调保存。
    private Vec3 tail, tailDirection;
    private BlockPos block;
    private BlockState state;
    private double tailFraction;

    /** 物理线程按投射物维护接触状态。 */
    ProjectileSurfaceTrace(BallisticProjectile projectile) {
        this.projectile = projectile;
    }

    /** 开始实际飞行的一段，质量为千克，速率为米每秒。保留上一段末端的接触。 */
    void begin(PhysicsLevel physics, Vec3 start, Vec3 end, float mass, float speed,
               Consumer<ProjectileSurfaceHit> sink) {
        this.physics = physics;
        this.sink = sink;
        this.start = start;
        Vec3 delta = end.subtract(start);
        length = delta.length();
        direction = length > 1e-7 ? delta.scale(1.0 / length) : Vec3.ZERO;
        this.mass = mass;
        this.speed = speed;
        cursor = 0;
    }

    /**
     * 物理线程在扣除本片穿深前调用。
     *
     * @param slice 当前实心片
     * @param speed 片首速率，米每秒
     * @param penetration 片首剩余穿深
     * @param resistance 按实心比例加权的每米抗穿值，立即挡停时传正无穷
     */
    void solid(VoxelRaySlice slice, float speed, double penetration, double resistance) {
        this.speed = speed;
        if (slice.startDistance() > cursor + EPS) gap(slice.entryPoint());
        int dominant = 0;
        for (int i = 1; i < slice.entryCount(); i++) {
            if (slice.solidVoxelCount(i) > slice.solidVoxelCount(dominant)) dominant = i;
        }
        if (!slice.blockPos(dominant).equals(block)) block = slice.blockPos(dominant).immutable();
        state = slice.blockState(dominant);
        // 取表层 1/4 格的局部做功比例，避免强度依赖步长、切片数或整墙厚度。
        tailFraction = penetration > 0 ? Math.min(1, 0.25 * resistance / penetration) : 1;
        if (cursor == 0 && tail == null) emitBlock(slice.entryPoint(), direction, true);
        cursor = slice.endDistance();
    }

    /** 物理线程结束当前段。停在介质内时丢弃未确认的出口。 */
    void finish(Vec3 end, boolean stopped, float exitSpeed) {
        speed = exitSpeed;
        if (stopped) tail = null;
        else if (length > cursor + EPS) gap(end);
        else if (cursor > 0) {
            tail = end;
            tailDirection = direction;
        }
    }

    /** 一段无实心体素的路径，顺序处理墙后出口和水面。 */
    private void gap(Vec3 end) {
        Vec3 from = start;
        if (cursor > 0) {
            from = start.add(direction.scale(cursor));
            emitBlock(from, direction, false);
        } else if (tail != null) {
            emitBlock(tail, tailDirection, false);
        }
        cursor = 0;
        tail = null;
        ProjectileWaterCrossings.trace(physics, from, end, this);
    }

    /** 物理线程以水面法向的动能分量决定喷溅强度。 */
    @Override
    public void cross(Vec3 point, boolean entering) {
        emit(point, UP, direction, Blocks.WATER.defaultBlockState(),
                entering ? Kind.WATER_ENTRY : Kind.WATER_EXIT, direction.y * direction.y, true);
    }

    /** 物理线程在空气侧产生一次固体事件。 */
    private void emitBlock(Vec3 point, Vec3 travel, boolean entering) {
        Vec3 normal = normal(point, block, state, travel, entering);
        float k = projectile.getPenetrationVelocityCoefficient();
        double loss = k > 0 ? 1 - Math.pow(1 - tailFraction, 2.0 / k) : tailFraction;
        emit(point, normal, travel, state, entering ? Kind.BLOCK_ENTRY : Kind.BLOCK_EXIT, loss, false);
    }

    /** 物理线程生成独立于命中回放的表现数据。 */
    private void emit(Vec3 point, Vec3 normal, Vec3 travel, BlockState material, Kind kind,
                      double fraction, boolean water) {
        double energy = SimulationScale.current().kineticEnergy(mass, (double) speed * speed);
        double strength = ProjectileSurfaceHit.intensity(energy, fraction, water,
                !water && projectile.hasWarheads());
        if (strength <= 0) return;
        int tier = ProjectileSurfaceHit.tier(strength);
        sink.accept(new ProjectileSurfaceHit(point, normal, travel, material, kind,
                tier, ProjectileSurfaceHit.scale(strength, tier), projectile.getId()));
    }

    /**
     * 按接触点与候选面的距离选取外法线，平顶形状直接使用原始实心顶高。
     * 切片沿主轴分层，次轴的接触有半个微体素的采样误差。深孔内部没有邻近外表面时取切片法线。
     *
     * @param point 切片边界，世界坐标
     * @param pos 主接触方块
     * @param state 接触前的方块状态
     * @param travel 运动单位向量
     * @param entering 是否进入实心区域
     * @return 朝向外部的轴向单位向量
     */
    static Vec3 normal(Vec3 point, BlockPos pos, BlockState state, Vec3 travel, boolean entering) {
        Vec3 out = entering ? travel.reverse() : travel;
        int top = VoxelMath.flatTop16(state);
        double height = top > 0 ? top / 16.0 : 1;
        double x = faceError(point.x - pos.getX(), out.x, 1);
        double y = faceError(point.y - pos.getY(), out.y, height);
        double z = faceError(point.z - pos.getZ(), out.z, 1);
        if (Math.min(x, Math.min(y, z)) > 0.25 + 1.0 / 16) {
            return Vec3.atLowerCornerOf(Direction.getNearest(out.x, out.y, out.z).getNormal());
        }
        if (y <= x && y <= z) return new Vec3(0, Math.signum(out.y), 0);
        if (x <= z) return new Vec3(Math.signum(out.x), 0, 0);
        return new Vec3(0, 0, Math.signum(out.z));
    }

    /** 平行于运动的面不参与候选。 */
    private static double faceError(double local, double outward, double extent) {
        return Math.abs(outward) < 1e-8 ? Double.POSITIVE_INFINITY
                : Math.abs(local - (outward > 0 ? extent : 0));
    }
}
