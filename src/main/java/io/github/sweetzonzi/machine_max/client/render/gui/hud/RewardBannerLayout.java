package io.github.sweetzonzi.machine_max.client.render.gui.hud;

/** 横幅固定尺寸的布局计算（CSS 逻辑像素）；不读取 DOM 的实时几何，也不触发布局提交。 */
record RewardBannerLayout(double width, double scoreWidth, int badgeColumns, int rowHeight) {
    static final int BADGE_SIZE = 37;
    static final int BADGE_GAP = 5;
    private static final int HEAD_GAP = 12;

    /**
     * 根据 AUI 逻辑视口和最终分数的位数分配空间。
     *
     * @param viewportWidth 逻辑视口宽度
     * @param viewportHeight 逻辑视口高度
     * @param digits 最终得分位数，与正在滚动的数字无关
     * @param fontSize 得分档位的最终字号
     */
    static RewardBannerLayout of(double viewportWidth, double viewportHeight, int digits, double fontSize) {
        boolean compact = viewportHeight <= 310;
        double width = Math.max(0, Math.min(390, viewportWidth <= 720 ? viewportWidth - 20 : viewportWidth / 2 - 32));
        double content = Math.max(0, width - (compact ? 14 : 20));
        // 数字按位数预留宽度，避免滚分期间反复改变图标的可用空间。
        double scoreWidth = Math.min(content * .48, 12 + Math.ceil(digits * fontSize * .66));
        int columns = Math.max(1, (int) Math.floor((content - scoreWidth - HEAD_GAP + BADGE_GAP) / (BADGE_SIZE + BADGE_GAP)));
        return new RewardBannerLayout(width, scoreWidth, columns, compact ? 16 : 21);
    }

    double headerHeight(int badgeCount) {
        int rows = Math.max(1, (badgeCount + badgeColumns - 1) / badgeColumns);
        return rows * (BADGE_SIZE + BADGE_GAP) - BADGE_GAP;
    }

    /** 每排右对齐；坐标相对于标题栏右上角的徽标槽原点。 */
    Point badgePosition(int index, int count) {
        int row = index / badgeColumns;
        int column = index % badgeColumns;
        int rowCount = Math.min(badgeColumns, count - row * badgeColumns);
        return new Point(-scoreWidth - HEAD_GAP - (rowCount - 1 - column) * (BADGE_SIZE + BADGE_GAP),
                row * (BADGE_SIZE + BADGE_GAP));
    }

    record Point(double x, double y) {}
}
