package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.Color;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 无边框单色 AUI 武器快切模板的无头解析与样式契约。
 *
 * <p>固定三条关键底线：模板不含 {@code <script>}（生产环境无 Rhino 依赖）、
 * 初始经 {@code mm-ws-hidden} 彻底隐藏、以及 {@code --mm-accent-rgb} 注入后单色主题变量正确解析。</p>
 */
class WeaponSelectorOverlayStyleTest {

    private static final Path TEMPLATE_DIR = Path.of(
            "src/main/resources/assets/apricityui/apricity/machine_max/weapon_selector");

    @Test
    void templateHasNoScriptAndResolvesHiddenAndMonochromeAccent() throws Exception {
        String html = Files.readString(TEMPLATE_DIR.resolve("weapon_selector.html"), StandardCharsets.UTF_8);
        String css = Files.readString(TEMPLATE_DIR.resolve("weapon_selector.css"), StandardCharsets.UTF_8);
        assertFalse(html.toLowerCase().contains("<script"), "快切页面必须保持纯 Java DOM 驱动，禁止包含 <script>");

        // 将外链样式表内联到无头测试文档，直接校验 AUI 解析与层叠结果
        String inlined = html.replace(
                "<link rel=\"stylesheet\" href=\"weapon_selector.css\">",
                "<style>" + css + "</style>");
        String key = "test://machine-max/weapon-selector-style.html";
        HTML.putTemple(key, inlined);
        Size.setViewportOverride(1280, 720);
        Document doc = null;
        try {
            doc = Document.create(key);
            assertNotNull(doc, "AUI 应能成功解析武器快切模板");
            Document activeDoc = doc;
            Document.runWithContext(activeDoc, () -> {
                activeDoc.commitStyleRecalc();
                activeDoc.commitRenderState();

                Element stage = activeDoc.getElementById("ws-stage");
                assertNotNull(stage, "模板必须包含 ws-stage 根节点");
                assertEquals("none", stage.getComputedStyle().display,
                        "初始携带 mm-ws-hidden 时舞台必须为 display: none");

                stage.getClassList().remove("mm-ws-hidden");
                activeDoc.body.setInlineStyleProperty("--mm-accent-rgb", "224, 160, 96");
                activeDoc.commitStyleRecalc();
                activeDoc.commitRenderState();

                assertNotEquals("none", stage.getComputedStyle().display,
                        "移除 mm-ws-hidden 后舞台应恢复显示");
                Element title = activeDoc.getElementById("ws-title");
                assertNotNull(title, "模板必须包含 ws-title");
                assertEquals(0xFFE0A060, Color.parse(title.getComputedStyle().color),
                        "注入 --mm-accent-rgb 后标题必须按单色主色渲染");
                assertNotNull(activeDoc.getElementById("ws-model"), "模板必须包含 3D 载体预览元素");
                assertNotNull(activeDoc.getElementById("ws-callout"), "模板必须包含 45° 绕行折线元素");

                Element slots = activeDoc.getElementById("ws-slots");
                assertNotNull(slots, "模板必须包含 ws-slots 容器");
                Element block = slots.appendChild(activeDoc.createElement("div"));
                Element item = block.appendChild(activeDoc.createElement("div"));
                assertTrue(block.isConnected(), "自顶向下 appendChild 返回的槽位块必须在树上");
                assertTrue(item.isConnected(), "自顶向下 appendChild 返回的武器条目必须在树上，否则折线层将跳过离树元素");
            });
        } finally {
            if (doc != null && !doc.isDisposed()) doc.remove();
            Size.clearViewportOverride();
        }
    }
}
