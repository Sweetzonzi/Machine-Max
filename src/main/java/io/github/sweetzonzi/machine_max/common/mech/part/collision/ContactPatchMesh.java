package io.github.sweetzonzi.machine_max.common.mech.part.collision;

import com.jme3.bullet.collision.shapes.ConvexShape;
import com.jme3.bullet.collision.shapes.infos.ChildCollisionShape;
import com.jme3.bullet.collision.shapes.infos.IndexedMesh;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.machine_max.util.geometry.ConvexHull2D;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import jme3utilities.math.MyQuaternion;

import java.util.ArrayList;
import java.util.List;

/**
 * 单个凸子形状的近地投影。按物理世界缓存局部网格，每个实例的临时数组由同一物理线程复用。
 */
public final class ContactPatchMesh {
    /** 与 VoxelCarve 平顶雕刻共用的定点精度。 */
    public static final int UNITS_PER_METER = 256;
    private final Vector3f[] vertices;
    private final int[] edges;
    private final double[] distance;
    private final Vector3f up = new Vector3f();
    private final Vector3f projected = new Vector3f();
    private final ArrayList<Vec2> points = new ArrayList<>();

    /**
     * 物理线程把网格顶点换到刚体质心坐标系，按无向边去重。三角面内的对角线交点由二维凸包消去。
     * @param child 已完成缩放和质心换基的凸子形状
     * @param resolution Bullet 调试网格精度，0 为低，1 为高
     * @throws IllegalArgumentException 非凸形状不能用单个凸包表示时抛出
     */
    public ContactPatchMesh(ChildCollisionShape child, int resolution) {
        if (!(child.getShape() instanceof ConvexShape shape)) throw new IllegalArgumentException("需逐个裁剪凸子形状");
        var mesh = new IndexedMesh(shape, resolution);
        var positions = mesh.copyVertexPositions();
        var indices = mesh.copyIndices();
        var rotation = child.copyRotation(null);
        var offset = child.copyOffset(null);
        int n = positions.capacity() / 3;
        vertices = new Vector3f[n];
        distance = new double[n];
        for (int i = 0; i < n; i++) {
            var v = new Vector3f(positions.get(3 * i), positions.get(3 * i + 1), positions.get(3 * i + 2));
            vertices[i] = MyQuaternion.rotate(rotation, v, null).addLocal(offset);
        }
        // 每条边仅存两个顶点索引，缓存构造的内存开销与网格边数成正比。
        var pairs = new LongOpenHashSet(indices.capacity() / 2);
        for (int i = 0; i < indices.capacity(); i += 3) {
            for (int k = 0; k < 3; k++) {
                int a = indices.get(i + k), b = indices.get(i + (k + 1) % 3);
                pairs.add((long) Math.min(a, b) << 32 | Math.max(a, b));
            }
        }
        edges = new int[2 * pairs.size()];
        int next = 0;
        var it = pairs.iterator();
        while (it.hasNext()) {
            long pair = it.nextLong();
            edges[next++] = (int) (pair >>> 32);
            edges[next++] = (int) pair;
        }
    }

    /**
     * 物理线程在刚体局部空间用水平面裁剪凸网格，再将保留的顶点和跨界交点投影到世界地面。
     * @param pos 刚体质心世界坐标，单位米
     * @param rotation 刚体世界旋转
     * @param ceiling 地表加接触容差后的世界高度，单位米
     * @return 量化的世界 XZ 凸包，单位 1/256 米，未相交时为空
     */
    public List<Vec2> clip(Vec3d pos, Quaternion rotation, double ceiling) {
        points.clear();
        MyQuaternion.rotateInverse(rotation, Vector3f.UNIT_Y, up);
        for (int i = 0; i < vertices.length; i++) {
            var v = vertices[i];
            distance[i] = up.dot(v) + (pos.y - ceiling);
            if (distance[i] <= 0) project(v, pos, rotation);
        }
        if (points.isEmpty()) return List.of();
        for (int i = 0; i < edges.length; i += 2) {
            int a = edges[i], b = edges[i + 1];
            if ((distance[a] <= 0) == (distance[b] <= 0)) continue;
            float t = (float) (distance[a] / (distance[a] - distance[b]));
            projected.set(vertices[b]).subtractLocal(vertices[a]).multLocal(t).addLocal(vertices[a]);
            project(projected, pos, rotation);
        }
        return ConvexHull2D.hull(points);
    }

    /**
     * 物理线程投影一个局部顶点，保留世界平移的双精度。
     * @param v 刚体局部坐标，单位米
     * @param pos 刚体质心世界坐标，单位米
     * @param rotation 刚体世界旋转
     */
    private void project(Vector3f v, Vec3d pos, Quaternion rotation) {
        MyQuaternion.rotate(rotation, v, projected);
        points.add(new Vec2(Math.round((pos.x + projected.x) * UNITS_PER_METER),
                Math.round((pos.z + projected.z) * UNITS_PER_METER)));
    }
}
