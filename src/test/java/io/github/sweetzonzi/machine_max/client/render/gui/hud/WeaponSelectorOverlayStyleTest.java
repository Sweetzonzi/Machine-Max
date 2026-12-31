package io.github.sweetzonzi.machine_max.client.render.gui.hud;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.layout.Position;
import com.sighs.apricityui.layout.Size;
import com.sighs.apricityui.parser.Color;
import com.sighs.apricityui.parser.HTML;
import io.github.sweetzonzi.machine_max.client.render.gui.element.WeaponSelectorPreviewState;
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
                // html/body 必须声明 pointer-events: none，隐藏态绝不得命中任意坐标以防误拦截 GUI 鼠标点击
                assertNull(activeDoc.hitTest(new Position(640, 360)),
                        "隐藏态屏幕中央不得命中任何元素");
                assertNull(activeDoc.hitTest(new Position(160, 360)),
                        "隐藏态左侧区域不得命中任何元素");
                assertFalse(activeDoc.interceptsMouseEventsAt(new Position(640, 360)),
                        "隐藏态绝不得拦截鼠标事件");

                stage.getClassList().remove("mm-ws-hidden");
                activeDoc.body.setInlineStyleProperty("--mm-accent-rgb", "224, 160, 96");
                activeDoc.commitStyleRecalc();
                activeDoc.commitRenderState();

                assertNotEquals("none", stage.getComputedStyle().display,
                        "移除 mm-ws-hidden 后舞台应恢复显示");
                assertNull(activeDoc.hitTest(new Position(640, 360)),
                        "打开态中央留空区不得被 html/body/ws-stage 命中");
                assertNotNull(activeDoc.hitTest(new Position(160, 360)),
                        "打开态左侧武器交互区应可正常命中鼠标事件");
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

                // 校验 4 档渐进耐久 CSS 类在左侧卡片及弹药徽章上各自解析出对应的渐进警示色
                item.getClassList().add("ws-item");
                Element ammo = item.appendChild(activeDoc.createElement("span"));
                ammo.getClassList().add("ws-ammo");
                int[] expectedColors = {0xFFEED858, 0xFFE8862E, 0xFFDC3F3A, 0xFF9E1928};
                String[] faultClasses = {"is-light-damage", "is-damaged", "is-critical", "is-destroyed"};
                for (int i = 0; i < faultClasses.length; i++) {
                    for (String c : faultClasses) item.getClassList().remove(c);
                    item.getClassList().add(faultClasses[i]);
                    activeDoc.commitStyleRecalc();
                    activeDoc.commitRenderState();
                    String resolved = (i == 3)
                            ? ammo.getComputedStyle().backgroundColor
                            : ammo.getComputedStyle().color;
                    assertEquals(expectedColors[i], Color.parse(resolved),
                            "耐久类 " + faultClasses[i] + " 应映射至对应渐进警示色");
                }

                Element grid = slots.appendChild(activeDoc.createElement("div"));
                grid.setAttribute("class", "ws-device-grid");
                Element[] toggles = new Element[4];
                for (int i = 0; i < toggles.length; i++) {
                    toggles[i] = grid.appendChild(activeDoc.createElement("div"));
                    toggles[i].setAttribute("class", "ws-item ws-device");
                }
                Element axis = grid.appendChild(activeDoc.createElement("div"));
                axis.setAttribute("class", "ws-item ws-device ws-axis");
                for (boolean hover : new boolean[]{false, true, false}) {
                    axis.setHover(hover);
                    activeDoc.commitStyleRecalc();
                    activeDoc.commitRenderState();
                    var bounds = grid.getBoundingClientRect();
                    assertTrue(bounds.width > 0);
                    assertEquals(toggles[0].getBoundingClientRect().y, toggles[2].getBoundingClientRect().y,
                            0.1, "三个紧凑开关应同排");
                    assertTrue(toggles[3].getBoundingClientRect().y > toggles[2].getBoundingClientRect().y);
                    assertTrue(axis.getBoundingClientRect().y > toggles[3].getBoundingClientRect().y);
                    assertEquals(bounds.width, axis.getBoundingClientRect().width, 0.1, "滑条悬停前后均独占整行");
                }
            });
        } finally {
            if (doc != null && !doc.isDisposed()) doc.remove();
            Size.clearViewportOverride();
        }
    }

    @Test
    void progressiveDurabilityRampAndHealthByteEncodingAreMonotonicAndExact() {
        int white = WeaponSelectorPreviewState.DEFAULT_ACCENT_RGB;
        assertEquals(white, WeaponSelectorPreviewState.durabilityRgb(1.0f, white), "满血应严格维持单色主色");
        assertEquals(WeaponSelectorPreviewState.SLIGHT_DAMAGE_RGB,
                WeaponSelectorPreviewState.durabilityRgb(0.9989f, white), "微损起点应立即转为淡黄，与满血拉开区分");
        assertEquals(WeaponSelectorPreviewState.LIGHT_DAMAGE_RGB,
                WeaponSelectorPreviewState.durabilityRgb(0.75f, white), "75% 应落于明黄");
        assertEquals(WeaponSelectorPreviewState.MODERATE_DAMAGE_RGB,
                WeaponSelectorPreviewState.durabilityRgb(0.50f, white), "50% 应落于橙黄");
        assertEquals(WeaponSelectorPreviewState.HEAVY_DAMAGE_RGB,
                WeaponSelectorPreviewState.durabilityRgb(0.25f, white), "25% 应落于鲜红");
        assertEquals(WeaponSelectorPreviewState.DESTROYED_RED_RGB,
                WeaponSelectorPreviewState.durabilityRgb(0.0f, white), "0% / 损毁应落于深红");

        assertEquals(255, WeaponSelectorPreviewState.encodeHealthByte(1.0f), "满血独占 B=255");
        assertEquals(0, WeaponSelectorPreviewState.encodeHealthByte(0.0f), "损毁独占 B=0");
        int b99 = WeaponSelectorPreviewState.encodeHealthByte(0.99f);
        int b75 = WeaponSelectorPreviewState.encodeHealthByte(0.75f);
        int b50 = WeaponSelectorPreviewState.encodeHealthByte(0.50f);
        int b25 = WeaponSelectorPreviewState.encodeHealthByte(0.25f);
        int b01 = WeaponSelectorPreviewState.encodeHealthByte(0.01f);
        assertTrue(0 < b01 && b01 < b25 && b25 < b50 && b50 < b75 && b75 < b99 && b99 < 255,
                "受损区间编码应严格单调落于 1..254");
    }

    @Test
    void animationStateProgressesSmoothlyAndResetsAlongShortestArc() {
        WeaponSelectorPreviewState state = new WeaponSelectorPreviewState();
        state.applyAutoPreset(io.github.sweetzonzi.machine_max.client.render.gui.element.WeaponSelectorGeometry.ViewPreset.TOP);
        long t0 = 1_000_000_000L;
        state.markOpened(t0);
        assertEquals(0f, state.openProgress(t0), 1e-4f);
        assertTrue(state.renderZoom(t0) < 0.95f, "打开瞬间应从略缩状态推近");
        assertEquals(1f, state.openProgress(t0 + WeaponSelectorPreviewState.OPEN_ANIM_DURATION_NS), 1e-4f);
        assertEquals(1f, state.renderZoom(t0 + WeaponSelectorPreviewState.OPEN_ANIM_DURATION_NS), 1e-4f);

        // 拖拽至 350°（距 0° 最短弧为 +10°）后双击复位，应走最短弧平滑回到 0°
        state.orbit(-10.0 / 0.75, -20.0 / 0.65);
        long r0 = t0 + 500_000_000L;
        state.resetView(r0);
        state.stepFrame(r0 + WeaponSelectorPreviewState.RESET_ANIM_DURATION_NS / 2);
        assertTrue(Math.abs(WeaponSelectorPreviewState.shortestAngleDelta(state.yaw(), 0f)) < 5f,
                "双击复位应沿最短角路径平滑逼近目标角");
        state.stepFrame(r0 + WeaponSelectorPreviewState.RESET_ANIM_DURATION_NS);
        assertEquals(0f, state.yaw(), 1e-3f);
        assertEquals(84f, state.pitch(), 1e-3f);
        assertEquals(1f, state.zoom(), 1e-3f);
    }
}
