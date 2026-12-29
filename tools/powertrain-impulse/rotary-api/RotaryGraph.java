package lab;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.objects.PhysicsRigidBody;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLong;

/** Experimental, one common housing and one graph in a single-threaded PhysicsSpace. SI units. */
public final class RotaryGraph implements AutoCloseable {
    private static final AtomicLong IDS = new AtomicLong();
    public static final class Port {
        private final Builder owner;
        private final int index;
        private final New6Dof joint;
        private final double[] spec;
        private final long jointId;
        private Port(Builder b, New6Dof j, double... values) {
            owner = b;
            index = b.ports.size();
            joint = j;
            spec = values;
            jointId = j == null ? 0 : j.nativeId();
        }
        public Term times(double coefficient) { return new Term(this, coefficient); }
    }
    public record Term(Port port, double coefficient) {}
    public static final class Row {
        private final Builder owner;
        private final int index;
        private final boolean rigid;
        private final Term[] terms;
        private double meshEfficiency;
        private Row(Builder b, boolean hard, Term[] terms) {
            owner = b;
            index = b.rows.size();
            rigid = hard;
            this.terms = terms.clone();
        }
    }
    public static final class Builder {
        private final PhysicsRigidBody housing;
        private final ArrayList<Port> ports = new ArrayList<>();
        private final ArrayList<Row> rows = new ArrayList<>();
        private boolean sealed;
        private Builder(PhysicsRigidBody housing) { this.housing = housing; }
        /**
         * Axial spin with actual polar inertia, initially at rest in world coordinates. Unit axis local to
         * housing.
         */
        public Port rotor(double inertia, double x, double y, double z) {
            if (!(inertia > 0 && Double.isFinite(inertia) && Math.abs(x * x + y * y + z * z - 1) < 1e-8))
                throw new IllegalArgumentException("Rotor inertia or local unit axis");
            return add(new Port(this, null, inertia, x, y, z));
        }
        /** A view of joint's B-minus-A angular velocity. No extra wheel inertia. */
        public Port axle(New6Dof joint, int axis, int sign) {
            if (joint == null || joint.getBodyA() != housing || axis < 0 || axis > 2
                    || (sign != 1 && sign != -1))
                throw new IllegalArgumentException("Expected housing as A, a rotation axis and sign +/-1");
            for (Port p : ports)
                if (p.joint == joint)
                    throw new IllegalArgumentException("Duplicate axle");
            return add(new Port(this, joint, 0, axis, sign, 0));
        }
        private Port add(Port port) {
            if (sealed || ports.size() >= 8)
                throw new IllegalStateException("Lab allows eight ports");
            ports.add(port);
            return port;
        }
        public Row rigid(Term... terms) { return row(true, terms); }
        public Row clutch(Term... terms) { return row(false, terms); }
        /**
         * 在台架物理线程建图，离合下游串联一段无惯量齿轮。末端可接一个理想开差的公共输入。
         * 损耗行取齿轮输入轴速，容量随同一步的离合冲量变化。完全理想时只占一行。
         *
         * @param efficiency 双向啮合效率，取值 (0, 1]
         * @param terms 首项为离合上游轴乘 +1，其余项之和为折回输入端的负输出转速
         * @return 供 capacity 和 multiplier 使用的离合行，单位对应离合上游轴
         */
        public Row gearedClutch(double efficiency, Term... terms) {
            if (!(efficiency > 0 && efficiency <= 1) || !Double.isFinite(1 / efficiency)
                    || terms.length < 2)
                throw new IllegalArgumentException("Expected efficiency in (0,1] and a driven shaft");
            for (int i = 1; i < terms.length; ++i)
                if (terms[i].coefficient == 0) throw new IllegalArgumentException("Zero ratio");
            if (efficiency == 1) return clutch(terms);
            if (rows.size() > 2) throw new IllegalStateException("Lossy mesh needs two rows");
            Term[] downstream = new Term[terms.length - 1];
            for (int i = 1; i < terms.length; ++i)
                downstream[i - 1] = terms[i].port.times(-terms[i].coefficient);
            Row drive = clutch(terms);
            row(true, downstream).meshEfficiency = efficiency;
            return drive;
        }
        private Row row(boolean rigid, Term[] terms) {
            if (sealed || rows.size() >= 4 || terms.length == 0)
                throw new IllegalStateException("Lab allows four rows");
            for (Term t : terms)
                if (t.port.owner != this || !Double.isFinite(t.coefficient))
                    throw new IllegalArgumentException("Foreign port or nonfinite coefficient");
            if (!rigid && terms[0].coefficient != 1.0)
                throw new IllegalArgumentException(
                        "Specify clutch capacity at its first port, coefficient +1");
            for (int i = 0; i < terms.length; ++i)
                for (int j = 0; j < i; ++j)
                    if (terms[i].port == terms[j].port)
                        throw new IllegalArgumentException("Duplicate port in a row");
            Row row = new Row(this, rigid, terms);
            rows.add(row);
            return row;
        }
        public RotaryGraph attach(PhysicsSpace space) {
            if (sealed || ports.isEmpty() || rows.isEmpty() || !space.contains(housing)
                    || !housing.isDynamic())
                throw new IllegalStateException("Attach once to a live dynamic assembly");
            for (Port p : ports)
                if (p.joint != null && (!space.contains(p.joint) || p.joint.nativeId() != p.jointId))
                    throw new IllegalStateException("Stale joint");
            RotaryGraph result = new RotaryGraph(this, space);
            sealed = true;
            return result;
        }
    }
    public static Builder builder(PhysicsRigidBody housing) { return new Builder(housing); }

    private final Builder def;
    private final PhysicsSpace space;
    private final long id = IDS.incrementAndGet();
    private final Thread thread = Thread.currentThread();
    private final int n, m;
    private final double[] input, output;
    private boolean closed, pending, valid;
    private long serial;
    private RotaryGraph(Builder b, PhysicsSpace space) {
        def = b;
        this.space = space;
        n = b.ports.size();
        m = b.rows.size();
        input = new double[n + m];
        output = new double[2 * n + 2 * m + 2];
        long[] joints = new long[n];
        double[] shape = new double[4 * n], coefficients = new double[n * m];
        for (Port p : b.ports) {
            joints[p.index] = p.jointId;
            System.arraycopy(p.spec, 0, shape, 4 * p.index, 4);
        }
        double[] meshEfficiency = new double[m];
        for (Row r : b.rows) {
            meshEfficiency[r.index] = r.meshEfficiency;
            for (Term t : r.terms) coefficients[r.index * n + t.port.index] += t.coefficient;
        }
        requireIndependentRows(coefficients, n, m);
        resetInputs();
        install(space.nativeId(), id, b.housing.nativeId(), joints, shape, coefficients, meshEfficiency);
    }
    // Lab policy: reject redundant paths before driving the rig. Production needs a load-sharing model.
    private static void requireIndependentRows(double[] coefficients, int n, int m) {
        double[] a = coefficients.clone();
        int rank = 0;
        for (int col = 0; col < n && rank < m; ++col) {
            int pivot = rank;
            for (int r = rank + 1; r < m; ++r)
                if (Math.abs(a[r * n + col]) > Math.abs(a[pivot * n + col]))
                    pivot = r;
            if (Math.abs(a[pivot * n + col]) < 1e-10)
                continue;
            for (int j = col; j < n; ++j) {
                double w = a[pivot * n + j];
                a[pivot * n + j] = a[rank * n + j];
                a[rank * n + j] = w;
            }
            for (int r = rank + 1; r < m; ++r) {
                double k = a[r * n + col] / a[rank * n + col];
                for (int j = col; j < n; ++j) a[r * n + j] -= k * a[rank * n + j];
            }
            ++rank;
        }
        if (rank < m)
            throw new IllegalStateException("Redundant rows are outside the demo");
    }
    private void resetInputs() {
        Arrays.fill(input, 0);
        for (Row r : def.rows)
            if (r.rigid)
                input[n + r.index] = -1;
    }
    private void check(boolean ok) {
        if (!ok || closed || thread != Thread.currentThread())
            throw new IllegalStateException("Wrong owner, phase or thread");
    }
    public void torque(Port shaft, double nm) {
        check(!pending && shaft.owner == def && shaft.joint == null && Double.isFinite(nm));
        input[shaft.index] = nm;
    }
    public void capacity(Row clutch, double nm) {
        check(!pending && clutch.owner == def && !clutch.rigid && Double.isFinite(nm) && nm >= 0);
        input[n + clutch.index] = nm;
    }
    /** Prepare exactly one fixed substep. Unspecified torque and clutch capacity are zero. */
    public void submit() {
        check(!pending);
        valid = false;
        send(space.nativeId(), id, serial + 1, input);
        ++serial;
        pending = true;
        resetInputs();
    }
    public void read() {
        check(pending);
        receive(space.nativeId(), id, serial, output);
        valid = true;
        pending = false;
    }
    /** Relative to the housing, in rad/s, using the solver axis of the substep. */
    public double omega(Port p) {
        check(valid && p.owner == def);
        return output[p.index];
    }
    /** Net transmission impulse, excluding the engine torque, brakes on other constraints and ground. */
    public double impulse(Port p) {
        check(valid && p.owner == def);
        return output[n + p.index];
    }
    public double multiplier(Row r) {
        check(valid && r.owner == def);
        return output[2 * n + r.index];
    }
    public double slip(Row r) {
        check(valid && r.owner == def);
        return output[2 * n + m + r.index];
    }
    public double dt() {
        check(valid);
        return output[2 * n + 2 * m];
    }
    public int iterations() {
        check(valid);
        return (int) output[2 * n + 2 * m + 1];
    }
    public void close() {
        if (!closed) {
            check(true);
            detach(space.nativeId(), id);
            closed = true;
        }
    }
    private static native void install(
            long space, long id, long housing, long[] joints, double[] shape, double[] coefficients,
            double[] meshEfficiency);
    private static native void send(long space, long id, long serial, double[] input);
    private static native void receive(long space, long id, long serial, double[] output);
    private static native void detach(long space, long id);
}
