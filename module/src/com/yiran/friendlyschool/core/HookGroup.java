package com.yiran.friendlyschool.core;

import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;

/** 由目标持有的功能组。安装结果与运行时命中分别记录。 */
public abstract class HookGroup {
    private final String name;
    private final HookRegistry registry = new HookRegistry();
    private final Set<String> completed = new HashSet<>();
    private final Set<String> pending = new HashSet<>();
    private final Set<String> skipped = new HashSet<>();
    private final Set<String> logged = new HashSet<>();
    private boolean incomplete;
    private int matches;
    private boolean absent;

    protected HookGroup(String name) {
        this.name = name;
    }

    public final String shortName() {
        return name;
    }

    protected final void log(String message) {
        Xp.log(name + " | " + message);
    }

    protected final void logOnce(String message) {
        synchronized (logged) {
            if (logged.size() >= 256 || !logged.add(message)) return;
        }
        log(message);
    }

    /** attach/onCreate 两阶段只补装未完成的功能。一个功能失败不影响后续功能。 */
    public final synchronized void installFeature(String feature, Runnable install) {
        if (completed.contains(feature)) return;
        incomplete = false;
        matches = 0;
        absent = false;
        int before = registry.size();
        try {
            install.run();
        } catch (Throwable problem) {
            failed(feature + " 安装异常: " + problem.getClass().getSimpleName());
        }
        if (absent && !incomplete && matches == 0) {
            skipped.add(feature);
            pending.remove(feature);
            return;
        }
        skipped.remove(feature);
        if (!incomplete && matches == 0) failed(feature + " 没有可用方法");
        if (incomplete) {
            pending.add(feature);
        } else {
            completed.add(feature);
            pending.remove(feature);
        }
        logOnce("安装 " + feature + " " + (incomplete ? "未完成" : "完成")
                + " 匹配=" + matches + " 新增登记=" + (registry.size() - before));
    }

    public final synchronized String status() {
        return "完成=" + completed.size() + " 未完成=" + pending + (skipped.isEmpty() ? "" : " 未集成=" + skipped);
    }

    /** 可选依赖不存在时显式标记，下一装载阶段允许复查。 */
    protected final synchronized void optionalMissing(String label) {
        absent = true;
        logOnce("可选组件未加载 " + label);
    }

    protected final synchronized void failed(String message) {
        incomplete = true;
        logOnce(message);
    }

    protected final void hook(Method method, Hooker hooker) {
        hook(method, ExceptionMode.DEFAULT, hooker);
    }

    protected final void hook(Method method, ExceptionMode mode, Hooker hooker) {
        registry.once(method, () -> Xp.hook(method, mode, hooker));
        recordMatches(1);
    }

    /** 成组安装的挂钩仅在整组成功后计数。 */
    protected final synchronized void recordMatches(int count) {
        matches += count;
    }

    protected final int hookConstructors(Class<?> type, Hooker hooker) {
        int count = 0;
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            try {
                registry.once(constructor, () -> Xp.hook(constructor, hooker));
                count++;
            } catch (Throwable t) {
                failed(type.getName() + " 构造器注册失败 " + t.getClass().getSimpleName());
            }
        }
        recordMatches(count);
        return count;
    }

    protected final int hookAllNamed(Class<?> type, String name, Hooker hooker) {
        return each(type, name, method -> hook(method, hooker));
    }

    protected final int each(Class<?> type, String name, java.util.function.Consumer<Method> action) {
        int count = 0;
        for (Method m : type.getDeclaredMethods()) {
            if (!name.equals(m.getName())) continue;
            try {
                action.accept(m);
                count++;
            } catch (Throwable t) {
                failed("注册失败 " + type.getName() + "#" + name + " " + t.getClass().getSimpleName());
            }
        }
        if (count == 0) failed("无可用重载 " + type.getName() + "#" + name);
        return count;
    }

    protected static Object defaultValueOf(Class<?> t) {
        if (!t.isPrimitive() || t == void.class) return null;
        if (t == boolean.class) return Boolean.FALSE;
        if (t == int.class) return 0;
        if (t == long.class) return 0L;
        if (t == short.class) return (short) 0;
        if (t == byte.class) return (byte) 0;
        if (t == char.class) return (char) 0;
        if (t == float.class) return 0f;
        if (t == double.class) return 0d;
        return null;
    }

    protected final void hookAllMethodsNoop(Class<?> type, String name, String label) {
        int count = each(type, name, m -> {
            if (m.getReturnType().isPrimitive() && m.getReturnType() != void.class)
                throw new IllegalArgumentException("不能为基本类型返回 null");
            hook(m, chain -> null);
        });
        if (count > 0) logOnce("hook installed: " + label + " (" + count + ")");
    }

    /** 让门禁方法直接返回 false（广告开关这类）。 */
    protected final void hookFalse(ClassLoader cl, String className, final String method, final String label) {
        try {
            Class<?> cls = Xp.findClass(className, cl);
            Method m = HookRegistry.declared(cls, method, boolean.class);
            hook(m, chain -> {
                logOnce("gate " + label + " -> false (" + method + ")");
                return Boolean.FALSE;
            });
            log("hook installed: " + label + " " + className + "#" + method);
        } catch (Throwable t) {
            failed("hook FAILED: " + label + " " + className + "#" + method + " : " + t);
        }
    }

    /** 让指定签名的方法变成空实现（返回 null）。 */
    protected final void hookNoop(ClassLoader cl, String className, final String method,
                                  Object[] params, String label) {
        try {
            Class<?> cls = Xp.findClass(className, cl);
            Method m = cls.getDeclaredMethod(method, toClassArray(params, cl));
            if (m.getReturnType().isPrimitive() && m.getReturnType() != void.class)
                throw new NoSuchMethodException("返回类型不兼容 " + label);
            hook(m, chain -> {
                logOnce("noop " + label + " (" + method + ")");
                return null;
            });
            log("hook installed: " + label + " " + className + "#" + method);
        } catch (Throwable t) {
            failed("hook FAILED: " + label + " " + className + "#" + method + " : " + t);
        }
    }

    protected final void hookReplaceAllNamed(ClassLoader cl, String className, String name, String label) {
        try {
            Class<?> type = Xp.findClass(className, cl);
            int count = each(type, name, m -> {
                Class<?> rt = m.getReturnType();
                if (rt == boolean.class || rt == Boolean.class) hook(m, chain -> Boolean.TRUE);
                else if (rt == int.class || rt == Integer.class) hook(m, chain -> 0);
                else if (!rt.isPrimitive() || rt == void.class) hook(m, chain -> null);
                else throw new IllegalArgumentException("不支持的返回类型");
            });
            if (count > 0) logOnce("hook installed: " + label + " (" + count + ")");
        } catch (Throwable t) {
            failed("hook FAILED: " + label + " " + t);
        }
    }


    /** 按资源名找视图，置 GONE 并把高度压成 0（避免留下空槽位）。 */
    protected final void hideViewById(View root, String resName) {
        if (root == null || resName == null) {
            return;
        }
        try {
            int id = root.getResources().getIdentifier(resName, "id", root.getContext().getPackageName());
            if (id != 0) {
                View v = root.findViewById(id);
                if (v != null) {
                    v.setVisibility(View.GONE);
                    ViewGroup.LayoutParams lp = v.getLayoutParams();
                    if (lp != null) {
                        lp.height = 0;
                        v.setLayoutParams(lp);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 参数类型数组：既接受 {@code Class}，也接受**类名字符串** —— legacy 的
     * {@code findAndHookMethod} 两种都吃（字符串由它自己 findClass 解出来），
     * 本模块 WakeUp 的"首页弹窗"就是写成字符串传的。
     *
     * 迁移时这里曾经只做 {@code (Class<?>) params[i]} 强转 —— 结果字符串形态直接抛
     * ClassCastException，那条 hook 静默地没装上（2026-10-01 真机发现）。
     * 解不出来的类名当错误上抛，由调用点的 try/catch 落成 hook FAILED 日志。
     */
    private static Class<?>[] toClassArray(Object[] params, ClassLoader cl) throws ClassNotFoundException {
        Class<?>[] out = new Class<?>[params.length];
        for (int i = 0; i < params.length; i++) {
            Object p = params[i];
            if (p instanceof Class) {
                out[i] = (Class<?>) p;
            } else if (p instanceof String) {
                out[i] = Xp.findClass((String) p, cl);
            } else {
                throw new IllegalArgumentException("参数类型既不是 Class 也不是 String: " + p);
            }
        }
        return out;
    }
}
