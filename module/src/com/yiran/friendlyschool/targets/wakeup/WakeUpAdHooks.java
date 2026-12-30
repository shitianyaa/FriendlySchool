package com.yiran.friendlyschool.targets.wakeup;

import android.content.Context;
import com.yiran.friendlyschool.core.DexKitCache;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.Xp;
import static com.yiran.friendlyschool.targets.wakeup.WakeUpTarget.APP;

/** 开屏定位、首页推广和更新提示。 */
final class WakeUpAdHooks extends HookGroup {
    WakeUpAdHooks() {
        super(WakeUpTarget.NAME);
    }

    void install(ClassLoader cl, Context context, WakeUpCompatibility layout) {
        installFeature("开屏", () -> installSplashGate(cl, context, layout));
        installFeature("课表下拉", () -> installPullDownBlocker(cl));
        installFeature("自动更新", () -> installAutomaticUpdateBlocker(cl));
    }

    private void installSplashGate(ClassLoader cl, Context context, WakeUpCompatibility layout) {
        String legacy = APP + "aaa.utils.OooOOOO";
        java.lang.reflect.Method cold = Xp.findMethod(Xp.findClassIfExists(legacy, cl), "OooO0OO");
        if (layout == WakeUpCompatibility.LEGACY && cold != null && cold.getReturnType() == boolean.class
                && java.lang.reflect.Modifier.isStatic(cold.getModifiers())) {
            hookFalse(cl, legacy, "OooO0OO", "开屏广告");
            hookFalse(cl, legacy, "OooO00o", "插播广告");
            hookFalse(cl, legacy, "OooO0O0", "商城位广告");
            hookNoop(cl, APP + "schedule.home.HomeBannerController", "OooOo00",
                    new Object[0], "首页 banner");
            hookNoop(cl, APP + "manage.HomeDialogHelper", "OooOOO0",
                    new Object[] { "androidx.activity.ComponentActivity", "kotlin.jvm.functions.Function0" },
                    "首页弹窗");
            return;
        }
        try {
            long version = DexKitCache.versionCode(context);
            if (layout == WakeUpCompatibility.V572) {
                hookNoop(cl, APP + "tab.pages.main.banner.HomeBannerController", "OooOo00",
                        new Object[0], "首页 banner");
            }
            if (layout == WakeUpCompatibility.V572 || layout == WakeUpCompatibility.V590) {
                String continuation = layout == WakeUpCompatibility.V590
                        ? "oO00ooO0.o0000Ooo" : "oO0OOoO0.OooOo00";
                // 只让广告弹窗查询返回空结果，保留初始化和后续回调。
                hookNoop(cl, APP + "launch.popup.HomeDialogHelper", "OooO0oO",
                        new Object[] { "androidx.activity.ComponentActivity",
                                APP + "promotion.data.dto.Bannerconf", continuation }, "首页弹窗");
            }
            WakeUpSplashGate gate = WakeUpSplashGate.resolve(context, cl, version);
            if (gate == null) {
                failed("开屏门禁暂不可用，保留原行为");
                return;
            }
            String owner = gate.method.getDeclaringClass().getName();
            if (!gate.hot.isEmpty()) hookFalse(cl, owner, gate.hot, "插播广告");
            else failed("插播广告无唯一匹配");
            if (!gate.store.isEmpty()) hookFalse(cl, owner, gate.store, "商城位广告");
            else failed("商城位广告无唯一匹配");
            hook(gate.method, chain -> {
                if (!gate.fromSplash()) return chain.proceed();
                logOnce("gate 开屏广告 -> false (SplashActivity)");
                return Boolean.FALSE;
            });
        } catch (Throwable t) {
            failed("hook FAILED: 开屏广告 " + t);
        }
    }
    /** 关闭课表下拉推广，宿主在禁用时会重置已展开的区域。 */
    private void installPullDownBlocker(ClassLoader cl) {
        try {
            Class<?> cls = Xp.findClassIfExists(APP + "schedule.pages.main.pulldown.PullDownBehavior", cl);
            if (cls == null) {
                cls = Xp.findClass(APP + "behavior.PullDownBehavior", cl);
            }
            java.lang.reflect.Method method = cls.getDeclaredMethod("setPullDownEnabled", boolean.class);
            if (method.getReturnType() != void.class || java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                throw new NoSuchMethodException(cls.getName() + "#setPullDownEnabled(boolean)");
            }
            hook(method, chain -> {
                logOnce("gate 课表下拉推广 -> false");
                return chain.proceed(new Object[] { Boolean.FALSE });
            });
            log("hook installed: 课表下拉推广 " + cls.getName());
        } catch (Throwable t) {
            failed("hook FAILED: 课表下拉推广 " + t);
        }
    }

    /** 首页自动更新任务以 null 表示没有待展示的弹窗，弹窗队列会继续处理。 */
    private void installAutomaticUpdateBlocker(ClassLoader cl) {
        try {
            String job = "HomeDialogHelper$initData$2$checkUpdateJob$1";
            Class<?> cls = Xp.findClassIfExists(APP + "launch.popup." + job, cl);
            if (cls == null) {
                cls = Xp.findClass(APP + "manage." + job, cl);
            }
            java.lang.reflect.Method method = cls.getDeclaredMethod("invokeSuspend", Object.class);
            if (method.getReturnType() != Object.class || java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                throw new NoSuchMethodException(cls.getName() + "#invokeSuspend(Object)");
            }
            hook(method, chain -> {
                logOnce("noop 自动更新提示");
                return null;
            });
            log("hook installed: 自动更新提示 " + cls.getName());
        } catch (Throwable t) {
            failed("hook FAILED: 自动更新提示 " + t);
        }
    }
}
