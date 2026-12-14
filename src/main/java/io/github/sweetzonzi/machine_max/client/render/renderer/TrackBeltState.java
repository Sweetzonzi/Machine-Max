package io.github.sweetzonzi.machine_max.client.render.renderer;

import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackEnvelope2D;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.util.geometry.BeltPath2D;
import io.github.sweetzonzi.machine_max.util.geometry.Circle2D;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.List;

import static io.github.sweetzonzi.machine_max.client.render.renderer.TrackRenderer.LINK_WIDTH;

/**
 * 一条履带在客户端主线程上跨 tick 保留的求解数据。
 * 相位按主动轮转角累计，垂度按轮对匹配历史。两者都不能从单帧链节坐标还原。
 * 绘制阶段只通过 {@link #frame} 取得对应时刻的链节，绝不推进求解。
 */
final class TrackBeltState {
    private static final double TICK_SECONDS = 1.0 / 20.0;
    /** 垂度跟随支撑变化的一阶低通时间常数（秒）。 */
    private static final double SAG_SECONDS = 0.15;
    /** 轮面支撑探针在世界坐标各轴上的半径（米）。 */
    private static final double SUPPORT_PROBE = 0.08;

    private final TrackBeltPhase phase = new TrackBeltPhase();
    private final TrackBeltLayout.InterpolatedFrame links = new TrackBeltLayout.InterpolatedFrame();
    private long sampleTick = Long.MIN_VALUE;
    private TrackLink requestedLink;
    private long requestedFrame;
    private TrackLink layoutOwner;
    private boolean broken;
    private boolean built;
    private float sectorPhase;

    /** 「主动轮无有效啮合段」已记录过，恢复后清零。 */
    private boolean warned;
    /** 凸包回退已记录过；同一安装拓扑只记一条。 */
    private boolean fallbackLogged;

    private final BeltPath2D.SagBuffer sagBuffer = new BeltPath2D.SagBuffer();
    private final Vector3f start = new Vector3f();
    private final Vector3f end = new Vector3f();
    private final Vector3f displacement = new Vector3f();
    /** 上一 tick 的语义段与实际绘制垂度，按相同段序保存。 */
    private List<BeltPath2D.Segment> previousSegments = List.of();
    private double[] sagHeights = {};
    private double[] nextSagHeights = {};

    /** 断带、修复或同步替换实例后需用新的节序重新建立布局。 */
    private boolean matches(TrackLink link) {
        return layoutOwner == link && links.count() == link.linkCount() && broken == link.isBroken()
                && built == link.isBuilt() && (!broken || sectorPhase == link.sectorPhase());
    }

    /** 渲染入口。先登记当前实例的需求，同一插值时刻的主画面和阴影共享计算结果。 */
    @Nullable
    TrackBeltLayout.InterpolatedFrame frame(TrackLink link, float partialTick, long renderFrame) {
        requestedFrame = renderFrame;
        requestedLink = link;
        if (!matches(link)) return null;
        links.interpolate(partialTick);
        return links;
    }

    /** 按渲染需求更新几何。离屏时仅跟踪轮角，所有成员休眠后跳过包络和地形查询。 */
    void tick(TrackLink link, SubPart sprocket, long now, long renderFrame) {
        // 不在首个 tick 消耗需求，避免低帧率下补跑的第二个 tick 把可见履带当成离屏。
        boolean requested = requestedLink == link && requestedFrame == renderFrame;
        if (!requested) requestedLink = null;
        boolean cached = matches(link);
        boolean sleeping = allMembersSleeping(link);
        if (sleeping && cached) {
            // 不重复播放停下前最后一个 tick 的位移，也不把休眠时长算入唤醒时的轮角预测。
            links.hold();
            sampleTick = now;
            return;
        }
        // 活动期间离屏可能改变轮组位置。即使下次入镜前已休眠，也不能沿用旧几何。
        if (!requested || !cached) {
            layoutOwner = null;
            links.clear();
        }
        TrackEnvelope2D.Result envelope = requested ? link.envelope(1f) : null;
        var contact = validTickContact(link, envelope);
        Matrix4f wheelPose = envelope == null ? sprocket.getWorldPositionMatrix(1f) : envelope.sprocketWorld();
        double wheel = wheelAngle(link, wheelPose, 1f);
        double elapsed = sampleTick == Long.MIN_VALUE ? TICK_SECONDS : (now - sampleTick) * TICK_SECONDS;
        boolean frozen = !link.isBuilt() || link.isBroken();
        double predicted = frozen ? 0 : link.sprocketOmegaX() * elapsed;
        if (contact == null) phase.advanceWheel(wheel, predicted, frozen);
        else phase.advance(wheel, contact.startAngle() + wheel, predicted, frozen);
        sampleTick = now;
        if (!requested) return;

        if (contact == null || !publishLayout(link, envelope, contact, wheel, now, sleeping)) {
            layoutOwner = null;
            links.clear();
            clearSag();
            return;
        }
        layoutOwner = link;
        broken = link.isBroken();
        built = link.isBuilt();
        sectorPhase = link.sectorPhase();
    }

    /** 所有履带轮都休眠时复用布局；任一刚体被碰撞唤醒后恢复逐 tick 更新。 */
    private static boolean allMembersSleeping(TrackLink link) {
        for (SubPart member : link.members()) if (member.isActive()) return false;
        return true;
    }

    /** 依据 tick 位姿、相位和地形支撑更新链节采样。 */
    private boolean publishLayout(TrackLink link, TrackEnvelope2D.Result envelope,
                                  BeltPath2D.ArcContact contact, double wheel, long tick, boolean sleeping) {
        BeltPath2D base = envelope.path();
        int count = link.linkCount();
        double pitch = link.attr().lengthPerLink();
        double entry = contact.startAngle() + wheel;
        double label = phase.label(wheel, entry, 1f,
                base.inputCircles().getFirst().radius() / pitch, Math.signum(contact.sweep()));
        // 断带时沿用服务端扇区相位，使遍历索引仍对应材料节号和断口位置。
        if (link.isBroken() && link.sectors().isBuilt()) {
            double mid = pathMidArc(base, contact);
            if (!Double.isNaN(mid)) {
                double start = base.distanceAt(contact.contactPoints().getFirst());
                double linksPerSector = (double) count / link.sectors().size();
                label = (start - mid) / pitch - link.sectorPhase() * linksPerSector;
            }
        }
        // 已经休眠的履带首次入镜时直接取稳定垂度，避免永久停在滤波的第一步。
        BeltPath2D path = saggedPath(link, envelope, sleeping ? 1 : sagBlendFactor(TICK_SECONDS));
        TrackBeltLayout layout = new TrackBeltLayout(path, contact, count, pitch, label);
        if (!layout.isValid() && path != base) {
            clearSag();
            layout = new TrackBeltLayout(base, contact, count, pitch, label);
        }
        if (!layout.isValid()) return false;

        links.update(layout, tick, wheel);
        return true;
    }

    /** 客户端 tick：只从有效布局提取主动轮接触入口，供相位积分使用。 */
    @Nullable
    private BeltPath2D.ArcContact validTickContact(TrackLink link,
                                                   @Nullable TrackEnvelope2D.Result envelope) {
        if (envelope == null) return null;
        noteFallback(link, envelope);
        var contact = envelope.path().wheelContact(0);
        if (contact != null && new TrackBeltLayout(envelope.path(), contact,
                link.linkCount(), link.attr().lengthPerLink(), 0).isValid()) {
            warned = false;
            return contact;
        }
        if (!warned) MachineMax.LOGGER.warn("履带主动轮无有效啮合段，暂缓绘制：{}", link.typeId());
        warned = true;
        return null;
    }

    /**
     * 凸包回退每个安装拓扑只记一条：轮组重叠在悬挂压缩下是正常状态，逐 tick 记录会刷屏，
     * 而悬挂在阈值附近抖动时“进入 / 离开回退”也会反复触发。
     *
     * <p>回退原因由 {@link TrackEnvelope2D.Result#fallbackReason()} 给出。</p>
     */
    private void noteFallback(TrackLink link, TrackEnvelope2D.Result envelope) {
        if (!envelope.fallback() || fallbackLogged) return;
        fallbackLogged = true;
        MachineMax.LOGGER.warn("{}；履带 {} 的成员数={}（同一安装拓扑只记录一次）",
                envelope.fallbackReason(), link.typeId(), link.members().size());
    }

    /** 主动轮接触弧中点的路径弧长；包络里没有有效接触时返回 NaN。 */
    private static double pathMidArc(BeltPath2D path, BeltPath2D.ArcContact contact) {
        List<Vec2> points = contact.contactPoints();
        if (points.isEmpty()) return Double.NaN;
        return path.distanceAt(points.get(points.size() / 2));
    }

    /** 取主动轮相对安装座的自转角，剔除整车俯仰对履带输送量的影响。 */
    static double wheelAngle(TrackLink link, Matrix4f wheelPose, float partialTick) {
        Matrix4f relative = link.sprocketReferencePose(partialTick).invert().mul(wheelPose);
        return Math.atan2(relative.m12(), relative.m11());
    }

    /** 计算每个客户端 tick 的一阶低通混合系数，限制单次支撑变化的垂度幅度。 */
    static double sagBlendFactor(double seconds) {
        return -Math.expm1(-Math.clamp(seconds, 0, TICK_SECONDS) / SAG_SECONDS);
    }

    /** 使垂度历史失效，保留可复用数组。 */
    private void clearSag() {
        previousSegments = List.of();
    }

    /**
     * 按当前 tick 的支撑和地形约束推进跨段垂度，将限幅后的结果写回历史。
     *
     * @param link 提供与包络轮序一致的成员表及其同步支撑状态
     * @param envelope 当前 tick 的基础包络和主动轮位姿
     * @param blend 当前 tick 一阶低通的混合系数
     */
    private BeltPath2D saggedPath(TrackLink link, TrackEnvelope2D.Result envelope, double blend) {
        BeltPath2D base = envelope.path();
        List<BeltPath2D.Segment> segments = base.segments();
        Matrix4f world = envelope.sprocketWorld();
        Vec2 down = envelope.worldDownInPlane();
        if (segments.isEmpty()) {
            clearSag();
            return base;
        }
        if (nextSagHeights.length < segments.size()) nextSagHeights = new double[segments.size()];
        for (int i = 0; i < segments.size(); i++) {
            BeltPath2D.Segment span = segments.get(i);
            nextSagHeights[i] = 0;
            if (!span.isStraight()) continue;

            Vec2 outward = base.outwardNormal(span.direction());
            double downAcross = outward.dot(down);
            double free = BeltPath2D.freeSagHeight(span.baseLength(), downAcross);
            if (free == 0) continue;

            // 重力朝向跨段外侧时，任一端支撑就令该段以绷直为目标。
            boolean startSupported = link.members().get(span.fromWheel()).isWheelSupported();
            boolean endSupported = link.members().get(span.toWheel()).isWheelSupported();
            boolean blocked = downAcross > 0 && (startSupported || endSupported);
            Vec2 direction = outward.mul(downAcross);
            double target = blocked ? 0 : base.limitSag(span, direction, free);
            double prior = previousHeight(segments, i);
            double filtered = Math.min(free, Math.fma(blend, target - prior, prior));
            // 收垂期间只在已加载的方块形状能确认支撑与余隙时保留残余垂度。
            if (blocked && filtered > 0) {
                double thickness = link.attr().thicknessMeters();
                Level level = link.vehicle().level;
                boolean confirmed = (startSupported && confirmsSupport(level, world, down,
                        base.inputCircles().get(span.fromWheel()), thickness))
                        || (endSupported && confirmsSupport(level, world, down,
                        base.inputCircles().get(span.toWheel()), thickness));
                if (!confirmed || !sweptSurfaceClear(level, world, span, outward, filtered, thickness)) filtered = 0;
            }
            nextSagHeights[i] = filtered;
        }
        // 滤波后的旧垂度可能超过当前轮盘余隙，由几何层再次限幅并回写数组。
        BeltPath2D path = base.withSag(down, nextSagHeights, sagBuffer);
        double[] swap = sagHeights;
        sagHeights = nextSagHeights;
        nextSagHeights = swap;
        previousSegments = segments;
        return path;
    }

    /** 按有向轮对、出现序号及相邻接触匹配上一 tick 的跨段，拓扑变化处从零起算。 */
    private double previousHeight(List<BeltPath2D.Segment> segments, int index) {
        BeltPath2D.Segment span = segments.get(index);
        int occurrence = 0, count = 0;
        for (int i = 0; i < segments.size(); i++) {
            if (sameContact(span, segments.get(i))) {
                if (i < index) occurrence++;
                count++;
            }
        }
        int previousIndex = -1, previousCount = 0;
        for (int i = 0; i < previousSegments.size(); i++) {
            if (sameContact(span, previousSegments.get(i))) {
                if (previousCount == occurrence) previousIndex = i;
                previousCount++;
            }
        }
        // 同轮对可在环上出现多次，只有次数与相邻接触吻合时才继承历史。
        if (previousCount != count || previousIndex < 0) return 0;
        for (int offset = -1; offset <= 1; offset += 2) {
            if (!sameContact(segments.get(Math.floorMod(index + offset, segments.size())),
                    previousSegments.get(Math.floorMod(previousIndex + offset, previousSegments.size())))) return 0;
        }
        return sagHeights[previousIndex];
    }

    /** 比较接触拓扑，允许轮姿与切点随 tick 变化。 */
    private static boolean sameContact(BeltPath2D.Segment a, BeltPath2D.Segment b) {
        return a.fromWheel() == b.fromWheel() && a.toWheel() == b.toWheel() && a.isStraight() == b.isStraight();
    }

    /** 在外轮廓朝下的轮缘附近确认是否有已加载的原版方块碰撞形状。 */
    private boolean confirmsSupport(Level level, Matrix4f world, Vec2 down, Circle2D wheel, double thickness) {
        double radius = (wheel.radius() + thickness) / down.length();
        world.transformPosition(0, (float) (wheel.x() + down.x() * radius),
                (float) (wheel.y() + down.y() * radius), start);
        AABB probe = new AABB(start.x - SUPPORT_PROBE, start.y - SUPPORT_PROBE, start.z - SUPPORT_PROBE,
                start.x + SUPPORT_PROBE, start.y + SUPPORT_PROBE, start.z + SUPPORT_PROBE);
        return chunksLoaded(level, probe) && level.getBlockCollisions(null, probe).iterator().hasNext();
    }

    /** 用包围盒保守检测外表面从基础直线到候选曲线的扫掠余隙。 */
    private boolean sweptSurfaceClear(Level level, Matrix4f world, BeltPath2D.Segment span, Vec2 outward,
                                      double height, double thickness) {
        world.transformPosition(0, (float) (span.start().x() + outward.x() * thickness),
                (float) (span.start().y() + outward.y() * thickness), start);
        world.transformPosition(0, (float) (span.end().x() + outward.x() * thickness),
                (float) (span.end().y() + outward.y() * thickness), end);
        world.transformDirection(0, (float) (outward.x() * height), (float) (outward.y() * height), displacement);
        // 两端外表面界定基础跨段，按下垂位移、程序化节宽和外法线转动外扩。
        double normalMotion = thickness * BeltPath2D.sagSlopeBound(span.baseLength(), height);
        double widthX = LINK_WIDTH * 0.5 * Math.abs(world.m00()) + normalMotion;
        double widthY = LINK_WIDTH * 0.5 * Math.abs(world.m01()) + normalMotion;
        double widthZ = LINK_WIDTH * 0.5 * Math.abs(world.m02()) + normalMotion;
        AABB swept = new AABB(
                Math.min(start.x, end.x) + Math.min(0, displacement.x) - widthX,
                Math.min(start.y, end.y) + Math.min(0, displacement.y) - widthY,
                Math.min(start.z, end.z) + Math.min(0, displacement.z) - widthZ,
                Math.max(start.x, end.x) + Math.max(0, displacement.x) + widthX,
                Math.max(start.y, end.y) + Math.max(0, displacement.y) + widthY,
                Math.max(start.z, end.z) + Math.max(0, displacement.z) + widthZ);
        return chunksLoaded(level, swept) && !level.getBlockCollisions(null, swept).iterator().hasNext();
    }

    /** 碰撞查询覆盖的区块须全部就绪，未知地形按余隙不足处理。 */
    private static boolean chunksLoaded(Level level, AABB box) {
        // 方块碰撞形状可越过方块边界，查询范围留一格。
        int minX = Mth.floor(box.minX - 1) >> 4, maxX = Mth.floor(box.maxX + 1) >> 4;
        int minZ = Mth.floor(box.minZ - 1) >> 4, maxZ = Mth.floor(box.maxZ + 1) >> 4;
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (!level.getChunkSource().hasChunk(x, z)) return false;
            }
        }
        return true;
    }
}
