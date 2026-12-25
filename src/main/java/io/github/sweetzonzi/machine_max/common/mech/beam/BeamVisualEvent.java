package io.github.sweetzonzi.machine_max.common.mech.beam;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;

/**
 * 光束表现事件的共通载体与客户端接收钩子（模式同 {@code MuzzleFlashLight}）。
 *
 * <p>共通侧与网络处理器只经 {@link #dispatch} 投递，不直接引用任何客户端渲染类。</p>
 */
public record BeamVisualEvent(
        ResourceKey<Level> dimension,
        int beamKey,
        BeamPreset preset,
        Vec3 start,
        Vec3 end,
        Vec3 up,
        boolean impacted,
        boolean stop,
        boolean scattered,
        Vec3 impactNormal
) {
    @Nullable
    private static volatile Consumer<BeamVisualEvent> sink;

    public static void setSink(@Nullable Consumer<BeamVisualEvent> consumer) {
        sink = consumer;
    }

    public static void dispatch(BeamVisualEvent event) {
        Consumer<BeamVisualEvent> consumer = sink;
        if (consumer != null) {
            consumer.accept(event);
        }
    }
}
