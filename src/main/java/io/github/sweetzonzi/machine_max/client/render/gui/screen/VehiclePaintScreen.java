package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.screen.ApricityScreen;
import io.github.sweetzonzi.machine_max.client.render.gui.element.VehicleModelElement;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPart;
import io.github.sweetzonzi.machine_max.common.mech.vehicle.VehicleCore;
import io.github.sweetzonzi.machine_max.common.menu.VehiclePaintMenu;
import io.github.sweetzonzi.machine_max.network.payload.assembly.VehiclePaintPayload;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.neoforged.neoforge.network.PacketDistributor;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

import java.util.*;

import static io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry.*;

/**
 * 喷漆罐打开的整车外观编辑器。AUI 负责布局和输入，{@link PaintDraft} 持有本地试色。
 * 只有应用和关闭会向服务端发送请求，浏览、对比和旋转车模均不写入实车。
 */
public final class VehiclePaintScreen extends ApricityScreen implements MenuAccess<VehiclePaintMenu> {
    private final VehiclePaintMenu menu;
    private final PaintDraft draft = new PaintDraft();
    private final Map<UUID, String> labels = new LinkedHashMap<>();
    private final Map<UUID, Element> rows = new LinkedHashMap<>();
    private final Map<UUID, Element> paintNames = new HashMap<>();
    private final Map<String, Element> choices = new LinkedHashMap<>();
    private final Map<String, VehicleModelElement> samples = new HashMap<>();
    private Document doc;
    private VehicleModelElement viewport;
    private VehicleCore car;
    private boolean waiting;
    private String message = "";

    /**
     * 客户端主线程建立非暂停界面，原版菜单模糊在绘制文档前执行。
     * @param menu 服务器绑定的涂装会话
     * @param inventory 玩家背包
     * @param title 菜单标题
     */
    public VehiclePaintScreen(VehiclePaintMenu menu, Inventory inventory, Component title) {
        super("machine_max/paint/editor.html");
        this.menu = menu;
        setPauseGame(false);
        setShowDefaultBackground(true);
    }

    /**
     * 客户端主线程访问当前会话。
     * @return 当前持有的无槽位菜单
     */
    @Override public VehiclePaintMenu getMenu() { return menu; }

    /**
     * 客户端主线程绑定载入或重建的页面，保留当前会话的选择与试涂。
     */
    @Override protected void init() {
        super.init();
        var current = getLinkedDocument();
        if (current == null || current.body == null || doc == current) return;
        doc = current;
        doc.body.addEventListener("load", event -> bind());
        bind();
    }

    /**
     * 渲染线程先提交世界与 HUD 批次，只对其执行原版菜单模糊。
     * @param graphics 当前 GUI 绘制上下文
     * @param mouseX 鼠标横坐标，GUI 像素
     * @param mouseY 鼠标纵坐标，GUI 像素
     * @param partialTick 帧插值
     */
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.flush();
        renderBlurredBackground(partialTick);
    }

    /**
     * 客户端主线程释放预览，并且只关闭本窗口持有的服务端容器。
     */
    @Override public void removed() {
        if (viewport != null) viewport.releaseMaintenanceSurface();
        samples.values().forEach(VehicleModelElement::releaseMaintenanceSurface);
        if (minecraft != null && minecraft.player != null && minecraft.player.containerMenu == menu) {
            if (minecraft.player.connection.getConnection().isConnected()) {
                // 空列表只结束当前会话，未提交的草稿留在客户端。
                PacketDistributor.sendToServer(new VehiclePaintPayload(menu.containerId, menu.session, List.of()));
            }
            minecraft.player.containerMenu = minecraft.player.inventoryMenu;
        }
        super.removed();
    }

    /**
     * 客户端主线程等待载具快照，处理回执和其他玩家的涂装广播。
     */
    @Override public void tick() {
        super.tick();
        if (minecraft.player == null || minecraft.player.containerMenu != menu || doc == null) {
            onClose();
            return;
        }
        var current = menu.target();
        if (current == null && car == null) return;
        if (car == null) {
            car = current;
            populate();
        }
        if (car != current || car.isRemoved) { onClose(); return; }
        if (viewport == null) return;
        var picked = viewport.takePickedPart();
        if (picked != null && labels.containsKey(picked) && !waiting) select(picked);
        if (draft.comparing() && GLFW.glfwGetMouseButton(minecraft.getWindow().getWindow(),
                GLFW.GLFW_MOUSE_BUTTON_LEFT) != GLFW.GLFW_PRESS) compare(false);
        boolean changed = false;
        for (var id : draft.parts()) {
            var part = car.findPart(id);
            if (part == null) { onClose(); return; }
            changed |= draft.sync(id, part.textureName);
        }
        var result = menu.takeResult();
        if (result != null) {
            if (result == VehiclePaintMenu.Result.CLOSED) { onClose(); return; }
            waiting = false;
            draft.discard();
            message = switch (result) {
                case CONFLICT -> PAINT_CONFLICT.component().getString();
                case INVALID -> PAINT_INVALID.component().getString();
                default -> "";
            };
            changed = true;
        }
        if (changed) {
            buildChoices();
            refresh();
        }
    }

    /**
     * 主线程给当前文档注册按钮事件。重复初始化同一个元素时避免重复监听。
     */
    private void bind() {
        if (!(element("preview") instanceof VehicleModelElement view) || view == viewport) return;
        if (viewport != null) viewport.releaseMaintenanceSurface();
        viewport = view;
        element("title").setTextContent(PAINT_TITLE.component().getString());
        element("scope").setTextContent(PAINT_SCOPE.component().getString());
        element("options").setTextContent(PAINT_OPTIONS.component().getString());
        element("hint").setTextContent(PAINT_VIEW.component().getString());
        element("status").setTextContent(PAINT_LOADING.component().getString());
        button("reset", PAINT_RESET.component(), () -> choose(null));
        button("discard", PAINT_DISCARD.component(), () -> {
            draft.discard();
            samples.values().forEach(VehicleModelElement::releaseMaintenanceSurface);
            message = "";
            refresh();
        });
        button("apply", PAINT_APPLY.component(), this::apply);
        var compare = element("compare");
        compare.setTextContent(PAINT_COMPARE.component().getString());
        compare.addEventListener("mousedown", event -> compare(true));
        compare.addEventListener("mouseup", event -> compare(false));
        if (car != null) buildRows();
    }

    /**
     * 主线程按部件名、变体和实例标识排序。同名件按稳定顺序编号以便独立定位。
     */
    private void populate() {
        List<RegularPart> parts = car.partMap.values().stream().filter(p -> p.variant.textures.size() > 1)
                .sorted(Comparator.comparing((RegularPart p) -> p.name).thenComparing(p -> p.variantName)
                        .thenComparing(p -> p.uuid)).toList();
        Map<String, Integer> counts = new HashMap<>();
        String vehicleName = Component.translatable(car.name).getString();
        for (var part : parts) {
            String label = Component.translatable(part.name).getString();
            if (!vehicleName.isBlank() && label.startsWith(vehicleName + " ")) {
                label = label.substring(vehicleName.length()).stripLeading();
            }
            labels.put(part.uuid, label);
            counts.merge(label, 1, Integer::sum);
            draft.add(part.uuid, part.variant.textures.keySet(), part.textureName);
        }
        var numbers = new HashMap<String, Integer>();
        labels.replaceAll((id, name) -> counts.get(name) == 1 ? name
                : name + " #" + numbers.merge(name, 1, Integer::sum));
        if (viewport != null) buildRows();
    }

    /**
     * 主线程只在首次加载和页面重建时生成左栏，整车入口独立于可滚动列表。
     */
    private void buildRows() {
        viewport.setPaintPreview(car, draft, null);
        element("vehicle").setTextContent(Component.translatable(car.name).getString());
        rows.clear();
        paintNames.clear();
        var container = element("parts");
        container.setInnerHTML("");
        var whole = element("whole");
        rows.put(null, whole);
        whole.setTextContent(PAINT_WHOLE.component().getString());
        whole.addEventListener("click", event -> select(null));
        labels.forEach((id, name) -> {
            var row = append(container, "button", "part", "");
            append(row, "div", "part-name", name);
            paintNames.put(id, append(row, "div", "minor", ""));
            row.addEventListener("mouseenter", event -> viewport.highlightPaintParts(Set.of(id)));
            row.addEventListener("mouseleave", event -> viewport.highlightPaintParts(Set.of()));
            row.addEventListener("click", event -> select(id));
            rows.put(id, row);
        });
        buildChoices();
        refresh();
    }

    /**
     * 主线程为当前范围生成缩略图和译名。重名涂装列明实际适用件。
     */
    private void buildChoices() {
        viewport.highlightPaintParts(Set.of());
        var container = element("finishes");
        container.setInnerHTML("");
        choices.clear();
        samples.clear();
        var keys = draft.choices();
        var names = new HashMap<String, String>();
        for (String key : keys) names.put(key, Component.translatable(key).getString());
        for (String key : keys) {
            var row = append(container, "button", "finish", "");
            var model = append(row, "machinemax-vehicle-model", "sample", "");
            if (model instanceof VehicleModelElement thumb) {
                thumb.setPaintPreview(car, draft, key);
                samples.put(key, thumb);
            }
            String name = names.get(key);
            append(row, "div", "name", name);
            if (draft.selected() == null) {
                append(row, "div", "minor", PAINT_COVERS.component(draft.coverage(key), labels.size()).getString());
                if (Collections.frequency(names.values(), name) > 1) {
                    var matches = new StringJoiner(" · ");
                    var targets = new HashSet<UUID>();
                    labels.forEach((id, label) -> {
                        var part = car.findPart(id);
                        if (part != null && part.variant.textures.containsKey(key)) {
                            matches.add(label);
                            targets.add(id);
                        }
                    });
                    append(row, "div", "minor", matches.toString());
                    row.addEventListener("mouseenter", event -> viewport.highlightPaintParts(targets));
                    row.addEventListener("mouseleave", event -> viewport.highlightPaintParts(Set.of()));
                }
            }
            row.addEventListener("click", event -> choose(key));
            choices.put(key, row);
        }
    }

    /**
     * 主线程切换范围，保留每一件的草稿。
     * @param id 单件标识，空值回到整车
     */
    private void select(@Nullable UUID id) {
        if (waiting || car == null || Objects.equals(id, draft.selected())) return;
        draft.select(id);
        message = "";
        buildChoices();
        element("finishes").setScrollTop(0);
        refresh();
    }

    /**
     * 主线程仅改动本地草稿。
     * @param key 所选完整键，空值恢复当前范围的默认值
     */
    private void choose(@Nullable String key) {
        if (waiting || car == null) return;
        draft.choose(key);
        // 整车候选图中不支持该候选色的部件沿用草稿，试色后只刷新这些局部覆盖的缩略图。
        if (draft.selected() == null) {
            samples.forEach((sample, thumb) -> {
                if (draft.coverage(sample) < labels.size()) thumb.releaseMaintenanceSurface();
            });
        }
        message = "";
        refresh();
    }

    /**
     * 主线程按住时显示实车，松开恢复草稿。
     * @param held 对比按钮的按压状态
     */
    private void compare(boolean held) {
        if (car == null || waiting || held == draft.comparing() || held && draft.count() == 0) return;
        draft.compare(held);
        refresh();
    }

    /**
     * 主线程只发送本次变化集。在回执到达前禁止重复提交。
     */
    private void apply() {
        if (waiting || draft.count() == 0 || draft.count() > VehiclePaintMenu.MAX_EDITS) return;
        waiting = true;
        draft.compare(false);
        PacketDistributor.sendToServer(new VehiclePaintPayload(menu.containerId, menu.session, draft.changes()));
        refresh();
    }

    /**
     * 主线程更新列表选中状态、当前外观和实际变化计数，保留滚动位置与相机。
     */
    private void refresh() {
        String whole = PAINT_WHOLE.component().getString();
        String mixed = PAINT_MIXED.component().getString();
        String active = draft.current();
        String scope = labels.getOrDefault(draft.selected(), whole);
        element("caption").setTextContent((draft.comparing() ? PAINT_ORIGINAL.component().getString() : scope)
                + "  /  " + (active == null ? mixed : Component.translatable(active).getString()));
        rows.forEach((id, row) -> {
            boolean selected = Objects.equals(id, draft.selected());
            boolean edited = !draft.comparing() && (id == null ? draft.count() != 0 : draft.changed(id));
            row.setClassName("part" + (selected ? " selected" : "") + (edited ? " edited" : ""));
            if (id != null) {
                var label = paintNames.get(id);
                label.setClassName(edited ? "minor edited" : "minor");
                label.setTextContent((edited ? "• " : "") + Component.translatable(draft.preview(id)).getString());
            }
            row.setDisabled(waiting);
        });
        choices.forEach((key, row) -> {
            row.setClassName("finish" + (key.equals(active) ? " selected" : ""));
            row.setDisabled(waiting);
        });
        int count = draft.count();
        boolean excessive = count > VehiclePaintMenu.MAX_EDITS;
        element("status").setTextContent(waiting ? PAINT_WAITING.component().getString()
                : !message.isEmpty() ? message : excessive ? PAINT_LIMIT.component(VehiclePaintMenu.MAX_EDITS).getString()
                : PAINT_PENDING.component(count).getString());
        element("apply").setDisabled(waiting || count == 0 || excessive);
        element("discard").setDisabled(waiting || count == 0);
        element("compare").setDisabled(waiting || count == 0);
        element("reset").setDisabled(waiting);
    }

    /**
     * 主线程绑定固定操作按钮。
     * @param id 页面元素标识
     * @param label 按钮译文
     * @param action 按下时执行的本地操作
     */
    private void button(String id, Component label, Runnable action) {
        var button = element(id);
        button.setTextContent(label.getString());
        button.addEventListener("click", event -> {
            if (!button.isDisabled() && car != null && !waiting) action.run();
        });
    }

    /**
     * 主线程查找编辑器文档中的固定元素。
     * @param id 页面内唯一标识
     * @return 对应的 AUI 元素
     */
    private Element element(String id) { return doc.getElementById(id); }

    /**
     * 主线程追加元素，译文和自定义部件名只作纯文本写入。
     * @param parent 父元素
     * @param tag 已注册标签
     * @param style 样式类名
     * @param text 显示文本
     * @return 文档实际挂接的元素
     */
    private Element append(Element parent, String tag, String style, String text) {
        var node = doc.createElement(tag);
        node.setClassName(style);
        if (!text.isEmpty()) node.setTextContent(text);
        return parent.appendChild(node);
    }
}
