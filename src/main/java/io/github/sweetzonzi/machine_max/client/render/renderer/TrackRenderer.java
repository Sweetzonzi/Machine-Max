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
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackLink;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.track.TrackSectors;
import io.github.sweetzonzi.machine_max.util.geometry.BeltPath2D;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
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
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 履带节渲染：主动轮包裹段锁定角节距，其余路径吸收包络长度变化。
 *
 * <p>包络与连续节序映射在客户端 tick 计算一次并缓存为链节采样；渲染帧只插值相邻 tick 的位置、朝向和长度。</p>
 *
 * <p><b>节数与节距</b>：N 取 {@link TrackLink#linkCount()}（服务端推导后持久化的权威值），
 * 节距取型号的 {@link TrackAttr#lengthPerLink()}。两者都来自载具 / 型号
 * 数据，不随本端某一帧的包络变化（载具刚放出时成员位姿可能还没就绪，据此推导会把 N 锁在退化包络上）。
 * {@link #tick()}（20tps）按实际轮位姿展开角度，仅为已登记渲染需求的履带求接触入口。
 * {@link TrackBeltPhase} 按实际主动轮位姿在客户端 tick 推进。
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
 * <p><b>挂载方式</b>：本类作为 {@link VisualEffectRenderer} 在每 tick 更新相位与可见履带布局，
 * {@link #getRenderStage()} 不返回阶段，因此不参与 {@code RenderLevelStageEvent} 调度。
 * 实际绘制入口是 {@link #renderTrack}，由 {@link VehicleWorldRenderer} 经 {@link SubPartRenderer}
 * 在主动轮处调用，使履带与零件模型共用世界视图及阴影视图：</p>
 * <ul>
 *   <li>渲染类型使用带 lightmap / overlay / normal 的实体类型，节的颜色随世界光照；</li>
 *   <li>阴影阶段复用同一帧的履带布局，仅提交实心链节。</li>
 * </ul>
 *
 * <p>线程：包络求解、支撑检测和垂度推进在客户端 tick 执行，渲染阶段只读取相邻 tick 的链节采样并插值。
 * 两者在客户端主线程串行运行，物理线程不访问。</p>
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
    private static Level frameLevel;

    /** 程序化节的贴图：原版 4×4 纯白纹理。铺设预览的实体节框共用。 */
    static final ResourceLocation LINK_TEXTURE =
            ResourceLocation.withDefaultNamespace("textures/misc/white.png");
    /** 程序化回退的单节统一基色。 */
    private static final int LINK_COLOR = 0xFF9A968C;
    /** 模型路径的顶点色：不额外着色，明暗交给实体管线的两向光照。 */
    private static final int MODEL_COLOR = 0xFFFFFFFF;

    /** 按安装拓扑保留相位；全量同步重建 TrackLink 时，断带和修复承接相同状态。 */
    private static final Map<TrackKey, TrackBeltState> STATES = new ConcurrentHashMap<>();
    /** 同一渲染帧之间可能连续补跑多个 tick，它们共用上一次绘制登记的需求。 */
    private static long renderFrame;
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

    /** 推进渲染帧号，换世界时清理旧世界的履带状态。 */
    @SubscribeEvent
    public static void onRenderFrame(RenderFrameEvent.Pre event) {
        renderFrame++;
        Level level = Minecraft.getInstance().level;
        if (level != frameLevel) {
            STATES.keySet().removeIf(key -> key.vehicle().level != level);
            frameLevel = level;
        }
    }

    /**
     * 客户端 tick 中按需求解可见履带，并发布链节布局。
     * 离屏履带继续积分主动轮相位，但不运行包络与地形支撑检测；所有履带轮休眠时复用已有布局。
     */
    @Override
    public void tick() {
        Level level = Minecraft.getInstance().level;
        if (level == null) {
            STATES.clear();
            return;
        }
        long now = level.getGameTime();
        for (var entry : STATES.entrySet()) {
            TrackKey key = entry.getKey();
            TrackBeltState state = entry.getValue();
            SubPart sprocket = key.sprocket();
            TrackLink link = sprocket.trackLink;
            if (link == null || link.isDisposed() || key.vehicle().level != level || !key.matches(link)) {
                STATES.remove(key, state);
                continue;
            }

            state.tick(link, sprocket, now, renderFrame);
        }
    }

    @Override
    public void physTick(@NotNull PhysicsLevel physicsLevel) {
    }

    /**
     * 绘制 {@code subPart} 所属的整条履带；{@code subPart} 不是该履带的主动轮时直接返回。
     *
     * <p>由世界主画面与阴影阶段调用，姿态栈已按本阶段的相机位置平移。</p>
     *
     * @param subPart     当前子零件；只有主动轮才会触发绘制，避免履带被每个成员轮各画一遍
     * @param poseStack   已把世界原点映射到相机相对原点的姿态栈
     * @param packedLight 主动轮处的打包光照坐标，整条履带共用
     * @param partialTick 帧间插值系数
     * @param mode        绘制路径：近处 {@code MODEL}，远处 {@code PROCEDURAL}
     * @param shadow      是否仅提交实心链节的投影
     */
    public static void renderTrack(@NotNull SubPart subPart, @NotNull PoseStack poseStack,
                                   @NotNull MultiBufferSource bufferSource,
                                   float partialTick, int packedLight,
                                   @NotNull TrackRenderMode mode, boolean shadow) {
        TrackLink link = subPart.trackLink;
        if (link == null || link.isDisposed() || !link.isSprocket(subPart)) return;

        // 主画面与阴影共享 tick 缓存；此处只插值已求解的链节采样，不构造包络或检测地形。
        TrackBeltState state = STATES.computeIfAbsent(new TrackKey(link), ignored -> new TrackBeltState());
        var frame = state.frame(link, partialTick, renderFrame);
        if (frame == null) return;

        LinkVisual visual = mode == TrackRenderMode.MODEL ? visualFor(link, subPart) : null;
        // 两端采样已去除主动轮自转。使用同一时刻的轮心和轮轴将其放回世界。
        Matrix4f pose = subPart.getWorldPositionMatrix(partialTick);
        pose.rotateX((float) -TrackBeltState.wheelAngle(link, pose, partialTick));
        renderBelt(poseStack, bufferSource, frame, pose, link, visual, packedLight, shadow);
    }

    /**
     * 在客户端 tick 末计算整条履带的剔除盒，同时覆盖所属主动轮。
     *
     * <p>履带节贴着轮面走，因此取全部成员轮在当 tick 的剔除盒并集，
     * 再按“履带厚度 + 一个节距 + 最大垂度”外扩。
     * 这个外扩量覆盖两处外伸——两轮之间不贴轮的直边段（切线段会离开两侧的轮盒），
     * 以及平直节端部探出弧面的部分。轮距远大于型号节距的布局仍可能让履带在屏幕边缘晚一帧出现。</p>
     *
     * <p>剔除盒只用于视锥判定，不参与绘制；判据取保守侧：偏大只是让刚出屏的载具多画一帧，
     * 偏小会让整条履带在包络超出剔除盒时整圈消失。缺少任一成员轮的有效剔除盒时不做剔除。</p>
     *
     * @param link 履带实例
     * @param members 成员表快照，含主动轮
     * @return 剔除用 AABB；包络不完整时返回 null
     */
    @Nullable
    static AABB buildCullingBounds(TrackLink link, List<SubPart> members) {
        if (members.isEmpty()) return null;
        double margin = link.attr().thicknessMeters() + link.attr().lengthPerLink() + BeltPath2D.MAX_SAG_HEIGHT;
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (SubPart member : members) {
            AABB box = member.getRenderBoundingBox();
            if (box == null) return null;
            minX = Math.min(minX, box.minX);
            minY = Math.min(minY, box.minY);
            minZ = Math.min(minZ, box.minZ);
            maxX = Math.max(maxX, box.maxX);
            maxY = Math.max(maxY, box.maxY);
            maxZ = Math.max(maxZ, box.maxZ);
        }
        return new AABB(minX - margin, minY - margin, minZ - margin,
                maxX + margin, maxY + margin, maxZ + margin);
    }

    /** 按插值后的链节采样提交绘制；阴影阶段省略装配和断口的线框。 */
    private static void renderBelt(PoseStack poseStack, MultiBufferSource bufferSource,
                                   TrackBeltLayout.InterpolatedFrame layout, Matrix4f sprocketWorld,
                                   TrackLink link, @Nullable LinkVisual visual, int packedLight, boolean shadow) {
        if (layout.count() <= 0) return;
        float wheelAxis = layout.wheelAxis();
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
            if (state == LinkState.HIDDEN || (shadow && state != LinkState.SOLID)) continue;
            boolean wire = state == LinkState.WIRE;
            float halfLength = layout.halfLength(i);
            double pointX = layout.pointX(i), pointY = layout.pointY(i);
            double tangentX = layout.tangentX(i), tangentY = layout.tangentY(i);
            double normalX = layout.normalX(i), normalY = layout.normalY(i);

            // 节局部基：程序化路径 +X = 切线 / +Y = 外法线 / +Z = 轮轴，模型路径
            // +X = 轮轴 / +Y = 内法线 / +Z = 切线；两条矩阵都是右手系。
            poseStack.pushPose();
            if (visual != null) {
                LinkSlot slot = visual.slots().get(i % visual.slots().size());
                poseStack.mulPose(new Matrix4f(sprocketWorld)
                        .mul(TrackLinkPose.model(tangentX, tangentY, normalX, normalY,
                                pointX, pointY, wheelAxis, thickness)));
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
                poseStack.mulPose(new Matrix4f(sprocketWorld)
                        .mul(TrackLinkPose.procedural(tangentX, tangentY, normalX, normalY,
                                pointX, pointY, wheelAxis, halfThickness)));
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
