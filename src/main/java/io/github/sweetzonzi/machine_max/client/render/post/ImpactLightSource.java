package io.github.sweetzonzi.machine_max.client.render.post;

import io.github.sweetzonzi.machine_max.MachineMax;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Vector3f;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * 直接命中的短时表面照明，粒子仍负责表现亮芯与火花。
 * <p>登记、游戏时钟清理和逐帧采集都只在客户端主线程执行。</p>
 */
public final class ImpactLightSource implements ScreenSpaceLightSource {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(MachineMax.MOD_ID, "impact");
    private static final int DURATION_TICKS = 2;
    private static final int MAX_PENDING = 96;
    private static final int MAX_LIGHTS_PER_FRAME = 4;
    private static final float RADIUS_M = 2.5f;
    private static final float PEAK_INTENSITY = 12f;
    private static final float MAX_INTENSITY = 48f;
    private static final float OCCLUSION_TOLERANCE_M = 0.2f;

    static final ImpactLightSource INSTANCE = new ImpactLightSource();

    private record Entry(Vec3 position, Vec3i color, float intensity, long startTick) {}

    private final Deque<Entry> entries = new ArrayDeque<>();
    private final ScreenSpaceLight light = new ScreenSpaceLight();
    private final Vector3f viewPos = new Vector3f();
    private final Vector3f color = new Vector3f();
    @Nullable private Level level;

    private ImpactLightSource() {}

    /**
     * 将本次命中光登记到当前世界；管理器只保留最近的有限条目。
     * @param level 命中所在的客户端世界
     * @param position 命中光的世界坐标
     * @param color sRGB，三个通道各为 [0, 255]
     * @param intensity 命中强度乘材质倍率后的非负值
     */
    public static void onImpact(Level level, Vec3 position, Vec3i color, float intensity) {
        INSTANCE.advance(level);
        if (INSTANCE.entries.size() >= MAX_PENDING) INSTANCE.entries.removeFirst();
        INSTANCE.entries.addLast(new Entry(position, color, Math.min(MAX_INTENSITY, intensity * PEAK_INTENSITY),
                level.getGameTime()));
    }

    /**
     * 推进维护时钟：换维度清空旧记录，暂停时游戏时钟冻结。
     * @param current 当前客户端世界，退出时为 null
     */
    void advance(@Nullable Level current) {
        if (level != current) {
            entries.clear();
            level = current;
        }
        if (current == null) return;
        long now = current.getGameTime();
        while (!entries.isEmpty() && now - entries.getFirst().startTick() >= DURATION_TICKS) entries.removeFirst();
    }

    @Override
    public ResourceLocation id() { return ID; }

    @Override
    public int priority() { return ScreenSpaceLightPriority.IMPACT_LIGHT; }

    /**
     * 由新到旧提交可见命中，每帧至多四盏，密集破片不会独占共享光源表。
     * @param frame 当前相机和游戏插值时钟
     * @param out 屏幕空间光源表
     */
    @Override
    public void collect(LightFrameContext frame, ScreenSpaceLightBuffer out) {
        Level current = frame.level();
        if (current == null || current != level || entries.isEmpty()) return;

        long now = current.getGameTime();
        Vec3 camera = frame.cameraPos();
        var iter = entries.descendingIterator();
        int submitted = 0;
        while (iter.hasNext() && submitted < MAX_LIGHTS_PER_FRAME) {
            Entry entry = iter.next();
            float u = ((now - entry.startTick()) + frame.partialTick()) / DURATION_TICKS;
            if (u >= 1f) break;
            float fade = 1f - Math.max(0f, u);

            Vec3 pos = entry.position();
            viewPos.set((float) (pos.x - camera.x), (float) (pos.y - camera.y), (float) (pos.z - camera.z));
            frame.modelViewMatrix().transformPosition(viewPos);
            Vec3i rgb = entry.color();
            color.set(rgb.getX() / 255f, rgb.getY() / 255f, rgb.getZ() / 255f);
            light.setPoint(viewPos, RADIUS_M, color, entry.intensity() * fade * fade,
                    ScreenSpaceLight.OcclusionMode.SOURCE_DEPTH, OCCLUSION_TOLERANCE_M);
            light.setNearRadius(0.5f);
            light.setGlow(entry.intensity(), 0f); // 固定采样数，保持无光晕
            light.setGlare(0f);
            if (out.submit(light) == ScreenSpaceLightBuffer.SubmitResult.ACCEPTED) submitted++;
        }
    }
}
