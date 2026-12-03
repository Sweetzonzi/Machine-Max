package io.github.sweetzonzi.machine_max.client.render.gui.screen;

import com.sighs.apricityui.render.Base;
import com.sighs.apricityui.spi.AuiServices;
import io.github.sweetzonzi.machine_max.MachineMax;
import io.github.sweetzonzi.machine_max.client.render.gui.element.MaintenancePreview;
import io.github.sweetzonzi.machine_max.common.menu.ItemStorageSubsystemMenu;
import io.github.sweetzonzi.machine_max.datagen.MMLanguageRegistry;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import org.lwjgl.glfw.GLFW;

import static io.github.sweetzonzi.machine_max.client.render.gui.screen.StorageScreenLayout.HOTBAR_GAP;
import static io.github.sweetzonzi.machine_max.client.render.gui.screen.StorageScreenLayout.PITCH;
import static io.github.sweetzonzi.machine_max.client.render.gui.screen.StorageScreenLayout.SLOT_SIZE;

/** 原版储物菜单的两栏界面；隐藏格只移出客户端视区，库存顺序保持固定。 */
public final class ItemStorageSubsystemScreen extends AbstractContainerScreen<ItemStorageSubsystemMenu> {
    private static final int PANEL = 0xD0101414;
    private static final int DIVIDER = 0x48C9D4CC;
    private static final int TEXT = 0xFFF1F3EF;
    private static final int MUTED = 0xFFB4BDB6;
    private static final int ACCENT = 0xFFEF4242;
    private static final int HIDDEN = -4096;
    private final MaintenancePreview preview = new MaintenancePreview();
    private StorageScreenLayout layout;
    private int firstRow;
    private int firstColumn;
    private Drag drag = Drag.NONE;
    private int capturedButton = -1;
    private double scrollbarGrab;
    private long previewClick;
    private boolean reportedPreviewFailure;

    private enum Drag { NONE, VERTICAL, HORIZONTAL, MODEL }

    /**
     * 创建储物屏幕；物品操作由菜单处理。
     * @param menu 原版储物菜单
     * @param inventory 本地玩家背包
     * @param title 子系统显示名
     */
    public ItemStorageSubsystemScreen(ItemStorageSubsystemMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
    }

    /** 重排视区时丢弃旧拖拽的临时目标，保留鼠标物品和两个滚动偏移。 */
    @Override
    protected void init() {
        imageWidth = width;
        imageHeight = height;
        super.init();
        layout = StorageScreenLayout.fit(width, height, menu.getContainerRows(), menu.getContainerColumns());
        drag = Drag.NONE;
        capturedButton = -1;
        previewClick = 0;
        isQuickCrafting = false;
        quickCraftSlots.clear();
        positionSlots();
    }

    /** 更新原版槽位的显示坐标和命中位置，不重建槽位或调整菜单编号。 */
    private void positionSlots() {
        firstRow = Math.clamp(firstRow, 0, menu.getContainerRows() - layout.rows());
        int columns = menu.getContainerColumns();
        firstColumn = Math.clamp(firstColumn, 0, columns - layout.columns());
        int capacity = menu.getContainer().getContainerSize();
        for (int i = 0; i < capacity; i++) {
            Slot slot = menu.getSlot(i);
            int row = i / columns - firstRow;
            int column = i % columns - firstColumn;
            // 原版按坐标命中；把隐藏格同时移出横纵轴，不改 isActive 或快移资格。
            boolean visible = row >= 0 && row < layout.rows() && column >= 0 && column < layout.columns();
            slot.x = visible ? layout.cargo().x() + column * PITCH + 1 : HIDDEN;
            slot.y = visible ? layout.cargo().y() + row * PITCH + 1 : HIDDEN;
        }
        for (int i = 0; i < 36; i++) {
            Slot slot = menu.getSlot(capacity + i);
            slot.x = layout.player().x() + (i % 9) * PITCH + 1;
            slot.y = layout.player().y() + (i / 9) * PITCH + (i >= 27 ? HOTBAR_GAP : 0) + 1;
        }
        hoveredSlot = null;
    }

    /**
     * 先套用原版模糊，再绘制储物面板；槽位和鼠标物品由原版在上层绘制。
     * @param graphics 界面绘制上下文
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     * @param partialTick 帧插值
     */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.flush();
        renderBlurredBackground(partialTick);
        graphics.fill(0, 0, width, height, 0x30101616);
        // 覆写容器背景后，需显式接回原本由它调用的 renderBg。
        renderBg(graphics, partialTick, mouseX, mouseY);
        // 先提交背景和预览，再丢弃 HUD、模糊过程及底板留下的深度。
        // 原版随后绘制物品、堆叠数和鼠标物品，只与容器自己的前景比较深度。
        graphics.flush();
        AuiServices.render().clearDepthBuffer();
    }

    /**
     * 复用原版槽位、光标物品和提示的层级。
     * @param graphics 界面绘制上下文
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     * @param partialTick 帧插值
     */
    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        renderTooltip(graphics, mouseX, mouseY);
    }

    /**
     * 标题由背景层和容量一起绘制，保留原版槽位层。
     * @param graphics 界面绘制上下文
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     */
    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {}

    /**
     * 绘制标题、分区和右栏；只在预览范围内绘制车体及引线。
     * @param graphics 界面绘制上下文
     * @param partialTick 帧插值
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     */
    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        var masthead = layout.title();
        drawBand(graphics, masthead);
        int titleX = masthead.x() + 6;
        int titleY = masthead.y() + 3;
        graphics.fill(masthead.x(), masthead.y(), masthead.x() + 2, masthead.y() + masthead.height(), ACCENT);
        String heading = MMLanguageRegistry.GUI_STORAGE_TITLE.translated().getString();
        graphics.drawString(font, heading, titleX, titleY, TEXT, false);
        if (!heading.equals(title.getString())) {
            int nameX = titleX + font.width(heading) + 6;
            drawFitted(graphics, title.getString(), nameX, titleY, masthead.x() + masthead.width() - nameX - 4, MUTED);
        }

        int capacity = menu.getContainer().getContainerSize();
        int occupied = 0;
        for (int i = 0; i < menu.slots.size(); i++) {
            Slot slot = menu.getSlot(i);
            if (i < capacity && slot.hasItem()) occupied++;
            if (slot.x != HIDDEN) drawSlotSkin(graphics, slot, mouseX, mouseY, i - capacity - 26);
        }
        var cargoHeader = layout.cargoHeader();
        drawBand(graphics, cargoHeader);
        drawCargoTitle(graphics, cargoHeader, occupied, capacity);
        drawLabeledBand(graphics, layout.playerHeader(), Component.translatable("container.inventory"));
        drawScrollbar(graphics, layout.vertical(), true, mouseX, mouseY);
        drawScrollbar(graphics, layout.horizontal(), false, mouseX, mouseY);

        var area = layout.preview();
        if (area.width() == 0) return;
        drawLabeledBand(graphics, layout.previewHeader(), MMLanguageRegistry.GUI_AI_RELATIONS_DEVICE.translated());
        graphics.fill(area.x(), area.y(), area.x() + area.width(), area.y() + area.height(), 0x9E000000);
        if (!drawPreview(graphics, area, partialTick)) {
            var message = font.plainSubstrByWidth(MMLanguageRegistry.GUI_STORAGE_PREVIEW_UNAVAILABLE.translated().getString(), area.width() - 8);
            graphics.drawCenteredString(font, message, area.x() + area.width() / 2, area.y() + area.height() / 2 - 4, MUTED);
        }
    }

    /**
     * 在客户端渲染线程绘制与对应内容同宽的标题底板，用细线收边。
     * @param graphics 界面绘制上下文
     * @param area 标题区域，单位为 GUI 像素
     */
    private void drawBand(GuiGraphics graphics, StorageScreenLayout.Area area) {
        int right = area.x() + area.width();
        int bottom = area.y() + area.height();
        graphics.fill(area.x(), area.y(), right, bottom, PANEL);
        graphics.fill(area.x(), bottom - 1, right, bottom, DIVIDER);
    }

    /**
     * 在客户端渲染线程绘制能放进带宽的字形，不依靠裁剪切割文字。
     * @param graphics 界面绘制上下文
     * @param text 已本地化的标题
     * @param x 文字左缘的 GUI 横坐标
     * @param y 文字顶部的 GUI 纵坐标
     * @param width 可用宽度；小于或等于零时不绘制
     * @param color 文字的 ARGB 颜色
     */
    private void drawFitted(GuiGraphics graphics, String text, int x, int y, int width, int color) {
        if (width > 0) graphics.drawString(font, font.plainSubstrByWidth(text, width), x, y, color, false);
    }

    /**
     * 在客户端渲染线程绘制没有容量读数的分区标题带。
     * @param graphics 界面绘制上下文
     * @param area 标题区域，单位为 GUI 像素
     * @param label 标题组件
     */
    private void drawLabeledBand(GuiGraphics graphics, StorageScreenLayout.Area area, Component label) {
        drawBand(graphics, area);
        drawFitted(graphics, label.getString(), area.x() + 4, area.y() + 2, area.width() - 8, TEXT);
    }

    /**
     * 在客户端渲染线程右对齐容量读数；极窄格网缩小读数并省略放不下的标题。
     * @param graphics 界面绘制上下文
     * @param area 储物标题区域，单位为 GUI 像素
     * @param occupied 所有已占用的储物槽数，包含未显示的格子
     * @param capacity 储物槽总数
     */
    private void drawCargoTitle(GuiGraphics graphics, StorageScreenLayout.Area area, int occupied, int capacity) {
        String count = occupied + " / " + capacity;
        String label = MMLanguageRegistry.GUI_STORAGE_SLOTS.translated().getString();
        int countWidth = font.width(count);
        int right = area.x() + area.width() - 3;
        float scale = Math.min(1f, (area.width() - 6f) / countWidth);
        if (font.width(label) + countWidth + 11 <= area.width()) {
            graphics.drawString(font, label, area.x() + 4, area.y() + 2, TEXT, false);
        }
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(right - countWidth * scale, area.y() + (area.height() - font.lineHeight * scale) / 2f, 0f);
        pose.scale(scale, scale, 1f);
        graphics.drawString(font, count, 0, 0, TEXT, false);
        pose.popPose();
    }

    /**
     * 预览缺席或绘制出错时仅降级右栏，不阻断原版库存界面。
     * @param graphics 界面绘制上下文
     * @param area 预览裁剪区
     * @param partialTick 帧插值
     * @return 是否绘制了预览
     */
    private boolean drawPreview(GuiGraphics graphics, StorageScreenLayout.Area area, float partialTick) {
        var target = menu.clientTarget();
        if (target == null) return false;
        // 切换目标或裁剪前先提交底板，否则延迟的 GUI 批次会盖住车体和引线。
        graphics.flush();
        graphics.enableScissor(area.x(), area.y(), area.x() + area.width(), area.y() + area.height());
        var render = AuiServices.render();
        try (var ignored = render.pushFilterRenderState()) {
            // 车体的遮挡在离屏目标内计算；合成、引线与读数不参与主目标的深度比较。
            Base.pushDepthTest(false);
            try {
                render.disableDepthTest();
                render.setDepthMask(false);
                render.setShaderColor(1f, 1f, 1f, 1f);
                return preview.draw(graphics.pose(), target, partialTick, area.x(), area.y(), area.width(), area.height(),
                        (float) minecraft.getWindow().getGuiScale());
            } finally {
                try {
                    Base.commitDraws();
                } finally {
                    Base.popDepthTest();
                }
            }
        } catch (RuntimeException failure) {
            if (!reportedPreviewFailure) {
                reportedPreviewFailure = true;
                MachineMax.LOGGER.warn("储物预览绘制失败", failure);
            }
            return false;
        } finally {
            graphics.disableScissor();
        }
    }

    /**
     * 背景与物品分层；原版仍负责物品、叠堆数、耐久和分堆预览。
     * @param graphics 界面绘制上下文
     * @param slot 此次绘制的真实菜单槽
     */
    @Override
    protected void renderSlot(GuiGraphics graphics, Slot slot) {
        if (slot.x != HIDDEN) super.renderSlot(graphics, slot);
    }

    /**
     * 在客户端渲染线程绘制单格底板和四角，随后由容器绘制格内物品。
     * @param graphics 界面绘制上下文
     * @param slot 可见的真实菜单槽
     * @param mouseX 鼠标的 GUI 横坐标
     * @param mouseY 鼠标的 GUI 纵坐标
     * @param hotbarKey 快捷栏位置，1 至 9；其他值不绘制编号
     */
    private void drawSlotSkin(GuiGraphics graphics, Slot slot, int mouseX, int mouseY, int hotbarKey) {
        int x = slot.x - 1, y = slot.y - 1;
        boolean hover = mouseX >= x && mouseX < x + SLOT_SIZE && mouseY >= y && mouseY < y + SLOT_SIZE;
        boolean occupied = slot.hasItem();
        graphics.fill(x, y, x + SLOT_SIZE, y + SLOT_SIZE, hover ? 0xCF35433E : occupied ? 0xE0172020 : 0xAC0D1314);
        int edge = hover ? 0xFFE4F0E6 : occupied ? 0x8CCFDBD0 : 0x6EC5D0C4;
        int corner = SLOT_SIZE - 3;
        for (int dx = 0; dx <= corner; dx += corner) {
            for (int dy = 0; dy <= corner; dy += corner) {
                int a = x + dx + 1, b = y + dy + 1;
                graphics.fill(dx == 0 ? a : a - 2, b, dx == 0 ? a + 3 : a + 1, b + 1, edge);
                graphics.fill(a, dy == 0 ? b + 1 : b - 2, a + 1, dy == 0 ? b + 3 : b, edge);
            }
        }
        if (hotbarKey >= 1 && hotbarKey <= 9) {
            var pose = graphics.pose();
            pose.pushPose();
            pose.translate(x + 2, y + 3, 0f);
            pose.scale(0.67f, 0.67f, 1f);
            graphics.drawString(font, Integer.toString(hotbarKey), 0, 0, 0xAACAD2C5, false);
            pose.popPose();
        }
    }

    /**
     * 根据可见格数绘制对应比例的滚动柄。
     * @param graphics 界面绘制上下文
     * @param area 滚动条轨道
     * @param vertical 是否沿纵轴
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     */
    private void drawScrollbar(GuiGraphics graphics, StorageScreenLayout.Area area, boolean vertical, int mouseX, int mouseY) {
        if (area.width() == 0) return;
        int visible = vertical ? layout.rows() : layout.columns();
        int total = vertical ? menu.getContainerRows() : menu.getContainerColumns();
        int length = vertical ? area.height() : area.width();
        int thumb = thumbLength(length, visible, total);
        int offset = Math.round((length - thumb) * ((vertical ? firstRow : firstColumn) / (float) (total - visible)));
        int color = area.contains(mouseX, mouseY) ? TEXT : 0xB3B9C5CA;
        graphics.fill(area.x(), area.y(), area.x() + area.width(), area.y() + area.height(), PANEL);
        if (vertical) graphics.fill(area.x(), area.y() + offset, area.x() + area.width(), area.y() + offset + thumb, color);
        else graphics.fill(area.x() + offset, area.y(), area.x() + offset + thumb, area.y() + area.height(), color);
    }

    /**
     * 计算可拖动的滚动柄长度，至少保留 6 像素。
     * @param length 轨道长度
     * @param visible 可见格数
     * @param total 总格数
     * @return 滚动柄长度，单位为 GUI 像素
     */
    private static int thumbLength(int length, int visible, int total) {
        return Math.clamp((int) ((long) length * visible / total), 6, length - 1);
    }

    /**
     * 将鼠标拖动映射为整数格偏移，使原版命中与绘制同时更新。
     * @param axis 正在拖动的轨道方向
     * @param x 鼠标横坐标
     * @param y 鼠标纵坐标
     * @param starting 是否在轨道上按下，而不是继续拖动
     */
    private void dragScrollbar(Drag axis, double x, double y, boolean starting) {
        boolean vertical = axis == Drag.VERTICAL;
        var area = vertical ? layout.vertical() : layout.horizontal();
        int length = vertical ? area.height() : area.width();
        int visible = vertical ? layout.rows() : layout.columns();
        int total = vertical ? menu.getContainerRows() : menu.getContainerColumns();
        int thumb = thumbLength(length, visible, total);
        double along = vertical ? y - area.y() : x - area.x();
        int current = vertical ? firstRow : firstColumn;
        if (starting) {
            int offset = Math.round((length - thumb) * (current / (float) (total - visible)));
            // 拖住柄时保留抓取点；点轨道空白才将柄移到鼠标附近。
            if (along >= offset && along < offset + thumb) {
                scrollbarGrab = along - offset;
                return;
            }
            scrollbarGrab = thumb / 2d;
        }
        int step = (int) Math.round(Math.clamp((along - scrollbarGrab) / (length - thumb), 0d, 1d) * (total - visible));
        if (step == current) return;
        if (vertical) firstRow = step;
        else firstColumn = step;
        positionSlots();
    }

    /**
     * 滚动条和预览先消费自己的按键，其余操作交给原版槽位。
     * @param x 鼠标横坐标
     * @param y 鼠标纵坐标
     * @param button 鼠标按钮
     * @return 是否消费按下事件
     */
    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (capturedButton != -1) return true;
        Drag hit = layout.vertical().contains(x, y) ? Drag.VERTICAL
                : layout.horizontal().contains(x, y) ? Drag.HORIZONTAL
                : layout.preview().contains(x, y) ? Drag.MODEL : Drag.NONE;
        if (hit == Drag.NONE || isQuickCrafting) return super.mouseClicked(x, y, button);
        capturedButton = button;
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) return true;
        drag = hit;
        if (drag == Drag.MODEL) {
            long now = net.minecraft.Util.getMillis();
            if (previewClick != 0 && now - previewClick < 250) preview.resetView();
            previewClick = now;
        } else {
            dragScrollbar(drag, x, y, true);
        }
        return true;
    }

    /**
     * 执行已经开始的本页拖动，避免进入原版拖拽分堆。
     * @param x 鼠标横坐标
     * @param y 鼠标纵坐标
     * @param button 鼠标按钮
     * @param dx 本次横向位移
     * @param dy 本次纵向位移
     * @return 是否消费该事件
     */
    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (capturedButton == -1) return super.mouseDragged(x, y, button, dx, dy);
        if (drag == Drag.NONE || button != capturedButton) return true;
        if (drag == Drag.MODEL) {
            if (Math.abs(dx) + Math.abs(dy) > 0) previewClick = 0;
            preview.orbit(dx, dy);
        } else {
            dragScrollbar(drag, x, y, false);
        }
        return true;
    }

    /**
     * 结束本页手势；未被本页接管的手势由原版结算。
     * @param x 鼠标横坐标
     * @param y 鼠标纵坐标
     * @param button 松开的鼠标按钮
     * @return 是否消费该事件
     */
    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (capturedButton == -1) return super.mouseReleased(x, y, button);
        if (button == capturedButton) {
            capturedButton = -1;
            drag = Drag.NONE;
        }
        return true;
    }

    /**
     * 预览取滚轮缩放，储物区按整格滚动；分堆期间保持位置稳定。
     * @param x 鼠标横坐标
     * @param y 鼠标纵坐标
     * @param horizontalScroll 横向滚轮增量
     * @param verticalScroll 纵向滚轮增量
     * @return 是否消费滚轮事件
     */
    @Override
    public boolean mouseScrolled(double x, double y, double horizontalScroll, double verticalScroll) {
        if (layout.preview().contains(x, y)) {
            if (!isQuickCrafting && capturedButton == -1) preview.zoom(verticalScroll);
            return true;
        }
        if (!layout.cargo().contains(x, y) && !layout.vertical().contains(x, y) && !layout.horizontal().contains(x, y)) {
            return super.mouseScrolled(x, y, horizontalScroll, verticalScroll);
        }
        if (isQuickCrafting || capturedButton != -1) return true;
        boolean horizontal = horizontalScroll != 0 || hasShiftDown() && layout.horizontal().width() != 0;
        double delta = horizontal && horizontalScroll != 0 ? horizontalScroll : verticalScroll;
        int steps = (int) Math.copySign(Math.ceil(Math.min(32, Math.abs(delta))), delta);
        if (horizontal) firstColumn -= steps;
        else firstRow -= steps;
        positionSlots();
        return true;
    }

    /**
     * 整个窗口是维护界面，空白区不视作原版箱子外的丢弃区。
     * @param mouseX 鼠标横坐标
     * @param mouseY 鼠标纵坐标
     * @param left 菜单左边界
     * @param top 菜单上边界
     * @param button 鼠标按钮
     * @return 一律为 false；显式丢弃键仍由原版处理
     */
    @Override
    protected boolean hasClickedOutside(double mouseX, double mouseY, int left, int top, int button) {
        return false;
    }

    /** 归还预览缓冲并保留原版容器关闭流程。 */
    @Override
    public void removed() {
        preview.close();
        super.removed();
    }
}
