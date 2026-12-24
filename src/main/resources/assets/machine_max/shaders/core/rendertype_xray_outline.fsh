#version 150

// Machine-Max: 武器快切 3D 载体 Part 级耐久着色轮廓勾边着色器 - 片段着色器
// 输入缓冲为带深度测试的离屏 Part-ID + 耐久缓冲（空白像素 alpha=0）：
//   R, G = 所属 AbstractPart 唯一整数 ID（1..65534）；
//   B    = SubPart 耐久字节（255=完好无损，1..254=连续受损比例，0=已损毁）。
// 输出规则（按 StrokeScale 随分辨率自适应加粗，保持约 2px 逻辑线宽，绝无立方体内部杂线）：
// 1. 整体外轮廓（内外各一圈，合宽约 2px 逻辑像素）：按对应 Part 耐久色带着色 + 外侧暗墨衬边；
// 2. Part 间分界线（双侧各自取本 Part 耐久色，非共享耐久下同 Part 受损子零件交界亦绘分界）；
// 3. 同一 Part 内部像素全部 discard，让底层轻透 X-ray 透视原样透出。

uniform sampler2D Sampler0;
uniform vec2 TexelSize;
uniform vec4 OutlineColor;
uniform vec4 PartOutlineColor;
uniform vec4 HaloColor;
uniform float StrokeScale;

in vec2 texCoord0;

out vec4 fragColor;

ivec3 samplePart(vec2 baseTexel, vec2 offset) {
    vec2 uv = (baseTexel + offset + vec2(0.5)) * TexelSize;
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return ivec3(0, 0, 255);
    }
    vec4 c = texture(Sampler0, uv);
    if (c.a < 0.5) {
        return ivec3(0, 0, 255);
    }
    return ivec3(
        int(c.r * 255.0 + 0.5),
        int(c.g * 255.0 + 0.5),
        int(c.b * 255.0 + 0.5)
    );
}

bool isOccupied(ivec3 p) {
    return p.x != 0 || p.y != 0;
}

bool isHealthBoundary(int a, int b) {
    if (a == b) return false;
    if ((a >= 255) != (b >= 255)) return true;
    if ((a <= 0) != (b <= 0)) return true;
    return abs(a - b) >= 8;
}

// 统一渐进耐久色带（与 WeaponSelectorPreviewState#durabilityRgb 逐段一致）：
// 满血=单色主题色（默认白），微损=淡黄 → 75%明黄 → 50%橙黄 → 25%鲜红 → 濒毁暗红 → 损毁深红
vec3 durabilityColor(int healthByte, vec3 healthyRgb) {
    if (healthByte >= 255) {
        return healthyRgb;
    }
    if (healthByte <= 0) {
        return vec3(0.620, 0.098, 0.157); // #9E1928 深红（已损毁）
    }
    float ratio = float(healthByte - 1) / 253.0;
    vec3 c0 = vec3(0.741, 0.133, 0.188); // #BD2230 暗红 (0%+)
    vec3 c1 = vec3(0.863, 0.247, 0.227); // #DC3F3A 鲜红 (25%)
    vec3 c2 = vec3(0.910, 0.525, 0.180); // #E8862E 橙黄 (50%)
    vec3 c3 = vec3(0.910, 0.784, 0.259); // #E8C842 明黄 (75%)
    vec3 c4 = vec3(0.957, 0.910, 0.557); // #F4E88E 淡黄 (100%-)
    if (ratio <= 0.25) return mix(c0, c1, ratio / 0.25);
    if (ratio <= 0.50) return mix(c1, c2, (ratio - 0.25) / 0.25);
    if (ratio <= 0.75) return mix(c2, c3, (ratio - 0.50) / 0.25);
    return mix(c3, c4, (ratio - 0.75) / 0.25);
}

float faultAlpha(float baseAlpha, int healthByte, float boost) {
    if (healthByte >= 255) return baseAlpha;
    return clamp(baseAlpha + boost, 0.0, 0.96);
}

void main() {
    // 对齐至精确纹素中心，避免 FBO 线性采样在 Part 交界处混出伪 ID 或伪耐久字节
    vec2 baseTexel = floor(texCoord0 / TexelSize);
    ivec3 center = samplePart(baseTexel, vec2(0.0, 0.0));

    float s = clamp(StrokeScale, 1.0, 2.0);
    float innerDist = 1.15 * s;
    float outerDist = 1.45 * s;
    float haloDist = min(outerDist + 1.05 * s, 4.15);
    float innerDistSq = innerDist * innerDist;
    float outerDistSq = outerDist * outerDist;
    float haloDistSq = haloDist * haloDist;
    int innerR = int(ceil(innerDist));
    int outerR = int(ceil(outerDist));
    int haloR = int(ceil(haloDist));

    if (!isOccupied(center)) {
        // 1. 整体外轮廓外侧环：取最近占据像素的耐久色（等距优先更严重损伤）
        if (OutlineColor.a > 0.001) {
            bool hitOuter = false;
            float bestD2 = 1e9;
            int bestHealth = 255;
            for (int dy = -3; dy <= 3; dy++) {
                if (dy < -outerR || dy > outerR) continue;
                for (int dx = -3; dx <= 3; dx++) {
                    if (dx < -outerR || dx > outerR) continue;
                    if (dx == 0 && dy == 0) continue;
                    float d2 = float(dx * dx + dy * dy);
                    if (d2 > outerDistSq) continue;
                    ivec3 n = samplePart(baseTexel, vec2(float(dx), float(dy)));
                    if (isOccupied(n)) {
                        if (!hitOuter || d2 < bestD2 - 0.001 || (abs(d2 - bestD2) <= 0.001 && n.z < bestHealth)) {
                            hitOuter = true;
                            bestD2 = d2;
                            bestHealth = n.z;
                        }
                    }
                }
            }
            if (hitOuter) {
                vec3 col = durabilityColor(bestHealth, OutlineColor.rgb);
                float a = faultAlpha(OutlineColor.a, bestHealth, 0.24);
                fragColor = vec4(col * a, a);
                return;
            }
        }

        // 2. 外轮廓外侧暗墨轻衬边：确保在白云/亮天空与暗阴影下轮廓同样清晰
        if (HaloColor.a > 0.001) {
            for (int dy = -4; dy <= 4; dy++) {
                if (dy < -haloR || dy > haloR) continue;
                for (int dx = -4; dx <= 4; dx++) {
                    if (dx < -haloR || dx > haloR) continue;
                    if (dx == 0 && dy == 0) continue;
                    float d2 = float(dx * dx + dy * dy);
                    if (d2 > haloDistSq) continue;
                    if (isOccupied(samplePart(baseTexel, vec2(float(dx), float(dy))))) {
                        fragColor = vec4(HaloColor.rgb * HaloColor.a, HaloColor.a);
                        return;
                    }
                }
            }
        }

        discard;
    }

    // 3. 占据像素：内侧一圈同时承担整体外轮廓加粗与各 Part 自身颜色的分界轮廓
    bool onOuterEdge = false;
    bool onPartSeam = false;
    for (int dy = -3; dy <= 3; dy++) {
        if (dy < -innerR || dy > innerR) continue;
        for (int dx = -3; dx <= 3; dx++) {
            if (dx < -innerR || dx > innerR) continue;
            if (dx == 0 && dy == 0) continue;
            float d2 = float(dx * dx + dy * dy);
            if (d2 > innerDistSq) continue;
            ivec3 n = samplePart(baseTexel, vec2(float(dx), float(dy)));
            if (!isOccupied(n)) {
                onOuterEdge = true;
            } else if (n.x != center.x || n.y != center.y || isHealthBoundary(center.z, n.z)) {
                onPartSeam = true;
            }
        }
    }

    if (onOuterEdge && OutlineColor.a > 0.001) {
        vec3 col = durabilityColor(center.z, OutlineColor.rgb);
        float a = faultAlpha(OutlineColor.a, center.z, 0.24);
        fragColor = vec4(col * a, a);
        return;
    }

    if (onPartSeam && PartOutlineColor.a > 0.001) {
        vec3 col = durabilityColor(center.z, PartOutlineColor.rgb);
        float a = faultAlpha(PartOutlineColor.a, center.z, 0.28);
        fragColor = vec4(col * a, a);
        return;
    }

    // 同一 Part 内部像素：直接透出底层 X-ray 透视
    discard;
}
