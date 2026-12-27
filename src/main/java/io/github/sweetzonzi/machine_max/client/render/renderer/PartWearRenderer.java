package io.github.sweetzonzi.machine_max.client.render.renderer;

import cn.solarmoon.spark_core.animation.model.ModelPose;
import cn.solarmoon.spark_core.animation.model.origin.OBone;
import cn.solarmoon.spark_core.animation.renderer.ModelRenderHelperKt;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.sweetzonzi.machine_max.client.render.MMRenderTypes;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.PartStaleness;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.HashMap;
import java.util.Map;

/** 将选中的累计做旧贴图叠加绘制在部件现有模型几何上。 */
public final class PartWearRenderer {
    private static ResourceManager cachedResourceManager;
    private static final Map<ResourceLocation, Boolean> textureAvailability = new HashMap<>();

    private PartWearRenderer() {
    }

    /**
     * 渲染线程按实车陈旧度选择当前底图的阶段贴图。
     * @param part 陈旧度来源
     * @param bones 子件骨骼
     * @param pose 动画姿态
     * @param partialTick 帧插值，范围 0 到 1
     * @param poseStack 当前子件的姿态栈
     * @param bufferSource 当前批次缓冲
     * @param packedLight 打包光照
     * @param overlay 叠层坐标
     * @param color 顶点颜色
     * @param translucent 是否使用半透明材质
     * @param baseTexture 本批次底图
     * @param immediate 是否跳过延迟提交的加速管线
     */
    public static void render(AbstractPart<?> part, Map<String, OBone> bones, ModelPose pose,
                              float partialTick, PoseStack poseStack, MultiBufferSource bufferSource,
                              int packedLight, int overlay, int color, boolean translucent,
                              ResourceLocation baseTexture, boolean immediate) {
        int stage = PartStaleness.stage(part.getStaleness());
        if (stage == 0) return;

        // 试涂可临时覆盖底图，做旧层要跟随本批次的图集，同时保持实车的陈旧度。
        ResourceLocation texture = getStageTexture(baseTexture, stage);
        if (!textureExists(texture)) return;

        var renderType = translucent ? RenderType.entityTranslucent(texture) : RenderType.entityCutout(texture);
        // 弹痕有同帧延后提交路径。实色锈斑以更靠前的深度写入，透明像素经 cutout 丢弃。
        if (!immediate && !translucent && part instanceof RegularPart regular && !regular.getHitDecals().isEmpty()) {
            renderType = MMRenderTypes.WEAR_OVER_DECALS.apply(texture);
        }
        var consumer = bufferSource.getBuffer(renderType);
        for (OBone bone : bones.values()) {
            if (bone.getShouldGlow()) continue;
            ModelRenderHelperKt.render(bone, pose, poseStack, consumer, packedLight,
                    overlay, color, partialTick, false, immediate);
        }
    }

    /** 在底色贴图扩展名之前插入两位数的做旧阶段后缀。 */
    static ResourceLocation getStageTexture(ResourceLocation baseTexture, int stage) {
        String path = baseTexture.getPath();
        String extension = path.endsWith(".png") ? ".png" : "";
        String stem = extension.isEmpty() ? path : path.substring(0, path.length() - extension.length());
        String suffix = stage < 10 ? "_wear_0" + stage : "_wear_" + stage;
        return ResourceLocation.fromNamespaceAndPath(baseTexture.getNamespace(), stem + suffix + extension);
    }

    /** 查询并缓存阶段贴图是否存在；资源管理器更换时清空旧缓存。 */
    private static boolean textureExists(ResourceLocation texture) {
        ResourceManager manager = Minecraft.getInstance().getResourceManager();
        if (manager != cachedResourceManager) {
            cachedResourceManager = manager;
            textureAvailability.clear();
        }
        return textureAvailability.computeIfAbsent(texture, key -> manager.getResource(key).isPresent());
    }
}
