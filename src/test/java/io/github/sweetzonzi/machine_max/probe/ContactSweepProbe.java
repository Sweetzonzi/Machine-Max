package io.github.sweetzonzi.machine_max.probe;

import com.jme3.bullet.CollisionConfiguration;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.SolverMode;
import com.jme3.bullet.StepFlag;
import com.jme3.bullet.collision.ManifoldPoints;
import com.jme3.bullet.collision.PersistentManifolds;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CapsuleCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.collision.shapes.CylinderCollisionShape;
import com.jme3.bullet.collision.shapes.HullCollisionShape;
import com.jme3.bullet.collision.shapes.MultiSphere;
import com.jme3.bullet.collision.shapes.SphereCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.bullet.util.DebugShapeFactory;
import com.jme3.bullet.util.NativeLibrary;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.common.mech.part.collision.ContactPatchMesh;
import io.github.sweetzonzi.machine_max.util.geometry.ConvexHull2D;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import io.github.sweetzonzi.voxel_carve.api.VoxelMath;
import jme3utilities.math.MyQuaternion;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 独立 Bullet 空间内的接触面实验。运行 {@code gradlew --offline probeTest --tests *ContactSweepProbe}。
 * 在两块同高的静态地形之间拖行，按子形状聚合真实地形落点。只验证达到刮擦条件后的水平覆盖，
 * 固定下切一层，不启动游戏、不计摩擦功阈值、粗糙度、提交配额及同步。掩码写入 build/contact-sweep，
 * 覆盖率、漏刮、多刮、连通分量和空洞计数见 probeTest 报告的标准输出。
 * 测试环境变量 MM_CONTACT_BENCH 非空时，另测单个子形状的缓存裁剪和二维凸包耗时。
 * 各形状的解析式只用于校验，裁剪路径统一使用 {@link ContactPatchMesh}。
 */
class ContactSweepProbe {
    private static final int N = VoxelMath.GRID_SIZE;
    // 俯视图横轴 Z、纵轴 X，原点在图心，地表 Y=0。
    private static final int W = 10 * N, H = 4 * N;
    private static final int Q = ContactPatchMesh.UNITS_PER_METER, CELL = Q / N;
    private static final int[] NEIGHBORS = {-1, 1, -W, W};
    private static final float HALF_X = 31f / 32, HALF_Z = 15.5f / 32, HALF_Y = .075f;
    private static final float RAIL = .125f;
    private static final float PITCH = (float) Math.toRadians(8);
    private static final float RADIUS = .4f, HALF_LENGTH = .75f;
    private static final double BAND = .5 / N;
    // 在 100 Hz 下最多等 0.1 s。仅在四分之一个微体素内且地面流形持续存在时容许补段。
    private static final int MAX_GAP_STEPS = 10;
    private static final double MAX_GAP_HEIGHT = .25 / N;
    private static final Path OUT = Path.of("build/contact-sweep");

    enum Trial {
        STRAIGHT, TURN, SPIN, RAILS, FAST, EDGE, LIFT, FREE, HULL, WEDGE,
        SPHERE, MULTISPHERE, CYLINDER, CAPSULE, CYLINDER_X, CAPSULE_X;

        /**
         * 测试线程选取解析基准所需的形状族。
         * @return 测试几何是否为球体或沿水平轴放置的回转体
         */
        boolean curved() {
            return switch (this) {
                case SPHERE, MULTISPHERE, CYLINDER, CAPSULE, CYLINDER_X, CAPSULE_X -> true;
                default -> false;
            };
        }
    }

    private enum Replay { MESH, HYBRID, LINKED, UNGATED }

    private record Step(Pose pose, Map<Integer, List<Vec2>> points, BitSet near) {}

    /**
     * 在测试线程加载与 MM 一致的物理库并准备输出目录。
     * @throws IOException 报告目录无法创建时抛出
     */
    @BeforeAll
    static void prepare() throws IOException {
        NativeLibraryLoader.load();
        Files.createDirectories(OUT);
    }

    /**
     * 在测试线程用 100 Hz 步长记录同一批接触，分别检验承重点、逐帧盖印、相邻帧扫掠。
     * @param trial 几何和初速度工况
     * @throws IOException 报告写入失败时抛出
     */
    @ParameterizedTest
    @EnumSource(Trial.class)
    void sweep(Trial trial) throws IOException {
        var space = new PhysicsSpace(new Vector3f(-1000, -1000, -1000), new Vector3f(1000, 1000, 1000),
                PhysicsSpace.BroadphaseType.DBVT, NativeLibrary.countThreads(), new CollisionConfiguration(8192, 1));
        space.setGravity(new Vector3f(0, -9.81f, 0));
        space.getSolverInfo().setMode(SolverMode.SIMD | SolverMode.WarmStart | SolverMode.CacheFriendly
                | SolverMode.CacheDirection | SolverMode.ArticulatedWarmStart | SolverMode.Interleave);
        var floors = new ArrayList<PhysicsRigidBody>();
        for (float z : new float[]{-4, 4}) {
            var ground = new CompoundCollisionShape();
            ground.addChildShape(new BoxCollisionShape(8, .5f, 4), new Vector3f());
            var floor = new PhysicsRigidBody(ground, 0);
            floor.setPhysicsLocation(new Vector3f(0, -.5f, z));
            floor.setFriction(.7f);
            space.addCollisionObject(floor);
            floors.add(floor);
        }
        PhysicsRigidBody body = plate(trial);
        space.addCollisionObject(body);
        var bearing = new Mask();
        var stamps = new Mask();
        var swept = new Mask();
        var control = new Mask();
        Map<Integer, List<Vec2>> priorControl = Map.of();
        List<Vector3f> bottom = trial == Trial.HULL || trial == Trial.FREE ? bottomFace(body) : List.of();
        var reference = new BitSet();
        var geometry = new BitSet();
        var loadedWedge = new BitSet();
        var children = ((CompoundCollisionShape) body.getCollisionShape()).listChildren();
        var low = new ContactPatchMesh[children.length];
        var high = new ContactPatchMesh[children.length];
        for (int i = 0; i < children.length; i++) {
            low[i] = new ContactPatchMesh(children[i], DebugShapeFactory.lowResolution);
            high[i] = new ContactPatchMesh(children[i], DebugShapeFactory.highResolution);
        }
        double margin = children[0].getShape().getMargin();
        var trace = new ArrayList<Step>();
        int steps = trial == Trial.FAST || trial == Trial.EDGE ? 24 : 80;
        int loaded = 0;
        double maxTilt = 0;
        var histogram = new TreeMap<Integer, Integer>();
        var prior = new Frame();
        Pose last = null;
        try {
            for (int i = 0; i < steps; i++) {
                if (trial == Trial.LIFT && i == 20) {
                    var v = body.getLinearVelocity(null);
                    v.y = 1.65f;
                    body.setLinearVelocity(v);
                }
                // 本步碰撞检测用积分前的位姿。基准由几何独立计算，不参与触点扫掠。
                Pose pose = new Pose(body);
                var up = MyQuaternion.rotate(pose.rotation, Vector3f.UNIT_Y, null);
                maxTilt = Math.max(maxTilt, Math.toDegrees(Math.atan2(Math.hypot(up.x, up.z), up.y)));
                if (trial == Trial.LIFT && (body.getLinearVelocity(null).y > .1f || pose.pos.y > HALF_Y)) {
                    last = null;
                } else {
                    reference(trial, last == null ? pose : last, pose, reference, geometry, margin);
                    last = pose;
                }
                space.update(.01f, 0, StepFlag.contactProcessed);
                Frame frame = sample(space, body);
                if (trial == Trial.WEDGE && !frame.all.isEmpty()) {
                    // 三棱柱跨缝时会弹起，区分真实承载区间和所有经过近地带的位姿。
                    Pose from = prior.all.isEmpty() ? pose : trace.getLast().pose;
                    reference(trial, from, pose, loadedWedge, geometry, margin);
                }
                var replayPoints = frame.all;
                histogram.merge(frame.all.values().stream().mapToInt(List::size).sum(), 1, Integer::sum);
                if (trial == Trial.STRAIGHT) {
                    // 从真实四角中固定拿掉同一个角。三点对照和网格回放使用同样的残缺输入。
                    var corners = ConvexHull2D.hull(frame.all.get(0));
                    assertEquals(4, corners.size(), "三点对照需要完整的矩形基准");
                    replayPoints = Map.of(0, corners.subList(0, 3));
                    control.paint(priorControl, replayPoints);
                    priorControl = replayPoints;
                } else if (!bottom.isEmpty()) {
                    // 单独测量近地支撑面补全，不给失去承载的步插值。
                    var face = frame.bearing.isEmpty() ? List.<Vec2>of() : pose.clip(bottom);
                    Map<Integer, List<Vec2>> support = face.isEmpty() ? Map.of() : Map.of(0, face);
                    control.paint(priorControl, support);
                    priorControl = support;
                }
                trace.add(new Step(pose, replayPoints, frame.near));
                if (!frame.bearing.isEmpty()) {
                    loaded++;
                    bearing.paint(prior.bearing, frame.bearing);
                    stamps.paint(Map.of(), frame.all);
                    swept.paint(prior.all, frame.all);
                }
                prior = frame;
            }
        } finally {
            space.removeCollisionObject(body);
            floors.forEach(space::removeCollisionObject);
            space.destroy();
        }
        System.out.printf(Locale.ROOT, "%s loaded=%d/%d maxTilt=%.4f contacts=%s%n",
                trial, loaded, steps, maxTilt, histogram);
        write(trial, "reference", reference, reference);
        write(trial, "bearing", bearing.read(), reference);
        write(trial, "stamps", stamps.read(), reference);
        BitSet result = swept.read();
        write(trial, "sweep", result, reference);
        assertFalse(reference.isEmpty());
        assertTrue(loaded > 0);
        if (trial == Trial.STRAIGHT) {
            BitSet three = control.read();
            write(trial, "three", three, reference);
            assertEquals(1, components(three));
            assertEquals(0, holes(three));
            assertTrue(three.cardinality() < reference.cardinality(), "三点扫掠应缺少第四角");
        } else if (trial == Trial.HULL || trial == Trial.FREE) {
            // 凸体可仅返回单点，自由转动的接触可在角、棱和面之间切换。对这两组验收近地面补全。
            result = control.read();
            write(trial, "support", result, reference);
        }
        if (!trial.curved() && trial != Trial.WEDGE) verify(trial, result, reference);
        // 网格裁剪以碰撞体的近地带作基准。端点试验单独比较零宽棱边和不含外扩边距的名义凸包。
        if (trial != Trial.EDGE && trial != Trial.FREE && trial != Trial.HULL) geometry = reference;
        assertFalse(geometry.isEmpty());
        write(trial, "geometry", geometry, geometry);
        write(trial, "contacts", trial == Trial.STRAIGHT ? control.read() : swept.read(), geometry);
        for (int i = 0; i < 2; i++) {
            String mode = i == 0 ? "low" : "high";
            var meshes = i == 0 ? low : high;
            var image = replay(meshes, trace, Replay.MESH);
            write(trial, mode, image, geometry);
            if (!trial.curved()) verify(trial, image, trial == Trial.WEDGE ? loadedWedge : geometry);
            if (trial == Trial.WEDGE && i == 1) write(trial, "loaded", image, loadedWedge);
            if (System.getenv("MM_CONTACT_BENCH") != null) benchmark(trial, mode, meshes[0], trace);
        }
        var hybrid = replay(high, trace, Replay.HYBRID);
        write(trial, "hybrid", hybrid, geometry);
        if (trial == Trial.STRAIGHT) assertEquals(control.read(), hybrid);
        var linked = replay(high, trace, Replay.LINKED);
        write(trial, "linked", linked, geometry);
        verify(trial, linked, trial == Trial.WEDGE ? loadedWedge : geometry);
        if (trial == Trial.WEDGE || trial.curved()) {
            var ungated = replay(high, trace, Replay.UNGATED);
            write(trial, "ungated", ungated, geometry);
        }
    }

    /**
     * 在测试线程对同一批位姿和触点回放扫掠。子形状分开落笔，缺少地形接触记录时断开。
     * UNGATED 仅用于分离网格误差，直接把所有位姿裁到近地带内，不能用作实际刮擦判据。
     * @param meshes 按 child 编号缓存的局部网格
     * @param trace 同一物理试验的全部子步
     * @param mode 逐步裁剪、仅补全退化触点、衔接短暂贴地段或纯几何对照
     * @return 读回的顶层覆盖掩码
     */
    private static BitSet replay(ContactPatchMesh[] meshes, List<Step> trace, Replay mode) {
        var mask = new Mask();
        Map<Integer, List<Vec2>> previous = Map.of();
        for (int i = 0; i < trace.size(); i++) {
            Step step = trace.get(i);
            Map<Integer, List<Vec2>> current = new HashMap<>();
            for (int child = 0; child < meshes.length; child++) {
                var points = step.points.get(child);
                if (points == null && mode != Replay.UNGATED) {
                    if (mode != Replay.LINKED || !previous.containsKey(child) || !supportedGap(trace, i, child)) continue;
                }
                List<Vec2> face = mode == Replay.HYBRID ? ConvexHull2D.hull(points) : List.of();
                if (face.size() < 3) {
                    // 台架掩码横轴为世界 Z，纵轴为世界 X。
                    face = meshes[child].clip(step.pose.pos, step.pose.rotation, BAND).stream()
                            .map(p -> new Vec2(p.y(), p.x())).toList();
                }
                if (!face.isEmpty()) current.put(child, face);
            }
            mask.paint(previous, current);
            previous = current;
        }
        return mask.read();
    }

    /**
     * 测试线程在离线轨迹中检查两端承载、中间连续贴地的短缺口。台架的地形均为 Y=0 的同一平面。
     * 调用方要求上一步有可连接的轮廓。只补几何，不为零冲量步分配摩擦功。
     * @param trace 记录的子步序列
     * @param i 当前无承载样本的子步下标
     * @param child 子形状编号
     * @return 同一个子形状在时限内恢复承载且逐步有贴地记录时为真
     */
    private static boolean supportedGap(List<Step> trace, int i, int child) {
        for (int k = i; k < trace.size() && k <= i + MAX_GAP_STEPS; k++) {
            Step step = trace.get(k);
            if (step.points.containsKey(child)) return true;
            if (!step.near.get(child)) return false;
        }
        return false;
    }

    /**
     * 测试线程回放已缓存网格的裁剪，不含建网、物理解算、扫掠、写掩码和网络。预热后取九批的中位数。
     * @param trial 工况
     * @param mode 网格精度
     * @param mesh 第一个子形状的缓存
     * @param trace 刚体实测位姿
     */
    private static void benchmark(Trial trial, String mode, ContactPatchMesh mesh, List<Step> trace) {
        long[] times = new long[9];
        int vertices = 0;
        for (int k = -6; k < times.length; k++) {
            long start = System.nanoTime();
            for (int i = 0; i < 512; i++) {
                var pose = trace.get(i % trace.size()).pose;
                vertices += mesh.clip(pose.pos, pose.rotation, BAND).size();
            }
            if (k >= 0) times[k] = System.nanoTime() - start;
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT, "%s %s clip=%.3f us vertices=%d%n", trial, mode, times[4] / 512000.0, vertices);
    }

    /**
     * 测试线程检查连通性、漏刮面积和越界距离。轴向平移与双梁间隙不留外扩容差。
     * @param trial 台架工况
     * @param result 待检查的微体素列
     * @param reference 由刚体位姿独立求得的基准列
     */
    private static void verify(Trial trial, BitSet result, BitSet reference) {
        assertEquals(trial == Trial.RAILS || trial == Trial.LIFT ? 2 : 1, components(result), "断裂或跨越空隙");
        assertEquals(0, holes(result), "刮痕内部有空洞");
        var missed = (BitSet) reference.clone();
        missed.andNot(result);
        assertTrue(missed.cardinality() <= .01 * reference.cardinality(), "漏刮面积超过基准的 1%");
        var outside = (BitSet) result.clone();
        outside.andNot(reference);
        // 棱边首次接触有半径 7.5 cm 的端盖。旋转工况用子步两端凸包近似旋转弧，容许一圈边界列。
        int margin = switch (trial) {
            case EDGE -> (int) Math.ceil(.075 * N);
            case TURN, SPIN, FREE, WEDGE -> 1;
            default -> 0;
        };
        for (int i = outside.nextSetBit(0); i >= 0; i = outside.nextSetBit(i + 1)) {
            boolean near = false;
            for (int y = Math.max(0, i / W - margin); y <= Math.min(H - 1, i / W + margin); y++) {
                int x = reference.nextSetBit(y * W + Math.max(0, i % W - margin));
                if (x >= 0 && x <= y * W + Math.min(W - 1, i % W + margin)) near = true;
            }
            assertTrue(near, "超出底面允许范围的列 " + i % W + "," + i / W);
        }
    }

    /**
     * 在测试线程构造 300 kg 复合刚体。仅 FREE 不约束转动，平转工况开放偏航。
     * @param trial 试验的形状、姿态与运动约束
     * @return 尚未加入物理空间的刚体
     */
    private static PhysicsRigidBody plate(Trial trial) {
        var shape = new CompoundCollisionShape();
        double height = HALF_Y;
        if (trial == Trial.RAILS) {
            // 两根等宽底梁。右梁在局部交换长宽再旋转，检验烘焙是否正确处理子形状变换。
            shape.addChildShape(new BoxCollisionShape(RAIL, HALF_Y, HALF_Z), new Vector3f(RAIL - HALF_X, 0, 0));
            shape.addChildShape(new BoxCollisionShape(HALF_Z, HALF_Y, RAIL), new Vector3f(HALF_X - RAIL, 0, 0),
                    new Quaternion().fromAngles(0, (float) (Math.PI / 2), 0).toRotationMatrix());
        } else if (trial.curved()) {
            int axis = trial == Trial.CYLINDER_X || trial == Trial.CAPSULE_X ? 0 : 2;
            shape.addChildShape(switch (trial) {
                case SPHERE -> new SphereCollisionShape(RADIUS);
                case MULTISPHERE -> new MultiSphere(RADIUS);
                case CYLINDER, CYLINDER_X -> new CylinderCollisionShape(RADIUS, 2 * HALF_LENGTH, axis);
                case CAPSULE, CAPSULE_X -> new CapsuleCollisionShape(RADIUS, 2 * HALF_LENGTH, axis);
                default -> throw new IllegalArgumentException(trial.name());
            });
            height = RADIUS;
        } else if (trial == Trial.HULL || trial == Trial.WEDGE) {
            var vertices = new ArrayList<Vector3f>();
            for (float y : new float[]{-HALF_Y, HALF_Y}) {
                vertices.add(new Vector3f(-HALF_X, y, -HALF_Z));
                vertices.add(new Vector3f(HALF_X, y, -HALF_Z));
                if (trial == Trial.WEDGE) vertices.add(new Vector3f(0, y, HALF_Z));
                else {
                    vertices.add(new Vector3f(-HALF_X, y, HALF_Z));
                    vertices.add(new Vector3f(HALF_X, y, HALF_Z));
                }
            }
            var hull = new HullCollisionShape(vertices);
            shape.addChildShape(hull, new Vector3f());
            height += hull.getMargin();
        } else {
            shape.addChildShape(new BoxCollisionShape(HALF_X, HALF_Y, trial == Trial.FAST ? .05f : HALF_Z),
                    new Vector3f());
        }
        var body = new PhysicsRigidBody(shape, 300);
        if (trial == Trial.EDGE || trial == Trial.FREE) {
            body.setPhysicsRotation(new Quaternion().fromAngles(PITCH, 0, 0));
            height = HALF_Y * Math.cos(PITCH) + HALF_Z * Math.sin(PITCH);
        }
        boolean spin = trial == Trial.SPIN;
        boolean rotating = spin || trial == Trial.TURN || trial == Trial.FREE || trial == Trial.WEDGE;
        body.setPhysicsLocationDp(new Vec3d(.017, height - .0001, spin ? -1.5 : trial.curved() ? -3 : -3.5));
        if (trial != Trial.FREE) body.setAngularFactor(rotating ? Vector3f.UNIT_Y : Vector3f.ZERO);
        if (rotating) body.setAngularVelocity(new Vector3f(0, 6, 0));
        if (spin) body.setLinearFactor(Vector3f.UNIT_Y);
        else body.setLinearVelocity(new Vector3f(0, 0, trial == Trial.FAST || trial == Trial.EDGE ? 30 : 8));
        body.setFriction(.6f);
        body.setDamping(0, 0);
        return body;
    }

    /**
     * 测试线程取单个无偏移子形状的底面。凸体在台架上水平放置，底面高度计入碰撞边距。
     * @param body 带单个 Box 或凸包的复合刚体
     * @return 局部空间按周向排列的底面顶点，单位米
     */
    private static List<Vector3f> bottomFace(PhysicsRigidBody body) {
        var child = ((CompoundCollisionShape) body.getCollisionShape()).listChildren()[0].getShape();
        if (child instanceof BoxCollisionShape box) {
            var h = box.getHalfExtents(null);
            return List.of(new Vector3f(-h.x, -h.y, -h.z), new Vector3f(h.x, -h.y, -h.z),
                    new Vector3f(h.x, -h.y, h.z), new Vector3f(-h.x, -h.y, h.z));
        }
        var xyz = ((HullCollisionShape) child).copyHullVertices();
        float min = Float.POSITIVE_INFINITY;
        for (int i = 1; i < xyz.length; i += 3) min = Math.min(min, xyz[i]);
        var bottom = new ArrayList<Vec2>();
        for (int i = 0; i < xyz.length; i += 3) {
            if (xyz[i + 1] <= min + 1e-5) bottom.add(new Vec2(xyz[i], xyz[i + 2]));
        }
        float y = min - child.getMargin();
        return ConvexHull2D.hull(bottom).stream().map(p -> new Vector3f((float) p.x(), y, (float) p.y())).toList();
    }

    private static final class Frame {
        final BitSet near = new BitSet();
        final Map<Integer, List<Vec2>> all = new HashMap<>();
        final Map<Integer, List<Vec2>> bearing = new HashMap<>();
    }

    /**
     * 测试线程在求解后逐点取地形侧原始落点，按 1/256 米量化。正冲量决定整帧能否落笔，
     * 每个凸子形状分别记录贴地状态，供短缺口对照使用。
     * @param space 仅有一个运动刚体和两段同高地形的空间
     * @param body 发生刮擦的复合刚体
     * @return 同一子形状在两个地形流形中的点合并后的快照
     */
    private static Frame sample(PhysicsSpace space, PhysicsRigidBody body) {
        Frame frame = new Frame();
        var normal = new Vector3f();
        var p = new Vec3d();
        for (long manifold : space.listManifoldIds()) {
            boolean a = PersistentManifolds.getBodyAId(manifold) == body.nativeId();
            if (!a && PersistentManifolds.getBodyBId(manifold) != body.nativeId()) continue;
            for (long id : PersistentManifolds.listPointIds(manifold)) {
                ManifoldPoints.getNormalWorldOnB(id, normal);
                boolean loaded = ManifoldPoints.getAppliedImpulse(id) > 0;
                if ((a ? normal.y : -normal.y) < .7) continue;
                if (a) ManifoldPoints.getPositionWorldOnBDp(id, p);
                else ManifoldPoints.getPositionWorldOnADp(id, p);
                if (Math.abs(p.y) > .001) continue;
                int child = a ? ManifoldPoints.getIndex0(id) : ManifoldPoints.getIndex1(id);
                double separation = ManifoldPoints.getDistance1(id);
                if (separation <= MAX_GAP_HEIGHT) frame.near.set(child);
                if (!loaded && separation > 0) continue;
                var point = new Vec2(Math.round(p.z * Q), Math.round(p.x * Q));
                frame.all.computeIfAbsent(child, k -> new ArrayList<>()).add(point);
                if (loaded) frame.bearing.computeIfAbsent(child, k -> new ArrayList<>()).add(point);
            }
        }
        if (frame.bearing.isEmpty()) frame.all.clear();
        return frame;
    }

    private record Pose(Vec3d pos, Quaternion rotation) {
        /**
         * 测试线程在积分前复制质心位姿，供裁剪和解析基准使用。
         * @param body 已加入测试物理空间的刚体
         */
        Pose(PhysicsRigidBody body) {
            this(body.getPhysicsLocationDp(null), body.getPhysicsRotation(null));
        }

        /**
         * 测试线程用地面上方半个微体素处的平面裁剪底面，保留跨界边的交点。
         * @param bottom 局部坐标下的有序底面顶点，单位米
         * @return 量化后的近地多边形，世界 ZX 顺序，单位 1/256 米
         */
        List<Vec2> clip(List<Vector3f> bottom) {
            var points = new ArrayList<Vec2>();
            double limit = BAND - pos.y;
            var a = MyQuaternion.rotate(rotation, bottom.getLast(), null);
            for (var corner : bottom) {
                var b = MyQuaternion.rotate(rotation, corner, null);
                if ((a.y <= limit) != (b.y <= limit)) {
                    double t = (limit - a.y) / (b.y - a.y);
                    points.add(new Vec2(Math.round((pos.z + a.z + t * (b.z - a.z)) * Q),
                            Math.round((pos.x + a.x + t * (b.x - a.x)) * Q)));
                }
                if (b.y <= limit) points.add(new Vec2(Math.round((pos.z + b.z) * Q), Math.round((pos.x + b.x) * Q)));
                a = b;
            }
            return points;
        }
    }

    /**
     * 测试线程将微体素列中心逆变换回局部坐标，独立计算基准。每个子步等分为 32 段。
     * 比较触点时取名义底面或棱边，比较网格时取地面上方半个微体素之内的三维形状投影。
     * @param trial 当前工况
     * @param a 上个采样位姿
     * @param b 当前采样位姿
     * @param mask 累计覆盖的微体素列
     * @param geometry 棱边、倾斜箱体和凸包的近地带投影，其他工况直接使用 mask
     * @param margin 碰撞边距，单位米
     */
    private static void reference(Trial trial, Pose a, Pose b, BitSet mask, BitSet geometry, double margin) {
        var end = MyQuaternion.dot(a.rotation, b.rotation) < 0 ? b.rotation.clone().multLocal(-1) : b.rotation;
        int divisions = 32;
        for (int k = 0; k <= divisions; k++) {
            double t = (double) k / divisions;
            var q = MyQuaternion.slerp((float) t, a.rotation, end, null);
            var right = MyQuaternion.rotate(q, Vector3f.UNIT_X, null);
            var forward = MyQuaternion.rotate(q, Vector3f.UNIT_Z, null);
            var up = MyQuaternion.rotate(q, Vector3f.UNIT_Y, null);
            Vector3f[] axes = {right, up, forward};
            double det = right.x * forward.z - right.z * forward.x;
            double cx = a.pos.x + (b.pos.x - a.pos.x) * t - HALF_Y * up.x;
            double centerY = a.pos.y + (b.pos.y - a.pos.y) * t;
            double cy = centerY - HALF_Y * up.y;
            double cz = a.pos.z + (b.pos.z - a.pos.z) * t - HALF_Y * up.z;
            for (int row = 0; row < H; row++) {
                double x = (row + .5 - H / 2) / N - cx;
                for (int col = 0; col < W; col++) {
                    double z = (col + .5 - W / 2) / N - cz;
                    int index = row * W + col;
                    if (trial.curved()) {
                        if (roundInside(trial, x, Math.max(0, centerY - BAND), z, margin)) mask.set(index);
                        continue;
                    }
                    if (trial == Trial.HULL) {
                        double dx = Math.max(0, Math.abs(x) - HALF_X);
                        double dz = Math.max(0, Math.abs(z) - HALF_Z);
                        double dy = Math.max(0, cy - BAND);
                        if (dx * dx + dy * dy + dz * dz <= margin * margin) geometry.set(index);
                    } else if (trial == Trial.EDGE || trial == Trial.FREE) {
                        if (boxInside(axes, x - HALF_Y * up.x, BAND - centerY, z - HALF_Y * up.z)) geometry.set(index);
                    }
                    double u = (x * forward.z - z * forward.x) / det;
                    double v = (z * right.x - x * right.z) / det;
                    if (trial == Trial.WEDGE) {
                        // 三棱柱绕 Y 轴转动。用镜像半区到三角形边的距离求碰撞边距内的列。
                        double dy = Math.max(0, cy - BAND);
                        if (wedgeDistanceSquared(Math.abs(u), v) + dy * dy <= margin * margin) mask.set(index);
                        continue;
                    }
                    if (Math.abs(u) > HALF_X || trial == Trial.RAILS && Math.abs(u) < HALF_X - 2 * RAIL) continue;
                    if (trial == Trial.EDGE) {
                        double at = z + cz - (HALF_Z * Math.cos(PITCH) - HALF_Y * Math.sin(PITCH));
                        if (at < a.pos.z || at > b.pos.z) continue;
                    } else if (Math.abs(v) > (trial == Trial.FAST ? .05f : HALF_Z)) continue;
                    if (trial == Trial.FREE && cy + right.y * u + forward.y * v > BAND) continue;
                    mask.set(index);
                }
            }
        }
    }

    /**
     * 测试线程计算点到等腰三角形底面的平面距离平方，右半边在 Z 正向收尖。
     * @param u 局部 X 的绝对值，单位米
     * @param v 局部 Z，单位米
     * @return 距离平方，单位平方米，面内为零
     */
    private static double wedgeDistanceSquared(double u, double v) {
        double dx = u - HALF_X, dz = v + HALF_Z, length = 2 * HALF_Z;
        if (dz < 0) return Math.max(0, dx) * Math.max(0, dx) + dz * dz;
        if (dx * length + dz * HALF_X <= 0) return 0;
        double t = Math.clamp((dz * length - dx * HALF_X) / (HALF_X * HALF_X + length * length), 0, 1);
        dx += t * HALF_X;
        dz -= t * length;
        return dx * dx + dz * dz;
    }

    /**
     * 回转体的独立解析基准，台架约束其轴向不变。圆柱按内缩圆柱加球形边距计算。
     * @param trial 形状和朝向
     * @param x 列中心相对质心的横向位移，单位米
     * @param y 质心到近地半空间的距离，单位米
     * @param z 列中心相对质心的纵向位移，单位米
     * @param margin 圆柱碰撞边距，单位米
     * @return 列中心下方是否与近地部分相交
     */
    private static boolean roundInside(Trial trial, double x, double y, double z, double margin) {
        if (trial == Trial.SPHERE || trial == Trial.MULTISPHERE) return x * x + y * y + z * z <= RADIUS * RADIUS;
        boolean across = trial == Trial.CYLINDER_X || trial == Trial.CAPSULE_X;
        double axial = Math.abs(across ? x : z);
        double lateral = across ? z : x;
        if (trial == Trial.CAPSULE || trial == Trial.CAPSULE_X) {
            double d = Math.max(0, axial - HALF_LENGTH);
            return d * d + lateral * lateral + y * y <= RADIUS * RADIUS;
        }
        double end = Math.max(0, axial - (HALF_LENGTH - margin));
        double side = Math.max(0, Math.sqrt(lateral * lateral + y * y) - (RADIUS - margin));
        return end * end + side * side <= margin * margin;
    }

    /**
     * 测试线程用竖直半射线与有向包围盒的三组平行平面求交，独立检查斜放箱体的近地投影。
     * @param axes 转到世界空间的局部 XYZ 轴
     * @param x 列中心相对质心的横向位移，单位米
     * @param upper 近地带上界相对质心的高度，单位米
     * @param z 列中心相对质心的纵向位移，单位米
     * @return 列中心的竖直半射线是否穿过箱体
     */
    private static boolean boxInside(Vector3f[] axes, double x, double upper, double z) {
        double lower = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < axes.length; i++) {
            Vector3f axis = axes[i];
            double half = i == 0 ? HALF_X : i == 1 ? HALF_Y : HALF_Z;
            double offset = x * axis.x + z * axis.z;
            if (Math.abs(axis.y) < 1e-10) {
                if (Math.abs(offset) > half) return false;
                continue;
            }
            double a = (-half - offset) / axis.y, b = (half - offset) / axis.y;
            lower = Math.max(lower, Math.min(a, b));
            upper = Math.min(upper, Math.max(a, b));
            if (lower > upper) return false;
        }
        return true;
    }

    /** 在测试线程按方块累计顶层增量掩码。相邻两步的凸包只在同一个 child 内计算。 */
    private static final class Mask {
        final long[][] blocks = new long[W / N * (H / N)][VoxelMath.WORD_COUNT];

        /**
         * 将每个凸包扇形剖分后逐三角形盖印。退化为点或线段时沿用 0.15 米的等宽几何近似。
         * @param previous 上一步同高有效落点，空表表示只盖印本步
         * @param current 本步各子形状的落点，单位 1/256 米
         */
        void paint(Map<Integer, List<Vec2>> previous, Map<Integer, List<Vec2>> current) {
            current.forEach((child, points) -> {
                var both = new ArrayList<>(points);
                both.addAll(previous.getOrDefault(child, List.of()));
                var hull = ConvexHull2D.hull(both);
                if (hull.size() < 3) {
                    raster(hull.getFirst(), hull.getLast(), null);
                } else {
                    for (int i = 2; i < hull.size(); i++) raster(hull.getFirst(), hull.get(i - 1), hull.get(i));
                }
            });
        }

        /**
         * 测试线程用定点坐标在列中心做闭边判定，重叠位按或合并。
         * @param a 起点
         * @param b 第二点，可与起点重合
         * @param c 逆时针三角形第三点，空值表示圆头线段
         */
        private void raster(Vec2 a, Vec2 b, Vec2 c) {
            double r = c == null ? .075 * Q : 0;
            Vec2 end = c == null ? b : c;
            double x0 = Math.min(a.x(), Math.min(b.x(), end.x())) - r;
            double x1 = Math.max(a.x(), Math.max(b.x(), end.x())) + r;
            double y0 = Math.min(a.y(), Math.min(b.y(), end.y())) - r;
            double y1 = Math.max(a.y(), Math.max(b.y(), end.y())) + r;
            Vec2 ab = b.sub(a);
            for (int row = 0; row < H; row++) {
                int y = (row - H / 2) * CELL + CELL / 2;
                if (y < y0 || y > y1) continue;
                for (int col = 0; col < W; col++) {
                    int x = (col - W / 2) * CELL + CELL / 2;
                    if (x < x0 || x > x1) continue;
                    var p = new Vec2(x, y);
                    if (c == null) {
                        double t = ab.lengthSquared() == 0 ? 0 : Math.clamp(p.sub(a).dot(ab) / ab.lengthSquared(), 0, 1);
                        if (p.sub(a).sub(ab.mul(t)).lengthSquared() > r * r) continue;
                    } else if (ConvexHull2D.cross(a, b, p) < 0 || ConvexHull2D.cross(b, c, p) < 0
                            || ConvexHull2D.cross(c, a, p) < 0) continue;
                    int i = VoxelMath.voxelIndex(row % N, N - 1, col % N);
                    blocks[row / N * (W / N) + col / N][i >>> 6] |= 1L << (i & 63);
                }
            }
        }

        /**
         * 测试线程读回顶层掩码。
         * @return 以 Z 为快轴的俯视图
         */
        BitSet read() {
            var image = new BitSet();
            for (int row = 0; row < H; row++) for (int col = 0; col < W; col++) {
                int i = VoxelMath.voxelIndex(row % N, N - 1, col % N);
                if (VoxelMath.isBitSet(blocks[row / N * (W / N) + col / N], i)) image.set(row * W + col);
            }
            return image;
        }
    }

    /**
     * 测试线程统计四邻接连通分量，斜对角相接算作断开。
     * @param image 顶层列位图
     * @return 连通分量数
     */
    private static int components(BitSet image) {
        var left = (BitSet) image.clone();
        var queue = new ArrayDeque<Integer>();
        int count = 0;
        while (!left.isEmpty()) {
            int start = left.nextSetBit(0);
            left.clear(start);
            queue.add(start);
            count++;
            while (!queue.isEmpty()) {
                int p = queue.remove();
                for (int d : NEIGHBORS) {
                    int n = p + d;
                    if (n >= 0 && left.get(n) && Math.abs(p % W - n % W) <= 1) {
                        left.clear(n);
                        queue.add(n);
                    }
                }
            }
        }
        return count;
    }

    /**
     * 测试线程从未刮区域的连通分量中扣除外部背景。所有工况的图边留空。
     * @param image 顶层列位图
     * @return 完全包围的空洞数
     */
    private static int holes(BitSet image) {
        var background = (BitSet) image.clone();
        background.flip(0, W * H);
        return components(background) - 1;
    }

    /**
     * 测试线程输出每列的实际覆盖，便于复核内部断缝、轮廓误差和底梁间隙。
     * @param trial 试验工况
     * @param mode 参与对照的算法
     * @param image 实际覆盖
     * @param ref 独立几何基准
     * @throws IOException 掩码文件写入失败时抛出
     */
    private static void write(Trial trial, String mode, BitSet image, BitSet ref) throws IOException {
        var overlap = (BitSet) ref.clone();
        overlap.and(image);
        System.out.printf(Locale.ROOT, "%s %s cells=%d hit=%.2f%% missing=%d extra=%d components=%d holes=%d%n",
                trial, mode, image.cardinality(), 100.0 * overlap.cardinality() / ref.cardinality(),
                ref.cardinality() - overlap.cardinality(), image.cardinality() - overlap.cardinality(),
                components(image), holes(image));
        var text = new StringBuilder();
        for (int i = 0; i < H * W; i++) {
            text.append(image.get(i) ? '#' : '.');
            if (i % W == W - 1) text.append('\n');
        }
        Files.writeString(OUT.resolve(trial + "-" + mode + ".txt"), text);
    }
}
