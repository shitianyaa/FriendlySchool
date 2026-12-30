package com.yiran.friendlyschool.targets.yicampus;

import android.app.Activity;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.Xp;
import java.lang.reflect.Method;

/** 开屏原生出口和有界兜底。 */
final class YiCampusSplash extends HookGroup {
    YiCampusSplash() {
        super(YiCampusTarget.NAME);
    }

    /**
     * 开屏跳转延迟（毫秒）：SplashActivity.onCreate 返回后再等这么久就进主界面。
     *
     * 为什么需要这个出口：易校园的 SplashActivity 用 onCreate 里注册的 onPreDraw 监听器
     * 死等 ready 置位才放行首帧，而 ready 的置位点在广告决策回调上（有缓存广告 ->
     * showAdvert，没广告 -> showDefault，都在回调里）。本模块把广告链在“请求层”掐掉了
     * （见 installADReposBlocker / installAdvertManagerBlocker 的 loadStartAd /
     * showTopOnSplash），回调就再也不会来 —— 官方两条出口全灭，开屏永久卡住。
     * 2026-09-30 实测（探针）：isReady 被轮询 4068 次，
     * showAdvert / showDefault / initTimer / toNext 命中 0 次。
     *
     * 取值依据（同机实测时间线，易校园主进程）：
     *   进程启动 -> SplashActivity.onCreate 返回          ≈ 1.9s（易盾壳解密 + Application 初始化，App 自身开销）
     *   onCreate 返回 -> ADRepos#loadStartAd（App 请求开屏广告）≈ 同刻（差 ~9ms）
     * 也就是说 onCreate 一返回，App 自己的启动准备就已经走完，剩下的只有“广告”这一步，
     * 而这一步由本模块短路（请求被拦），所以这里不必再等：取 0，冷启动总耗时 = App 自身开销。
     * 想更保守就调大这个值 —— 它是唯一的性能旋钮。
     */
    private static final long SPLASH_JUMP_DELAY_MS = 0;

    /** 一次开屏只跳一次：谁跳的都算（官方出口或本模块兜底）。 */
    private static volatile boolean splashJumped = false;

    /** 开屏出口：把 activity 直接带进主界面（等价官方无广告主线 toNext(false)）。 */
    private void jumpFromSplash(Class<?> splashCls, Object activity, String via) {
        if (splashJumped) return;
        if (activity instanceof Activity) {
            Activity act = (Activity) activity;
            if (act.isFinishing() || act.isDestroyed()) return;
        }
        splashJumped = true;
        log("hit: Splash 跳转 (" + via + ") -> toNext(false)");
        try {
            invokeToNext(splashCls, activity);
        } catch (Throwable t) {
            splashJumped = false;
            log("SplashActivity#toNext failed (" + via + "): " + t);
        }
    }

    /**
     * 反射调 toNext。实测真实签名为 toNext(java.lang.Boolean)（对象型，
     * 探针方法表已确认）；保留基础类型形态做兜底，防目标升级/换混淆后形态变化。
     */
    private void invokeToNext(Class<?> splashCls, Object activity) throws Throwable {
        try {
            Method m = splashCls.getDeclaredMethod("toNext", Boolean.class);
            m.setAccessible(true);
            m.invoke(activity, Boolean.FALSE);
            return;
        } catch (NoSuchMethodException e) {
            log("toNext(Boolean) 不存在，退到基础类型形态");
        }
        Method m = splashCls.getDeclaredMethod("toNext", boolean.class);
        m.setAccessible(true);
        m.invoke(activity, Boolean.FALSE);
    }

    /** 通用出口是否已用掉（一个进程只跳一次启动页，防止中途出现的同名页被误跳）。 */
    private static volatile boolean genericSplashHandled = false;

    /** 通用出口是否装上了（自检行要报）。 */
    private static volatile boolean genericExitInstalled = false;

    /** 按类名那套出口是否已就绪。就绪时通用出口让位，只在"类名找不到"时才出手。 */
    private static volatile boolean splashSpecificPathReady = false;

    /**
     * 通用开屏出口：**不依赖类名**，挂 `Activity.onCreate` 的 after，
     * 凡是"启动页样"的 Activity 就按同一套逻辑跳走。
     *
     * 为什么需要它：下面 `installSplashBlocker` 的出口 A/B/C 全都建立在
     * `findClassIfExists("com.yunma.app.ui.start.SplashActivity")` 之上 ——
     * 目标 App 一升级，只要这个类**改名或挪包**，整套 hook 会全部落空，
     * 而"落空"本身是静默的（v1.0 卡死就是这么酿成的）。
     * 页面本身的形状不会变：名字里带 Splash、且自己声明了 `toNext(java.lang.Boolean)`，
     * 就认它是启动页 —— 这样即使类名被改，开屏也不会再卡死。
     */
    private void installGenericSplashExit() {
        try {
            Method m = Xp.findMethod(android.app.Activity.class, "onCreate",
                    android.os.Bundle.class);
            if (m == null) {
                throw new NoSuchMethodException("android.app.Activity#onCreate(Bundle)");
            }
            hook(m, chain -> {
                Object result = chain.proceed();
                if (genericSplashHandled || splashJumped) {
                    return result;
                }
                if (splashSpecificPathReady) {
                    return result;   // 按类名的出口已就绪 —— 不抢它的活，也不刷日志
                }
                final Object act = chain.getThisObject();
                if (act == null) {
                    return result;
                }
                final Class<?> cls = act.getClass();
                String simple = cls.getSimpleName();
                if (simple == null || !simple.toLowerCase().contains("splash")) {
                    return result;   // 只认"启动页样"
                }
                if (!declaresToNext(cls)) {
                    return result;   // 形状也要对得上
                }
                genericSplashHandled = true;
                failed("通用出口：按类名找不到启动页，但按形状认出了 " + cls.getName()
                        + " —— 目标 App 可能改过名/挪过包，走通用出口");
                final Class<?> splashCls2 = cls;
                new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                    @Override
                    public void run() {
                        jumpFromSplash(splashCls2, act, "通用出口(不依赖类名)");
                    }
                });
                return result;
            });
            genericExitInstalled = true;
            logOnce("hook installed: Splash 通用出口 (Activity.onCreate 按形状识别)");
        } catch (Throwable t) {
            log("Splash 通用出口安装失败: " + t);
        }
    }
    private static boolean declaresToNext(Class<?> c) {
        for (Method m : c.getDeclaredMethods()) {
            Class<?>[] pt = m.getParameterTypes();
            if (m.getName().equals("toNext") && pt.length == 1 && pt[0] == Boolean.class) return true;
        }
        return false;
    }

    void installSplashBlocker(ClassLoader cl) {
        installGenericSplashExit();
        try {
            final Class<?> splashCls = Xp.findClassIfExists("com.yunma.app.ui.start.SplashActivity", cl);
            if (splashCls == null) {
                // 静默失效是这类模块最贵的 bug（v1.0 卡死就是它）：类找不到必须出声。
                failed("Splash 出口自检：SplashActivity 类没找到（可能改名/挪包）——"
                        + "按类名的 A/B/C 三条出口全部没装上，本次只靠通用出口兜底");
                return;
            }
            // 出口自检：目标 App 升级后出口方法可能改名/消失，而“hook 装不上”是静默的
            // （v1.0 的教训）。这里把“实际找到哪几条出口”打进日志，排查时不必再上探针。
            Method[] splashMethods = splashCls.getDeclaredMethods();
            StringBuilder exits = new StringBuilder();
            for (String want : new String[]{"showAdvert", "showDefault", "toNext", "initTimer", "onCreate"}) {
                boolean found = false;
                for (Method m : splashMethods) {
                    if (m.getName().equals(want)) {
                        found = true;
                        break;
                    }
                }
                exits.append(want).append('=').append(found ? "有" : "缺").append(' ');
                if (!found) {
                    log("Splash 出口自检：" + want + " 不见了（目标 App 可能已升级/换混淆，需重新核对）");
                }
            }
            log("Splash 出口自检：" + exits.toString().trim() + "｜方法总数 " + splashMethods.length
                    + "｜通用出口=" + (genericExitInstalled ? "有" : "缺"));
            // 出口 A：有缓存广告 -> showAdvert(bean)。官方在此点跳转的时序已实测安全（0 秒进主界面）。
            int hookedA = hookAllNamed(splashCls, "showAdvert", chain -> {
                jumpFromSplash(splashCls, chain.getThisObject(), "官方 showAdvert");
                return null;
            });
            // 出口 B：官方“无广告”兜底 -> showDefault(bean)，与 showAdvert 同相位，同样直接跳。
            int hookedB = hookAllNamed(splashCls, "showDefault", chain -> {
                jumpFromSplash(splashCls, chain.getThisObject(), "官方 showDefault");
                return null;
            });
            // 装没装上必须可见：hookAllNamed 返回实际挂上的重载数，为 0 就是这扇门静默失效了。
            if (hookedA == 0) log("Splash 出口 A(showAdvert) 一个重载都没挂上！");
            if (hookedB == 0) log("Splash 出口 B(showDefault) 一个重载都没挂上！");
            // 观测：官方自己的 toNext（App 走自己的兜底时）也记一笔，避免重复跳转。
            hookAllNamed(splashCls, "toNext", chain -> {
                splashJumped = true;
                log("hit: 官方 toNext(" + (chain.getArgs().size() > 0 ? chain.getArg(0) : "?") + ")");
                return chain.proceed();
            });
            // 出口 C：onCreate 之后主动跳。官方两条出口都哑掉时（我们掐了广告请求链就会这样）
            // 全靠它 —— 开屏永不卡死，且不依赖任何广告回调。
            Method onCreate = Xp.findMethod(splashCls, "onCreate", android.os.Bundle.class);
            if (onCreate == null) {
                log("Splash 出口 C(onCreate) 没找到 —— 开屏兜底只剩通用出口");
            } else {
                hook(onCreate, chain -> {
                    Object result = chain.proceed();
                    if (!splashCls.isInstance(chain.getThisObject())) return result;
                    splashJumped = false;
                    final Object act = chain.getThisObject();
                    new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            jumpFromSplash(splashCls, act, "onCreate+" + SPLASH_JUMP_DELAY_MS + "ms");
                        }
                    }, SPLASH_JUMP_DELAY_MS);
                    return result;
                });
            }
            // initTimer 是 ready 放行之后的下游倒计时（不是兜底出口），不再 noop：
            // 正常情况下我们早在 showAdvert/showDefault 就跳走了，留着它只是少一处多余的干预。
            hookAllNamed(splashCls, "initTimer", chain -> {
                logOnce("hit: initTimer " + (chain.getArgs().size() > 0 ? chain.getArg(0) : "?") + "（未拦截）");
                return chain.proceed();
            });
            splashSpecificPathReady = onCreate != null;
            logOnce("hook installed: Splash 出口 (showAdvert×" + hookedA + " / showDefault×" + hookedB
                    + " / onCreate+" + SPLASH_JUMP_DELAY_MS + "ms)");
        } catch (Throwable t) {
            failed("SplashBlocker FAILED: " + t);
        }
    }
}
