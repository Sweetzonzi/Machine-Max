package io.github.sweetzonzi.machine_max.client.render.beam;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamMath;
import io.github.sweetzonzi.machine_max.common.mech.beam.BeamPreset;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

/**
 * 纯几何光束渲染原语：支持同心三层管状光束、矩形波能条带、径向公告板辉光、扩散环与螺旋能量带。
 *
 * <p>顶点均在相机相对坐标下发出；{@code poseMatrix} 通常为单位阵或仅含局部平移，
 * 相机旋转由 {@code viewRotation}（{@code RenderLevelStageEvent#getModelViewMatrix()}）单独提供给公告板读取右/上轴。</p>
 */
public final class BeamGeometry {

    private static final double TAU = Math.PI * 2.0;

    /**
     * 客户端短距离碰撞裁剪回调：用于在绘制散射细束时截断于相邻方块表面，避免穿墙。
     */
    @FunctionalInterface
    public interface RayClipper {
        double clip(Vec3 relOrigin, Vec3 dir, double maxLength);
    }

    private BeamGeometry() {
    }

    /**
     * 按预设绘制单条光束。
     *
     * @param buffer       使用 {@code MMRenderTypes.beamGlow()} 的顶点缓冲（{@code POSITION_COLOR}, {@code QUADS}）
     * @param poseMatrix   传给 {@code VertexConsumer#addVertex} 的矩阵（相机相对空间）
     * @param viewRotation 仅用于公告板读取相机右/上轴的视图旋转矩阵（{@code event.getModelViewMatrix()}）
     * @param start        相机相对起点
     * @param end          相机相对终点
     * @param up           光束参考上方向（矩形截面滚转用）
     * @param preset       光束预设
     * @param ageTicks     自光束出生起的连续年龄（tick）
     * @param remaining    剩余寿命（tick）
     * @param impact       是否绘制落点光斑
     * @param muzzle       是否绘制炮口辉光与扩散环
     * @param quality      画质档位：{@code 0}=最低，{@code 1}=中，{@code 2}=高
     */
    public static void draw(
            VertexConsumer buffer,
            Matrix4f poseMatrix,
            Matrix4f viewRotation,
            Vec3 start,
            Vec3 end,
            Vec3 up,
            BeamPreset preset,
            float ageTicks,
            float remaining,
            boolean impact,
            boolean muzzle,
            int quality
    ) {
        draw(buffer, poseMatrix, viewRotation, start, end, up, preset,
                ageTicks, remaining, impact, muzzle, quality,
                0, false, Vec3.ZERO, null);
    }

    /**
     * 按预设绘制单条光束；当 {@code scattered && impact} 时在落点追加纯视觉散射细束。
     */
    public static void draw(
            VertexConsumer buffer,
            Matrix4f poseMatrix,
            Matrix4f viewRotation,
            Vec3 start,
            Vec3 end,
            Vec3 up,
            BeamPreset preset,
            float ageTicks,
            float remaining,
            boolean impact,
            boolean muzzle,
            int quality,
            int beamKey,
            boolean scattered,
            Vec3 impactNormal,
            @Nullable RayClipper clipper
    ) {
        if (remaining <= 0f || ageTicks < 0f) {
            return;
        }
        Vec3 delta = end.subtract(start);
        double length = delta.length();
        if (!Double.isFinite(length) || length < 0.001) {
            return;
        }

        Vec3 forward = delta.scale(1.0 / length);
        Vec3 side = forward.cross(up);
        if (!Double.isFinite(side.lengthSqr()) || side.lengthSqr() < 1e-8) {
            Vec3 fallback = Math.abs(forward.y) < 0.9 ? new Vec3(0.0, 1.0, 0.0) : new Vec3(1.0, 0.0, 0.0);
            side = forward.cross(fallback);
        }
        Vec3 right = side.normalize();
        Vec3 vertical = right.cross(forward).normalize();

        double duration = Math.max(0.001, preset.durationTicks());
        double progress = preset.isSustainedVisual()
                ? Math.clamp((duration - remaining) / duration, 0.0, 1.0)
                : Math.clamp(ageTicks / duration, 0.0, 1.0);

        float fadeIn = preset.fadeInTicks() > 0f ? ageTicks / preset.fadeInTicks() : 1f;
        float fadeOut = preset.fadeOutTicks() > 0f ? remaining / preset.fadeOutTicks() : 1f;
        double seconds = ageTicks / 20.0;
        double wave = preset.flickerAmp() > 0f
                ? preset.flickerAmp() * Math.sin(TAU * seconds * preset.flickerFreq())
                : 0.0;
        float alpha = (float) Math.clamp(Math.min(1f, Math.min(fadeIn, fadeOut)) * (1.0 + wave), 0.0, 1.0);
        double scale = (preset.startScale() + (preset.endScale() - preset.startScale()) * progress) * (1.0 + wave);
        if (alpha <= 0f || !Double.isFinite(scale) || scale <= 0.0) {
            return;
        }

        double halfWidth = preset.width() * scale * 0.5;
        double halfHeight = preset.rectangular() ? preset.height() * scale * 0.5 : halfWidth;
        if (halfWidth <= 0.0 || halfHeight <= 0.0) {
            return;
        }
        double radius = Math.max(halfWidth, halfHeight);
        int q = Math.clamp(quality, 0, 2);
        int sides = 6 << q;

        Vec3 body = rgb(preset.colorRgb());
        Vec3 core = rgb(preset.coreColorRgb());
        Vec3 glow = rgb(preset.glowColorRgb());

        if (preset.isWavePulse()) {
            drawWavePulse(buffer, poseMatrix, start, forward, length, right, vertical,
                    radius, Math.min(halfWidth, halfHeight), preset, seconds, alpha, body, glow, core, muzzle, q);
        } else {
            Vec3[] section = preset.rectangular()
                    ? rectangle(right.scale(halfWidth), vertical.scale(halfHeight))
                    : circle(right.scale(halfWidth), vertical.scale(halfHeight), sides);
            tube(buffer, poseMatrix, start, end, section, preset.glowScale(), glow, alpha * preset.glowAlpha());
            tube(buffer, poseMatrix, start, end, section, 1.0, body, alpha * preset.beamAlpha());
            tube(buffer, poseMatrix, start, end, section, preset.coreRatio(), core, alpha * preset.coreAlpha());
        }

        if (muzzle && preset.muzzleGlowSize() > 0f) {
            billboard(buffer, poseMatrix, viewRotation, start, preset.muzzleGlowSize(), sides, body, alpha);
        }
        if (impact && preset.impactGlowSize() > 0f) {
            Vec3 center = end.subtract(forward.scale(Math.min(0.025, length * 0.5)));
            billboard(buffer, poseMatrix, viewRotation, center, preset.impactGlowSize(), sides, body, alpha);
        }
        if (scattered && impact) {
            drawScatter(buffer, poseMatrix, end, forward, impactNormal, radius, preset,
                    beamKey, ageTicks, progress, alpha, body, glow, core, q, clipper);
        }

        if (q >= 1 && preset.ringCount() > 0) {
            int count = Math.clamp(preset.ringCount(), 0, 32);
            double offset = (seconds + 0.5) % 1.0;
            double ringRadius = radius * preset.ringSize();
            Vec3[] rim = circle(right.scale(ringRadius), vertical.scale(ringRadius), sides);
            for (int i = 0; i < count; i++) {
                Vec3 center = start.add(delta.scale((i + offset) / count));
                Vec3 prev = center.add(rim[rim.length - 1]);
                for (Vec3 point : rim) {
                    Vec3 next = center.add(point);
                    ribbon(buffer, poseMatrix, prev, next, preset.ringWidth(), body, alpha);
                    prev = next;
                }
            }
        }

        if (q >= 2 && preset.helixCount() > 0) {
            int count = Math.clamp(preset.helixCount(), 0, 8);
            double turns = Math.clamp(preset.helixTurns(), -32.0, 32.0);
            int steps = Math.max(1, (int) Math.ceil(Math.abs(turns) * 12.0));
            double coilRadius = radius * preset.helixRadiusScale();
            for (int i = 0; i < count; i++) {
                double phase = (double) i / count - seconds * preset.helixSpeed();
                Vec3 prev = null;
                for (int j = 0; j <= steps; j++) {
                    double t = (double) j / steps;
                    double angle = TAU * (phase + turns * t);
                    Vec3 point = start
                            .add(delta.scale(t))
                            .add(right.scale(coilRadius * Math.cos(angle)))
                            .add(vertical.scale(coilRadius * Math.sin(angle)));
                    if (prev != null) {
                        ribbon(buffer, poseMatrix, prev, point, preset.helixWidth(), body, alpha * 0.9f);
                    }
                    prev = point;
                }
            }
        }
    }

    private static void drawWavePulse(
            VertexConsumer buffer,
            Matrix4f poseMatrix,
            Vec3 start,
            Vec3 forward,
            double length,
            Vec3 right,
            Vec3 up,
            double radius,
            double thickness,
            BeamPreset preset,
            double seconds,
            float alpha,
            Vec3 body,
            Vec3 glow,
            Vec3 core,
            boolean muzzle,
            int quality
    ) {
        Vec3 end = start.add(forward.scale(length));
        float energy = alpha * alpha;
        double coreWidth = thickness * 2.0 * preset.coreRatio();

        Vec3 haloNormalRaw = start.cross(forward);
        Vec3 haloNormal = haloNormalRaw.lengthSqr() > 1e-10 ? haloNormalRaw.normalize() : up;
        emitHalo(buffer, poseMatrix, start, end, haloNormal, radius * preset.glowScale() * 0.55, glow, energy * preset.glowAlpha());
        emitHalo(buffer, poseMatrix, start, end, haloNormal, thickness, body, alpha * preset.beamAlpha());

        Vec3[] coreSection = circle(right.scale(coreWidth * 0.5), up.scale(coreWidth * 0.5), 8);
        tube(buffer, poseMatrix, start, end, coreSection, 1.0, core, alpha * preset.coreAlpha() * 0.62f);

        int lanes = 4 + quality * 4;
        int repeats = Math.clamp((int) Math.ceil(length / 10.0), 1, 8);
        for (int i = 0; i < lanes; i++) {
            double angle = i * 2.39996323;
            double spread = radius * (0.42 + 0.65 * ((i * 0.618) % 1.0));
            Vec3 axis = start
                    .add(right.scale(Math.cos(angle) * spread))
                    .add(up.scale(Math.sin(angle) * spread));
            double span = Math.min(length * 0.72, 1.4 + (i * 1.731) % 4.8);
            double period = length + span;
            double speed = 14.0 + (i * 5.37) % 19.0;
            double width = thickness * (0.17 + 0.26 * ((i * 0.371) % 1.0));
            Vec3 edgeRaw = axis.cross(forward);
            Vec3 edge = (edgeRaw.lengthSqr() > 1e-10 ? edgeRaw.normalize() : up).scale(width * 0.5);
            for (int j = 0; j < repeats; j++) {
                double head = (seconds * speed + period * (j + (i * 0.75488) % 1.0) / repeats) % period;
                double tail = head - span;
                Vec3 a = axis.add(forward.scale(Math.max(0.0, tail)));
                Vec3 b = axis.add(forward.scale(Math.min(length, head)));
                float brightness = energy * preset.beamAlpha();
                ribbon(buffer, poseMatrix, a, b, width * 3.8, glow, brightness * 0.27f);
                float low = brightness * (float) (Math.max(0.0, -tail) / span);
                float high = brightness * (float) ((Math.min(length, head) - tail) / span);
                Vec3 tip = (i % 3 == 0) ? core : body;
                vertex(buffer, poseMatrix, a.add(edge), body, low);
                vertex(buffer, poseMatrix, b.add(edge), tip, high);
                vertex(buffer, poseMatrix, b.subtract(edge), tip, high);
                vertex(buffer, poseMatrix, a.subtract(edge), body, low);
            }
        }

        if (!muzzle || quality == 0) {
            return;
        }
        int steps = 24 * quality;
        for (int i = -1; i <= 1; i++) {
            boolean rear = i < 0;
            double t = (seconds * 20.0 / preset.durationTicks() - Math.max(i, 0) * 0.18) / 0.78;
            if (t < 0.0 || t > 1.0) {
                continue;
            }
            double distance = rear
                    ? -radius * (0.9 + 0.45 * t)
                    : radius * (0.12 + (i == 0 ? 1.1 : 4.2) * (1.0 - (1.0 - t) * (1.0 - t)));
            if (distance >= length) {
                continue;
            }
            double size = radius * (0.48 + (i == 0 ? 2.1 : 1.0) * Math.sqrt(t));
            double depth = rear ? radius * 0.14 : Math.min(distance, Math.min(length - distance, radius * 0.14));
            float opacity = alpha * (float) (1.0 - t) * 0.74f;
            Vec3 center = start.add(forward.scale(distance));
            Vec3 prev = null;
            for (int k = 0; k <= steps; k++) {
                double a = (k % steps) * TAU / steps;
                double jitter = Math.sin(13.0 * a + seconds * 42.0 + i * 2.1)
                        + 0.6 * Math.sin(19.0 * a - seconds * 63.0 - i);
                double r = size * (1.0 + 0.055 * jitter);
                Vec3 point = center
                        .add(right.scale(r * Math.cos(a)))
                        .add(up.scale(r * Math.sin(a)))
                        .add(forward.scale(depth * jitter * 0.6));
                if (prev != null) {
                    ribbon(buffer, poseMatrix, prev, point, thickness * 0.085, core, opacity);
                }
                prev = point;
            }
        }
    }

    private static void emitHalo(VertexConsumer buffer, Matrix4f poseMatrix,
                                 Vec3 start, Vec3 end, Vec3 normal,
                                 double width, Vec3 color, float opacity) {
        if (width <= 0.0 || opacity <= 0f) {
            return;
        }
        for (int sign = -1; sign <= 1; sign += 2) {
            Vec3 edge = normal.scale(width * sign);
            vertex(buffer, poseMatrix, start, color, opacity);
            vertex(buffer, poseMatrix, end, color, opacity);
            vertex(buffer, poseMatrix, end.add(edge), color, 0f);
            vertex(buffer, poseMatrix, start.add(edge), color, 0f);
        }
    }

    public static void tube(
            VertexConsumer buffer, Matrix4f poseMatrix,
            Vec3 start, Vec3 end, Vec3[] section,
            double scale, Vec3 color, float alpha
    ) {
        if (scale <= 0.0 || alpha <= 0f || section.length < 3) {
            return;
        }
        Vec3 offset = section[0].scale(scale);
        Vec3 a = start.add(offset);
        Vec3 b = end.add(offset);
        for (int i = 1; i <= section.length; i++) {
            offset = section[i % section.length].scale(scale);
            Vec3 c = end.add(offset);
            Vec3 d = start.add(offset);
            vertex(buffer, poseMatrix, a, color, alpha);
            vertex(buffer, poseMatrix, b, color, alpha);
            vertex(buffer, poseMatrix, c, color, alpha);
            vertex(buffer, poseMatrix, d, color, alpha);
            a = d;
            b = c;
        }
    }

    private static void drawScatter(
            VertexConsumer buffer,
            Matrix4f poseMatrix,
            Vec3 impactPoint,
            Vec3 forward,
            Vec3 impactNormal,
            double radius,
            BeamPreset preset,
            int beamKey,
            float ageTicks,
            double progress,
            float alpha,
            Vec3 body,
            Vec3 glow,
            Vec3 core,
            int quality,
            @Nullable RayClipper clipper
    ) {
        Vec3 n = impactNormal.lengthSqr() >= 1e-8 ? impactNormal.normalize() : forward.scale(-1.0);
        if (n.dot(forward) > 0.0) {
            n = n.scale(-1.0);
        }
        Vec3 scatterOrigin = impactPoint.add(n.scale(0.025));
        double baseLen = Math.clamp(radius * 18.0, 1.8, 4.8);
        double coreWidth = Math.clamp(radius * 0.42, 0.035, 0.14);
        boolean sustained = preset.isSustainedVisual();
        int count = sustained
                ? (quality == 0 ? 4 : (quality == 1 ? 6 : 9))
                : ((quality == 0 ? 5 : (quality == 1 ? 7 : 10)) + (preset.isWavePulse() ? 2 : 0));

        for (int i = 0; i < count; i++) {
            long raySeed;
            double grow;
            float env;
            if (sustained) {
                double period = 3.2 + (i % 3) * 0.9;
                double phase = i * 1.37;
                double cyclePos = (ageTicks + phase) / period;
                long cycleIdx = (long) Math.floor(cyclePos);
                double u = cyclePos - cycleIdx;
                env = u < 0.2 ? (float) (u / 0.2) : (float) Math.pow(1.0 - (u - 0.2) / 0.8, 1.3);
                grow = 0.35 + 0.65 * Math.sqrt(u);
                raySeed = beamKey * 0x9E3779B97F4A7C15L
                        ^ (cycleIdx * 0xBF58476D1CE4E5B9L)
                        ^ (i * 0x94D049BB133111EBL);
            } else {
                grow = Math.min(1.0, 0.25 + progress * 3.5);
                env = 1.0f;
                raySeed = beamKey * 0x9E3779B97F4A7C15L ^ (i * 0x94D049BB133111EBL);
            }
            if (env <= 0.01f) {
                continue;
            }
            Vec3 dir = BeamMath.scatterDirection(forward, n, i, count, raySeed);
            double fullLen = BeamMath.scatterRayLength(baseLen, raySeed) * grow;
            double clippedLen = (clipper != null && quality >= 1)
                    ? clipper.clip(scatterOrigin, dir, fullLen)
                    : fullLen;
            if (clippedLen < 0.08) {
                continue;
            }
            boolean hitSurface = clippedLen < fullLen - 0.05;
            float rayAlpha = alpha * env;
            Vec3 tip = scatterOrigin.add(dir.scale(clippedLen));
            taperedRibbon(buffer, poseMatrix, scatterOrigin, tip,
                    coreWidth * 2.8, coreWidth * 0.45, glow, glow, rayAlpha * 0.32f, 0f);
            taperedRibbon(buffer, poseMatrix, scatterOrigin, tip,
                    coreWidth, coreWidth * 0.15, core, body,
                    rayAlpha * 0.92f, hitSurface ? rayAlpha * 0.35f : 0f);
        }
    }

    public static void taperedRibbon(
            VertexConsumer buffer, Matrix4f poseMatrix,
            Vec3 a, Vec3 b,
            double startWidth, double endWidth,
            Vec3 startColor, Vec3 endColor,
            float startAlpha, float endAlpha
    ) {
        if ((startWidth <= 0.0 && endWidth <= 0.0) || (startAlpha <= 0f && endAlpha <= 0f)) {
            return;
        }
        Vec3 normal = a.cross(b);
        double lengthSqr = normal.lengthSqr();
        if (lengthSqr < 1e-10) {
            return;
        }
        Vec3 unitN = normal.scale(1.0 / Math.sqrt(lengthSqr));
        Vec3 startOff = unitN.scale(startWidth * 0.5);
        Vec3 endOff = unitN.scale(endWidth * 0.5);
        vertex(buffer, poseMatrix, a.add(startOff), startColor, startAlpha);
        vertex(buffer, poseMatrix, b.add(endOff), endColor, endAlpha);
        vertex(buffer, poseMatrix, b.subtract(endOff), endColor, endAlpha);
        vertex(buffer, poseMatrix, a.subtract(startOff), startColor, startAlpha);
    }

    public static void ribbon(
            VertexConsumer buffer, Matrix4f poseMatrix,
            Vec3 a, Vec3 b, double width, Vec3 color, float alpha
    ) {
        if (width <= 0.0 || alpha <= 0f) {
            return;
        }
        Vec3 normal = a.cross(b);
        double length = normal.length();
        if (length < 1e-10) {
            return;
        }
        Vec3 offset = normal.scale(width * 0.5 / length);
        vertex(buffer, poseMatrix, a.add(offset), color, alpha);
        vertex(buffer, poseMatrix, b.add(offset), color, alpha);
        vertex(buffer, poseMatrix, b.subtract(offset), color, alpha);
        vertex(buffer, poseMatrix, a.subtract(offset), color, alpha);
    }

    /**
     * 相机朝向的径向渐变圆斑。
     * 相机右/上轴取视图旋转矩阵 {@code viewRotation} 的第 0/1 行（逆旋转即转置）。
     */
    public static void billboard(
            VertexConsumer buffer, Matrix4f poseMatrix, Matrix4f viewRotation,
            Vec3 center, double size, int sides, Vec3 color, float alpha
    ) {
        if (size <= 0.0 || alpha <= 0f || sides < 3) {
            return;
        }
        Vec3 right = new Vec3(viewRotation.m00(), viewRotation.m10(), viewRotation.m20());
        Vec3 up = new Vec3(viewRotation.m01(), viewRotation.m11(), viewRotation.m21());
        Vec3[] edge = circle(right.scale(size * 0.5), up.scale(size * 0.5), sides);
        Vec3 white = new Vec3(1.0, 1.0, 1.0);
        Vec3 prevOffset = edge[edge.length - 1];
        Vec3 inner = center.add(prevOffset.scale(0.3));
        Vec3 outer = center.add(prevOffset);
        for (Vec3 offset : edge) {
            Vec3 nextInner = center.add(offset.scale(0.3));
            Vec3 nextOuter = center.add(offset);
            vertex(buffer, poseMatrix, center, white, alpha);
            vertex(buffer, poseMatrix, inner, color, alpha * 0.55f);
            vertex(buffer, poseMatrix, nextInner, color, alpha * 0.55f);
            vertex(buffer, poseMatrix, center, white, alpha);
            vertex(buffer, poseMatrix, inner, color, alpha * 0.55f);
            vertex(buffer, poseMatrix, outer, color, 0f);
            vertex(buffer, poseMatrix, nextOuter, color, 0f);
            vertex(buffer, poseMatrix, nextInner, color, alpha * 0.55f);
            inner = nextInner;
            outer = nextOuter;
        }
    }

    public static Vec3[] circle(Vec3 right, Vec3 up, int sides) {
        Vec3[] points = new Vec3[sides];
        for (int i = 0; i < sides; i++) {
            double angle = i * TAU / sides;
            points[i] = right.scale(Math.cos(angle)).add(up.scale(Math.sin(angle)));
        }
        return points;
    }

    public static Vec3[] rectangle(Vec3 right, Vec3 up) {
        return new Vec3[]{
                right.add(up),
                up.subtract(right),
                right.add(up).scale(-1.0),
                right.subtract(up)
        };
    }

    private static Vec3 rgb(int value) {
        return new Vec3(
                ((value >>> 16) & 0xFF) / 255.0,
                ((value >>> 8) & 0xFF) / 255.0,
                (value & 0xFF) / 255.0
        );
    }

    private static void vertex(VertexConsumer buffer, Matrix4f poseMatrix,
                               Vec3 point, Vec3 color, float alpha) {
        buffer.addVertex(poseMatrix, (float) point.x, (float) point.y, (float) point.z)
                .setColor((float) color.x, (float) color.y, (float) color.z, alpha);
    }
}
