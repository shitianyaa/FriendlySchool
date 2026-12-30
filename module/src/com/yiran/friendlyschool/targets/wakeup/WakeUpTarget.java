package com.yiran.friendlyschool.targets.wakeup;

import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTargetBase;

/** 只编排装载阶段。系统任务早挂，页面规则使用应用就绪时的类加载器。 */
public final class WakeUpTarget extends SchoolTargetBase {
    static final String TARGET_PKG = "com.suda.yzune.wakeupschedule";
    static final String APP = TARGET_PKG + ".";
    static final String NAME = "WakeUp课程表";

    private final WakeUpLaunchTasks launch = new WakeUpLaunchTasks();
    private final WakeUpAdHooks ads = new WakeUpAdHooks();
    private final WakeUpUiHooks ui = new WakeUpUiHooks();
    private final WakeUpNavigation nav = new WakeUpNavigation();
    private final WakeUpSkinPersistence skins = new WakeUpSkinPersistence();

    public WakeUpTarget() {
        super(NAME, TARGET_PKG);
    }

    @Override
    public void install(HookContext ctx) {
        boolean main = TARGET_PKG.equals(ctx.processName);
        if (main) nav.installFeature("页面入口", nav::hookHybridBlocker);
        launch.installFeature("启动任务", () -> launch.installLaunchTaskKill(ctx.classLoader));
        ctx.onAppReadyWithContext((cl, context) -> {
            launch.installFeature("启动任务", () -> launch.installLaunchTaskKill(cl));
            launch.installFeature("广告组件", () -> launch.installSubsystemHooks(cl));
            if (!main) return;
            WakeUpCompatibility layout = WakeUpCompatibility.resolve(context);
            ads.install(cl, context, layout);
            ui.install(cl, layout);
            nav.install(cl, layout);
            if (layout.known()) skins.install(cl, layout);
            logOnce("安装摘要 " + layout + " 启动 " + launch.status() + " 广告 " + ads.status()
                    + " 导航 " + nav.status() + " 界面 " + ui.status()
                    + (layout.known() ? " 主题 " + skins.status() : " 未适配版本，跳过专用界面和主题规则"));
        });
    }
}
