// Machine-Max standalone experiment. Included only in a private copy of Bullet's sequential solver.
// One synchronous physics thread, one rig, chassis A and two distinct wheel bodies B, unit angular factors.
#include <jni.h>
#include <cmath>

namespace {
struct AxleSample {
    const void* owner[2];
    const void* tag[2];
    double raw[2], data[10];
    int mode, mask, solved, error;
};
thread_local AxleSample axle;

int portOf(const btSolverConstraint& row) {
    for (int k = 0; k < 2; ++k)
        if (row.m_originalContactPoint == axle.owner[k] && &row.m_relpos1CrossNormal[0] == axle.tag[k])
            return k;
    return -1;
}

void recordDrive(const btSolverConstraint& row) {
    int k = portOf(row);
    if (k < 0) return;
    if (axle.mask & (1 << k)) axle.error = 1;
    axle.mask |= 1 << k;
    axle.raw[k] = row.m_appliedImpulse;
}

double bounded(double value, double limit) {
    return value < -limit ? -limit : value > limit ? limit : value;
}

// For a given carrier speed c, y = a*c + b. Solve carrier momentum balance on the nine clutch faces.
double carrier(double slope, double offset) {
    auto f = axle.data;
    for (int a = -1; a <= 1; ++a) for (int b = -1; b <= 1; ++b) {
        double num = f[6]*f[2] - offset + (a ? a*f[8] : f[4]*f[0])
                     + 1.5*(b ? b*f[9] : f[5]*f[1]);
        double den = f[6] + slope + (a ? 0 : f[4]) + (b ? 0 : 2.25*f[5]);
        double c = num/den;
        double jA = bounded(f[4]*(f[0]-c), f[8]);
        double jB = bounded(f[5]*(f[1]-1.5*c), f[9]);
        if (std::abs(f[6]*(c-f[2]) + slope*c + offset - jA - 1.5*jB) < 1e-9) return c;
    }
    axle.error = 2;
    return 0;
}

btVector3 angular(const btSolverBody& b) {
    return b.m_angularVelocity + b.m_externalTorqueImpulse + b.m_deltaAngularVelocity;
}

// Replace precisely the two tagged PGS rows. Return the squared residual for Bullet's stopping test.
double coupledRows(btAlignedObjectArray<btSolverConstraint>& rows, btAlignedObjectArray<btSolverBody>& bodies) {
    btSolverConstraint* r[2] = {};
    for (int i = 0; i < rows.size(); ++i) {
        int k = portOf(rows[i]);
        if (k >= 0) r[k] = &rows[i];
    }
    if (!r[0] || !r[1] || r[0]->m_solverBodyIdA != r[1]->m_solverBodyIdA ||
            r[0]->m_solverBodyIdB == r[1]->m_solverBodyIdB) {
        axle.error = 3;
        return 0;
    }
    auto& chassis = bodies[r[0]->m_solverBodyIdA];
    double w[2], d[2], y[2], next[2];
    auto f = axle.data;
    double direct = axle.mode == 1 ? f[2] : 0;
    for (int i = 0; i < 2; ++i) {
        auto& q = *r[i];
        auto& wheel = bodies[q.m_solverBodyIdB];
        w[i] = -q.m_relpos1CrossNormal.dot(angular(chassis)) - q.m_relpos2CrossNormal.dot(angular(wheel));
        d[i] = q.m_relpos1CrossNormal.dot(q.m_angularComponentA) + q.m_relpos2CrossNormal.dot(q.m_angularComponentB);
        y[i] = direct - q.m_appliedImpulse;
    }
    double cross = r[0]->m_relpos1CrossNormal.dot(r[1]->m_angularComponentA);
    if (axle.mode < 3) {
        // Equal torque, cap on average speed. f[1] = 2 / (G^2 I).
        double inv = .5*(d[0]+d[1]+2*cross) + f[1];
        double delta = (f[0] - f[1]*y[0] - .5*(w[0]+w[1]))/inv;
        next[0] = next[1] = direct + bounded(y[0]+delta-direct, r[0]->m_upperLimit);
    } else {
        // v = base + W*y = t*c + k*(freeS - k^T*y / I_s), t=(1,1)/8 and k=(-1,1)/4.
        double u = -.25*f[3] - w[0] + d[0]*y[0] + cross*y[1];
        double v =  .25*f[3] - w[1] + cross*y[0] + d[1]*y[1];
        double l = d[0]+.0625/f[7], h = d[1]+.0625/f[7], x = cross-.0625/f[7];
        double det = l*h-x*x;
        if (!(det > 0)) { axle.error = 4; return 0; }
        double a0 = (h-x)/det/8, a1 = (l-x)/det/8;
        double b0 = (h*u-x*v)/det, b1 = (l*v-x*u)/det;
        double c = carrier((a0+a1)/8, (b0+b1)/8);
        next[0] = a0*c+b0;
        next[1] = a1*c+b1;
    }
    double residual = 0;
    for (int i = 0; i < 2; ++i) {
        auto& q = *r[i];
        double p = direct-next[i], change = p-q.m_appliedImpulse;
        if (!std::isfinite(p) || p > q.m_upperLimit+1e-8 || p < q.m_lowerLimit-1e-8) {
            axle.error = 5;
            return 0;
        }
        q.m_appliedImpulse = p;
        btVector3 zero(0,0,0);
        chassis.applyImpulse(zero, q.m_angularComponentA, change);
        bodies[q.m_solverBodyIdB].applyImpulse(zero, q.m_angularComponentB, change);
        residual += change*change*d[i]*d[i];
    }
    ++axle.solved;
    return residual;
}
}

// Called exactly where the axis-0 non-servo motor writes its Jacobian in getInfo2.
// The tag is only used for identity during this solve. No pointer from Java is dereferenced.
void markDriveRow(const void* owner, const void* jacobian) {
    for (int k = 0; k < 2; ++k) if (owner == axle.owner[k]) {
        if (axle.tag[k]) axle.error = 6;
        axle.tag[k] = jacobian;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_sweetzonzi_machine_1max_probe_ObservedAxle_arm(
        JNIEnv* env, jclass, jlong left, jlong right, jint mode, jdoubleArray data) {
    axle = {};
    axle.owner[0] = reinterpret_cast<void*>(left);
    axle.owner[1] = reinterpret_cast<void*>(right);
    axle.mode = mode;
    env->GetDoubleArrayRegion(data, 0, 10, axle.data);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_sweetzonzi_machine_1max_probe_ObservedAxle_finish(
        JNIEnv* env, jclass, jdoubleArray data) {
    double values[] = {axle.raw[0], axle.raw[1], double(axle.mask), double(axle.solved), double(axle.error)};
    env->SetDoubleArrayRegion(data, 0, 5, values);
    axle = {};
}
