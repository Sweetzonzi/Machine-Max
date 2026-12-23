package io.github.sweetzonzi.machine_max.common.control.drive;

/**
 * 参考轨迹：沿弧长均匀采样的几何、曲率与限速。
 *
 * <p>参考由若干定曲率段拼成（直线或圆弧），逐点存 {@code (x, z, heading, curvature, speedLimit)}，
 * 弧长由采样间距与下标算出。航向取段内解析切线而不是相邻两点连线：
 * 两点连线在段内曲率为 0、顶点处曲率无穷大，跟踪器每过顶点都会抖。</p>
 *
 * <p>限速由 {@link Builder#build} 沿弧长算成速度剖面，含两部分：逐点的曲率限速
 * {@code v_max(κ / cornering_margin)}，以及一道后向制动 pass 得到的“弯前减速”，
 * 后者用规划减速度 {@code braking_margin · 名义减速度}。前向加速 pass 从入口车速推到限速。</p>
 *
 * <p>查询方法都按弧长或二维坐标做局部插值，构造完成后只读；线程：任意线程可读。</p>
 */
public final class ReferencePath {

    /** 直线段的曲率容差（1/m），小于此值按直线积分，避免 {@code 1/κ} 溢出。 */
    private static final double STRAIGHT_EPSILON = 1.0e-9;

    /** 段边界判定容差（m），吸收 {@code index * spacing} 的浮点误差。 */
    private static final double BOUNDARY_TOLERANCE = 1.0e-6;

    /**
     * 消歧用的弧长窗宽（m）：只在这一段弧长里挑投影点，窗外的候选即使更近也不参与。
     *
     * <p>闭合参考的终点与起点重合，二者的距离差就是沿弧长错开的那一点：接缝上两根候选的距离可以完全相等，
     * 也可以只差车辆位姿的舍入量级。用距离做门限分不开“接缝的两侧”与“真的在别处”，用弧长可以——
     * 车辆一拍走不出几米，上一拍的弧长附近的那一根才是它此刻所在的那一段。窗宽取到一秒内最高车速的
     * 量级，够覆盖一拍的行进与投影滞后。</p>
     */
    private static final double CONTINUITY_WINDOW = 5.0;

    /**
     * 窗口内最近点比全场最近点差多少（m）时改按全场最近点解。
     *
     * <p>窗内找不到像样的候选（传送、被顶开、换参考后第一次投影、参考端点之外）时退回全场最近点，
     * 因此消歧不会把投影锁死在一条分支上。容差留出接缝前后那几厘米的位姿抖动：车刚起步时往接缝后
     * 错一点，窗内入口那一根比窗外的终点那一根远几厘米，这一侧仍按入口解。</p>
     */
    private static final double REACQUIRE_TOLERANCE = 0.5;

    /**
     * 参考上的一个点。
     *
     * @param s 弧长（m），自参考起点起算
     * @param x 世界 X 坐标（格）
     * @param z 世界 Z 坐标（格）
     * @param heading 航向（rad），从 +X 轴转向 +Z 轴为正
     * @param curvature 曲率（1/m），正值为右转
     * @param speedLimit 速度剖面给出的限速（m/s）
     */
    public record ReferencePoint(double s, double x, double z, double heading, double curvature, double speedLimit) {
    }

    /**
     * 车辆位置在参考上的投影。
     *
     * @param point 垂足处的参考点
     * @param lateralError 横向误差（m），正值为车在参考右侧
     */
    public record Projection(ReferencePoint point, double lateralError) {
    }

    private final double spacing;
    private final double length;
    private final boolean reverse;
    private final double[] xs;
    private final double[] zs;
    private final double[] headings;
    private final double[] curvatures;
    private final double[] speedLimits;

    private ReferencePath(double spacing, boolean reverse, double[] xs, double[] zs, double[] headings,
                          double[] curvatures, double[] speedLimits) {
        this.spacing = spacing;
        this.length = spacing * (xs.length - 1);
        this.reverse = reverse;
        this.xs = xs;
        this.zs = zs;
        this.headings = headings;
        this.curvatures = curvatures;
        this.speedLimits = speedLimits;
    }

    /**
     * 创建参考构建器。
     *
     * @param spacing 采样间距上限（m），须为有限正数；实际间距会被微调成正好铺满全程
     * @return 空构建器
     * @throws IllegalArgumentException 间距非正
     */
    public static Builder builder(double spacing) {
        return new Builder(spacing);
    }

    /**
     * 参考总长。
     *
     * @return 弧长（m）
     */
    public double length() {
        return length;
    }

    /**
     * 本参考是否为倒车段。
     *
     * <p>单条参考恒为单向（纯前进或纯倒车），换向点由规划器拆成多条参考依次执行。
     * 无论前进还是倒车，样点的 {@code heading} 始终是车头朝向，{@code curvature} 始终是转向曲率
     * （正值为右打方向盘）；区别在于沿弧长前进时位置向车尾移动，且航向按 {@code -curvature} 变化。</p>
     *
     * @return 为 {@code true} 时表示倒车行驶，{@code false} 表示前进
     */
    public boolean isReverse() {
        return reverse;
    }

    /**
     * 采样点数。
     *
     * @return 点数，至少 2
     */
    public int pointCount() {
        return xs.length;
    }

    /**
     * 起点。
     *
     * @return 弧长为 0 处的参考点
     */
    public ReferencePoint start() {
        return pointAt(0);
    }

    /**
     * 终点。
     *
     * @return 弧长为 {@link #length()} 处的参考点
     */
    public ReferencePoint end() {
        return pointAt(xs.length - 1);
    }

    /**
     * 按弧长取样，超出两端时夹到端点。
     *
     * @param s 弧长（m）
     * @return 该处插值得到的参考点，{@code s} 字段是夹取后的弧长
     */
    public ReferencePoint sampleAt(double s) {
        double clamped = Math.max(0.0, Math.min(length, s));
        if (!Double.isFinite(clamped)) {
            throw new IllegalArgumentException("弧长必须是有限数（m），实际为 " + s);
        }
        double position = clamped / spacing;
        int index = (int) Math.floor(position);
        if (index >= xs.length - 1) {
            return pointAt(xs.length - 1);
        }
        double t = position - index;
        return new ReferencePoint(
                clamped,
                lerp(xs[index], xs[index + 1], t),
                lerp(zs[index], zs[index + 1], t),
                lerpAngle(headings[index], headings[index + 1], t),
                lerp(curvatures[index], curvatures[index + 1], t),
                lerp(speedLimits[index], speedLimits[index + 1], t));
    }

    /**
     * 把二维位置投影到参考上，按入口连续性解算。
     *
     * <p>等价于 {@code project(x, z, 0.0)}：参考的起点就是车辆装这条参考时所处的位置，因此入口一方是默认先验。</p>
     *
     * @param x 世界 X 坐标（格）
     * @param z 世界 Z 坐标（格）
     * @return 垂足与横向误差
     */
    public Projection project(double x, double z) {
        return project(x, z, 0.0);
    }

    /**
     * 把二维位置投影到参考上，用一条弧长先验消解折返与闭合参考的分支歧义。
     *
     * <p>横向误差按垂足处的参考航向取右向量的点积，正值为车在参考右侧。</p>
     *
     * <p>逐段扫描只回答得了“最近的折线段是哪一条”，回答不了“是这条参考的哪一段弧长”。闭合参考的终点与
     * 起点是同一个几何位置：车停在接缝上时两根候选的距离都为零，往接缝后错一微米则终点那一根严格更近。
     * 只看距离，从入口起步的第一拍就会被判成已经跑到终点，车当场收尾。折返与自交的参考同理，两条分支
     * 相距几十厘米时最近点会在两条之间来回跳。距离本身分不开这两种情形，弧长可以：车辆一拍走不出几米，
     * 上一拍的弧长附近的那一根才是它此刻所在的那一段。</p>
     *
     * <p>因此扫描分两个口径，同一趟里各取各的最近点：全场最近点，以及弧长落在 {@code hintS} 上下
     * {@link #CONTINUITY_WINDOW} 米之内（{@code hintS} 未给出时没有窗口）的最近点。窗口内有像样的候选就用
     * 窗口内的——接缝两侧因此不会互换；窗口内容最远点比全场最近点差出 {@link #REACQUIRE_TOLERANCE} 以上时
     * 说明窗内的那一段已经不对了（传送、被顶开、换参考后的第一次投影），改按全场最近点重新捕获。
     * 全场扫描始终保留，投影不会锁死在一条分支上。</p>
     *
     * @param x 世界 X 坐标（格）
     * @param z 世界 Z 坐标（格）
     * @param hintS 上一拍投影到的弧长（m）；投影点取窗口内最近的一根，只在这一段弧长附近找
     * @return 垂足与横向误差
     */
    public Projection project(double x, double z, double hintS) {
        int count = xs.length;
        double windowFrom = hintS - CONTINUITY_WINDOW;
        double windowTo = hintS + CONTINUITY_WINDOW;
        double nearest = Double.MAX_VALUE;
        double nearestS = 0.0;
        double windowNearest = Double.MAX_VALUE;
        double windowS = 0.0;
        for (int segment = 0; segment < count - 1; segment++) {
            double offset = offsetOn(segment, x, z);
            double distance = distance(segment, offset, x, z);
            double s = (segment + offset) * spacing;
            if (distance < nearest) {
                nearest = distance;
                nearestS = s;
            }
            if (s >= windowFrom && s <= windowTo && distance < windowNearest) {
                windowNearest = distance;
                windowS = s;
            }
        }
        boolean windowUsable = windowNearest <= nearest + REACQUIRE_TOLERANCE;
        ReferencePoint point = sampleAt(windowUsable ? windowS : nearestS);
        double lateralError = -(x - point.x()) * Math.sin(point.heading())
                + (z - point.z()) * Math.cos(point.heading());
        return new Projection(point, lateralError);
    }

    /**
     * 段内垂足参数。
     *
     * @param segment 段号，有效范围 {@code [0, pointCount - 2]}
     * @param x 世界 X 坐标（格）
     * @param z 世界 Z 坐标（格）
     * @return 夹到 {@code [0, 1]} 的垂足参数；段退化成点时恒为 0
     */
    private double offsetOn(int segment, double x, double z) {
        double ax = xs[segment];
        double az = zs[segment];
        double dx = xs[segment + 1] - ax;
        double dz = zs[segment + 1] - az;
        double squaredLength = dx * dx + dz * dz;
        if (squaredLength <= STRAIGHT_EPSILON) {
            return 0.0;
        }
        double offset = ((x - ax) * dx + (z - az) * dz) / squaredLength;
        return Math.max(0.0, Math.min(1.0, offset));
    }

    /**
     * 段上垂足到给定位置的距离。
     *
     * @param segment 段号，有效范围 {@code [0, pointCount - 2]}
     * @param offset 段内参数，见 {@link #offsetOn}
     * @param x 世界 X 坐标（格）
     * @param z 世界 Z 坐标（格）
     * @return 距离（m），非负
     */
    private double distance(int segment, double offset, double x, double z) {
        double ax = xs[segment];
        double az = zs[segment];
        double cx = ax + (xs[segment + 1] - ax) * offset;
        double cz = az + (zs[segment + 1] - az) * offset;
        return Math.hypot(x - cx, z - cz);
    }

    private ReferencePoint pointAt(int index) {
        return new ReferencePoint(
                index * spacing,
                xs[index], zs[index], headings[index], curvatures[index], speedLimits[index]);
    }

    private static double lerp(double from, double to, double t) {
        return from + (to - from) * t;
    }

    private static double lerpAngle(double from, double to, double t) {
        double delta = wrapAngle(to - from);
        return from + delta * t;
    }

    /**
     * 把角度归一化到 (-π, π]。
     *
     * @param angle 任意角度（rad）
     * @return 归一化后的角度（rad）
     */
    public static double wrapAngle(double angle) {
        double wrapped = angle % (Math.PI * 2.0);
        if (wrapped <= -Math.PI) {
            wrapped += Math.PI * 2.0;
        } else if (wrapped > Math.PI) {
            wrapped -= Math.PI * 2.0;
        }
        return wrapped;
    }

    /** 一段定曲率路径。 */
    private record Segment(double curvature, double length) {
    }

    /**
     * 参考构建器：按顺序追加直线与圆弧段，再一次性算出速度剖面。
     */
    public static final class Builder {

        private final double requestedSpacing;
        private final java.util.List<Segment> segments = new java.util.ArrayList<>();
        private double startX;
        private double startZ;
        private double startHeading;
        private boolean reverse;

        private Builder(double requestedSpacing) {
            if (!Double.isFinite(requestedSpacing) || requestedSpacing <= 0.0) {
                throw new IllegalArgumentException("采样间距必须是有限正数（m），实际为 " + requestedSpacing);
            }
            this.requestedSpacing = requestedSpacing;
        }

        /**
         * 标记本参考为倒车段。
         *
         * @return 本构建器
         */
        public Builder reverse() {
            this.reverse = true;
            return this;
        }

        /**
         * 设置本参考的行驶方向。
         *
         * @param reverse 为 {@code true} 表示倒车段，{@code false} 表示前进段
         * @return 本构建器
         */
        public Builder reverse(boolean reverse) {
            this.reverse = reverse;
            return this;
        }

        /**
         * 设置起点位姿，不设置时从原点朝 +X 出发。
         *
         * @param x 起点 X 坐标（格）
         * @param z 起点 Z 坐标（格）
         * @param heading 起点航向（rad），从 +X 轴转向 +Z 轴为正
         * @return 本构建器
         */
        public Builder startAt(double x, double z, double heading) {
            this.startX = x;
            this.startZ = z;
            this.startHeading = heading;
            return this;
        }

        /**
         * 追加一段直线。
         *
         * @param length 段长（m），须为有限非负数
         * @return 本构建器
         */
        public Builder line(double length) {
            return segment(0.0, length);
        }

        /**
         * 追加一段定曲率圆弧。
         *
         * @param curvature 曲率（1/m），正值为右转；须为有限数
         * @param length 弧长（m），须为有限非负数
         * @return 本构建器
         */
        public Builder arc(double curvature, double length) {
            return segment(curvature, length);
        }

        /**
         * 追加一段定半径圆弧，是 {@link #arc(double, double)} 的常用写法。
         *
         * @param radius 半径（m），须为有限正数
         * @param sweep 车头航向变化量（rad），正值为车头向右偏；弧长按 {@code radius · |sweep|} 计算
         * @return 本构建器
         */
        public Builder turn(double radius, double sweep) {
            if (!Double.isFinite(radius) || radius <= 0.0) {
                throw new IllegalArgumentException("圆弧半径必须是有限正数（m），实际为 " + radius);
            }
            if (!Double.isFinite(sweep)) {
                throw new IllegalArgumentException("转角必须是有限数（rad），实际为 " + sweep);
            }
            double direction = reverse ? -1.0 : 1.0;
            return segment(direction * Math.signum(sweep) / radius, Math.abs(sweep) * radius);
        }

        private Builder segment(double curvature, double length) {
            if (!Double.isFinite(curvature)) {
                throw new IllegalArgumentException("曲率必须是有限数（1/m），实际为 " + curvature);
            }
            if (!Double.isFinite(length) || length < 0.0) {
                throw new IllegalArgumentException("段长必须是有限非负数（m），实际为 " + length);
            }
            if (length > 0.0) {
                segments.add(new Segment(curvature, length));
            }
            return this;
        }

        /**
         * 从静止起步构建参考：入口车速为 0，速度剖面由前向加速 pass 推上去。
         *
         * @param nominalSpeed 名义车速（m/s），须为有限正数
         * @param envelope 车控包络
         * @param tuning 跟踪参数，取其中的两个余量与制动余量
         * @return 带速度剖面的参考
         */
        public ReferencePath build(double nominalSpeed, SpeedEnvelope envelope, TrackingTuning tuning) {
            return build(nominalSpeed, 0.0, envelope, tuning);
        }

        /**
         * 构建参考并沿弧长算出速度剖面。
         *
         * <p>可行性在这里判定：若从入口车速减速到第一个弯心所需的减速度超过规划减速度，
         * 该参考不可行，直接抛出——跟踪器只能吸收扰动，无法通过满舵半径不足的弯。
         * 生成方应当加宽弯道或延长进场，而不是把不可行参考交给跟踪器硬闯。</p>
         *
         * @param nominalSpeed 名义车速（m/s），须为有限正数
         * @param entrySpeed 入口车速（m/s），车辆在 {@code s = 0} 处的实际车速，须为有限非负数
         * @param envelope 车控包络
         * @param tuning 跟踪参数，取其中的过弯余量、制动余量与名义减速度推导
         * @return 带速度剖面的参考
         * @throws IllegalArgumentException 段为空、名义车速非正、入口车速为负、曲率超过满舵能力，或入场制动不可行
         */
        public ReferencePath build(double nominalSpeed, double entrySpeed, SpeedEnvelope envelope, TrackingTuning tuning) {
            return build(nominalSpeed, entrySpeed, nominalSpeed, envelope, tuning);
        }

        /**
         * 构建参考并沿弧长算出速度剖面，同时约束末端出口车速。
         *
         * <p>规划器在换向点（前进与倒车交界）和最终停靠点将 {@code exitSpeed} 置为 {@code 0}（或低速），
         * 后向制动 pass 会自动沿参考往前推减速段，使车辆在终点前平顺刹停而不冲过头。</p>
         *
         * @param nominalSpeed 名义车速（m/s），须为有限正数
         * @param entrySpeed 入口车速（m/s），车辆在 {@code s = 0} 处沿行驶方向的速率，须为有限非负数
         * @param exitSpeed 出口车速上限（m/s），车辆在终点处的限速，须为有限非负数
         * @param envelope 车控包络
         * @param tuning 跟踪参数，取其中的过弯余量、制动余量与名义减速度推导
         * @return 带速度剖面的参考
         * @throws IllegalArgumentException 段为空、名义车速非正、入口或出口车速为负、曲率超过满舵能力，或入场制动不可行
         */
        public ReferencePath build(double nominalSpeed, double entrySpeed, double exitSpeed,
                                   SpeedEnvelope envelope, TrackingTuning tuning) {
            if (!Double.isFinite(nominalSpeed) || nominalSpeed <= 0.0) {
                throw new IllegalArgumentException("名义车速必须是有限正数（m/s），实际为 " + nominalSpeed);
            }
            if (!Double.isFinite(entrySpeed) || entrySpeed < 0.0) {
                throw new IllegalArgumentException("入口车速必须是有限非负数（m/s），实际为 " + entrySpeed);
            }
            if (!Double.isFinite(exitSpeed) || exitSpeed < 0.0) {
                throw new IllegalArgumentException("出口车速必须是有限非负数（m/s），实际为 " + exitSpeed);
            }
            if (segments.isEmpty()) {
                throw new IllegalArgumentException("参考至少要有一段");
            }
            double totalLength = 0.0;
            for (Segment segment : segments) {
                totalLength += segment.length();
            }
            int count = Math.max(2, (int) Math.ceil(totalLength / requestedSpacing) + 1);
            double spacing = totalLength / (count - 1);
            double[] xs = new double[count];
            double[] zs = new double[count];
            double[] headings = new double[count];
            double[] curvatures = new double[count];
            buildGeometry(xs, zs, headings, curvatures, spacing);
            double[] speedLimits = buildSpeedProfile(
                    curvatures, spacing, nominalSpeed, entrySpeed, exitSpeed, envelope, tuning);
            return new ReferencePath(spacing, reverse, xs, zs, headings, curvatures, speedLimits);
        }

        private void buildGeometry(double[] xs, double[] zs, double[] headings, double[] curvatures, double spacing) {
            int count = xs.length;
            int index = 0;
            double cursorS = 0.0;
            double px = startX;
            double pz = startZ;
            double ph = startHeading;
            double direction = reverse ? -1.0 : 1.0;
            for (Segment segment : segments) {
                double segmentEnd = cursorS + segment.length();
                while (index < count && index * spacing <= segmentEnd + BOUNDARY_TOLERANCE) {
                    double local = index * spacing - cursorS;
                    double x;
                    double z;
                    double heading;
                    if (Math.abs(segment.curvature()) < STRAIGHT_EPSILON) {
                        x = px + direction * local * Math.cos(ph);
                        z = pz + direction * local * Math.sin(ph);
                        heading = ph;
                    } else {
                        double radius = 1.0 / segment.curvature();
                        double centerX = px - radius * Math.sin(ph);
                        double centerZ = pz + radius * Math.cos(ph);
                        heading = ph + direction * segment.curvature() * local;
                        x = centerX + radius * Math.sin(heading);
                        z = centerZ - radius * Math.cos(heading);
                    }
                    xs[index] = x;
                    zs[index] = z;
                    headings[index] = heading;
                    curvatures[index] = segment.curvature();
                    index++;
                }
                if (Math.abs(segment.curvature()) < STRAIGHT_EPSILON) {
                    px += direction * segment.length() * Math.cos(ph);
                    pz += direction * segment.length() * Math.sin(ph);
                } else {
                    double radius = 1.0 / segment.curvature();
                    double centerX = px - radius * Math.sin(ph);
                    double centerZ = pz + radius * Math.cos(ph);
                    ph += direction * segment.curvature() * segment.length();
                    px = centerX + radius * Math.sin(ph);
                    pz = centerZ - radius * Math.cos(ph);
                }
                cursorS = segmentEnd;
            }
            // 浮点尾差：段长累加与采样间距的舍入可能留下最后一点，按终点位姿补齐
            while (index < count) {
                xs[index] = px;
                zs[index] = pz;
                headings[index] = ph;
                curvatures[index] = segments.get(segments.size() - 1).curvature();
                index++;
            }
        }

        private double[] buildSpeedProfile(double[] curvatures, double spacing, double nominalSpeed,
                                           double entrySpeed, double exitSpeed,
                                           SpeedEnvelope envelope, TrackingTuning tuning) {
            int count = curvatures.length;
            double[] limits = new double[count];
            for (int i = 0; i < count; i++) {
                double curvature = Math.abs(curvatures[i]);
                if (!envelope.isFeasible(curvature / tuning.corneringMargin())) {
                    throw new IllegalArgumentException(
                            "参考在 s = " + (i * spacing) + " m 处的曲率 " + curvature
                                    + " 1/m 超过满舵能力 " + envelope.maxCurvature() + " 1/m");
                }
                limits[i] = Math.min(nominalSpeed, envelope.speedLimitWithin(curvature, tuning.corneringMargin()));
            }
            limits[count - 1] = Math.min(limits[count - 1], exitSpeed);
            double planDeceleration = BrakingEstimator.nominalDeceleration(envelope) * tuning.brakingMargin();
            // 后向 pass：从终点限速往前推，弯前与终点前自动减速
            for (int i = count - 2; i >= 0; i--) {
                double allowed = Math.sqrt(limits[i + 1] * limits[i + 1]
                        + 2.0 * planDeceleration * spacing);
                limits[i] = Math.min(limits[i], allowed);
            }
            if (entrySpeed > limits[0] + 1.0e-6) {
                double required = (entrySpeed * entrySpeed - limits[0] * limits[0]) / (2.0 * spacing);
                throw new IllegalArgumentException(
                        "参考不可行：入口车速 " + entrySpeed + " m/s 超过 s = 0 处的限速 "
                                + limits[0] + " m/s，按 " + spacing + " m 步长推算需要 "
                                + required + " m/s² 减速度，高于规划值 " + planDeceleration + " m/s²");
            }
            // 前向 pass：从入口车速按加速度能力推到限速
            limits[0] = Math.min(limits[0], entrySpeed);
            for (int i = 1; i < count; i++) {
                double allowed = Math.sqrt(limits[i - 1] * limits[i - 1]
                        + 2.0 * TrackingDefaults.PROFILE_ACCELERATION * spacing);
                limits[i] = Math.min(limits[i], allowed);
            }
            return limits;
        }
    }
}
