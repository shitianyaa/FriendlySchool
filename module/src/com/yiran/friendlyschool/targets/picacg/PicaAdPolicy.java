package com.yiran.friendlyschool.targets.picacg;

import java.util.Locale;

/**
 * PicACG 去广告的纯 Java 规则层（无 Android 依赖，供离线单元测试直接覆盖）：
 *   1. 首页轮播条目广告判定（type == "ads"）；
 *   2. 分类页 3 列宫格去除内置广告槽（索引 0 弹窗入口 + 索引 3 正方形 WebView 广告）后的索引映射。
 */
final class PicaAdPolicy {

    /** 分类页内置项数量下限：至少覆盖原索引 0..3（含两处广告槽）才启用无缺口重排。 */
    static final int MIN_CATEGORY_DEFAULT_SIZE = 4;

    /** 分类页内置区被移除的广告槽数量（原索引 0 与原索引 3）。 */
    static final int REMOVED_CATEGORY_AD_SLOTS = 2;

    private PicaAdPolicy() {
    }

    /** 判断首页轮播 BannerObject#getType() 是否为广告条目。 */
    static boolean isAdBannerType(String type) {
        return type != null && "ads".equals(type.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 分类页去广告后的显示总数。
     * 原内置区 kD(0..7) 去掉 0（弹窗广告按钮）和 3（正方形 WebView 广告）后剩余 6 项，
     * 恰好凑满 2 行 3 列，不留任何网格空洞。
     */
    static int remapCategoryCount(int originalCount, int defaultSize) {
        if (defaultSize < MIN_CATEGORY_DEFAULT_SIZE || originalCount < REMOVED_CATEGORY_AD_SLOTS) {
            return Math.max(0, originalCount);
        }
        return originalCount - REMOVED_CATEGORY_AD_SLOTS;
    }

    /**
     * 将去广告后的显示位置映射回原适配器 / CategoryFragment#C(int) 位置：
     *   - display 0 -> orig 1（排行榜）
     *   - display 1 -> orig 2（游戏）
     *   - display 2 -> orig 4（哔咔小程式）
     *   - display >= 2 -> display + 2
     */
    static int remapCategoryPosition(int displayPosition, int defaultSize) {
        if (defaultSize < MIN_CATEGORY_DEFAULT_SIZE || displayPosition < 0) {
            return displayPosition;
        }
        if (displayPosition == 0) {
            return 1;
        }
        if (displayPosition == 1) {
            return 2;
        }
        return displayPosition + REMOVED_CATEGORY_AD_SLOTS;
    }
}
