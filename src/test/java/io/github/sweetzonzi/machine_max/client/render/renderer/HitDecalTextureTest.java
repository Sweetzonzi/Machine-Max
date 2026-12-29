package io.github.sweetzonzi.machine_max.client.render.renderer;

import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.machine_max.common.mech.part.attr.MaterialAttr.MaterialVisualAttr;
import io.github.sweetzonzi.machine_max.testing.ContentFiles;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.Map;

import static io.github.sweetzonzi.ballistics_framework.api.PenetrationResult.*;
import static io.github.sweetzonzi.machine_max.common.mech.part.attr.HitDecalStyle.DEFAULT;
import static org.junit.jupiter.api.Assertions.*;

class HitDecalTextureTest {
    /**
     * 测试线程从第一方材料定义收集两档纹理，跨内容包检查实际可解码的 PNG 及其透明、可见像素。
     *
     * @throws IOException 无法读取内容或贴图时抛出
     */
    @Test
    void materialTexturesHaveVisibleInkAndTransparentBackground() throws IOException {
        var ids = new HashSet<ResourceLocation>();
        for (var file : ContentFiles.jsonTreeInEveryNamespace("materials")) {
            var visual = ContentFiles.json(file).get("visual");
            if (visual == null) continue;
            var attr = MaterialVisualAttr.CODEC.parse(JsonOps.INSTANCE, visual)
                    .getOrThrow(error -> new IllegalArgumentException(file + " " + error));
            for (var style : attr.hitDecals().values()) {
                style.texture().ifPresent(ids::add);
                style.largeTexture().ifPresent(ids::add);
            }
        }
        assertFalse(ids.isEmpty(), "内置材料应提供弹痕图案");
        try (var files = Files.list(ContentFiles.PACKS)) {
            var packs = files.filter(Files::isDirectory).toList();
            for (var id : ids) {
                var path = packs.stream().map(pack -> pack.resolve(id.getNamespace()).resolve(id.getPath()))
                        .filter(Files::isRegularFile).findFirst().orElseThrow(() -> new AssertionError(id));
                var image = ImageIO.read(path.toFile());
                assertNotNull(image, id.toString());
                boolean visible = false;
                boolean clear = false;
                for (int y = 0; y < image.getHeight(); y++) {
                    for (int x = 0; x < image.getWidth(); x++) {
                        int alpha = image.getRGB(x, y) >>> 24;
                        visible |= alpha > 0;
                        clear |= alpha == 0;
                    }
                }
                assertTrue(visible && clear, id.toString());
            }
        }
    }

    /** 测试线程检查短边分档边界，以及缺省金属配置中跳弹和挡停的共用图案。 */
    @Test
    void caliberAndPenetrationSelectFourDistinctTextures() {
        assertEquals("machine_max:textures/decals/penetration_8.png", DEFAULT.textureFor(PENETRATED, .249).toString());
        assertEquals("machine_max:textures/decals/penetration_16.png", DEFAULT.textureFor(PENETRATED, .25).toString());
        assertEquals("machine_max:textures/decals/impact_8.png", DEFAULT.textureFor(BLOCKED, .249).toString());
        assertEquals("machine_max:textures/decals/impact_16.png", DEFAULT.textureFor(BLOCKED, .25).toString());
        assertEquals(DEFAULT.textureFor(BLOCKED, .249), DEFAULT.textureFor(RICOCHET, .249));
        assertEquals(DEFAULT.textureFor(BLOCKED, .25), DEFAULT.textureFor(RICOCHET, .25));
    }

    /**
     * 测试线程从打包资源中读取实际选中的四张 PNG，校验目录、分辨率与透明通道。
     * @throws IOException PNG 读取失败。
     */
    @Test
    void builtinProvidesEachPixelSizeDirectly() throws IOException {
        var sizes = Map.of(DEFAULT.textureFor(PENETRATED, .12), 8, DEFAULT.textureFor(PENETRATED, .4), 16,
                DEFAULT.textureFor(BLOCKED, .12), 8, DEFAULT.textureFor(BLOCKED, .4), 16);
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
