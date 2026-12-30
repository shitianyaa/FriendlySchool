package com.yiran.friendlyschool.targets.wakeup;

import android.content.Context;

import com.yiran.friendlyschool.core.DexKitCache;
import com.yiran.friendlyschool.core.Xp;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;

/** 用开屏调用链确定广告策略类，再按广告位标识查找同类的热启动与商城开关。 */
final class WakeUpSplashGate {
    private static final String SPLASH = "com.suda.yzune.wakeupschedule.SplashActivity";
    private static final String KNOWN_572 = "o0OOo000.OooO0OO#OooO0OO#o0OO00O#OooO00o#OooO0O0";
    private static final int RULE_VERSION = 4;

    final Method method;
    private final String caller;
    final String hot;
    final String store;

    private WakeUpSplashGate(Method method, String caller, String hot, String store) {
        this.method = method;
        this.caller = caller;
        this.hot = hot;
        this.store = store;
    }

    boolean fromSplash() {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            if (SPLASH.equals(frame.getClassName()) && caller.equals(frame.getMethodName())) {
                return true;
            }
        }
        return false;
    }

    static WakeUpSplashGate resolve(Context context, ClassLoader cl, long version) {
        if (context == null) return null;
        try {
            return DexKitCache.lookup(context, "wakeup-splash", RULE_VERSION, version,
                    WakeUpSplashGate::discover, value -> parse(value, cl),
                    () -> version == 572 ? parse(KNOWN_572, cl) : null);
        } catch (Throwable t) {
            Xp.log("WakeUp 开屏缓存不可用: " + t);
            return version == 572 ? parse(KNOWN_572, cl) : null;
        }
    }

    private static String discover(DexKitBridge bridge) {
        List<MethodData> callers = bridge.findMethod(FindMethod.create().matcher(
                MethodMatcher.create().declaredClass(SPLASH).paramCount(0).returnType("void")
                        .usingStrings("not showAd,jumpMainPage", "fetchAD")));
        if (callers.size() != 1) return "";
        MethodData caller = callers.get(0);
        List<String> strings = caller.getUsingStrings();
        if (Modifier.isStatic(caller.getModifiers()) || !strings.contains("fetchAD")
                || !strings.contains("not showAd,jumpMainPage")) return "";
        MethodData match = null;
        for (MethodData target : caller.getInvokes()) {
            if (target.getParamCount() != 0 || !"boolean".equals(target.getReturnTypeName())
                    || !Modifier.isStatic(target.getModifiers())) continue;
            if (match != null && !match.getDescriptor().equals(target.getDescriptor())) return "";
            match = target;
        }
        if (match == null) return "";
        String owner = match.getClassName();
        return owner + "#" + match.getName() + "#" + caller.getName()
                + "#" + placement(bridge, owner, "hotSplash")
                + "#" + placement(bridge, owner, "scheduleInsert");
    }

    private static String placement(DexKitBridge bridge, String owner, String placement) {
        List<MethodData> methods = bridge.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                .declaredClass(owner).paramCount(0).returnType("boolean")
                .usingStrings(Arrays.asList(placement, "adType"), StringMatchType.Equals)));
        if (methods.size() != 1 || !Modifier.isStatic(methods.get(0).getModifiers())) return "";
        return methods.get(0).getName();
    }

    private static String checkedPlacement(Method cold, String name) {
        if (name.isEmpty() || name.equals(cold.getName())) return "";
        try {
            Method m = cold.getDeclaringClass().getDeclaredMethod(name);
            if (m.getReturnType() == boolean.class && Modifier.isStatic(m.getModifiers())) return name;
        } catch (NoSuchMethodException ignored) {
            // 辅助广告位失效不能影响开屏。
        }
        return "";
    }

    private static WakeUpSplashGate parse(String value, ClassLoader cl) {
        String[] parts = value.split("#", -1);
        if (parts.length != 5) return null;
        try {
            Method caller = Xp.findClass(SPLASH, cl).getDeclaredMethod(parts[2]);
            Method gate = Xp.findClass(parts[0], cl).getDeclaredMethod(parts[1]);
            if (caller.getReturnType() != void.class || Modifier.isStatic(caller.getModifiers())
                    || gate.getReturnType() != boolean.class || !Modifier.isStatic(gate.getModifiers())
                    || gate.getDeclaringClass().getClassLoader() == null) return null;
            String hot = checkedPlacement(gate, parts[3]);
            String store = checkedPlacement(gate, parts[4]);
            if (hot.equals(store)) {
                hot = "";
                store = "";
            }
            return new WakeUpSplashGate(gate, parts[2], hot, store);
        } catch (ReflectiveOperationException | LinkageError | SecurityException e) {
            return null;
        }
    }
}
