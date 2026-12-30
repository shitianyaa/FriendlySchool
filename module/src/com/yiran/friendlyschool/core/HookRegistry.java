package com.yiran.friendlyschool.core;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

/** 每个功能组独立登记。不同组可以有意监听同一方法，失败的注册留给下一阶段。 */
public final class HookRegistry {
    private final Set<Executable> installed = new HashSet<>();

    public synchronized void once(Executable method, Runnable register) {
        if (installed.contains(method)) return;
        register.run();
        installed.add(method);
    }

    public synchronized int size() {
        return installed.size();
    }

    /** 只允许明确声明的返回类型；继承来的方法需要调用方额外限定实例范围。 */
    public static Method declared(Class<?> type, String name, Class<?> result, Class<?>... args)
            throws NoSuchMethodException {
        Method method = type.getDeclaredMethod(name, args);
        if (method.getReturnType() != result) throw new NoSuchMethodException(type.getName() + "#" + name);
        return method;
    }
}
