#version 150

// Machine-Max: 武器快切 3D 载体 Part 级轮廓勾边着色器 - 片段着色器
// 输入缓冲为带深度测试的离屏 Part-ID 缓冲（同一 Part 全部骨骼共用同一精确整数 ID，空白像素 alpha=0）：
// 1. 载体外缘 1px（8 邻域）：较亮的单色外轮廓线 + 外侧 1px 暗墨衬边；
// 2. Part 与 Part 之间接缝（右/下单侧 1px）：较柔和的单色 Part 分界线；
// 3. 同一 Part 内部像素全部 discard，让底层 X-ray 透视原样透出，绝无立方体内部杂线。

uniform sampler2D Sampler0;
uniform vec2 TexelSize;
uniform vec4 OutlineColor;
uniform vec4 PartOutlineColor;
uniform vec4 HaloColor;

in vec2 texCoord0;

out vec4 fragColor;

ivec2 samplePartId(vec2 baseTexel, vec2 offset) {
    vec2 uv = (baseTexel + offset + vec2(0.5)) * TexelSize;
    if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) {
        return ivec2(0, 0);
    }
    vec4 c = texture(Sampler0, uv);
    if (c.a < 0.5) {
        return ivec2(0, 0);
    }
    return ivec2(int(c.r * 255.0 + 0.5), int(c.g * 255.0 + 0.5));
}

bool isOccupied(ivec2 id) {
    return id.x != 0 || id.y != 0;
}

void main() {
    // 对齐至精确纹素中心，避免 FBO 线性采样在 Part 交界处混出伪 ID
    vec2 baseTexel = floor(texCoord0 / TexelSize);
    ivec2 center = samplePartId(baseTexel, vec2(0.0, 0.0));

    if (!isOccupied(center)) {
        // 1. 整体外轮廓 1px（8 邻域）
        bool hitRing1 =
            isOccupied(samplePartId(baseTexel, vec2(-1.0,  0.0))) ||
            isOccupied(samplePartId(baseTexel, vec2( 1.0,  0.0))) ||
            isOccupied(samplePartId(baseTexel, vec2( 0.0, -1.0))) ||
            isOccupied(samplePartId(baseTexel, vec2( 0.0,  1.0))) ||
            isOccupied(samplePartId(baseTexel, vec2(-1.0, -1.0))) ||
            isOccupied(samplePartId(baseTexel, vec2( 1.0, -1.0))) ||
            isOccupied(samplePartId(baseTexel, vec2(-1.0,  1.0))) ||
            isOccupied(samplePartId(baseTexel, vec2( 1.0,  1.0)));
        if (hitRing1 && OutlineColor.a > 0.001) {
            fragColor = vec4(OutlineColor.rgb * OutlineColor.a, OutlineColor.a);
            return;
        }

        // 2. 外轮廓外侧 1px 暗墨轻衬边（4 邻域）：保证在白云/亮天空下轮廓依然清晰
        if (HaloColor.a > 0.001) {
            bool hitRing2 =
                isOccupied(samplePartId(baseTexel, vec2(-2.0,  0.0))) ||
                isOccupied(samplePartId(baseTexel, vec2( 2.0,  0.0))) ||
                isOccupied(samplePartId(baseTexel, vec2( 0.0, -2.0))) ||
                isOccupied(samplePartId(baseTexel, vec2( 0.0,  2.0)));
            if (hitRing2) {
                fragColor = vec4(HaloColor.rgb * HaloColor.a, HaloColor.a);
                return;
            }
        }

        discard;
    }

    // 3. Part 与 Part 之间的分界轮廓：只查右/下两邻域，保证接缝严格 1px 不双倍加粗
    if (PartOutlineColor.a > 0.001) {
        ivec2 rightId = samplePartId(baseTexel, vec2(1.0, 0.0));
        ivec2 downId = samplePartId(baseTexel, vec2(0.0, 1.0));
        bool partSeam =
            (isOccupied(rightId) && rightId != center) ||
            (isOccupied(downId) && downId != center);
        if (partSeam) {
            fragColor = vec4(PartOutlineColor.rgb * PartOutlineColor.a, PartOutlineColor.a);
            return;
        }
    }

    // 同一 Part 内部像素：直接透出底层 X-ray 透视
    discard;
}
