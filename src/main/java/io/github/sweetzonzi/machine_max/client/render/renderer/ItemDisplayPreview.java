package io.github.sweetzonzi.machine_max.client.render.renderer;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.github.sweetzonzi.machine_max.client.render.gui.hud.WeaponSelectorOverlay;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.InteractBox;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.AbstractSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.ItemDisplaySubsystem;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.SeatSubsystem;
import io.github.sweetzonzi.machine_max.common.registry.MMAttachments;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.NeoForgeRenderTypes;
import net.neoforged.neoforge.client.model.pipeline.VertexConsumerWrapper;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * 物品展示空槽位的客户端半透明放置预览与发光光照辅助。
 *
 * <p>目标选择与 {@link InteractBox#interact} 和 {@link ItemDisplaySubsystem#onInteract}
 * 保持同一口径：仅在本地玩家手持物品、瞄准交互区且首个可交互目标为空展示位并处于交互距离内时
 * 给出预览目标。全部待绘状态与缓冲代理均在渲染线程单实例复用，避免热路径逐帧分配与拷贝物品栈。</p>
 */
final class ItemDisplayPreview {
    /** 空槽位放置预览的不透明度倍率。 */
    static final float PREVIEW_ALPHA = 0.4f;

    /** 渲染线程复用的预览世界变换与待绘槽位状态；每帧最多只有一个预览目标。 */
    private static final Matrix4f PENDING_TRANSFORM = new Matrix4f();
    private static final TranslucentBufferSource REUSABLE_BUFFER =
            new TranslucentBufferSource(PREVIEW_ALPHA, ItemDisplayPreview::toTranslucent);
    @Nullable
    private static SubPart pendingSubPart;
    private static float pendingScale;
    private static int pendingLight;

    private ItemDisplayPreview() {}

    /**
     * 计算展示物品与放置预览实际使用的打包光照值。
     *
     * @param glowing 安装属性是否开启自发光
     * @param hostLight 宿主子零件采样的环境打包光照值
     * @return 开启自发光时返回满亮度，否则沿用宿主光照
     */
    static int effectiveLight(boolean glowing, int hostLight) {
        return glowing ? LightTexture.FULL_BRIGHT : hostLight;
    }

    /**
     * 客户端渲染线程在每帧载具绘制前解析本地玩家当前瞄准的空展示位。
     *
     * @param client 当前客户端实例
     * @return 满足全部交互条件时返回目标展示位，否则返回 {@code null}
     */
    @Nullable
    static ItemDisplaySubsystem resolve(Minecraft client) {
        LocalPlayer player = client.player;
        if (player == null || client.level == null || client.screen != null
                || client.getOverlay() != null || WeaponSelectorOverlay.isOpen()) {
            return null;
        }
        if (!player.isAlive() || player.isSpectator() || !SeatSubsystem.canUseItems(player)) {
            return null;
        }
        if (player.getMainHandItem().isEmpty() || !player.hasData(MMAttachments.getENTITY_EYESIGHT().get())) {
            return null;
        }
        InteractBox box = player.getData(MMAttachments.getENTITY_EYESIGHT().get()).getPreferredInteractBox();
        if (box == null) {
            return null;
        }
        ItemDisplaySubsystem display = selectTarget(box.getInteractTargets());
        return display != null && display.canPreviewPlacement(player) ? display : null;
    }

    /**
     * 客户端渲染线程登记本帧待绘制的空展示位，复写静态暂存槽而不分配闭包或矩阵对象。
     *
     * @param subPart 持有展示位的子零件
     * @param modelToWorld 本帧该子零件的模型到世界矩阵
     * @param locatorMatrix 展示定位器在模型空间内的变换矩阵
     * @param scale 物品展示倍率
     * @param light 生效后的打包光照值
     */
    static void queue(SubPart subPart, Matrix4f modelToWorld, Matrix4f locatorMatrix, float scale, int light) {
        PENDING_TRANSFORM.set(modelToWorld).mul(locatorMatrix);
        pendingSubPart = subPart;
        pendingScale = scale;
        pendingLight = light;
    }

    /**
     * 客户端渲染线程清空本帧待绘预览引用，防止跨帧持有子零件对象。
     */
    static void clearPending() {
        pendingSubPart = null;
    }

    /**
     * 客户端渲染线程在全部不透明车身与发光层提交后绘制待绘的半透明预览。
     * 直接读取玩家主手 {@link ItemStack} 只读渲染，不复制物品栈组件。
     *
     * @param poseStack 已应用相机平移的世界姿态栈
     * @param bufferSource 主画面的缓冲源
     */
    static void renderPending(PoseStack poseStack, MultiBufferSource bufferSource) {
        SubPart subPart = pendingSubPart;
        if (subPart == null) return;
        pendingSubPart = null;

        Minecraft client = Minecraft.getInstance();
        LocalPlayer player = client.player;
        if (player == null) return;
        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) return;

        poseStack.pushPose();
        REUSABLE_BUFFER.begin(bufferSource);
        try {
            poseStack.mulPose(PENDING_TRANSFORM);
            poseStack.scale(pendingScale, pendingScale, pendingScale);
            client.getItemRenderer().renderStatic(held, ItemDisplayContext.FIXED, pendingLight,
                    OverlayTexture.NO_OVERLAY, poseStack, REUSABLE_BUFFER, subPart.getLevel(), subPart.getId());
        } finally {
            REUSABLE_BUFFER.end();
            poseStack.popPose();
        }
    }

    /**
     * 按交互区解析顺序挑出首个可交互目标；只有它是空物品展示位时才返回预览目标。
     *
     * @param targets 交互区展平后的子系统目标列表
     * @return 应显示放置预览的空展示位，不满足时返回 {@code null}
     */
    @Nullable
    static ItemDisplaySubsystem selectTarget(Iterable<? extends AbstractSubsystem> targets) {
        AbstractSubsystem selected = selectFirstInteractable(
                targets,
                AbstractSubsystem::isInteractable,
                target -> target instanceof ItemDisplaySubsystem display && display.getDisplayedItem().isEmpty()
        );
        return selected instanceof ItemDisplaySubsystem display ? display : null;
    }

    /**
     * 跳过当前不可交互的候选项，只检查第一个可交互目标是否符合条件。
     *
     * @param targets 声明顺序的候选目标序列
     * @param interactable 判断目标当前是否可交互
     * @param eligible 判断首个可交互目标是否应显示预览
     * @param <T> 候选目标类型
     * @return 首个可交互且符合条件的目标，否则返回 {@code null}
     */
    @Nullable
    static <T> T selectFirstInteractable(Iterable<? extends T> targets,
                                         Predicate<? super T> interactable,
                                         Predicate<? super T> eligible) {
        for (T target : targets) {
            if (!interactable.test(target)) continue;
            return eligible.test(target) ? target : null;
        }
        return null;
    }

    /**
     * 为本模组的自定义模型物品按缓冲源类型选择镂空或原版半透明图层。
     *
     * @param buffer 当前物品绘制传入的缓冲源
     * @param texture 物品模型贴图
     * @return 处于半透明预览时返回 {@link RenderType#entityTranslucentCull}，否则返回 {@link RenderType#entityCutout}
     */
    static RenderType entityRenderType(MultiBufferSource buffer, ResourceLocation texture) {
        return buffer instanceof TranslucentBufferSource
                ? RenderType.entityTranslucentCull(texture)
                : RenderType.entityCutout(texture);
    }

    /**
     * 按指定不透明度倍率与图层映射规则构造独立的半透明缓冲源代理，供单元测试使用。
     *
     * @param delegate 底层缓冲源
     * @param alphaScale 顶点 alpha 缩放倍率，范围为 0 到 1
     * @param remapper 将不透明或镂空图层映射为半透明图层的函数
     * @return 已绑定底层缓冲源的半透明代理
     */
    static MultiBufferSource translucentBuffer(MultiBufferSource delegate, float alphaScale,
                                               UnaryOperator<RenderType> remapper) {
        var proxy = new TranslucentBufferSource(alphaScale, remapper);
        proxy.begin(delegate);
        return proxy;
    }

    /**
     * 将不透明或镂空物品渲染图层映射为半透明图层：已知原版/NeoForge 图层直接切到对应的原版半透明图层，
     * 其余第三方模组的不透明实体图层通过公开构造补开 {@link RenderStateShard#TRANSLUCENT_TRANSPARENCY}。
     *
     * @param type 物品渲染器请求的原始图层
     * @return 支持顶点透明度混合的对应图层
     */
    static RenderType toTranslucent(RenderType type) {
        if (type == RenderType.solid() || type == RenderType.cutout() || type == RenderType.cutoutMipped()) {
            return RenderType.translucent();
        }
        if (type == Sheets.solidBlockSheet() || type == Sheets.cutoutBlockSheet()) {
            return Sheets.translucentCullBlockSheet();
        }
        if (type == NeoForgeRenderTypes.ITEM_LAYERED_SOLID.get()
                || type == NeoForgeRenderTypes.ITEM_LAYERED_CUTOUT.get()
                || type == NeoForgeRenderTypes.ITEM_LAYERED_CUTOUT_MIPPED.get()) {
            return NeoForgeRenderTypes.ITEM_LAYERED_TRANSLUCENT.get();
        }
        if (type == Sheets.chestSheet()) return RenderType.entityTranslucentCull(Sheets.CHEST_SHEET);
        if (type == Sheets.bedSheet()) return RenderType.entityTranslucentCull(Sheets.BED_SHEET);
        if (type == Sheets.shulkerBoxSheet()) return RenderType.entityTranslucent(Sheets.SHULKER_SHEET);
        if (type == Sheets.signSheet()) return RenderType.entityTranslucent(Sheets.SIGN_SHEET);
        if (type == Sheets.bannerSheet()) return RenderType.entityTranslucentCull(Sheets.BANNER_SHEET);
        if (type == Sheets.shieldSheet()) return RenderType.entityTranslucentCull(Sheets.SHIELD_SHEET);
        if (type.format() != DefaultVertexFormat.NEW_ENTITY
                || type.mode() != VertexFormat.Mode.QUADS
                || type.sortOnUpload()
                || !shouldWrapAsTranslucent(type.name)) {
            return type;
        }
        return new TranslucentRenderType(type);
    }

    /**
     * 判断非排序的实体四边形图层是否适合通过补开半透明混合来实现预览。
     * 排除自发光、附魔光效、轮廓与投影等自带混合状态的专用图层。
     *
     * @param name {@link RenderStateShard#name} 图层名称
     * @return 需要补开半透明混合时为真
     */
    static boolean shouldWrapAsTranslucent(@Nullable String name) {
        if (name == null || name.isEmpty()) return false;
        return switch (name) {
            case "eyes", "breeze_eyes", "breeze_wind", "energy_swirl", "beacon_beam",
                    "entity_decal", "entity_shadow", "crumbling", "dragon_explosion_alpha",
                    "leash", "water_mask", "outline", "glint", "glint_translucent",
                    "entity_glint", "entity_glint_direct", "armor_entity_glint" -> false;
            default -> !name.contains("translucent") && !name.contains("glint");
        };
    }

    /**
     * 按倍率缩放单字节不透明度并夹紧到有效区间。
     *
     * @param alpha 原始顶点不透明度，范围为 0 到 255
     * @param alphaScale 不透明度倍率
     * @return 夹紧在 0 到 255 之间的缩放后不透明度
     */
    static int scaleAlpha(int alpha, float alphaScale) {
        return Math.clamp(Math.round(alpha * alphaScale), 0, 255);
    }

    /**
     * 渲染线程复用的半透明缓冲源代理。单次预览内按身份复用自定义图层包装与相邻顶点消费者包装，
     * 避免多骨骼模型逐骨拆批与重复分配。
     */
    static final class TranslucentBufferSource implements MultiBufferSource {
        private final float alphaScale;
        private final UnaryOperator<RenderType> remapper;
        private final Map<RenderType, RenderType> mappedTypes = new IdentityHashMap<>(4);
        @Nullable
        private MultiBufferSource delegate;
        @Nullable
        private VertexConsumer lastDelegateConsumer;
        @Nullable
        private TranslucentVertexConsumer lastWrappedConsumer;

        private TranslucentBufferSource(float alphaScale, UnaryOperator<RenderType> remapper) {
            this.alphaScale = alphaScale;
            this.remapper = remapper;
        }

        void begin(MultiBufferSource delegate) {
            this.delegate = delegate;
            this.lastDelegateConsumer = null;
            this.lastWrappedConsumer = null;
        }

        void end() {
            this.delegate = null;
            this.lastDelegateConsumer = null;
            this.lastWrappedConsumer = null;
            if (!mappedTypes.isEmpty()) mappedTypes.clear();
        }

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            MultiBufferSource target = this.delegate;
            if (target == null) {
                throw new IllegalStateException("TranslucentBufferSource used outside begin/end");
            }
            RenderType mapped;
            if (type == null) {
                mapped = remapper.apply(null);
            } else {
                mapped = mappedTypes.get(type);
                if (mapped == null) {
                    mapped = remapper.apply(type);
                    if (mapped instanceof TranslucentRenderType) {
                        mappedTypes.put(type, mapped);
                    }
                }
            }
            VertexConsumer raw = target.getBuffer(mapped);
            if (raw == lastDelegateConsumer && lastWrappedConsumer != null) {
                return lastWrappedConsumer;
            }
            TranslucentVertexConsumer wrapped = new TranslucentVertexConsumer(raw, alphaScale);
            lastDelegateConsumer = raw;
            lastWrappedConsumer = wrapped;
            return wrapped;
        }
    }

    /** 复用原图层着色器与贴图状态，仅叠加原版半透明混合的轻量包装图层。 */
    private static final class TranslucentRenderType extends RenderType {
        private TranslucentRenderType(RenderType delegate) {
            super(
                    "machine_max_item_display_preview",
                    delegate.format(),
                    delegate.mode(),
                    delegate.bufferSize(),
                    false,
                    true,
                    () -> {
                        delegate.setupRenderState();
                        RenderStateShard.TRANSLUCENT_TRANSPARENCY.setupRenderState();
                    },
                    () -> {
                        RenderStateShard.TRANSLUCENT_TRANSPARENCY.clearRenderState();
                        delegate.clearRenderState();
                    }
            );
        }
    }

    /**
     * 仅缩放顶点不透明度的 {@link VertexConsumer} 包装器。
     *
     * <p>依赖 {@link VertexConsumerWrapper} 继承 {@link VertexConsumer} 的默认实现，
     * 使 {@code putBulkData}、{@code addVertex(11参)}、{@code setColor(int)} 与
     * {@code setColor(float...)} 统一经由 {@link #setColor(int, int, int, int)} 乘上预览透明度。</p>
     */
    static final class TranslucentVertexConsumer extends VertexConsumerWrapper {
        private final float alphaScale;

        /**
         * 构造按固定倍率缩放不透明度的顶点消费者。
         *
         * @param parent 底层顶点消费者
         * @param alphaScale 不透明度倍率
         */
        TranslucentVertexConsumer(VertexConsumer parent, float alphaScale) {
            super(parent);
            this.alphaScale = alphaScale;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            return super.setColor(red, green, blue, scaleAlpha(alpha, alphaScale));
        }
    }
}
