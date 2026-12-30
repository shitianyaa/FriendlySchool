package com.yiran.friendlyschool.core;

import android.app.Application;
import android.content.Context;

import java.lang.reflect.Method;

/**
 * 一次进程注入的上下文。
 *
 * 合并前两个模块各自在 handleLoadPackage 里挂 Application.attach / Application.onCreate，
 * 现在这段逻辑只有一份，就是 {@link #onAppReady}。
 *
 * 与 legacy 版的差异只有一处：入参从 {@code XC_LoadPackage.LoadPackageParam} 换成了
 * 「包名 / 进程名 / ClassLoader」三元组 —— 现代 API 里没有 LoadPackageParam 这个等价物，
 * 这些东西都在 {@code PackageReadyParam} 上（见入口类 FriendlySchoolHook）。
 */
public final class HookContext {

    /** 目标 App 的包名。 */
    public final String packageName;

    /** 进程名（可能是 :remote 之类）。 */
    public final String processName;

    /** 这个进程的应用 ClassLoader（现代 API 里是 PackageReadyParam#getClassLoader）。 */
    public final ClassLoader classLoader;

    private final HookRegistry lifecycle = new HookRegistry();

    public HookContext(String packageName, String processName, ClassLoader classLoader) {
        this.packageName = packageName;
        this.processName = processName;
        this.classLoader = classLoader;
    }

    /** 要等 App 自己装载完才能做的事。 */
    public interface AppReady {
        void run(ClassLoader appClassLoader);
    }

    /**
     * 在 Application 被 attach 之后、以及 onCreate 之后各回调一次。
     *
     * 两次是刻意的：被加固（易盾）的 App 在 attach 时业务类可能还没解密装载，
     * 各功能需按注册结果去重，第二次只补装未完成项。
     *
     * 与 legacy 实现保持同样的取值：
     *   attach   -> Context.getClassLoader()（chain 的 0 号参数）
     *   onCreate -> Application.getClassLoader()（chain 的 this 指针）
     * 原方法先执行（proceed），回调在之后 —— 与 legacy 的 afterHookedMethod 同相位。
     */
    public void onAppReady(final AppReady action) {
        onAppReadyWithContext((cl, context) -> action.run(cl));
    }

    /** 在 attach 和 onCreate 之后传递宿主上下文。 */
    public interface AppReadyWithContext {
        void run(ClassLoader cl, Context context);
    }

    public void onAppReadyWithContext(final AppReadyWithContext action) {
        register("attach", action, Context.class);
        register("onCreate", action);
    }

    private void register(String phase, AppReadyWithContext action, Class<?>... params) {
        try {
            Method method = Application.class.getDeclaredMethod(phase, params);
            lifecycle.once(method, () -> Xp.hook(method, chain -> {
                Object result = chain.proceed();
                try {
                    Context context = (Context) (params.length == 0 ? chain.getThisObject() : chain.getArg(0));
                    if (context != null && packageName.equals(context.getPackageName())) {
                        ClassLoader cl = context.getClassLoader();
                        if (cl != null) action.run(cl, context);
                        else Xp.log("Application#" + phase + " 缺少 ClassLoader");
                    }
                } catch (Throwable t) {
                    Xp.log("onAppReady(" + phase + ") 回调失败: " + t.getClass().getSimpleName());
                }
                return result;
            }));
        } catch (Throwable t) {
            Xp.log("Application#" + phase + " 注册失败: " + t.getClass().getSimpleName());
        }
    }

    /**
     * 拿 Application Context（ActivityThread.currentApplication()，boot classloader 反射，
     * 不碰目标 App 类）。拿不到返回 null —— 调用方必须退回原方法并出声，不得静默降级。
     */
    public static Context currentApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread", false, null);
            java.lang.reflect.Method current = at.getDeclaredMethod("currentApplication");
            current.setAccessible(true);
            Object app = current.invoke(null);
            return app instanceof android.content.Context ? (android.content.Context) app : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
