package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.model.ModelInstance;
import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.model.origin.OModel;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import cn.solarmoon.spark_core.physics.level.PhysicsLevel;
import cn.solarmoon.spark_core.visual_effect.VisualEffectRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.fitting.FittingVisual;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackAttr;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackEnvelope2D;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackSectors;
import io.github.sweetzonzi.machine_max.util.geometry.BeltPath2D;
import io.github.sweetzonzi.machine_max.util.geometry.Circle2D;
import io.github.sweetzonzi.machine_max.util.geometry.Vec2;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 履带节渲染：主动轮包裹段锁定角节距，其余路径吸收包络长度变化。
 *
 * <p>几何全部是客户端本地计算：每个渲染帧用 {@code partialTick} 的轮位姿重建
 * {@link TrackEnvelope2D}；{@link TrackBeltLayout} 按连续节序映射位置。</p>
 *
 * <p><b>节数与节距</b>：N 取 {@link TrackLink#linkCount()}（服务端推导后持久化的权威值），
 * 节距取型号的 {@link TrackAttr#lengthPerLink()}。两者都来自载具 / 型号
 * 数据，不随本端某一帧的包络变化（载具刚放出时成员位姿可能还没就绪，据此推导会把 N 锁在退化包络上）。
 * {@link #tick()}（20tps）按实际轮位姿展开角度，仅为已登记渲染需求的履带求接触入口。
 * {@link TrackBeltPhase} 在渲染时对齐当帧位姿。
 * {@link TrackLink} 本身只在创建 / 解散 / 断带 / 修复 / 成员变化时同步。</p>
 *
 * <p><b>两条绘制路径</b>：</p>
 * <ul>
 *   <li>{@link TrackRenderMode#MODEL}：近处实体渲染。型号的 {@code visual.model} 解析成
 *       {@link OModel}，按型号的 {@code link_bones} 切成槽位后逐节取槽 {@code i % K} 绘制；
 *       {@code link_bones} 为空时整模型是一个槽位。模型或骨骼名不可用时回退程序化。</li>
 *   <li>{@link TrackRenderMode#PROCEDURAL}：远处渲染。始终画程序化扁长方体，不加载内容包模型。</li>
 * </ul>
 *
 * <p><b>挂载方式</b>：本类作为 {@link VisualEffectRenderer} 只承担每 tick 的相位积分，
 * {@link #getRenderStage()} 不返回阶段，因此不参与 {@code RenderLevelStageEvent} 调度。
 * 实际绘制入口是 {@link #renderTrack}，由 {@link MMVehicleEntityRenderer}（以及
 * {@link DistantVehicleRenderer}）在主动轮所属实体的 {@code render} 中调用，使履带与零件
 * 模型共用实体渲染管线：</p>
 * <ul>
 *   <li>渲染类型使用带 lightmap / overlay / normal 的实体类型，节的颜色随世界光照；</li>
 *   <li>Iris 的阴影 pass 由 {@code ShadowRenderer} 直接调用 {@code EntityRenderDispatcher}
 *       与各实体的渲染器，不触发 {@code RenderLevelStageEvent}；只有实体管线里的几何会被
 *       写进阴影贴图。</li>
 * </ul>
 *
 * <p>线程：客户端 tick 和各渲染阶段在客户端主线程串行运行。需求集合与相位由这两个阶段共用，
 * 物理线程不访问；垂度及帧缓存只在渲染阶段读写。</p>
 */
@EventBusSubscriber(modid = MachineMax.MOD_ID, value = Dist.CLIENT)
public class TrackRenderer extends VisualEffectRenderer {
    /** 绘制路径：近处用型号模型（按槽位取节），远处用程序化扁长方体。 */
    public enum TrackRenderMode {
        MODEL,
        PROCEDURAL
    }

    /** 程序化回退的单节宽度（米）；模型路径以模型横向尺寸为准。铺设预览共用同一几何。 */
    static final double LINK_WIDTH = 0.35;
    /** 节长占节距的比例，剩余部分作为节间小间隙。 */
    static final double LINK_LENGTH_RATIO = 0.92;
    /** 线框节的顶点色：偏亮的灰，与实体节的基色区分。 */
    private static final int WIRE_COLOR = 0xFFB8B4AA;

    /**
     * 一节链板的三档表现，与未装配部件的线框语言同构。
     *
     * <ul>
     *   <li>{@link #SOLID}：材料在位。非断口扇区即使有战损也画实体，战损只体现在装甲与 HUD。</li>
     *   <li>{@link #WIRE}：设计在位、材料没成形——未建造的整圈骨架，或已上料、正在补焊的断口。</li>
     *   <li>{@link #HIDDEN}：材料被打掉、还没补（断口扇区材料为 0）。</li>
     * </ul>
     */
    private enum LinkState { SOLID, WIRE, HIDDEN }
    private static final double TICK_SECONDS = 1.0 / 20.0;
    /** 垂度跟随支撑变化的一阶低通时间常数（秒）。 */
    private static final double SAG_SECONDS = 0.15;
    private static final double MAX_FRAME_SECONDS = 0.05;
    /** 轮面支撑探针在世界坐标各轴上的半径（米）。 */
    private static final double SUPPORT_PROBE = 0.08;
    private static Level frameLevel;
    private static long renderFrame;
    private static long previousFrameTime;
    private static double sagBlend;
    /** 程序化节的贴图：原版 4×4 纯白纹理。铺设预览的实体节框共用。 */
    static final ResourceLocation LINK_TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/misc/white.png");
    /** 程序化回退的单节统一基色。 */
    private static final int LINK_COLOR = 0xFF9A968C;
    /** 模型路径的顶点色：不额外着色，明暗交给实体管线的两向光照。 */
    private static final int MODEL_COLOR = 0xFFFFFFFF;

    /** 按安装拓扑保留相位；全量同步重建 TrackLink 时，断带和修复承接相同状态。 */
    private static final Map<TrackKey, State> STATES = new ConcurrentHashMap<>();
    /** 各渲染阶段登记的实例，由下一次客户端 tick 消费；不跨实例继承。 */
    private static final Set<TrackLink> RENDER_REQUESTS = new HashSet<>();
    /** 型号模型资源按型号 id 缓存，避免每帧新建 {@link ModelPose}、切槽与渲染类型。 */
    private static final Map<ResourceLocation, LinkVisual> VISUALS = new ConcurrentHashMap<>();
    /** 已经报过「模型不可用」的型号，避免每帧刷日志；持有时该型号一律走程序化路径。 */
    private static final Set<ResourceLocation> UNUSABLE_MODELS = ConcurrentHashMap.newKeySet();

    private record TrackKey(VehicleCore vehicle, SubPart sprocket, List<SubPart> members, ResourceLocation type) {
        TrackKey(TrackLink link) {
            this(link.vehicle(), link.sprocket(), link.members(), link.typeId());
        }

        boolean matches(TrackLink link) {
            return vehicle == link.vehicle() && sprocket == link.sprocket()
                    && members.equals(link.members()) && type.equals(link.typeId());
        }
    }

    /** 单条履带的相位快照，以及渲染阶段独占的路径、垂度历史和工作缓冲。 */
    private static final class State {
        /** 已发布的快照只读；每次推进或首次建立接触入口时替换。 */
        private TrackBeltPhase phase;
        private long sampleTick;
        private long cachedFrame = -1;
        private TrackEnvelope2D.Result frameEnvelope;
        private TrackBeltLayout frameLayout;
        /** 「主动轮无有效啮合段」已记录过，恢复后清零。 */
        private boolean warned;
        /** 凸包回退已记录过；同一安装拓扑只记一条。 */
        private boolean fallbackLogged;

        private final BeltPath2D.SagBuffer sagBuffer = new BeltPath2D.SagBuffer();
        private final Vector3f start = new Vector3f();
        private final Vector3f end = new Vector3f();
        private final Vector3f displacement = new Vector3f();
        /** 上一帧的语义段与实际绘制垂度，按相同段序保存。 */
        private List<BeltPath2D.Segment> previousSegments = List.of();
        private double[] sagHeights = {};
        private double[] nextSagHeights = {};

        /** 使垂度历史失效，保留可复用数组。 */
        private void clearSag() {
            previousSegments = List.of();
        }

        /**
         * 按当帧支撑和地形约束推进跨段垂度，将限幅后的结果写回渲染历史。
         *
         * @param link 提供与包络轮序一致的成员表及其同步支撑状态
         * @param envelope 当帧插值的基础包络和主动轮位姿
         * @param blend 本帧一阶低通的混合系数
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
            // 滤波后的旧垂度可能超过当帧轮盘余隙，由几何层再次限幅并回写数组。
            BeltPath2D path = base.withSag(down, nextSagHeights, sagBuffer);
            double[] swap = sagHeights;
            sagHeights = nextSagHeights;
            nextSagHeights = swap;
            previousSegments = segments;
            return path;
        }

        /** 按有向轮对、出现序号及相邻接触匹配上帧跨段，拓扑变化处从零起算。 */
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

        /** 比较接触拓扑，允许轮姿与切点随帧变化。 */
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

    /**
     * 一个型号的模型渲染资源。
     *
     * @param renderType 该型号贴图的实体渲染类型
     * @param pose       静态姿态（节模型没有动画）
     * @param slots      槽位表，按节序排列；第 i 节取 {@code slots.get(i % slots.size())}
     */
    private record LinkVisual(RenderType renderType, ModelPose pose, List<LinkSlot> slots) {
    }

    /**
     * 一个槽位：这一节的骨骼，以及它在模型里的参考点。
     *
     * @param bones     该槽位的骨骼，按模型定义顺序
     * @param refX      参考点（该节外表面中点）相对模型原点的位置，绘制前平移 {@code -ref}
     * @param refY      Y 分量
     * @param refZ      Z 分量
     */
    private record LinkSlot(List<OBone> bones, float refX, float refY, float refZ) {
    }

    /** 每个渲染帧只更新时间一次，供近景、远景和阴影共用同一份履带布局。 */
    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Pre event) {
        Minecraft minecraft = Minecraft.getInstance();
        Level level = minecraft.level;
        long now = System.nanoTime();
        renderFrame++;
        // 换世界时丢弃旧世界的履带历史，首帧从零时差起算。
        if (level != frameLevel) {
            STATES.keySet().removeIf(key -> key.vehicle().level != level);
            RENDER_REQUESTS.removeIf(link -> link.vehicle().level != level);
            frameLevel = level;
            previousFrameTime = now;
        }
        sagBlend = sagBlendFactor(minecraft.isPaused() ? 0 : (now - previousFrameTime) * 1e-9);
        previousFrameTime = now;
    }

    /** 计算本帧的一阶低通混合系数，长帧截断以限制一次收垂的幅度。 */
    static double sagBlendFactor(double seconds) {
        return -Math.expm1(-Math.clamp(seconds, 0, MAX_FRAME_SECONDS) / SAG_SECONDS);
    }

    /** 客户端 tick：按需重算接触入口；有渲染历史的履带离屏后仍采样主动轮。 */
    @Override
    public void tick() {
        Level level = Minecraft.getInstance().level;
        if (level == null) {
            RENDER_REQUESTS.clear();
            STATES.clear();
            return;
        }
        long now = level.getGameTime();
        for (var entry : STATES.entrySet()) {
            TrackKey key = entry.getKey();
            State state = entry.getValue();
            SubPart sprocket = key.sprocket();
            TrackLink link = sprocket.trackLink;
            if (link == null || link.isDisposed() || key.vehicle().level != level || !key.matches(link)) {
                STATES.remove(key, state);
                continue;
            }

            // 全量同步可以替换实例并保留相位；旧实例的需求不会让新实例额外求解。
            TrackEnvelope2D.Result envelope = RENDER_REQUESTS.remove(link) ? link.envelope(1f) : null;
            var contact = validTickContact(state, link, envelope);
            Matrix4f wheelPose = envelope == null ? sprocket.getWorldPositionMatrix(1f) : envelope.sprocketWorld();
            double wheel = wheelAngle(link, wheelPose, 1f);
            double elapsed = state.phase == null ? TICK_SECONDS : (now - state.sampleTick) * TICK_SECONDS;
            TrackBeltPhase next = state.phase == null ? new TrackBeltPhase() : new TrackBeltPhase(state.phase);
            // 未建造与断带冻结输送角，继续跟踪实际轮角和冻结状态。
            boolean frozen = !link.isBuilt() || link.isBroken();
            double predicted = frozen ? 0 : link.sprocketOmegaX() * elapsed;
            if (contact == null) {
                next.advanceWheel(wheel, predicted, frozen);
            } else {
                next.advance(wheel, contact.startAngle() + wheel, predicted, frozen);
            }
            state.sampleTick = now;
            state.phase = next;
        }
        // 丢弃未消费的旧实例需求；后续渲染会重新登记。
        RENDER_REQUESTS.clear();
    }

    /** 客户端 tick：只从有效布局提取主动轮接触入口，供相位插值使用。 */
    @Nullable
    private static BeltPath2D.ArcContact validTickContact(State state, TrackLink link,
                                                          @Nullable TrackEnvelope2D.Result envelope) {
        if (envelope == null) return null;
        noteFallback(state, link, envelope);
        var contact = envelope.path().wheelContact(0);
        if (contact != null && new TrackBeltLayout(envelope.path(), contact,
                link.linkCount(), link.attr().lengthPerLink(), 0).isValid()) {
            state.warned = false;
            return contact;
        }
        if (!state.warned) MachineMax.LOGGER.warn("履带主动轮无有效啮合段，暂缓绘制：{}", link.typeId());
        state.warned = true;
        return null;
    }

    @Override
    public void physTick(@NotNull PhysicsLevel physicsLevel) {
    }

    /**
     * 凸包回退每个安装拓扑只记一条：轮组重叠在悬挂压缩下是正常状态，逐帧记录会刷屏，
     * 而悬挂在阈值附近抖动时“进入 / 离开回退”也会反复触发。
     *
     * <p>回退原因由 {@link TrackEnvelope2D.Result#fallbackReason()} 给出。</p>
     */
    private static void noteFallback(State state, TrackLink link, TrackEnvelope2D.Result envelope) {
        if (!envelope.fallback() || state.fallbackLogged) return;
        state.fallbackLogged = true;
        MachineMax.LOGGER.warn("{}；履带 {} 的成员数={}（同一安装拓扑只记录一次）",
                envelope.fallbackReason(), link.typeId(), link.members().size());
    }

    /**
     * 绘制 {@code subPart} 所属的整条履带；{@code subPart} 不是该履带的主动轮时直接返回。
     *
     * <p>由实体渲染管线调用（{@link MMVehicleEntityRenderer} / {@link DistantVehicleRenderer}），
     * 因此 {@code poseStack} 的当前变换必须把世界原点映射到相机相对原点：
     * {@code MMVehicleEntityRenderer} 用 {@code translate(-entityPos)} 达到，远处渲染器用
     * {@code modelViewMatrix + translate(-camPos)} 达到。</p>
     *
     * @param subPart     实体对应的 SubPart；只有主动轮才会触发绘制，避免同一条履带被每个成员轮各画一遍
     * @param poseStack   已把世界原点映射到相机相对原点的姿态栈
     * @param packedLight 主动轮处的打包光照坐标，整条履带共用
     * @param partialTick 帧间插值系数
     * @param mode        绘制路径：近处 {@code MODEL}，远处 {@code PROCEDURAL}
     */
    public static void renderTrack(@NotNull SubPart subPart, @NotNull PoseStack poseStack,
                                   @NotNull MultiBufferSource bufferSource,
                                   float partialTick, int packedLight,
                                   @NotNull TrackRenderMode mode) {
        TrackLink link = subPart.trackLink;
        if (link == null || link.isDisposed() || !link.isSprocket(subPart)) return;

        // 帧布局还未就绪时也登记；近景、远景和阴影的请求按实例去重。
        RENDER_REQUESTS.add(link);
        State state = STATES.computeIfAbsent(new TrackKey(link), ignored -> new State());
        if (state.cachedFrame != renderFrame) prepareFrame(state, link, partialTick);
        if (state.frameLayout == null) return;

        LinkVisual visual = mode == TrackRenderMode.MODEL ? visualFor(link, subPart) : null;
        renderBelt(poseStack, bufferSource, state.frameEnvelope, state.frameLayout, link, visual, packedLight);
    }

    /** 按当前位姿与输送相位生成整帧布局，变形不可用时采用基础包络。 */
    private static void prepareFrame(State state, TrackLink link, float partialTick) {
        state.cachedFrame = renderFrame;
        state.frameLayout = null;
        TrackBeltPhase phase = state.phase;
        TrackEnvelope2D.Result envelope = link.envelope(partialTick);
        if (envelope == null) {
            state.clearSag();
            return;
        }
        BeltPath2D base = envelope.path();
        var contact = base.wheelContact(0);
        if (contact == null) {
            state.clearSag();
            return;
        }
        int count = link.linkCount();
        double pitch = link.attr().lengthPerLink();
        double wheel = wheelAngle(link, envelope.sprocketWorld(), partialTick);
        double entry = contact.startAngle() + wheel;
        boolean needsAnchor = phase == null || !phase.hasEntry();
        if (needsAnchor) phase = anchorFramePhase(link, phase, wheel, entry, partialTick);
        double label = phase.label(wheel, entry, partialTick,
                base.inputCircles().getFirst().radius() / pitch, Math.signum(contact.sweep()));
        // 断带时整条带的节相位改用服务端权威的 sector_phase（折算成节）：这样遍历索引就是材料节号，
        // 断口按节号画。客户端自己的积分相位在断带那一刻会跳一下，对称节模型看不出来
        if (link.isBroken() && link.sectors().isBuilt()) {
            double mid = pathMidArc(base, contact);
            if (!Double.isNaN(mid)) {
                double start = base.distanceAt(contact.contactPoints().getFirst());
                double linksPerSector = (double) count / link.sectors().size();
                label = (start - mid) / pitch - link.sectorPhase() * linksPerSector;
            }
        }
        // 相位从基础路径的主动轮切点求出，变形只更新路径累计距离与非啮合节距。
        BeltPath2D path = state.saggedPath(link, envelope, sagBlend);
        TrackBeltLayout layout = new TrackBeltLayout(path, contact, count, pitch, label);
        if (!layout.isValid() && path != base) {
            state.clearSag();
            layout = new TrackBeltLayout(base, contact, count, pitch, label);
        }
        if (layout.isValid()) {
            if (needsAnchor) {
                if (state.phase == null) state.sampleTick = link.vehicle().level.getGameTime();
                state.phase = phase;
            }
            state.frameEnvelope = envelope;
            state.frameLayout = layout;
        }
    }

    /** 渲染阶段：首次入镜直接用当帧接触定位节序，轮角的两端仍对齐当前 tick。 */
    private static TrackBeltPhase anchorFramePhase(TrackLink link, @Nullable TrackBeltPhase previous,
                                                   double wheel, double entry, float partialTick) {
        TrackBeltPhase phase = previous == null ? new TrackBeltPhase() : new TrackBeltPhase(previous);
        if (previous == null) {
            boolean frozen = !link.isBuilt() || link.isBroken();
            SubPart sprocket = link.sprocket();
            phase.advanceWheel(wheelAngle(link, sprocket.getWorldPositionMatrix(0f), 0f), 0, frozen);
            phase.advanceWheel(wheelAngle(link, sprocket.getWorldPositionMatrix(1f), 1f),
                    frozen ? 0 : link.sprocketOmegaX() * TICK_SECONDS, frozen);
        }
        phase.anchorEntry(wheel, entry, partialTick);
        return phase;
    }

    private static double wheelAngle(TrackLink link, Matrix4f wheelPose, float partialTick) {
        Matrix4f relative = link.sprocketReferencePose(partialTick).invert().mul(wheelPose);
        return Math.atan2(relative.m12(), relative.m11());
    }

    /**
     * 计算实体剔除使用的世界 AABB。
     *
     * <p>非履带主动轮直接返回实体自身的完整刚体盒。履带主动轮额外并入整条履带的范围：
     * 履带节贴着轮面走，因此取全部成员轮刚体 AABB 的并集，再按“履带厚度 + 一个节距 + 最大垂度”外扩。
     * 这个外扩量覆盖两处外伸——两轮之间不贴轮的直边段（切线段会离开两侧的轮盒），
     * 以及平直节端部探出弧面的部分。轮距远大于型号节距的布局仍可能让履带在屏幕边缘晚一帧出现。</p>
     *
     * <p>剔除盒只用于视锥判定，不参与绘制；判据取保守侧：偏大只是让刚出屏的载具多画一帧，
     * 偏小会让整条履带在包络超出剔除盒时整圈消失。成员轮尚未生成实体、取不到 AABB 时跳过该轮。</p>
     *
     * <p>轮位姿每帧变化，这里不保留跨帧缓存，也不解析型号模型。</p>
     *
     * @param subPart 实体对应的子零件，可为 null
     * @param ownBox  实体自身的完整刚体 AABB
     * @return 剔除用 AABB；非主动轮或取不到任何成员轮时原样返回 {@code ownBox}
     */
    public static AABB cullingAabb(@Nullable SubPart subPart, AABB ownBox) {
        if (subPart == null || ownBox == null) return ownBox;
        TrackLink link = subPart.trackLink;
        if (link == null || link.isDisposed() || !link.isSprocket(subPart)) return ownBox;

        double margin = link.attr().thicknessMeters() + link.attr().lengthPerLink() + BeltPath2D.MAX_SAG_HEIGHT;
        double minX = ownBox.minX;
        double minY = ownBox.minY;
        double minZ = ownBox.minZ;
        double maxX = ownBox.maxX;
        double maxY = ownBox.maxY;
        double maxZ = ownBox.maxZ;
        // 逐轮取盒时直接带外扩量比较，避开每帧为每个成员轮各建一个 inflate 后的 AABB
        for (SubPart member : link.members()) {
            if (member == null) continue;
            AABB box = member.getPhysicsBoundingBox();
            if (box == null) continue;
            minX = Math.min(minX, box.minX - margin);
            minY = Math.min(minY, box.minY - margin);
            minZ = Math.min(minZ, box.minZ - margin);
            maxX = Math.max(maxX, box.maxX + margin);
            maxY = Math.max(maxY, box.maxY + margin);
            maxZ = Math.max(maxZ, box.maxZ + margin);
        }
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static void renderBelt(PoseStack poseStack, MultiBufferSource bufferSource,
                                   TrackEnvelope2D.Result envelope, TrackBeltLayout layout,
                                   TrackLink link, @Nullable LinkVisual visual, int packedLight) {
        double length = envelope.path().length();
        if (!(length > 1e-6)) return;
        float wheelAxis = (float) -Math.signum(envelope.path().signedArea());
        float thickness = link.attr().thicknessMeters();
        float halfThickness = thickness * 0.5f;
        float halfWidth = (float) (LINK_WIDTH * 0.5);

        // 程序化节使用同一个不透明实体缓冲，保留实体光照与阴影，每条履带取一次。
        VertexConsumer proceduralConsumer = visual == null
                ? bufferSource.getBuffer(RenderType.entitySolid(LINK_TEXTURE)) : null;
        // 扇区状态与节数在整条带的绘制期间是同一版快照，取一次就够
        TrackSectors sectors = link.sectors();
        int links = link.linkCount();
        int tornLinks = sectors.isBuilt() ? TrackSectors.tornLinks(links, sectors.size()) : 0;
        for (int i = 0; i < layout.count(); i++) {
            LinkState state = linkState(sectors, links, tornLinks, i);
            if (state == LinkState.HIDDEN) continue;
            boolean wire = state == LinkState.WIRE;
            BeltPath2D.Sample sample = layout.sample(i);
            float halfLength = (float) (layout.spacing(sample) * LINK_LENGTH_RATIO * 0.5);
            Vec2 point = sample.point();
            Vec2 tangent = sample.tangent();
            Vec2 normal = sample.normal();

            // 节局部基：程序化路径 +X = 切线 / +Y = 外法线 / +Z = 轮轴，模型路径
            // +X = 轮轴 / +Y = 内法线 / +Z = 切线；两条矩阵都是右手系。
            poseStack.pushPose();
            if (visual != null) {
                LinkSlot slot = visual.slots().get(i % visual.slots().size());
                poseStack.mulPose(new Matrix4f(envelope.sprocketWorld())
                        .mul(TrackLinkPose.model(tangent, normal, point, wheelAxis, thickness)));
                // 槽位骨骼的 pivot 不用对齐到采样点，平移量把该节自己的参考点送到采样点
                poseStack.translate(-slot.refX(), -slot.refY(), -slot.refZ());
                if (wire) {
                    // 骨骼没有立方体（纯网格）时这套描边画不出东西，退回程序化长方体的线框
                    if (!hasCubes(slot.bones())) {
                        renderLinkOutline(poseStack, bufferSource, halfLength, halfThickness, halfWidth);
                    } else {
                        SubPartRenderer.renderBonesAsLines(slot.bones(), visual.pose(), 1f,
                                poseStack, bufferSource, packedLight, WIRE_COLOR);
                    }
                } else {
                    renderSlot(poseStack, bufferSource, visual, slot, packedLight);
                }
            } else {
                poseStack.mulPose(new Matrix4f(envelope.sprocketWorld())
                        .mul(TrackLinkPose.procedural(tangent, normal, point, wheelAxis, halfThickness)));
                if (wire) {
                    renderLinkOutline(poseStack, bufferSource, halfLength, halfThickness, halfWidth);
                } else {
                    renderProceduralLink(poseStack, proceduralConsumer, halfLength, halfThickness,
                            halfWidth, packedLight, LINK_COLOR);
                }
            }
            poseStack.popPose();
        }
    }

    /**
     * 一节链板该画成哪一档。
     *
     * <p>未建造（材料扇区为空）时整圈都是线框骨架。断口的节号按材料扇区算：
     * 扇区 {@code j} 的断口占它起点起的 {@code R} 节，按节号数而不是按弧长窗口，
     * 这样非啮合段节距被拉开时缺口仍恰好 {@code R} 节、相邻扇区的缺口也自动连成一段。</p>
     *
     * @param sectors   整条带的材料扇区（同一版快照）
     * @param links     节数 N
     * @param tornLinks 每个断口缺的节数 R
     * @param index     遍历索引；断带时它等于材料节号（相位换成服务端权威值）
     */
    private static LinkState linkState(TrackSectors sectors, int links, int tornLinks, int index) {
        if (!sectors.isBuilt()) return LinkState.WIRE;
        int sectorCount = sectors.size();
        if (links <= 0 || sectorCount <= 0) return LinkState.SOLID;
        for (int j = 0; j < sectorCount; j++) {
            if (!sectors.isTorn(j)) continue;
            int start = (int) Math.ceil((double) j * links / sectorCount);
            if (Math.floorMod(index - start, links) < tornLinks) {
                return sectors.fill(j) <= 0f ? LinkState.HIDDEN : LinkState.WIRE;
            }
        }
        return LinkState.SOLID;
    }

    private static boolean hasCubes(List<OBone> bones) {
        for (OBone bone : bones) {
            if (!bone.getCubes().isEmpty()) return true;
        }
        return false;
    }

    /** 主动轮接触弧中点的路径弧长；包络里没有有效接触时返回 NaN。 */
    private static double pathMidArc(BeltPath2D path, BeltPath2D.ArcContact contact) {
        List<Vec2> points = contact.contactPoints();
        if (points.isEmpty()) return Double.NaN;
        return path.distanceAt(points.get(points.size() / 2));
    }

    /**
     * 程序化节的线框描边：十二棱，用 {@link RenderType#lines()} 画。
     *
     * <p>与未装配部件的线框同一种表现，用于未建造的整圈骨架与补焊中的缺口。</p>
     */
    static void renderLinkOutline(PoseStack poseStack, MultiBufferSource bufferSource,
                                  float halfLength, float halfThickness, float halfWidth) {
        VertexConsumer lines = bufferSource.getBuffer(RenderType.lines());
        PoseStack.Pose pose = poseStack.last();
        float x0 = -halfLength, x1 = halfLength;
        float y0 = -halfThickness, y1 = halfThickness;
        float z0 = -halfWidth, z1 = halfWidth;
        // 底 / 顶两圈
        edge(lines, pose, WIRE_COLOR, x0, y0, z0, x1, y0, z0);
        edge(lines, pose, WIRE_COLOR, x1, y0, z0, x1, y0, z1);
        edge(lines, pose, WIRE_COLOR, x1, y0, z1, x0, y0, z1);
        edge(lines, pose, WIRE_COLOR, x0, y0, z1, x0, y0, z0);
        edge(lines, pose, WIRE_COLOR, x0, y1, z0, x1, y1, z0);
        edge(lines, pose, WIRE_COLOR, x1, y1, z0, x1, y1, z1);
        edge(lines, pose, WIRE_COLOR, x1, y1, z1, x0, y1, z1);
        edge(lines, pose, WIRE_COLOR, x0, y1, z1, x0, y1, z0);
        // 四条竖棱
        edge(lines, pose, WIRE_COLOR, x0, y0, z0, x0, y1, z0);
        edge(lines, pose, WIRE_COLOR, x1, y0, z0, x1, y1, z0);
        edge(lines, pose, WIRE_COLOR, x1, y0, z1, x1, y1, z1);
        edge(lines, pose, WIRE_COLOR, x0, y0, z1, x0, y1, z1);
    }

    private static void edge(VertexConsumer consumer, PoseStack.Pose pose, int color,
                             float x0, float y0, float z0, float x1, float y1, float z1) {
        float nx = x1 - x0, ny = y1 - y0, nz = z1 - z0;
        float scale = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz));
        consumer.addVertex(pose, x0, y0, z0)
                .setColor(color)
                .setNormal(pose, nx * scale, ny * scale, nz * scale);
        consumer.addVertex(pose, x1, y1, z1)
                .setColor(color)
                .setNormal(pose, nx * scale, ny * scale, nz * scale);
    }

    /**
     * 取型号的模型渲染资源；模型不可用（缺失、{@code link_bones} 与模型不符）时返回
     * {@code null}，调用方回退程序化。不可用的型号按 id 记住，不再重试。
     */
    @Nullable
    private static LinkVisual visualFor(TrackLink link, SubPart sprocket) {
        FittingVisual visual = link.type().visual();
        ResourceLocation key = link.typeId();
        LinkVisual cached = VISUALS.get(key);
        if (cached != null) return cached;
        if (UNUSABLE_MODELS.contains(key)) return null;

        ModelIndex index = new ModelIndex("fitting", visual.model());
        OModel model = OModel.getOrEmpty(index);
        if (model.getBones().isEmpty()) {
            markUnusable(key, "履带型号 {} 的模型 {} 不存在或为空，改用程序化履带", key, visual.model());
            return null;
        }
        ModelInstance instance = new ModelInstance(sprocket.part, index);
        ModelPose pose = instance.getPose();
        List<LinkSlot> slots = buildSlots(link, model, pose);
        if (slots == null) return null;
        LinkVisual created = new LinkVisual(RenderType.entityCutout(visual.texture()), pose, slots);
        VISUALS.put(key, created);
        return created;
    }

    /**
     * 按型号的 {@code link_bones} 切槽：每个名字一个槽位，参考点取该骨骼 pivot 在模型里的位置
     * （经父链静态变换）。列表为空时整个模型的全部骨骼是一个槽位，参考点取模型原点。
     *
     * @return 型号的 {@code link_bones} 与模型不符时返回 {@code null}（已告警一次）
     */
    @Nullable
    private static List<LinkSlot> buildSlots(TrackLink link, OModel model, ModelPose pose) {
        List<String> names = link.type().linkBones();
        if (names.isEmpty()) {
            // 空列表不读 pivot：整模型的骨骼一起画，参考点就是模型原点
            return List.of(new LinkSlot(List.copyOf(model.getBones().values()), 0f, 0f, 0f));
        }
        List<LinkSlot> slots = new ArrayList<>(names.size());
        for (String name : names) {
            OBone bone = model.getBone(name);
            if (bone == null) {
                markUnusable(link.typeId(), "履带型号 {} 的 link_bones 里 {} 不在模型 {} 的骨骼表中，改用程序化履带",
                        link.typeId(), name, link.type().visual().model());
                return null;
            }
            if (bone.getCubes().isEmpty() && bone.getMesh() == null) {
                markUnusable(link.typeId(), "履带型号 {} 的 link_bones 里 {} 没有几何，改用程序化履带",
                        link.typeId(), name);
                return null;
            }
            Vector3f reference = pose.getBonePose(name).getSpaceBonePivot(Vec3.ZERO, 1f);
            slots.add(new LinkSlot(List.of(bone), reference.x, reference.y, reference.z));
        }
        return List.copyOf(slots);
    }

    /** 型号模型不可用：记一次日志并按 id 记住，后续帧直接回退程序化。 */
    private static void markUnusable(ResourceLocation key, String message, Object... args) {
        if (UNUSABLE_MODELS.add(key)) {
            MachineMax.LOGGER.warn(message, args);
        }
    }

    /**
     * 丢掉按型号缓存的模型外观。
     *
     * <p>服务端下发内容包重载时 Spark-Core 会清空并重建 {@code OModel.ORIGINS} 与型号表，
     * 缓存里的 {@link ModelPose} 与骨骼对象随之失效：继续用会画旧几何、并把旧骨骼挂在新 pivot 上。
     * 由客户端入口在内容包加载完成时调用。</p>
     */
    public static void invalidateModels() {
        VISUALS.clear();
        UNUSABLE_MODELS.clear();
    }

    /** 绘制一个槽位的骨骼；明暗交给实体管线的两向光照。 */
    private static void renderSlot(PoseStack poseStack, MultiBufferSource bufferSource,
                                   LinkVisual visual, LinkSlot slot, int packedLight) {
        VertexConsumer consumer = bufferSource.getBuffer(visual.renderType());
        for (OBone bone : slot.bones()) {
            ModelRenderHelperKt.render(bone, visual.pose(), poseStack, consumer,
                    packedLight, OverlayTexture.NO_OVERLAY, MODEL_COLOR, 1f, false);
        }
    }

    /**
     * 画一节扁长方体。每个面按外法线顺序给出逆时针顶点，正面剔除下从外面可见；
     * 明暗由实体着色器（两向光照 + 光照图）计算。
     *
     * <p>顶点色与渲染类型由调用方给定：实体履带用 {@link #LINK_COLOR} + {@link RenderType#entitySolid}，
     * 铺设预览用半透明实体类型 + 放置预览的绿 / 红，两者共用同一份节几何。</p>
     */
    static void renderProceduralLink(PoseStack poseStack, VertexConsumer consumer,
                                     float halfLength, float halfThickness, float halfWidth,
                                     int packedLight, int color) {
        PoseStack.Pose pose = poseStack.last();

        float x0 = -halfLength;
        float x1 = halfLength;
        float y0 = -halfThickness;
        float y1 = halfThickness;
        float z0 = -halfWidth;
        float z1 = halfWidth;

        // +Y / -Y
        quad(consumer, pose, packedLight, color, 0, 1, 0,
                x0, y1, z1, x1, y1, z1, x1, y1, z0, x0, y1, z0);
        quad(consumer, pose, packedLight, color, 0, -1, 0,
                x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1);
        // +Z / -Z
        quad(consumer, pose, packedLight, color, 0, 0, 1,
                x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1);
        quad(consumer, pose, packedLight, color, 0, 0, -1,
                x1, y0, z0, x0, y0, z0, x0, y1, z0, x1, y1, z0);
        // +X / -X
        quad(consumer, pose, packedLight, color, 1, 0, 0,
                x1, y0, z1, x1, y0, z0, x1, y1, z0, x1, y1, z1);
        quad(consumer, pose, packedLight, color, -1, 0, 0,
                x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0);
    }

    private static void quad(VertexConsumer consumer, PoseStack.Pose pose, int packedLight, int color,
                             float nx, float ny, float nz,
                             float x0, float y0, float z0,
                             float x1, float y1, float z1,
                             float x2, float y2, float z2,
                             float x3, float y3, float z3) {
        vertex(consumer, pose, packedLight, color, nx, ny, nz, x0, y0, z0);
        vertex(consumer, pose, packedLight, color, nx, ny, nz, x1, y1, z1);
        vertex(consumer, pose, packedLight, color, nx, ny, nz, x2, y2, z2);
        vertex(consumer, pose, packedLight, color, nx, ny, nz, x3, y3, z3);
    }

    private static void vertex(VertexConsumer consumer, PoseStack.Pose pose, int packedLight, int color,
                               float nx, float ny, float nz,
                               float x, float y, float z) {
        consumer.addVertex(pose, x, y, z)
                .setColor(color)
                .setUv(0f, 0f)
                .setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(packedLight)
                .setNormal(pose, nx, ny, nz);
    }

}
