// Windows lab, Libbulletjme 23.2.0, one dynamic common housing and one graph.
// Uses only the public/protected solver hooks. No change to Bullet's iteration loop.
#include "lab_RotaryGraph.h"
#include "jmePhysicsSpace.h"
#include "BulletDynamics/ConstraintSolver/btGeneric6DofSpring2Constraint.h"
#include <algorithm>
#include <cmath>
#include <typeinfo>

namespace {
using Joint = btGeneric6DofSpring2Constraint;
using Base = btSequentialImpulseConstraintSolver;
using Bodies = btAlignedObjectArray<btSolverBody>;
constexpr int N = 8, R = 4;
static_assert(sizeof(btScalar) == sizeof(double), "Double precision required");
enum Phase { Idle, Ready, Running, Done, Bad };

struct Graph {
    jlong id = 0, sequence = 0;
    Phase phase = Idle;
    int n = 0, m = 0, iterations = 0, hub = -1, wheel[N]{};
    btRigidBody* housing = nullptr;
    Joint* joint[N]{};
    double spec[N][4]{}, coef[R][N]{}, input[N + R]{}, out[2 * N + 2 * R + 2]{};
    double speed[N]{}, p[R]{}, cap[R]{}, H[R][R]{}, dt = 0;
    double eta[R]{}, start[R]{};
    btVector3 axis[N], hubInv[N], wheelInv[N];
    bool active = false, finished = false;

    Graph() {
        for (int i = 0; i < N; ++i) {
            axis[i].setZero();
            hubInv[i].setZero();
            wheelInv[i].setZero();
        }
    }
    static bool supported(const btRigidBody& body) {
        return !body.isStaticOrKinematicObject() &&
               (body.getAngularFactor() - btVector3(1, 1, 1)).length2() < 1e-20;
    }
    bool live(btDynamicsWorld* world) const {
        bool found = false;
        for (int k = 0; k < world->getNumCollisionObjects(); ++k)
            if (world->getCollisionObjectArray()[k] == housing) found = true;
        if (!found || !supported(*housing)) return false;
        bool wheelFound = false;
        for (int i = 0; i < n; ++i)
            if (joint[i]) {
                Joint* j = joint[i];
                found = false;
                for (int k = 0; k < world->getNumConstraints(); ++k)
                    if (world->getConstraint(k) == j) found = true;
                if (!found || !j->isEnabled() || &j->getRigidBodyA() != housing ||
                    !supported(j->getRigidBodyB()))
                    return false;
                auto* motor = j->getRotationalLimitMotor(int(spec[i][1]));
                if (motor->m_enableMotor || motor->m_enableSpring || motor->m_loLimit <= motor->m_hiLimit)
                    return false;
                for (int k = 0; k < i; ++k)
                    if (joint[k] && &joint[k]->getRigidBodyB() == &j->getRigidBodyB()) return false;
                wheelFound = true;
            }
        return wheelFound;
    }
    static int bodyIndex(Bodies& b, btRigidBody* rb) {
        for (int k = 0; k < b.size(); ++k)
            if (b[k].m_originalBody == rb) return k;
        return -1;
    }
    static btVector3 velocity(const btSolverBody& b) {
        return b.m_angularVelocity + b.m_externalTorqueImpulse + b.m_deltaAngularVelocity;
    }
    double omega(Bodies& b, int i) const {
        double spin = joint[i] ? axis[i].dot(velocity(b[wheel[i]])) : speed[i];
        return spin - axis[i].dot(velocity(b[hub]));
    }
    void impulse(Bodies& b, int i, double value) {
        btVector3 z(0, 0, 0);
        if (joint[i])
            b[wheel[i]].applyImpulse(z, wheelInv[i], value);
        else
            speed[i] += value / spec[i][0];
        b[hub].applyImpulse(z, hubInv[i], -value);
    }
    void setup(Bodies& b, btTypedConstraint** joints, int count, double h) {
        active = false;
        if (phase != Running) return;
        hub = bodyIndex(b, housing);
        if (hub < 0) return;
        if (finished || !(h > 0)) {
            phase = Bad;
            return;
        }
        dt = h;
        iterations = 0;
        for (int i = 0; i < n; ++i) {
            auto s = spec[i];
            if (joint[i]) {
                bool found = false;
                for (int k = 0; k < count; ++k)
                    if (joints[k] == joint[i]) found = true;
                if (!found) {
                    phase = Bad;
                    return;
                }
                auto& rb = joint[i]->getRigidBodyB();
                wheel[i] = bodyIndex(b, &rb);
                if (wheel[i] < 0) {
                    phase = Bad;
                    return;
                }
                // Base setup has run getInfo1, including calculateTransforms, for these live joints.
                axis[i] = joint[i]->getAxis(int(s[1])) * s[2];
                wheelInv[i] = rb.getInvInertiaTensorWorld() * axis[i];
            } else {
                axis[i] = housing->getWorldTransform().getBasis() * btVector3(s[1], s[2], s[3]);
            }
            if (!(std::abs(axis[i].length2() - 1) < 1e-5)) {
                phase = Bad;
                return;
            }
            hubInv[i] = housing->getInvInertiaTensorWorld() * axis[i];
        }
        // K maps simultaneous input impulses to relative spin. Shared housing terms include i != j.
        double K[N][N]{};
        for (int i = 0; i < n; ++i) {
            for (int j = 0; j < n; ++j) K[i][j] = axis[i].dot(hubInv[j]);
            K[i][i] += joint[i] ? axis[i].dot(wheelInv[i]) : 1 / spec[i][0];
        }
        for (int a = 0; a < m; ++a) {
            p[a] = 0;
            cap[a] = input[n + a] < 0 ? -1 : h * input[n + a];
            if (eta[a]) {
                // 子步起点，排除本步的已知矩、热启动和迭代增量。
                start[a] = 0;
                for (int i = 0; i < n; ++i) {
                    double spin = joint[i] ? axis[i].dot(b[wheel[i]].m_angularVelocity) : speed[i];
                    start[a] += coef[a][i] * (spin - axis[i].dot(b[hub].m_angularVelocity));
                }
            }
            for (int r = 0; r < m; ++r) {
                H[a][r] = 0;
                for (int i = 0; i < n; ++i)
                    for (int j = 0; j < n; ++j) H[a][r] += coef[a][i] * K[i][j] * coef[r][j];
            }
        }
        // Known shaft torques and their housing reactions enter exactly once.
        for (int i = 0; i < n; ++i)
            if (!joint[i]) impulse(b, i, h * input[i]);
        active = true;
    }
    // 独立行小台架。普通离合枚举粘着和两端饱和，损耗行的边界依赖同一次求解的上游冲量。
    bool solve(const double rhs[R], double x[R]) const {
        int faces = 1;
        for (int i = 0; i < m; ++i)
            faces *= eta[i] ? 4 : (cap[i] > 0 ? 3 : 1);
        for (int face = 0; face < faces; ++face) {
            int code = face, mode[R]{};
            double a[R][R + 1]{};
            for (int i = 0; i < m; ++i) {
                if (eta[i]) {
                    // 四种候选分别令末速为零、正驱、反拖、过零时损耗为零。
                    mode[i] = code % 4;
                    code /= 4;
                } else if (cap[i] > 0) {
                    mode[i] = code % 3;
                    code /= 3;
                }
                if (!eta[i] && cap[i] == 0) mode[i] = 3;
                if (mode[i]) {
                    a[i][i] = 1;
                    if (eta[i]) {
                        if (mode[i] == 1) a[i][i - 1] = eta[i] - 1;
                        if (mode[i] == 2) a[i][i - 1] = 1 / eta[i] - 1;
                    } else {
                        a[i][m] = (mode[i] == 1 ? -cap[i] : cap[i]);
                    }
                } else {
                    for (int j = 0; j < m; ++j) a[i][j] = H[i][j];
                    a[i][m] = rhs[i];
                }
            }
            bool valid = true;
            for (int i = 0; i < m; ++i) {
                int best = i;
                for (int k = i + 1; k < m; ++k)
                    if (std::abs(a[k][i]) > std::abs(a[best][i])) best = k;
                if (!(std::abs(a[best][i]) > 1e-12)) {
                    valid = false;
                    break;
                }
                if (best != i)
                    for (int j = i; j <= m; ++j) std::swap(a[i][j], a[best][j]);
                double div = a[i][i];
                for (int j = i; j <= m; ++j) a[i][j] /= div;
                for (int k = 0; k < m; ++k)
                    if (k != i) {
                        double f = a[k][i];
                        for (int j = i; j <= m; ++j) a[k][j] -= f * a[i][j];
                    }
            }
            if (!valid) continue;
            for (int i = 0; i < m; ++i) {
                x[i] = a[i][m];
                if (!std::isfinite(x[i]) || (cap[i] >= 0 && std::abs(x[i]) > cap[i] + 1e-10)) valid = false;
            }
            for (int i = 0; i < m; ++i) {
                double slip = rhs[i];
                for (int j = 0; j < m; ++j) slip -= H[i][j] * x[j];
                if (eta[i]) {
                    // 以损耗行速度 v 为正方向。d 反向施加，要求 d*v 在步首和步末均非负。
                    double f = (1 - eta[i]) * x[i - 1], b = (1 - 1 / eta[i]) * x[i - 1];
                    double lo = start[i] > 0 ? 0 : btMin(f, b);
                    double hi = start[i] < 0 ? 0 : btMax(f, b);
                    if (x[i] < lo - 1e-10 || x[i] > hi + 1e-10 ||
                        (slip > 1e-8 && x[i] < hi - 1e-10) || (slip < -1e-8 && x[i] > lo + 1e-10))
                        valid = false;
                    continue;
                }
                if ((mode[i] == 0 && std::abs(slip) > 1e-8) || (mode[i] == 1 && slip > 1e-8) ||
                    (mode[i] == 2 && slip < -1e-8))
                    valid = false;
            }
            if (valid) return true;
        }
        return false;
    }
    double update(Bodies& b) {
        if (!active || phase != Running) return 0;
        ++iterations;
        double rhs[R]{}, x[R]{}, worst = 0;
        // Only remove the current graph's accumulated effect. Keep the latest Bullet contacts.
        for (int a = 0; a < m; ++a) {
            for (int i = 0; i < n; ++i) rhs[a] += coef[a][i] * omega(b, i);
            for (int j = 0; j < m; ++j) rhs[a] += H[a][j] * p[j];
        }
        if (!solve(rhs, x)) {
            phase = Bad;
            return 0;
        }
        for (int a = 0; a < m; ++a) {
            double dp = x[a] - p[a];
            p[a] = x[a];
            for (int i = 0; i < n; ++i)
                if (coef[a][i] != 0) impulse(b, i, -coef[a][i] * dp);
            double r = H[a][a] * dp;
            worst = btMax(worst, r * r);
        }
        return worst;
    }
    void finish(Bodies& b) {
        if (!active || phase != Running) return;
        active = false;
        if (iterations == 0) {
            phase = Bad;
            return;
        }
        for (int i = 0; i < n; ++i) {
            out[i] = omega(b, i);
            out[n + i] = 0;
            for (int a = 0; a < m; ++a) out[n + i] -= coef[a][i] * p[a];
        }
        for (int a = 0; a < m; ++a) {
            out[2 * n + a] = p[a];
            out[2 * n + m + a] = 0;
            for (int i = 0; i < n; ++i) out[2 * n + m + a] += coef[a][i] * out[i];
        }
        out[2 * n + 2 * m] = dt;
        out[2 * n + 2 * m + 1] = iterations;
        for (int i = 0; i < 2 * n + 2 * m + 2; ++i)
            if (!std::isfinite(out[i])) {
                phase = Bad;
                return;
            }
        finished = true;
    }
};

// A graph is attached to this solver, never to thread_local state.
struct Solver final : Base {
    Graph g;
    void prepareSolve(int n, int m) override {
        Base::prepareSolve(n, m);
        if (!g.id) return;
        if (g.phase != Ready) {
            g.phase = Bad;
            return;
        }
        g.phase = Running;
        g.finished = false;
    }
    btScalar solveGroupCacheFriendlySetup(btCollisionObject** bodies, int count,
                                          btPersistentManifold** contacts, int nc, btTypedConstraint** joints,
                                          int nj, const btContactSolverInfo& info,
                                          btIDebugDraw* dbg) override {
        auto result = Base::solveGroupCacheFriendlySetup(bodies, count, contacts, nc, joints, nj, info, dbg);
        g.setup(m_tmpSolverBodyPool, joints, nj, info.m_timeStep);
        return result;
    }
    btScalar solveSingleIteration(int it, btCollisionObject** bodies, int count,
                                  btPersistentManifold** contacts, int nc, btTypedConstraint** joints, int nj,
                                  const btContactSolverInfo& info, btIDebugDraw* dbg) override {
        // One graph block before the regular joint/contact sweep. No callbacks to Java here.
        auto r = g.update(m_tmpSolverBodyPool);
        return btMax(r, Base::solveSingleIteration(it, bodies, count, contacts, nc, joints, nj, info, dbg));
    }
    btScalar solveGroupCacheFriendlyFinish(btCollisionObject** bodies, int count,
                                           const btContactSolverInfo& info) override {
        g.finish(m_tmpSolverBodyPool);
        return Base::solveGroupCacheFriendlyFinish(bodies, count, info);
    }
    void allSolved(const btContactSolverInfo& info, btIDebugDraw* dbg) override {
        Base::allSolved(info, dbg);
        if (g.id) g.phase = (g.phase == Running && g.finished) ? Done : Bad;
    }
};

void fail(JNIEnv* env, const char* message) {
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}
btDynamicsWorld* worldOf(jlong sid) {
    return reinterpret_cast<jmePhysicsSpace*>(sid)->getDynamicsWorld();
}
Graph* graphOf(JNIEnv* env, jlong sid, jlong id) {
    auto* solver = dynamic_cast<Solver*>(worldOf(sid)->getConstraintSolver());
    if (!solver || !id || solver->g.id != id) {
        fail(env, "Stale graph or solver");
        return nullptr;
    }
    return &solver->g;
}
}  // namespace

JNIEXPORT void JNICALL Java_lab_RotaryGraph_install(JNIEnv* env, jclass, jlong sid, jlong id, jlong housing,
                                                    jlongArray joints, jdoubleArray spec,
                                                    jdoubleArray coefficients, jdoubleArray efficiency) {
    auto* w = worldOf(sid);
    auto* prev = w->getConstraintSolver();
    auto* solver = dynamic_cast<Solver*>(prev);
    if (w->getWorldType() != BT_DISCRETE_DYNAMICS_WORLD || (!solver && typeid(*prev) != typeid(Base)) ||
        (solver && solver->g.id)) {
        fail(env, "Requires a plain SI space with no graph");
        return;
    }
    int n = env->GetArrayLength(joints), size = env->GetArrayLength(coefficients);
    if (!id || n < 1 || n > N || size < 1 || size % n || size / n > R || env->GetArrayLength(spec) != 4 * n ||
        env->GetArrayLength(efficiency) != size / n) {
        fail(env, "Graph dimensions");
        return;
    }
    Graph g;
    g.id = id;
    g.n = n;
    g.m = size / n;
    g.housing = reinterpret_cast<btRigidBody*>(housing);
    jlong ids[N];
    env->GetLongArrayRegion(joints, 0, n, ids);
    for (int i = 0; i < n; ++i) {
        env->GetDoubleArrayRegion(spec, 4 * i, 4, g.spec[i]);
        g.joint[i] = reinterpret_cast<Joint*>(ids[i]);
        if ((!ids[i] && !(g.spec[i][0] > 0)) || (ids[i] && !(g.spec[i][1] >= 0 && g.spec[i][1] <= 2))) {
            fail(env, "Rotor or joint axis");
            return;
        }
    }
    env->GetDoubleArrayRegion(efficiency, 0, g.m, g.eta);
    for (int a = 0; a < g.m; ++a) {
        if (g.eta[a] && (!a || g.eta[a - 1] || !(g.eta[a] > 0 && g.eta[a] < 1))) {
            fail(env, "Missing upstream row or invalid mesh efficiency");
            return;
        }
        env->GetDoubleArrayRegion(coefficients, n * a, n, g.coef[a]);
    }
    if (!g.live(w)) {
        fail(env, "Need unit angular factors, distinct live wheels, free axes and no other motor or spring");
        return;
    }
    if (!solver) {
        // Libbulletjme's single-threaded jmePhysicsSpace supplies its own new'ed SI solver.
        // Mirror the native PhysicsSpace.setSolverType path. Only run between steps in the lab.
        solver = new Solver();
        w->setConstraintSolver(solver);
        delete prev;
    }
    solver->g = g;
}
JNIEXPORT void JNICALL Java_lab_RotaryGraph_send(JNIEnv* env, jclass, jlong sid, jlong id, jlong serial,
                                                 jdoubleArray input) {
    auto* g = graphOf(env, sid, id);
    if (!g) return;
    if (g->phase != Idle || serial != g->sequence + 1 || env->GetArrayLength(input) != g->n + g->m ||
        !g->live(worldOf(sid))) {
        fail(env, "Invalid step, removed body or conflicting motor");
        return;
    }
    env->GetDoubleArrayRegion(input, 0, g->n + g->m, g->input);
    g->housing->activate(true);
    for (int i = 0; i < g->n; ++i)
        if (g->joint[i]) g->joint[i]->getRigidBodyB().activate(true);
    g->sequence = serial;
    g->phase = Ready;
}
JNIEXPORT void JNICALL Java_lab_RotaryGraph_receive(JNIEnv* env, jclass, jlong sid, jlong id, jlong serial,
                                                    jdoubleArray output) {
    auto* g = graphOf(env, sid, id);
    if (!g) return;
    if (g->phase != Done || g->sequence != serial || env->GetArrayLength(output) != 2 * g->n + 2 * g->m + 2) {
        fail(env, "Expected exactly one solved substep in a single island");
        return;
    }
    env->SetDoubleArrayRegion(output, 0, 2 * g->n + 2 * g->m + 2, g->out);
    g->phase = Idle;
}
JNIEXPORT void JNICALL Java_lab_RotaryGraph_detach(JNIEnv* env, jclass, jlong sid, jlong id) {
    auto* g = graphOf(env, sid, id);
    if (g) *g = Graph{};
}
