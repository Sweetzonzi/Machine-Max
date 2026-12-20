package io.github.sweetzonzi.machine_max.client.render.renderer;

import com.github.argon4w.acceleratedrendering.configs.FeatureConfig;
import com.github.argon4w.acceleratedrendering.configs.FeatureStatus;
import com.github.argon4w.acceleratedrendering.configs.PipelineSetting;
import com.github.argon4w.acceleratedrendering.core.CoreFeature;
import com.github.argon4w.acceleratedrendering.features.entities.AcceleratedEntityRenderingFeature;
import com.github.argon4w.acceleratedrendering.features.filter.FilterFeature;
import com.github.argon4w.acceleratedrendering.features.filter.FilterIMC;
import com.github.argon4w.acceleratedrendering.features.filter.FilterType;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/** 隔离可选的 Accelerated Rendering 依赖，仅处理主画面 AFTER_ENTITIES 的白名单误判。 */
final class VehicleArCompat {
    private VehicleArCompat() {}

    /**
     * 在客户端渲染线程检查阶段白名单。AR 按引用匹配阶段字符串，可能拒绝配置中明确允许的阶段。
     *
     * @return 仅在压入加速管线时返回 true，此时调用方须在 finally 中调用 {@link #end()}
     */
    static boolean begin() {
        if (!CoreFeature.isLoaded() || !CoreFeature.isRenderingLevel()
                || !AcceleratedEntityRenderingFeature.isEnabled()
                || AcceleratedEntityRenderingFeature.getDefaultPipelineSetting() != PipelineSetting.ACCELERATED
                || AcceleratedEntityRenderingFeature.shouldUseAcceleratedPipeline()) return false;

        // 有模组通过 IMC 声明阶段限制时保留 AR 的判定。
        if (!FilterFeature.isEnabled() || FilterFeature.getStageFilterSetting() != FeatureStatus.ENABLED
                || FilterFeature.getStageFilterType() != FilterType.WHITELIST
                || !FilterIMC.STAGE_BLACKLIST_SUPPLIERS.isEmpty()
                || FilterFeature.testStage(RenderLevelStageEvent.Stage.AFTER_ENTITIES)) return false;

        var names = FeatureConfig.CONFIG.filterStageFilterValues.get();
        if (!names.contains("after_entities") && !names.contains("minecraft:after_entities")) return false;

        AcceleratedEntityRenderingFeature.forceUseAcceleratedPipeline();
        return true;
    }

    /**
     * 在客户端渲染线程弹出本次绘制压入的实体管线，恢复外层事件的管线。
     * 每次 {@link #begin()} 返回 true 后只能调用一次。
     */
    static void end() {
        AcceleratedEntityRenderingFeature.resetPipeline();
    }
}
