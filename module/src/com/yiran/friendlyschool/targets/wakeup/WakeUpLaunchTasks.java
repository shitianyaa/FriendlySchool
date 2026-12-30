package com.yiran.friendlyschool.targets.wakeup;

import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.HookRegistry;
import com.yiran.friendlyschool.core.Xp;

/** 应用初始化任务及第三方 SDK。 */
final class WakeUpLaunchTasks extends HookGroup {
    WakeUpLaunchTasks() {
        super(WakeUpTarget.NAME);
    }

    // ------------------------------------------------------------ C组：launchmanager 任务拦截

    /** launchmanager 任务基类（框架类名 6.5.0/6.6.0 一致）。 */
    private static final String LAUNCH_TASK_BASE = "com.homework.launchmanager.task.Task";

    /**
     * C组任务名黑名单 —— 都是 App 自己写的任务标识字符串（6.5.0 各任务构造器
     * super("…") 逐一实读；R8 不动字符串常量，6.6.0 实测 10 个全在），
     * 不依赖任何混淆类名/方法名。
     */
    private static final String[] LAUNCH_TASK_KILL = new String[] {
            "AdvertisementSdkInitTask",   // C1  FastAd 广告聚合初始化
            "AdConfigTask",               // C2  广告配置拉取
            "OaidInitTask",               // C4  OAID 采集
            "DeviceIdTask",               // C9  设备唯一指纹
            "TrackerInitTask",            // C5  nlog.daxuesoutijiang.com 行为埋点
            "RLogInitTask",               // C6  远程日志上报
            "LoggerInitTask",             // C6  内部日志上报
            "PayTask",                    // C11 支付 SDK 初始化
            "PushInitDelayTask",          // C12 推送 SDK 延迟初始化
            "DpSdkTask",                  // C10 DProtect 风控/设备指纹
    };
    /**
     * C3/C7/C8：底层广告与反作弊子系统的直挂钩（类名/方法名可读且两版本一致）。
     *
     * 原 C1/C1b/C2/C4/C5/C6/C9/C10/C11/C12（按混淆类名挂钩的启动任务）已全部退役——
     * 6.6.0 里 o0O0Ooo.o00Ooo 这个类名甚至被混淆器换给了广告渲染回调类。统一改由
     * {@link #installLaunchTaskKill} 按任务名字符串拦截（见 {@link #install}），
     * 黑名单见 {@link #LAUNCH_TASK_KILL}。
     */
    void installSubsystemHooks(ClassLoader cl) {
        // C3: 快手反作弊武器库与僵尸进程探测彻底阻断 (WeaponHI & dg)
        try {
            Class<?> dgCls = Xp.findClassIfExists("com.kuaishou.weapon.p0.dg", cl);
            if (dgCls != null) {
                for (java.lang.reflect.Method m : dgCls.getDeclaredMethods()) {
                    Class<?> ret = m.getReturnType();
                    if (ret == String.class) {
                        hook(m, chain -> "");
                    } else if (ret == int.class || ret == Integer.class) {
                        hook(m, chain -> 0);
                    } else if (ret == java.util.Set.class) {
                        hook(m, chain -> java.util.Collections.emptySet());
                    } else if (ret == org.json.JSONObject.class) {
                        hook(m, chain -> new org.json.JSONObject());
                    } else {
                        hook(m, chain -> defaultValueOf(ret));
                    }
                }
                logOnce("hook installed: C3 快手武器库 dg#allMethods 探测置空");
            } else logOnce("可选组件未集成 dg");
        } catch (Throwable t) {
            failed("C3 dg hook FAILED: " + t);
        }

        try {
            Class<?> weaponCls = Xp.findClassIfExists("com.kuaishou.weapon.p0.WeaponHI", cl);
            if (weaponCls != null) {
                for (java.lang.reflect.Method m : weaponCls.getDeclaredMethods()) {
                    Class<?> ret = m.getReturnType();
                    if (ret == void.class) {
                        hook(m, chain -> defaultValueOf(ret));
                    } else if (ret == boolean.class || ret == Boolean.class) {
                        hook(m, chain -> Boolean.FALSE);
                    } else if (ret == String.class) {
                        hook(m, chain -> "");
                    } else {
                        hook(m, chain -> defaultValueOf(ret));
                    }
                }
                logOnce("hook installed: C3 快手武器库 WeaponHI 全部方法置空");
            } else logOnce("可选组件未集成 weapon");
        } catch (Throwable t) {
            failed("C3 WeaponHI hook FAILED: " + t);
        }

        // C7: FastAd 四大网盟聚合子入口彻底灭活 (百度, 穿山甲, 快手, 优量汇)
        hookReplaceAllNamed(cl, "com.fastad.baidu.FastAdBDManager", "initBaiduSDK", "C7 百度广告初始化");
        hookReplaceAllNamed(cl, "com.fastad.csj.FastAdCsjManager", "initCsjSDK", "C7 穿山甲广告初始化");
        String fastAdKs = "com.fastad.ks.FastAdKsManager";
        if (Xp.findClassIfExists(fastAdKs, cl) != null)
            hookReplaceAllNamed(cl, fastAdKs, "initKsSdk", "C7 快手广告初始化");
        else logOnce("可选组件未集成 FastAdKsManager");
        hookReplaceAllNamed(cl, "com.fastad.ylh.FastAdYlhManager", "initYlhSDK", "C7 优量汇广告初始化");

        // C8: 快手原生 KsAdSDK 灭活
        try {
            Class<?> ksSdkCls = Xp.findClassIfExists("com.kwad.sdk.api.KsAdSDK", cl);
            if (ksSdkCls != null) {
                for (java.lang.reflect.Method m : ksSdkCls.getDeclaredMethods()) {
                    if ("init".equals(m.getName())) {
                        hook(m, chain -> Boolean.TRUE);
                    } else if ("start".equals(m.getName())) {
                        hook(m, chain -> defaultValueOf(m.getReturnType()));
                    }
                }
                logOnce("hook installed: C8 KsAdSDK init/start 置空");
            } else logOnce("可选组件未集成 ksSdk");
        } catch (Throwable t) {
            failed("C8 KsAdSDK hook FAILED: " + t);
        }
    }

    /**
     * C组任务拦截：launchmanager（com.homework.launchmanager，框架类名两版本一致）
     * 的每个启动任务都会把**任务名字符串**传进基类构造器——
     * Task 唯一构造器是 Task(String)，两条继承链（直接 extends Task / 经
     * OooO0o(String)→super(str)）都把名字原样传入（6.6.0 反编译实证）。
     * 所以挂 Task 的全部构造器，getArg(0) 就是任务名，proceed 前即可判定，
     * 不依赖任何混淆类名；命中黑名单再对该实例的具体类动态 no-op 其 run()。
     *
     * 挂在 install() 的 attach 相位：任务实例的构造必然在 Application 初始化之后，
     * 即必然晚于本挂钩；构造先于 run，拦截才成立。
     */
    void installLaunchTaskKill(ClassLoader cl) {
        try {
            Class<?> taskCls = Xp.findClass(LAUNCH_TASK_BASE, cl);
            int ctorCount = hookConstructors(taskCls, chain -> {
                String taskName = null;
                try {
                    for (Object a : chain.getArgs().toArray()) {
                        if (a instanceof String && isKillTask((String) a)) {
                            taskName = (String) a;
                            break;
                        }
                    }
                    if (taskName == null) {
                        return chain.proceed();
                    }
                } catch (Throwable t) {
                    failed("C组 task 检查 FAILED: " + t);
                    return chain.proceed();
                }
                // 先让构造完成（字段写入、内部状态就绪），再取实例挂 run()
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self != null) {
                        hookTaskRunNoop(taskName, self.getClass());
                    } else {
                        logOnce("C组 告警: 任务 " + taskName
                                + " 构造完成但拿不到实例（getThisObject=null），本条未拦截");
                    }
                } catch (Throwable t) {
                    failed("C组 task kill FAILED (" + taskName + "): " + t);
                }
                return result;
            });
            if (ctorCount == 0) {
                failed("启动任务缺少可用构造器");
                return;
            }

            log("hook installed: C组 Task 构造器挂钩 " + ctorCount
                    + " 个，任务名黑名单 " + LAUNCH_TASK_KILL.length + " 项");
        } catch (Throwable t) {
            failed("C组 task kill 挂钩 FAILED: " + t);
        }
    }

    private void hookTaskRunNoop(String taskName, Class<?> taskClass) {
        try {
            java.lang.reflect.Method method = HookRegistry.declared(taskClass, "run", void.class);
            hook(method, chain -> {
                logOnce("C组 task kill: " + taskName);
                return null;
            });
        } catch (Throwable t) {
            logOnce("启动任务不可用 " + taskName + " " + t.getClass().getSimpleName());
        }
    }

    private boolean isKillTask(String name) {
        for (String s : LAUNCH_TASK_KILL) {
            if (s.equals(name)) {
                return true;
            }
        }
        return false;
    }
}
