package io.github.sweetzonzi.machine_max.client.target;

import io.github.sweetzonzi.machine_max.common.mech.target.Target;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.network.chat.Component;

/**
 * 目标标记的呈现文案规则：未识别目标使用通用“未知”文案，发现态未识别目标不写文案。
 */
public final class TargetPresentation {
    /** 未识别目标在锁定与下一候选预览中的通用文案翻译键。 */
    public static final String UNKNOWN_TARGET_KEY = "hud.machine_max.target_unknown";
    /** 下一候选在有效锁定距离内时的标签。 */
    public static final String NEXT_TAG = "NEXT";
    /** 下一候选位于发现范围内、但超出有效锁定距离时的标签。 */
    public static final String TOO_FAR_TAG = "TOO FAR";

    private TargetPresentation() {
    }

    /**
     * 取发现标记右侧文案。
     *
     * @param target     当前接触目标
     * @param identified 当前获取源此刻是否满足识别门
     * @return 已识别时为目标标签；发现态未识别时为空组件，不读取目标标签
     */
    public static Component foundLabel(Target target, boolean identified) {
        return identified ? target.label() : Component.empty();
    }

    /**
     * 取锁定或下一候选预览的称号；未识别时显示通用“未知”，不读取目标标签。
     *
     * @param target     当前目标
     * @param identified 当前获取源此刻是否满足识别门
     * @return 已识别时为目标标签；否则为通用“未知”文案组件
     */
    public static Component roleLabel(Target target, boolean identified) {
        return identified ? target.label() : Component.translatable(UNKNOWN_TARGET_KEY);
    }

    /** 超距短按时短暂替换名称，向上取整以免仍在范围外却显示零米。 */
    public static Component shortfallLabel(double shortfall) {
        return Component.translatable(MMLanguageRegistry.HUD_TARGET_SHORTFALL.tag, (long) Math.ceil(shortfall));
    }

    /**
     * 取下一候选标记顶部的短标签。
     *
     * @param outOfLockRange 候选是否超出当前获取源的有效锁定距离
     * @return 在锁定距离内时为 {@code NEXT}，超出时为 {@code TOO FAR}
     */
    public static String nextTag(boolean outOfLockRange) {
        return outOfLockRange ? TOO_FAR_TAG : NEXT_TAG;
    }
}
