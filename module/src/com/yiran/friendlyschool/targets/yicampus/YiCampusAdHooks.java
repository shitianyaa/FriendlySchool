package com.yiran.friendlyschool.targets.yicampus;

import android.content.Context;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.Xp;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;

/** 按 SDK 隔离广告和遥测注册，单项失败不影响后续项。 */
final class YiCampusAdHooks extends HookGroup {
    YiCampusAdHooks() {
        super(YiCampusTarget.NAME);
    }

    void install(ClassLoader cl) {
        installFeature("初始化", () -> installAdInitBlocker(cl));
        installFeature("广告请求", () -> {
            Class<?> repos = Xp.findClassIfExists("com.yunma.baseextend.repos.ADRepos", cl);
            if (repos == null) failed("ADRepos 未加载");
            else installADReposBlocker(repos);
        });
        installFeature("营销", () -> installAdvertManagerBlocker(cl));
        installFeature("课表广告", () -> installTimetableAdBlocker(cl));
        installFeature("快手", () -> installKuaishouWeaponBlocker(cl));
        installFeature("遥测", () -> installTelemetryBlocker(cl));
    }

    private void installAdInitBlocker(ClassLoader cl) {
        try {
            Class<?> appCls = Xp.findClassIfExists("com.yunma.baseextend.BaseExtendApplication", cl);
            if (appCls != null) {
                // 【重要】不要 no-op `initThird`：它是「初始化第三方 SDK」的入口，微信 SDK 也在其中。
                // 整体 no-op 会让 BaseExtendApplication.wxapi 永不初始化，从而让微信支付/小程序在
                // 第一次使用时抛 UninitializedPropertyAccessException 直接闪退（2026-10-01 定位）。
                // 广告专用入口仍照旧 no-op。
                hookAllMethodsNoop(appCls, "initThirdAd", "initThirdAd blocked");
                hookAllMethodsNoop(appCls, "initTopOn", "initTopOn blocked");
                hookAllMethodsNoop(appCls, "initJiZhun", "initJiZhun blocked");
                hookAllMethodsNoop(appCls, "initWhiteBox", "initWhiteBox blocked");
                hookAllMethodsNoop(appCls, "checkJiZhun", "checkJiZhun blocked");
                hookAllMethodsNoop(appCls, "checkWhiteBox", "checkWhiteBox blocked");

                hookAllNamed(appCls, "getHasSplashAd", chain -> Boolean.FALSE);
                hookAllNamed(appCls, "getStartingSplash", chain -> Boolean.FALSE);
            }

            String[] adMgrClasses = new String[] {
                    "cn.com.yunma.third.advert.AdInitUtil",
                    "cn.com.yunma.third.advert.AdYmManager",
                    "cn.com.yunma.third.advert.NonStaAdManager",
                    "cn.com.yunma.third.advert.jizhun.JZManager",
                    "cn.com.yunma.third.advert.promo.PromoManager",
                    "cn.com.yunma.third.advert.tobid.ToBidManager",
                    "cn.com.yunma.third.advert.topon.TopOnManager",
                    "cn.com.yunma.third.advert.whitebox.WhiteBoxManager",
                    "cn.com.yunma.third.advert.EcMallAdUtil",
                    "cn.hzjizhun.admin.JZAdSdk",
                    "com.baihemob.ad.BHAdSdk"
            };

            for (String className : adMgrClasses) {
                try {
                    Class<?> sdk = Xp.findClassIfExists(className, cl);
                    if (sdk == null) {
                        logOnce("可选 SDK 缺失 " + className);
                        continue;
                    }
                    int count = 0;
                    for (Method m : sdk.getDeclaredMethods()) {
                        Class<?> type = m.getReturnType();
                        if (type != void.class && type != boolean.class && type != Boolean.class) continue;
                        try {
                            hook(m, chain -> type == void.class ? null : Boolean.FALSE);
                            count++;
                        } catch (Throwable t) {
                            failed("广告 SDK 注册失败 " + m.getName() + " " + t.getClass().getSimpleName());
                        }
                    }
                    if (count == 0 && (className.endsWith(".JZManager") || className.endsWith(".WhiteBoxManager"))
                            && hasServiceAdFactory(sdk)) {
                        logOnce("保留广告对象工厂，使用应用初始化拦截 " + className);
                    } else if (count == 0) failed("广告 SDK 无匹配方法 " + className);
                    else logOnce("hook installed: " + className + " (" + count + ")");
                } catch (Throwable t) {
                    failed("广告 SDK 加载失败 " + className + " " + t.getClass().getSimpleName());
                }
            }
        } catch (Throwable t) {
            failed("AdInitBlocker FAILED: " + t);
        }
    }

    private static boolean hasServiceAdFactory(Class<?> sdk) {
        for (Method m : sdk.getDeclaredMethods()) {
            if (m.getName().equals("loadServiceAd") && m.getReturnType().getSimpleName().endsWith("ServiceAd"))
                return true;
        }
        return false;
    }

    private void installADReposBlocker(Class<?> adReposCls) {
        try {
            // 7.9.7 已改成异步回调。吞掉 void 请求会使调用方一直等待，保留回调链。
            for (Method m : adReposCls.getDeclaredMethods()) {
                String name = m.getName();
                if (!name.equals("getAdvertisingMap") && !name.equals("getAdvertisingMapNoCache")
                        && !name.equals("getAdvertisingThird")) continue;
                if (isCallbackRequest(m)) {
                    logOnce("保留异步广告回调 " + name + "，拦截开屏与营销展示");
                    continue;
                }
                if (!java.util.Map.class.isAssignableFrom(m.getReturnType())
                        || !m.getReturnType().isInstance(Collections.emptyMap())) {
                    failed("广告接口返回类型变化 " + name);
                    continue;
                }
                try {
                    hook(m, chain -> Collections.emptyMap());
                } catch (Throwable t) {
                    failed("广告接口安装异常 " + name + " " + t.getClass().getSimpleName());
                }
            }
            // 开屏广告的请求链：拦是要拦（不真发请求），但必须留日志 ——
            // 命中与否直接决定开屏走官方出口还是走模块兜底（见 installSplashBlocker）。
            hookNoopLogged(adReposCls, "loadStartAd", "ADRepos#loadStartAd 请求被拦");
            hookNoopLogged(adReposCls, "startAd", "ADRepos#startAd 请求被拦");
            hookAllMethodsNoop(adReposCls, "postAd", "postAd blocked");
        } catch (Throwable t) {
            failed("ADReposBlocker FAILED: " + t);
        }
    }

    private static boolean isCallbackRequest(Method method) {
        if (method.getReturnType() != void.class) return false;
        for (Class<?> type : method.getParameterTypes())
            if ("kotlin.jvm.functions.Function1".equals(type.getName())) return true;
        return false;
    }

    private void hookNoopLogged(Class<?> type, String name, String label) {
        each(type, name, m -> hook(m, chain -> {
            logOnce("hit: " + label);
            return defaultValueOf(m.getReturnType());
        }));
    }

    private void installAdvertManagerBlocker(ClassLoader cl) {
        try {
            Class<?> mgrCls = Xp.findClassIfExists("com.yunma.baseextend.ad.AdvertManager", cl);
            if (mgrCls != null) {
                hookAllMethodsNoop(mgrCls, "showTopOnMarketingPop", "showTopOnMarketingPop blocked");
                hookNoopLogged(mgrCls, "showTopOnSplash", "AdvertManager#showTopOnSplash 请求被拦");
                hookAllMethodsNoop(mgrCls, "showTopOnBanner", "showTopOnBanner blocked");
                hookAllMethodsNoop(mgrCls, "showTopOnNative", "showTopOnNative blocked");
                hookAllMethodsNoop(mgrCls, "showRewardVideoAd", "showRewardVideoAd blocked");
                hookAllMethodsNoop(mgrCls, "loadBanner", "loadBanner blocked");
                hookAllMethodsNoop(mgrCls, "loadNative", "loadNative blocked");
                hookAllMethodsNoop(mgrCls, "renderNative", "renderNative blocked");
            }
        } catch (Throwable t) {
            failed("AdvertManagerBlocker FAILED: " + t);
        }
    }
    private void installTimetableAdBlocker(ClassLoader cl) {
        try {
            Class<?> courseViewCls = Xp.findClassIfExists("com.yunma.timetable.widget.CourseView", cl);
            if (courseViewCls != null) {
                hookAllMethodsNoop(courseViewCls, "loadAd", "CourseView#loadAd blocked");
            }
            Class<?> tableMainCls = Xp.findClassIfExists("com.yunma.timetable.ui.TableMainFragment", cl);
            if (tableMainCls != null) {
                hookAllMethodsNoop(tableMainCls, "queryAd", "TableMainFragment#queryAd blocked");
            }
        } catch (Throwable t) {
            failed("TimetableAdBlocker FAILED: " + t);
        }
    }

    private void installKuaishouWeaponBlocker(ClassLoader cl) {
        try {
            Class<?> weaponCls = Xp.findClassIfExists("com.kuaishou.weapon.p0.WeaponHI", cl);
            if (weaponCls != null) {
                hookAllMethodsNoop(weaponCls, "init", "WeaponHI#init blocked");
                hookAllMethodsNoop(weaponCls, "initWeapon", "WeaponHI#initWeapon blocked");
            }

            Class<?> dgCls = Xp.findClassIfExists("com.kuaishou.weapon.p0.dg", cl);
            if (dgCls == null && weaponCls == null) {
                optionalMissing("快手");
                return;
            }
            if (dgCls != null) {
                for (Method m : dgCls.getDeclaredMethods()) {
                    Class<?> ret = m.getReturnType();
                    if (ret == String.class) {
                        hook(m, chain -> "");
                    } else if (ret == int.class || ret == Integer.class) {
                        hook(m, chain -> 0);
                    } else if (ret == boolean.class || ret == Boolean.class) {
                        hook(m, chain -> Boolean.FALSE);
                    } else if (ret == Set.class) {
                        hook(m, chain -> Collections.emptySet());
                    } else if (ret.getName().contains("JSONObject")) {
                        hook(m, chain -> new org.json.JSONObject());
                    } else {
                        hook(m, chain -> null);
                    }
                }
                logOnce("hook installed: Weapon dg methods noop");
            }
        } catch (Throwable t) {
            failed("KuaishouWeaponBlocker FAILED: " + t);
        }
    }
    private void installTelemetryBlocker(final ClassLoader cl) {
        probeAndNeutralizeMobGuard(cl, "初期注入");
        neutralizeAllDeclaredMethods(cl, "com.mob.commons.MobProductCollector", "MobProductCollector");

        if (!mobGuardBlocked && !retryScheduled) {
            retryScheduled = new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    () -> probeAndNeutralizeMobGuard(cl, "主线程延时3.5s重试"), 3500);
        }

        try {
            Class<?> adLogCls = Xp.findClassIfExists("com.yunma.baseextend.util.AdLogUtil", cl);
            if (adLogCls != null) {
                hookAllMethodsNoop(adLogCls, "postLog", "postLog blocked");
                hookAllMethodsNoop(adLogCls, "batchPost", "batchPost blocked");
                hookAllMethodsNoop(adLogCls, "createLog", "createLog blocked");
                hookAllMethodsNoop(adLogCls, "updateLog", "updateLog blocked");
            }
        } catch (Throwable t) {
            failed("AdLogUtil blocker FAILED: " + t);
        }
    }

    private boolean retryScheduled;
    private volatile boolean mobGuardBlocked;

    /**
     * 专用于 MobGuard 的安全灭活函数。
     *
     * 经过真机实测（2026-09-30），MobGuard 的方法表中声明了以 Lcom/mob/mgs/OnAppActiveListener;
     * 和 Lcom/mob/guard/OnAppActiveListener; 为参数的监听器方法。若使用 getDeclaredMethods()
     * 或 hookAllMethods() 枚举整表，ART 会强制预解析所有参数类型，因跨 loader/未装载必抛 NoClassDefFoundError。
     *
     * 正确解法：放弃整表枚举，使用 findAndHookMethod 精准 Hook 核心静态入口（如 getGuardId 等），
     * 彻底避开 ART 整表参数签名解析，实现稳定灭活。
     */
    private synchronized void probeAndNeutralizeMobGuard(ClassLoader cl, String phase) {
        if (mobGuardBlocked) {
            return;
        }
        try {
            Class<?> guardCls = Xp.findClassIfExists("com.mob.guard.MobGuard", cl);
            if (guardCls == null) {
                failed("MobGuard [" + phase + "]：未找到 com.mob.guard.MobGuard 类");
                return;
            }

            int hookedCount = 0;

            // 1. getGuardId() -> String：置空阻断设备全局标识获取
            try {
                Method m = Xp.findMethod(guardCls, "getGuardId");
                if (m == null) {
                    throw new NoSuchMethodException("com.mob.guard.MobGuard#getGuardId");
                }
                hook(m, chain -> {
                    logOnce("hit: MobGuard#getGuardId blocked -> empty string");
                    return "";
                });
                hookedCount++;
            } catch (Throwable t) {
                log("MobGuard hook getGuardId 失败: " + t);
            }

            // 2. 尝试无参或基础类型入口（如常见 init / syncInit 等）
            String[] noParamMethods = new String[]{"syncInit", "init", "start", "pullUp"};
            for (final String mName : noParamMethods) {
                try {
                    Method m = Xp.findMethod(guardCls, mName);
                    if (m == null) {
                        continue;   // 方法不存在 —— 与 legacy 里 findAndHookMethod 抛 NoSuchMethodError 同义
                    }
                    hook(m, chain -> {
                        logOnce("hit: MobGuard#" + mName + " blocked -> DO_NOTHING");
                        return null;
                    });
                    hookedCount++;
                } catch (Throwable t) {
                    log("MobGuard hook " + mName + " 失败: " + t);
                }
            }

            // 3. 尝试带 Context 参数的初始化入口
            for (final String mName : new String[]{"init", "syncInit", "pullUp"}) {
                try {
                    Method m = Xp.findMethod(guardCls, mName, android.content.Context.class);
                    if (m == null) {
                        continue;
                    }
                    hook(m, chain -> {
                        logOnce("hit: MobGuard#" + mName + "(Context) blocked -> DO_NOTHING");
                        return null;
                    });
                    hookedCount++;
                } catch (Throwable t) {
                    log("MobGuard hook " + mName + "(Context) 失败: " + t);
                }
            }

            if (hookedCount > 0) {
                mobGuardBlocked = true;
                logOnce("hook installed: MobGuard blocked (" + hookedCount + " entry methods hooked) [" + phase + "]");
            } else {
                log("MobGuard [" + phase + "] 0 个方法挂上，需核对方法签名");
            }
        } catch (Throwable t) {
            log("MobGuard [" + phase + "] 安全灭活异常: " + t);
        }
    }
    private void neutralizeAllDeclaredMethods(ClassLoader cl, String className, String label) {
        Method[] methods;
        try {
            Class<?> cls = Xp.findClassIfExists(className, cl);
            if (cls == null) {
                logOnce(label + " 未加载");
                return;
            }
            methods = cls.getDeclaredMethods();
        } catch (Throwable t) {
            log(className + " 方法表解析失败（缺依赖类），跳过: " + t);
            return;
        }
        int n = 0;
        for (Method m : methods) {
            try {
                hook(m, chain -> defaultValueOf(m.getReturnType()));
                n++;
            } catch (Throwable t) {
                failed(label + " 注册失败 " + m.getName() + " " + t.getClass().getSimpleName());
            }
        }
        if (n == 0) failed(label + " 无可用方法");
        else logOnce("hook installed: " + label + " blocked (" + n + " methods)");
    }
}
