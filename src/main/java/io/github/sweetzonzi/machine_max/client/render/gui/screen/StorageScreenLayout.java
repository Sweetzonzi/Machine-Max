package io.github.sweetzonzi.machine_max.client.render.gui.screen;

/** 原版 GUI 坐标中的储物视区；储物滚动使用整行、整列偏移。 */
record StorageScreenLayout(Area title, Area cargoHeader, Area cargo, Area playerHeader, Area player,
                           Area previewHeader, Area preview, Area vertical, Area horizontal, int rows, int columns) {
    static final int SLOT_SIZE = 18;
    static final int PITCH = 20;
    static final int HOTBAR_GAP = 4;
    private static final int MARGIN_X = 8;
    private static final int MARGIN_Y = 2;
    private static final int TITLE_HEIGHT = 15;
    private static final int TITLE_GAP = 4;
    private static final int BAND_HEIGHT = 12;
    private static final int BAND_GAP = 3;
    private static final int COLUMN_GAP = 8;
    private static final int SECTION_GAP = 7;
    private static final int TRACK = 5;
    private static final int TRACK_GAP = 1;
    private static final int PLAYER_WIDTH = gridSpan(9);
    private static final int PLAYER_HEIGHT = gridSpan(4) + HOTBAR_GAP;
    private static final int GRID_OFFSET = TITLE_HEIGHT + TITLE_GAP + BAND_HEIGHT + BAND_GAP;
    private static final int PLAYER_REGION = SECTION_GAP + BAND_HEIGHT + BAND_GAP + PLAYER_HEIGHT;
    private static final int PREVIEW_MIN = 96;

    /**
     * 右栏按窗口宽度取约三分之一；窗口太窄时优先保留完整背包。
     * 滚动条互相影响时重新预留相应空间。
     * @param width 窗口宽度，GUI 像素
     * @param height 窗口高度，GUI 像素
     * @param storageRows 内容包定义的总行数
     * @param storageColumns 内容包定义的总列数
     * @return 两栏、玩家背包和滚动条的当前布局
     */
    static StorageScreenLayout fit(int width, int height, int storageRows, int storageColumns) {
        int marginX = Math.clamp((width - PLAYER_WIDTH) / 2, 0, MARGIN_X);
        int marginY = Math.clamp((height - GRID_OFFSET - PLAYER_REGION - SLOT_SIZE - TRACK) / 2, 0, MARGIN_Y);
        int availableWidth = width - 2 * marginX;
        int availableHeight = height - 2 * marginY - GRID_OFFSET;
        int previewWidth = Math.min(availableWidth / 3, availableWidth - COLUMN_GAP - PLAYER_WIDTH - TRACK);
        int previewHeight = Math.min(previewWidth, availableHeight);
        boolean showPreview = previewHeight >= PREVIEW_MIN;
        int leftBudget = availableWidth - (showPreview ? COLUMN_GAP + previewWidth : 0);
        int cargoHeightBudget = Math.max(SLOT_SIZE, availableHeight - PLAYER_REGION);

        // 一条滚动轨占据的空间可能迫使另一轴也滚动。
        boolean vertical = storageRows > cellsFitting(cargoHeightBudget);
        boolean horizontal = storageColumns > cellsFitting(leftBudget - (vertical ? TRACK : 0));
        vertical |= storageRows > cellsFitting(cargoHeightBudget - (horizontal ? TRACK : 0));
        horizontal |= storageColumns > cellsFitting(leftBudget - (vertical ? TRACK : 0));
        int rows = Math.min(storageRows, cellsFitting(cargoHeightBudget - (horizontal ? TRACK : 0)));
        int columns = Math.min(storageColumns, cellsFitting(leftBudget - (vertical ? TRACK : 0)));
        int cargoWidth = gridSpan(columns);
        int cargoHeight = gridSpan(rows);
        int leftWidth = Math.max(PLAYER_WIDTH, cargoWidth + (vertical ? TRACK : 0));
        int panelWidth = showPreview ? availableWidth : leftWidth;
        int bodyHeight = Math.max(cargoHeight + (horizontal ? TRACK : 0) + PLAYER_REGION, showPreview ? previewHeight : 0);
        int x = Math.max(0, (width - panelWidth) / 2);
        int top = Math.max(0, (height - GRID_OFFSET - bodyHeight) / 2);
        if (showPreview) top = Math.min(top, height / 50);
        int bandY = top + TITLE_HEIGHT + TITLE_GAP;
        int gridY = top + GRID_OFFSET;
        int playerBandY = gridY + cargoHeight + (horizontal ? TRACK : 0) + SECTION_GAP;
        int previewX = x + panelWidth - previewWidth;
        return new StorageScreenLayout(
                new Area(x, top, panelWidth, TITLE_HEIGHT),
                new Area(x, bandY, cargoWidth, BAND_HEIGHT), new Area(x, gridY, cargoWidth, cargoHeight),
                new Area(x, playerBandY, PLAYER_WIDTH, BAND_HEIGHT),
                new Area(x, playerBandY + BAND_HEIGHT + BAND_GAP, PLAYER_WIDTH, PLAYER_HEIGHT),
                showPreview ? new Area(previewX, bandY, previewWidth, BAND_HEIGHT) : Area.EMPTY,
                showPreview ? new Area(previewX, gridY, previewWidth, previewHeight) : Area.EMPTY,
                vertical ? new Area(x + cargoWidth + TRACK_GAP, gridY, TRACK - TRACK_GAP, cargoHeight) : Area.EMPTY,
                horizontal ? new Area(x, gridY + cargoHeight + TRACK_GAP, cargoWidth, TRACK - TRACK_GAP) : Area.EMPTY,
                rows, columns);
    }

    /**
     * 格网末尾不附加空隙，使标题条和滚动轨对齐槽位边缘。
     * @param cells 格数，至少为 1
     * @return 格网跨度，单位为 GUI 像素
     */
    private static int gridSpan(int cells) {
        return (cells - 1) * PITCH + SLOT_SIZE;
    }

    /**
     * 从视区跨度计算可放下的整格数量。
     * @param span 可用的 GUI 像素，可为负值
     * @return 可见格数，至少留 1 格供操作
     */
    private static int cellsFitting(int span) {
        return Math.max(1, (span + PITCH - SLOT_SIZE) / PITCH);
    }

    /** 有效可绘制区域，单位为 GUI 像素。 */
    record Area(int x, int y, int width, int height) {
        private static final Area EMPTY = new Area(0, 0, 0, 0);

        /**
         * 检查点是否位于区域内，右边和下边不计入。
         * @param px 鼠标横坐标
         * @param py 鼠标纵坐标
         * @return 该点是否由此区域接收
         */
        boolean contains(double px, double py) {
            return px >= x && py >= y && px < x + width && py < y + height;
        }
    }
}
