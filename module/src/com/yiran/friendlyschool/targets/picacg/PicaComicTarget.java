package com.yiran.friendlyschool.targets.picacg;

import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTargetBase;

/**
 * PicACG 经典官方版（com.picacomic.fregata）纯净化与自动打卡目标。
 *
 * 目标画像（2.2.1.3.3.4 / versionCode 44）：
 *   1. 无加固壳，无第三方广告/统计 SDK，全量广告为自有 WebView（5 类容器）；
 *   2. BaseActivity#onResume 调用 utils.g#ar 做堆栈 Xposed 探测；
 *   3. 原版无自动打卡，个人页仅支持手动点击调用 RestClient -> b.a#an(token)（POST users/punch-in）。
 */
public final class PicaComicTarget extends SchoolTargetBase {

    private static final String TARGET_PKG = "com.picacomic.fregata";
    static final String NAME = "PicACG";

    private final PicaAdHooks adHooks = new PicaAdHooks();
    private final PicaCheckIn checkIn = new PicaCheckIn();

    public PicaComicTarget() {
        super(NAME, TARGET_PKG);
    }

    @Override
    public void install(HookContext ctx) {
        ctx.onAppReadyWithContext((cl, context) -> {
            adHooks.installFeature("广告横幅与弹窗", () -> adHooks.installMainAndWebViewAds(cl));
            adHooks.installFeature("首页轮播与支持页广告", () -> adHooks.installHomeBannerAndSupportAds(cl));
            adHooks.installFeature("列表与分类插播广告", () -> adHooks.installListAndCategoryAds(cl));
            adHooks.installFeature("反调试兜底", () -> adHooks.installAntiXposedBypass(cl));
            checkIn.installFeature("自动打卡", () -> checkIn.install(cl));
            logOnce("安装摘要 广告 " + adHooks.status() + " 打卡 " + checkIn.status());
        });
    }
}
