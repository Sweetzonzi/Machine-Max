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

/** 隔离可选的 Accelerated Rendering 依赖，管理载具主画面和发光层的管线状态。 */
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

    /**
     * 在客户端渲染线程让加色灯片与车壳进入同一条加速管线。
     * AR 将 eyes 归为半透明材质。灯片单独回退到原版时，随后提交的 AR 车壳会覆盖它。
     *
     * @return 仅在临时开启半透明加速时返回 true，调用方须在 finally 中调用 {@link #endGlow()}
     */
    static boolean beginGlow() {
        if (!CoreFeature.isLoaded() || !CoreFeature.isRenderingLevel()
                || !AcceleratedEntityRenderingFeature.isEnabled()
                || !AcceleratedEntityRenderingFeature.shouldUseAcceleratedPipeline()
                || CoreFeature.shouldForceAccelerateTranslucent()) return false;

        CoreFeature.forceEnableForceTranslucentAcceleration();
        return true;
    }

    /**
     * 客户端渲染线程在发光层提交结束时恢复外层半透明加速设置。
     * 每次 {@link #beginGlow()} 返回 true 后只能调用一次。
     */
    static void endGlow() {
        CoreFeature.resetForceTranslucentAcceleration();
    }
}
