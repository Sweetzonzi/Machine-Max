package io.github.sweetzonzi.machine_max.common.control.nav;

import io.github.sweetzonzi.machine_max.common.control.drive.ReferencePath;

import java.util.ArrayList;
import java.util.List;

/**
 * 定最小半径解析曲线：Dubins（纯前进）与 Reeds-Shepp（含倒车），以及单圆弧到点连接。
 *
 * <p>在 Machine-Max 的平面坐标系（{@code +X} 为 0、向 {@code +Z} 转动为正）下，
 * 转向曲率 {@code κ = +1/R}（右打）的前向运动学满足 {@code dx/ds = cos θ, dz/ds = sin θ, dθ/ds = +1/R}，
 * 倒车时 {@code dx/ds = -cos θ, dz/ds = -sin θ, dθ/ds = -1/R}，与 Reeds-Shepp (1990) 论文中的
 * 单位圆标准方程逐项同构（标准方程里的 L 对应 {@code +1/R}，R 对应 {@code -1/R}）。</p>
 *
 * <p>Hybrid A* 用本类承担两件事：一是提供非完整下界启发式，二是在搜索中尝试一步解析扩张到目标位姿，
 * 使规划结果在终点满足精确位置与朝向约束。</p>
 *
 * <p>线程：全部为无状态纯函数，任意线程可并发调用。</p>
 */
public final class AnalyticCurves {

    private static final double TWO_PI = Math.PI * 2.0;
    private static final double HALF_PI = Math.PI * 0.5;
    private static final double EPS = 1.0e-9;

    /**
     * 解析曲线的一段原语。
     *
     * @param curvature 转向曲率（1/m），取 {@code 0} 或 {@code ±1/minRadius}（单弧到点可取区间内任意值）
     * @param length 弧长（m），非负
     * @param reverse 是否倒车
     */
    public record Primitive(double curvature, double length, boolean reverse) {
    }

    /**
     * 一条完整的解析连接候选。
     *
     * @param primitives 依次执行的原语列表（已剔除零长段）
     * @param totalLength 总弧长（m）
     * @param hasReverse 是否包含倒车段
     */
    public record Curve(List<Primitive> primitives, double totalLength, boolean hasReverse) {
    }

    private AnalyticCurves() {
    }

    /**
     * 仅求解从 {@code start} 到 {@code goal} 的最短 Dubins 弧长（m），不分配曲线与原语列表。
     *
     * @param start 起点位姿
     * @param goal 终点位姿
     * @param minRadius 最小转弯半径（m），须为正
     * @return 最短 Dubins 弧长（m）
     */
    public static double shortestDubinsLength(Pose2D start, Pose2D goal, double minRadius) {
        requireRadius(minRadius);
        double dx = (goal.x() - start.x()) / minRadius;
        double dz = (goal.z() - start.z()) / minRadius;
        double cos = Math.cos(start.heading());
        double sin = Math.sin(start.heading());
        double x = dx * cos + dz * sin;
        double y = -dx * sin + dz * cos;
        double phi = ReferencePath.wrapAngle(goal.heading() - start.heading());
        double d = Math.hypot(x, y);
        if (d < EPS && Math.abs(phi) < EPS) {
            return 0.0;
        }
        double theta = Math.atan2(y, x);
        double alpha = mod2Pi(-theta);
        double beta = mod2Pi(phi - theta);

        BestCurve best = new BestCurve(true);
        evalDubinsLSL(d, alpha, beta, best);
        evalDubinsRSR(d, alpha, beta, best);
        evalDubinsLSR(d, alpha, beta, best);
        evalDubinsRSL(d, alpha, beta, best);
        evalDubinsRLR(d, alpha, beta, best);
        evalDubinsLRL(d, alpha, beta, best);
        return best.bestLen * minRadius;
    }

    /**
     * 仅求解从 {@code start} 到 {@code goal} 的最短 Reeds-Shepp 弧长（m），不分配曲线与原语列表。
     *
     * @param start 起点位姿
     * @param goal 终点位姿
     * @param minRadius 最小转弯半径（m），须为正
     * @return 最短 Reeds-Shepp 弧长（m）
     */
    public static double shortestReedsSheppLength(Pose2D start, Pose2D goal, double minRadius) {
        requireRadius(minRadius);
        double dx = (goal.x() - start.x()) / minRadius;
        double dz = (goal.z() - start.z()) / minRadius;
        double cos = Math.cos(start.heading());
        double sin = Math.sin(start.heading());
        double x = dx * cos + dz * sin;
        double y = -dx * sin + dz * cos;
        double phi = ReferencePath.wrapAngle(goal.heading() - start.heading());
        if (Math.hypot(x, y) < EPS && Math.abs(phi) < EPS) {
            return 0.0;
        }
        BestCurve best = new BestCurve(true);
        evaluateAllReedsShepp(x, y, phi, best);
        return best.bestLen * minRadius;
    }

    /**
     * 求解从 {@code start} 到 {@code goal} 的最短纯前进 Dubins 曲线（6 族）。
     *
     * @param start 起点位姿
     * @param goal 终点位姿
     * @param minRadius 最小转弯半径（m），须为正
     * @return 最短 Dubins 曲线
     */
    public static Curve shortestDubins(Pose2D start, Pose2D goal, double minRadius) {
        requireRadius(minRadius);
        double[] local = toUnitLocal(start, goal, minRadius);
        double x = local[0];
        double y = local[1];
        double phi = local[2];
        double d = Math.hypot(x, y);
        if (d < EPS && Math.abs(phi) < EPS) {
            return new Curve(List.of(), 0.0, false);
        }
        double theta = Math.atan2(y, x);
        double alpha = mod2Pi(-theta);
        double beta = mod2Pi(phi - theta);

        BestCurve best = new BestCurve(false);
        evalDubinsLSL(d, alpha, beta, best);
        evalDubinsRSR(d, alpha, beta, best);
        evalDubinsLSR(d, alpha, beta, best);
        evalDubinsRSL(d, alpha, beta, best);
        evalDubinsRLR(d, alpha, beta, best);
        evalDubinsLRL(d, alpha, beta, best);
        return best.toCurve(minRadius);
    }

    /**
     * 求解从 {@code start} 到 {@code goal} 的最短 Reeds-Shepp 曲线（完整 48 族）。
     *
     * @param start 起点位姿
     * @param goal 终点位姿
     * @param minRadius 最小转弯半径（m），须为正
     * @return 最短 Reeds-Shepp 曲线
     */
    public static Curve shortestReedsShepp(Pose2D start, Pose2D goal, double minRadius) {
        requireRadius(minRadius);
        double[] local = toUnitLocal(start, goal, minRadius);
        double x = local[0];
        double y = local[1];
        double phi = local[2];
        if (Math.hypot(x, y) < EPS && Math.abs(phi) < EPS) {
            return new Curve(List.of(), 0.0, false);
        }
        BestCurve best = new BestCurve(false);
        evaluateAllReedsShepp(x, y, phi, best);
        return best.toCurve(minRadius);
    }

    /**
     * 尝试用一条单段直线或单段圆弧从 {@code start} 直接连到目标平面点 {@code (goalX, goalZ)}。
     *
     * <p>用于只约束位置（不强求终朝向）的解析扩张：若目标在车头前方且过该点的切圆曲率不超过
     * {@code 1 / minRadius}，返回精确单段前进连接；若允许倒车且目标在车尾后方满足同样条件，
     * 返回单段倒车连接；否则返回 {@code null}。</p>
     *
     * @param start 起点位姿
     * @param goalX 目标 X（格）
     * @param goalZ 目标 Z（格）
     * @param minRadius 最小转弯半径（m），须为正
     * @param allowReverse 是否允许倒车单段连接
     * @return 可行单段曲线，或 {@code null}
     */
    public static Curve singleArcToPoint(Pose2D start, double goalX, double goalZ,
                                         double minRadius, boolean allowReverse) {
        requireRadius(minRadius);
        double dx = goalX - start.x();
        double dz = goalZ - start.z();
        double distSq = dx * dx + dz * dz;
        if (distSq < EPS * EPS) {
            return new Curve(List.of(), 0.0, false);
        }
        double cos = Math.cos(start.heading());
        double sin = Math.sin(start.heading());
        double localForward = dx * cos + dz * sin;
        double localRight = -dx * sin + dz * cos;
        boolean reverse;
        if (localForward > EPS) {
            reverse = false;
        } else if (allowReverse && localForward < -EPS) {
            reverse = true;
        } else {
            return null;
        }
        double maxCurvature = 1.0 / minRadius;
        if (Math.abs(localRight) < 1.0e-7) {
            double len = Math.abs(localForward);
            return new Curve(List.of(new Primitive(0.0, len, reverse)), len, reverse);
        }
        // 过 (0, 0) 且与局部前向轴相切、并过 (localForward, localRight) 的圆曲率 κ = 2·y / (x² + y²)
        double curvature = (2.0 * localRight) / distSq;
        if (Math.abs(curvature) > maxCurvature + EPS) {
            return null;
        }
        double radius = Math.abs(1.0 / curvature);
        double halfChord = 0.5 * Math.sqrt(distSq);
        double ratio = Math.min(1.0, halfChord / radius);
        double sweep = 2.0 * Math.asin(ratio);
        double length = radius * sweep;
        return new Curve(List.of(new Primitive(curvature, length, reverse)), length, reverse);
    }

    // ==================== Dubins 6 族 ====================

    private static void evalDubinsLSL(double d, double alpha, double beta, BestCurve best) {
        double sa = Math.sin(alpha);
        double sb = Math.sin(beta);
        double ca = Math.cos(alpha);
        double cb = Math.cos(beta);
        double tmp = 2.0 + d * d - 2.0 * Math.cos(alpha - beta) + 2.0 * d * (sa - sb);
        if (tmp < 0.0) return;
        double theta = Math.atan2(cb - ca, d + sa - sb);
        double t = mod2Pi(-alpha + theta);
        double p = Math.sqrt(tmp);
        double q = mod2Pi(beta - theta);
        best.offer3(1, t, 0, p, 1, q);
    }

    private static void evalDubinsRSR(double d, double alpha, double beta, BestCurve best) {
        double sa = Math.sin(alpha);
        double sb = Math.sin(beta);
        double ca = Math.cos(alpha);
        double cb = Math.cos(beta);
        double tmp = 2.0 + d * d - 2.0 * Math.cos(alpha - beta) + 2.0 * d * (sb - sa);
        if (tmp < 0.0) return;
        double theta = Math.atan2(ca - cb, d - sa + sb);
        double t = mod2Pi(alpha - theta);
        double p = Math.sqrt(tmp);
        double q = mod2Pi(-beta + theta);
        best.offer3(-1, t, 0, p, -1, q);
    }

    private static void evalDubinsLSR(double d, double alpha, double beta, BestCurve best) {
        double sa = Math.sin(alpha);
        double sb = Math.sin(beta);
        double ca = Math.cos(alpha);
        double cb = Math.cos(beta);
        double tmp = -2.0 + d * d + 2.0 * Math.cos(alpha - beta) + 2.0 * d * (sa + sb);
        if (tmp < 0.0) return;
        double p = Math.sqrt(tmp);
        double theta = Math.atan2(-ca - cb, d + sa + sb) - Math.atan2(-2.0, p);
        double t = mod2Pi(-alpha + theta);
        double q = mod2Pi(-beta + theta);
        best.offer3(1, t, 0, p, -1, q);
    }

    private static void evalDubinsRSL(double d, double alpha, double beta, BestCurve best) {
        double sa = Math.sin(alpha);
        double sb = Math.sin(beta);
        double ca = Math.cos(alpha);
        double cb = Math.cos(beta);
        double tmp = -2.0 + d * d + 2.0 * Math.cos(alpha - beta) - 2.0 * d * (sa + sb);
        if (tmp < 0.0) return;
        double p = Math.sqrt(tmp);
        double theta = Math.atan2(ca + cb, d - sa - sb) - Math.atan2(2.0, p);
        double t = mod2Pi(alpha - theta);
        double q = mod2Pi(beta - theta);
        best.offer3(-1, t, 0, p, 1, q);
    }

    private static void evalDubinsRLR(double d, double alpha, double beta, BestCurve best) {
        double sa = Math.sin(alpha);
        double sb = Math.sin(beta);
        double ca = Math.cos(alpha);
        double cb = Math.cos(beta);
        double tmp = (6.0 - d * d + 2.0 * Math.cos(alpha - beta) + 2.0 * d * (sa - sb)) / 8.0;
        if (Math.abs(tmp) > 1.0) return;
        double p = mod2Pi(TWO_PI - Math.acos(tmp));
        double theta = Math.atan2(ca - cb, d - sa + sb);
        double t = mod2Pi(alpha - theta + p * 0.5);
        double q = mod2Pi(alpha - beta - t + p);
        best.offer3(-1, t, 1, p, -1, q);
    }

    private static void evalDubinsLRL(double d, double alpha, double beta, BestCurve best) {
        double sa = Math.sin(alpha);
        double sb = Math.sin(beta);
        double ca = Math.cos(alpha);
        double cb = Math.cos(beta);
        double tmp = (6.0 - d * d + 2.0 * Math.cos(alpha - beta) + 2.0 * d * (sb - sa)) / 8.0;
        if (Math.abs(tmp) > 1.0) return;
        double p = mod2Pi(TWO_PI - Math.acos(tmp));
        double theta = Math.atan2(ca - cb, d + sa - sb);
        double t = mod2Pi(-alpha - theta + p * 0.5);
        double q = mod2Pi(beta - alpha - t + p);
        best.offer3(1, t, -1, p, 1, q);
    }

    // ==================== Reeds-Shepp 完整 48 族 ====================

    private static void evaluateAllReedsShepp(double x, double y, double phi, BestCurve best) {
        evalReedsSheppSymmetries(x, y, phi, false, best);
        // 时间反演后的对称位姿（反序执行原语，覆盖 CC|C 与 CSC|C 等非对称族）
        double cosPhi = Math.cos(phi);
        double sinPhi = Math.sin(phi);
        double xb = x * cosPhi + y * sinPhi;
        double yb = x * sinPhi - y * cosPhi;
        evalReedsSheppSymmetries(xb, yb, phi, true, best);
    }

    private static void evalReedsSheppSymmetries(double x, double y, double phi, boolean reverseOrder, BestCurve best) {
        evalReedsSheppCore(x, y, phi, 1, 1, reverseOrder, best);
        evalReedsSheppCore(-x, y, -phi, 1, -1, reverseOrder, best);
        evalReedsSheppCore(x, -y, -phi, -1, 1, reverseOrder, best);
        evalReedsSheppCore(-x, -y, phi, -1, -1, reverseOrder, best);
    }

    private static void evalReedsSheppCore(double x, double y, double phi,
                                           int steerSign, int lenSign, boolean reverseOrder, BestCurve best) {
        double sinPhi = Math.sin(phi);
        double cosPhi = Math.cos(phi);

        // 8.1 LpSpLp
        {
            double xi = x - sinPhi;
            double eta = y - 1.0 + cosPhi;
            double u = Math.hypot(xi, eta);
            double t = ReferencePath.wrapAngle(Math.atan2(eta, xi));
            if (t >= -EPS) {
                double v = ReferencePath.wrapAngle(phi - t);
                if (v >= -EPS) {
                    offerTransformed(best, steerSign, lenSign, reverseOrder,
                            1, Math.max(0.0, t), 0, u, 1, Math.max(0.0, v));
                }
            }
        }

        // 8.2 LpSpRp
        {
            double xi = x + sinPhi;
            double eta = y - 1.0 - cosPhi;
            double u1Sq = xi * xi + eta * eta;
            if (u1Sq >= 4.0 - EPS) {
                double u = Math.sqrt(Math.max(0.0, u1Sq - 4.0));
                double t1 = Math.atan2(eta, xi);
                double t = ReferencePath.wrapAngle(t1 + Math.atan2(2.0, u));
                if (t >= -EPS) {
                    double v = ReferencePath.wrapAngle(t - phi);
                    if (v >= -EPS) {
                        offerTransformed(best, steerSign, lenSign, reverseOrder,
                                1, Math.max(0.0, t), 0, u, -1, Math.max(0.0, v));
                    }
                }
            }
        }

        // 8.3 & 8.4 LpRmL（覆盖 C|C|C、C|CC，配 reverseOrder 覆盖 CC|C）
        {
            double xi = x - sinPhi;
            double eta = y - 1.0 + cosPhi;
            double u1 = Math.hypot(xi, eta);
            if (u1 <= 4.0 + EPS) {
                double alpha = Math.asin(Math.min(1.0, u1 * 0.25));
                double u = -2.0 * alpha;
                double t = ReferencePath.wrapAngle(Math.atan2(eta, xi) + Math.PI - alpha);
                double v = ReferencePath.wrapAngle(phi - t + u);
                if (t >= -EPS) {
                    offerTransformed(best, steerSign, lenSign, reverseOrder,
                            1, Math.max(0.0, t), -1, u, 1, v);
                }
            }
        }

        // 8.7 LpRupLumRm（L+(t) R+(u) L-(-u) R-(w)）
        if (!reverseOrder) {
            double xi = x + sinPhi;
            double eta = y - 1.0 - cosPhi;
            double u1 = Math.hypot(xi, eta);
            double rho = 0.25 * (2.0 + u1);
            if (rho <= 1.0 + EPS) {
                double u = Math.acos(Math.min(1.0, rho));
                double a = 2.0 * (1.0 - Math.cos(u) + Math.cos(2.0 * u));
                double b = 2.0 * (Math.sin(u) - Math.sin(2.0 * u));
                double t = ReferencePath.wrapAngle(Math.atan2(eta, xi) + Math.atan2(a, b));
                double w = ReferencePath.wrapAngle(t - 2.0 * u - phi);
                if (t >= -EPS && w <= EPS) {
                    offerTransformed(best, steerSign, lenSign, false,
                            1, Math.max(0.0, t), -1, u, 1, -u, -1, Math.min(0.0, w));
                }
            }
        }

        // 8.8 LpRumLumRp（L+(t) R-(-u) L-(-u) R+(w)）
        if (!reverseOrder) {
            double xi = x + sinPhi;
            double eta = y - 1.0 - cosPhi;
            double rho = (20.0 - (xi * xi + eta * eta)) / 16.0;
            if (rho >= -EPS && rho <= 1.0 + EPS) {
                double u = Math.acos(Math.max(0.0, Math.min(1.0, rho)));
                double a = 2.0 * (2.0 - Math.cos(u));
                double b = -2.0 * Math.sin(u);
                double t = ReferencePath.wrapAngle(Math.atan2(eta, xi) + Math.atan2(a, b));
                double w = ReferencePath.wrapAngle(t - phi);
                if (t >= -EPS && w >= -EPS) {
                    offerTransformed(best, steerSign, lenSign, false,
                            1, Math.max(0.0, t), -1, -u, 1, -u, -1, Math.max(0.0, w));
                }
            }
        }

        // 8.9 LpRmSmLm（L+(t) R-(-π/2) S-(-u) L-(-v)，配 reverseOrder 覆盖 LmSmRmLp 等）
        {
            double xi = x - sinPhi;
            double eta = y - 1.0 + cosPhi;
            double rSq = xi * xi + eta * eta;
            if (rSq >= 4.0 - EPS) {
                double u = Math.sqrt(Math.max(0.0, rSq - 4.0)) - 2.0;
                if (u >= -EPS) {
                    double uClamped = Math.max(0.0, u);
                    double t = ReferencePath.wrapAngle(Math.atan2(eta, xi) + Math.atan2(uClamped + 2.0, -2.0));
                    double v = ReferencePath.wrapAngle(t + HALF_PI - phi);
                    if (t >= -EPS && v >= -EPS) {
                        offerTransformed(best, steerSign, lenSign, reverseOrder,
                                1, Math.max(0.0, t), -1, -HALF_PI, 0, -uClamped, 1, -Math.max(0.0, v));
                    }
                }
            }
        }

        // 8.10 LpRmSmRm（L+(t) R-(-π/2) S-(-u) R-(-v)）
        {
            double xi = x + sinPhi;
            double eta = y - 1.0 - cosPhi;
            double r = Math.hypot(xi, eta);
            if (r >= 2.0 - EPS) {
                double u = Math.max(0.0, r - 2.0);
                double t = ReferencePath.wrapAngle(Math.atan2(eta, xi) + HALF_PI);
                double v = ReferencePath.wrapAngle(phi - t - HALF_PI);
                if (t >= -EPS && v >= -EPS) {
                    offerTransformed(best, steerSign, lenSign, reverseOrder,
                            1, Math.max(0.0, t), -1, -HALF_PI, 0, -u, -1, -Math.max(0.0, v));
                }
            }
        }

        // 8.11 LpRmSmLmRp（CCSCC：L+(t) R-(-π/2) S-(-u) L-(-π/2) R+(v)）
        if (!reverseOrder) {
            double xi = x + sinPhi;
            double eta = y - 1.0 - cosPhi;
            double rSq = xi * xi + eta * eta;
            if (rSq >= 20.0 - EPS) {
                double u = Math.sqrt(Math.max(0.0, rSq - 4.0)) - 4.0;
                if (u >= -EPS) {
                    double uClamped = Math.max(0.0, u);
                    double t = ReferencePath.wrapAngle(Math.atan2(eta, xi) + Math.atan2(uClamped + 4.0, -2.0));
                    double v = ReferencePath.wrapAngle(t - phi);
                    if (t >= -EPS && v >= -EPS) {
                        offerTransformed(best, steerSign, lenSign, false,
                                1, Math.max(0.0, t), -1, -HALF_PI, 0, -uClamped, 1, -HALF_PI, -1, Math.max(0.0, v));
                    }
                }
            }
        }
    }

    private static void offerTransformed(BestCurve best, int steerSign, int lenSign, boolean reverseOrder,
                                         int s0, double l0, int s1, double l1, int s2, double l2) {
        if (reverseOrder) {
            best.offer3(s2 * steerSign, l2 * lenSign, s1 * steerSign, l1 * lenSign, s0 * steerSign, l0 * lenSign);
        } else {
            best.offer3(s0 * steerSign, l0 * lenSign, s1 * steerSign, l1 * lenSign, s2 * steerSign, l2 * lenSign);
        }
    }

    private static void offerTransformed(BestCurve best, int steerSign, int lenSign, boolean reverseOrder,
                                         int s0, double l0, int s1, double l1, int s2, double l2, int s3, double l3) {
        if (reverseOrder) {
            best.offer4(s3 * steerSign, l3 * lenSign, s2 * steerSign, l2 * lenSign,
                    s1 * steerSign, l1 * lenSign, s0 * steerSign, l0 * lenSign);
        } else {
            best.offer4(s0 * steerSign, l0 * lenSign, s1 * steerSign, l1 * lenSign,
                    s2 * steerSign, l2 * lenSign, s3 * steerSign, l3 * lenSign);
        }
    }

    private static void offerTransformed(BestCurve best, int steerSign, int lenSign, boolean reverseOrder,
                                         int s0, double l0, int s1, double l1, int s2, double l2,
                                         int s3, double l3, int s4, double l4) {
        if (reverseOrder) {
            best.offer5(s4 * steerSign, l4 * lenSign, s3 * steerSign, l3 * lenSign,
                    s2 * steerSign, l2 * lenSign, s1 * steerSign, l1 * lenSign, s0 * steerSign, l0 * lenSign);
        } else {
            best.offer5(s0 * steerSign, l0 * lenSign, s1 * steerSign, l1 * lenSign,
                    s2 * steerSign, l2 * lenSign, s3 * steerSign, l3 * lenSign, s4 * steerSign, l4 * lenSign);
        }
    }

    private static double[] toUnitLocal(Pose2D start, Pose2D goal, double minRadius) {
        double dx = (goal.x() - start.x()) / minRadius;
        double dz = (goal.z() - start.z()) / minRadius;
        double cos = Math.cos(start.heading());
        double sin = Math.sin(start.heading());
        double lx = dx * cos + dz * sin;
        double ly = -dx * sin + dz * cos;
        double phi = ReferencePath.wrapAngle(goal.heading() - start.heading());
        return new double[]{lx, ly, phi};
    }

    private static double mod2Pi(double angle) {
        double m = angle % TWO_PI;
        return m < 0.0 ? m + TWO_PI : m;
    }

    private static void requireRadius(double minRadius) {
        if (!Double.isFinite(minRadius) || minRadius <= 0.0) {
            throw new IllegalArgumentException("最小转弯半径必须是有限正数（m），实际为 " + minRadius);
        }
    }

    /** 避免候选比较期间分配对象的轻量最佳曲线容器；{@code lengthOnly} 模式不分配原语数组。 */
    private static final class BestCurve {

        private final boolean lengthOnly;
        private double bestLen = Double.POSITIVE_INFINITY;
        private int count;
        private final int[] steers;
        private final double[] lengths;

        BestCurve(boolean lengthOnly) {
            this.lengthOnly = lengthOnly;
            this.steers = lengthOnly ? null : new int[5];
            this.lengths = lengthOnly ? null : new double[5];
        }

        void offer3(int s0, double l0, int s1, double l1, int s2, double l2) {
            double total = Math.abs(l0) + Math.abs(l1) + Math.abs(l2);
            if (total < bestLen) {
                bestLen = total;
                if (!lengthOnly) {
                    count = 3;
                    steers[0] = s0; lengths[0] = l0;
                    steers[1] = s1; lengths[1] = l1;
                    steers[2] = s2; lengths[2] = l2;
                }
            }
        }

        void offer4(int s0, double l0, int s1, double l1, int s2, double l2, int s3, double l3) {
            double total = Math.abs(l0) + Math.abs(l1) + Math.abs(l2) + Math.abs(l3);
            if (total < bestLen) {
                bestLen = total;
                if (!lengthOnly) {
                    count = 4;
                    steers[0] = s0; lengths[0] = l0;
                    steers[1] = s1; lengths[1] = l1;
                    steers[2] = s2; lengths[2] = l2;
                    steers[3] = s3; lengths[3] = l3;
                }
            }
        }

        void offer5(int s0, double l0, int s1, double l1, int s2, double l2, int s3, double l3, int s4, double l4) {
            double total = Math.abs(l0) + Math.abs(l1) + Math.abs(l2) + Math.abs(l3) + Math.abs(l4);
            if (total < bestLen) {
                bestLen = total;
                if (!lengthOnly) {
                    count = 5;
                    steers[0] = s0; lengths[0] = l0;
                    steers[1] = s1; lengths[1] = l1;
                    steers[2] = s2; lengths[2] = l2;
                    steers[3] = s3; lengths[3] = l3;
                    steers[4] = s4; lengths[4] = l4;
                }
            }
        }

        Curve toCurve(double minRadius) {
            List<Primitive> list = new ArrayList<>(count);
            double total = 0.0;
            boolean hasReverse = false;
            double invRadius = 1.0 / minRadius;
            for (int i = 0; i < count; i++) {
                double absLen = Math.abs(lengths[i]) * minRadius;
                if (absLen < 1.0e-7) {
                    continue;
                }
                boolean rev = lengths[i] < 0.0;
                if (rev) {
                    hasReverse = true;
                }
                list.add(new Primitive(steers[i] * invRadius, absLen, rev));
                total += absLen;
            }
            return new Curve(List.copyOf(list), total, hasReverse);
        }
    }
}
