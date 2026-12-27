package io.github.sweetzonzi.machine_max.client.render.renderer;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.util.Map;

import static io.github.sweetzonzi.ballistics_framework.api.PenetrationResult.*;
import static io.github.sweetzonzi.machine_max.client.render.renderer.VehicleHitDecals.textureFor;
import static org.junit.jupiter.api.Assertions.*;

class HitDecalTextureTest {
    /** 测试线程检查短边分档边界，以及跳弹和挡停的共用图案。 */
    @Test
    void caliberAndPenetrationSelectFourDistinctTextures() {
        assertEquals("machine_max:textures/decals/penetration_8.png", textureFor(PENETRATED, .249).toString());
        assertEquals("machine_max:textures/decals/penetration_16.png", textureFor(PENETRATED, .25).toString());
        assertEquals("machine_max:textures/decals/impact_8.png", textureFor(BLOCKED, .249).toString());
        assertEquals("machine_max:textures/decals/impact_16.png", textureFor(BLOCKED, .25).toString());
        assertEquals(textureFor(BLOCKED, .249), textureFor(RICOCHET, .249));
        assertEquals(textureFor(BLOCKED, .25), textureFor(RICOCHET, .25));
    }

    /**
     * 测试线程从打包资源中读取实际选中的四张 PNG，校验目录、分辨率与透明通道。
     * @throws IOException PNG 读取失败。
     */
    @Test
    void builtinProvidesEachPixelSizeDirectly() throws IOException {
        var sizes = Map.of(textureFor(PENETRATED, .12), 8, textureFor(PENETRATED, .4), 16,
                textureFor(BLOCKED, .12), 8, textureFor(BLOCKED, .4), 16);
        for (var entry : sizes.entrySet()) {
            var key = entry.getKey();
            var path = "/spark_modules/Machine-Max_Builtin/" + key.getNamespace() + "/" + key.getPath();
            try (var stream = getClass().getResourceAsStream(path)) {
                assertNotNull(stream, path);
                var image = ImageIO.read(stream);
                assertNotNull(image, path);
                assertEquals(entry.getValue().intValue(), image.getWidth(), path);
                assertEquals(entry.getValue().intValue(), image.getHeight(), path);
                assertTrue(image.getColorModel().hasAlpha(), path);
            }
        }
    }
}
