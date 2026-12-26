package io.github.sweetzonzi.machine_max.client.render.gui;

import io.github.sweetzonzi.machine_max.client.render.gui.element.WeaponSelectorPreviewState;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import net.minecraft.client.renderer.ShaderInstance;

/** 武器快切与命中回放共用的轮廓缓冲编码和着色器参数。 */
public final class XrayOutline {
    private XrayOutline() {}

    /**
     * 在客户端主线程采集子零件的同步耐久，按快切界面的耐久色带量化。
     *
     * @param sub 对应可见表面的子零件
     * @return 0 表示损毁，255 表示完好，1 到 254 表示其余耐久比例
     */
    public static int healthByte(SubPart sub) {
        return WeaponSelectorPreviewState.encodeHealthByte(WeaponSelectorPreviewState.subPartHealthRatio(sub));
    }

    /**
     * 打包写入离屏目标的纯色标识。空白像素保留零编号，同一物体的各个面使用相同编号。
     *
     * @param id 本次绘制内唯一的编号，范围 1 到 65534
     * @param healthByte 耐久字节，固定色轮廓使用 255
     * @return 不透明 ARGB 颜色，红绿通道分别保存编号低、高字节，蓝通道保存耐久
     */
    public static int idColor(int id, int healthByte) {
        return 0xff000000 | (id & 255) << 16 | (id & 0xff00) | (healthByte & 255);
    }

    /**
     * 渲染线程在每次合成前写齐参数，避免不同窗口共用着色器时互相影响。
     * 片元输出为预乘色，调用方负责绑定编号纹理与预乘混合状态。
     *
     * @param shader 当前资源提供的 rendertype_xray_outline
     * @param width 编号纹理宽度，单位为像素，须为正数
     * @param height 编号纹理高度，单位为像素，须为正数
     * @param scale 描边采样半径倍率，限定为 1 到 2
     * @param rgb 完好物体的 RGB 颜色
     * @param outerAlpha 外轮廓基础不透明度，范围 0 到 1
     * @param seamAlpha 物体分界线基础不透明度，范围 0 到 1
     * @param haloAlpha 暗色衬边不透明度，范围 0 到 1，0 表示关闭
     */
    public static void configure(ShaderInstance shader, int width, int height, float scale, int rgb,
                                 float outerAlpha, float seamAlpha, float haloAlpha) {
        float r = ((rgb >>> 16) & 255) / 255f;
        float g = ((rgb >>> 8) & 255) / 255f;
        float b = (rgb & 255) / 255f;
        shader.safeGetUniform("TexelSize").set(1f / width, 1f / height);
        shader.safeGetUniform("OutlineColor").set(r, g, b, outerAlpha);
        shader.safeGetUniform("PartOutlineColor").set(r, g, b, seamAlpha);
        shader.safeGetUniform("HaloColor").set(.067f, .078f, .071f, haloAlpha);
        shader.safeGetUniform("StrokeScale").set(Math.clamp(scale, 1f, 2f));
    }
}
