package com.yiran.friendlyschool.targets.wakeup;

import android.content.Context;
import com.yiran.friendlyschool.core.DexKitCache;
import com.yiran.friendlyschool.core.Xp;
import static com.yiran.friendlyschool.targets.wakeup.WakeUpTarget.APP;

/** 只在核过成员和资源的版本使用固定映射。其他版本只查稳定特征。 */
enum WakeUpCompatibility {
    LEGACY("schedule.ScheduleFragment", "aaa.model.", "aaa.widget.", "widget.",
            "bean.", "bean.", "utils.", "schedule."),
    V572("schedule.pages.main.ScheduleMainFragment", "promotion.data.dto.", "profile.pages.main.",
            "tab.pages.main.", "schedulesettings.data.dto.", "persistence.data.local.schedule.",
            "persistence.data.local.", "tab.pages.main."),
    V590(V572),
    UNKNOWN;

    final String fragment, banner, loginCard, insets, skin, table, settings, activity;

    // 7.0 沿用 6.8.2 的页面和存储类，底栏改为 loadTabs 时调整。
    WakeUpCompatibility(WakeUpCompatibility base) {
        fragment = base.fragment;
        banner = base.banner;
        loginCard = base.loginCard;
        skin = base.skin;
        table = base.table;
        settings = base.settings;
        activity = base.activity;
        insets = "";
    }

    WakeUpCompatibility() {
        fragment = banner = loginCard = insets = skin = table = settings = activity = "";
    }

    WakeUpCompatibility(String fragment, String banner, String login, String tab,
                        String skin, String table, String prefs, String activity) {
        this.fragment = APP + fragment;
        this.banner = APP + banner + "Bannerconf$HomeSourceBanner";
        loginCard = APP + login + "MineNewUserLoginView";
        insets = APP + tab + "MainAiTitleTabView$OooO0OO";
        this.skin = APP + skin + "SkinBean";
        this.table = APP + table + "TableConfig";
        settings = APP + prefs + "ScheduleSpUtils";
        this.activity = APP + activity + "ScheduleActivity";
    }

    boolean known() {
        return this != UNKNOWN;
    }

    static WakeUpCompatibility forVersion(long version) {
        if (version == 590) return V590;
        if (version == 572) return V572;
        return version >= 540 && version <= 560 ? LEGACY : UNKNOWN;
    }

    static WakeUpCompatibility resolve(Context context) {
        try {
            return forVersion(DexKitCache.versionCode(context));
        } catch (Exception e) {
            Xp.log("WakeUp 版本不可用，跳过固定映射");
            return UNKNOWN;
        }
    }
}
