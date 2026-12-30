package com.yiran.friendlyschool.targets.yicampus;

import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTargetBase;
import com.yiran.friendlyschool.core.Xp;

/** 系统防护提前安装，业务功能在应用就绪后分组补装。 */
public final class YiCampusTarget extends SchoolTargetBase {
    static final String TARGET_PKG = "cn.com.yunma.school.app";
    static final String NAME = "易校园";
    private final YiCampusPrivacy privacy = new YiCampusPrivacy();
    private final YiCampusSplash splash = new YiCampusSplash();
    private final YiCampusAdHooks ads = new YiCampusAdHooks();
    private final YiCampusUiHooks ui = new YiCampusUiHooks();

    public YiCampusTarget() {
        super(NAME, TARGET_PKG);
    }

    @Override
    public void install(HookContext ctx) {
        privacy.installSystemHooks(ctx.classLoader);
        ctx.onAppReady(cl -> {
            privacy.installSystemHooks(cl);
            if (Xp.findClassIfExists("com.yunma.baseextend.repos.ADRepos", cl) == null
                    && Xp.findClassIfExists("com.yunma.app.ui.start.SplashActivity", cl) == null) {
                logOnce("宿主业务类尚未就绪，等待下一装载阶段");
                return;
            }
            privacy.installFeature("应用防护", () -> privacy.installBackdoorBlocker(cl));
            privacy.installFeature("活动口令", () -> privacy.installPromotion(cl));
            ads.install(cl);
            splash.installFeature("开屏", () -> splash.installSplashBlocker(cl));
            ui.install(cl);
            logOnce("安装摘要 防护 " + privacy.status() + " 广告 " + ads.status()
                    + " 开屏 " + splash.status() + " 界面 " + ui.status());
        });
    }
}
