package lab;

import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.PhysicsTickListener;
import com.jme3.bullet.joints.New6Dof;
import com.jme3.bullet.objects.PhysicsRigidBody;

/**
 * Complete Java call site for the isolated rig. In MM use the existing Pre/Post instead of a second
 * listener.
 */
public final class RearDrive implements PhysicsTickListener, AutoCloseable {
    private final PhysicsSpace space;
    private final RotaryGraph graph;
    private final RotaryGraph.Port crank, left, right;
    private final RotaryGraph.Row clutch;
    private double engineNm, clutchNm;
    private int samples;

    public RearDrive(PhysicsSpace space, PhysicsRigidBody housing, New6Dof leftJoint, New6Dof rightJoint,
            double ratio) {
        this(space, housing, leftJoint, rightJoint, ratio, 1);
    }

    /**
     * 在台架物理线程安装一台发动机、一段减速齿轮和一个理想开放差速器。
     *
     * @param space 已经登记轮轴关节的空间
     * @param housing 两个轮轴共用的动态安装体
     * @param leftJoint 左轮关节，转轴为 0
     * @param rightJoint 右轮关节，转轴为 0
     * @param ratio 有符号总速比，非零
     * @param efficiency 差速器上游公共齿轮段的双向效率，取值 (0, 1]
     */
    public RearDrive(PhysicsSpace space, PhysicsRigidBody housing, New6Dof leftJoint, New6Dof rightJoint,
            double ratio, double efficiency) {
        if (!Double.isFinite(ratio) || ratio == 0)
            throw new IllegalArgumentException("Expected a nonzero signed ratio");
        this.space = space;
        var b = RotaryGraph.builder(housing);
        crank = b.rotor(0.30, 1, 0, 0); // kg m², local +X on the test housing
        left = b.axle(leftJoint, 0, +1); // joint A = housing, B = wheel
        right = b.axle(rightJoint, 0, +1);
        clutch = b.gearedClutch(efficiency, crank.times(1), left.times(-ratio / 2), right.times(-ratio / 2));
        graph = b.attach(space);
        space.addTickListener(this);
    }

    public void command(double engineNm, double clutchNm) {
        if (!Double.isFinite(engineNm) || !Double.isFinite(clutchNm) || clutchNm < 0)
            throw new IllegalArgumentException("Torque or capacity");
        this.engineNm = engineNm;
        this.clutchNm = clutchNm;
    }

    @Override
    public void prePhysicsTick(PhysicsSpace space, float dt) {
        graph.torque(crank, engineNm);
        graph.capacity(clutch, clutchNm);
        graph.submit();
    }

    @Override
    public void physicsTick(PhysicsSpace space, float dt) {
        graph.read();
        ++samples;
    }

    public double engineRadPerSec() { return graph.omega(crank); }
    public double leftImpulse() { return graph.impulse(left); }
    public double rightImpulse() { return graph.impulse(right); }
    public double leftMeanNm() { return leftImpulse() / graph.dt(); }
    public double slipRadPerSec() { return graph.slip(clutch); }
    public int samples() { return samples; }
    public int iterations() { return graph.iterations(); }
    @Override
    public void close() {
        space.removeTickListener(this);
        graph.close();
    }
}
