package com.yiran.friendlyschool.targets;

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
import java.util.Collections;
import java.util.List;

/** 光影边框国内首页的 Compose 轮播。仅替换首参，保留原函数的空列表分支。 */
final class GybkHomeBanner {
    private static final String OWNER = "com.takeray.nativeapp.feature.banner.HomeBannerCarouselKt";
    private static final String TRACE = "com.takeray.nativeapp.feature.banner.HomeBannerCarousel (HomeBannerCarousel.kt:";
    private static final String COMPOSER = "androidx.compose.runtime.Composer";
    private static final String CALLBACK = "kotlin.jvm.functions.Function1";

    private GybkHomeBanner() {}

    static Method resolve(Context context, ClassLoader cl) throws Exception {
        long version = DexKitCache.versionCode(context);
        Class<?> owner = Xp.findClass(OWNER, cl);
        return DexKitCache.lookup(context, "gybk-home", 1, version,
                GybkHomeBanner::discover, name -> decode(owner, name),
                () -> version == 400010 ? decode(owner, "H")
                        : version == 400002 ? decode(owner, "D") : null);
    }

    private static String discover(DexKitBridge bridge) {
        List<MethodData> candidates = bridge.findMethod(FindMethod.create().matcher(
                MethodMatcher.create().declaredClass(OWNER).returnType("void")
                        .usingStrings(Collections.singletonList(TRACE), StringMatchType.StartsWith)));
        if (candidates.size() != 1) return "";
        MethodData candidate = candidates.get(0);
        for (MethodData call : candidate.getInvokes()) {
            if ("java.util.List".equals(call.getClassName()) && "isEmpty".equals(call.getName())
                    && call.getParamCount() == 0) return candidate.getName();
        }
        return "";
    }

    private static Method decode(Class<?> owner, String name) {
        Method found = null;
        for (Method method : owner.getDeclaredMethods()) {
            if (!method.getName().equals(name) || method.getReturnType() != void.class
                    || !Modifier.isStatic(method.getModifiers())) continue;
            Class<?>[] p = method.getParameterTypes();
            if (p.length != 4 && p.length != 6) continue;
            if (p[0] != List.class || !CALLBACK.equals(p[1].getName())) continue;
            if (p.length == 4) {
                if (!COMPOSER.equals(p[2].getName()) || p[3] != int.class) continue;
            } else if (!"kotlin.jvm.functions.Function2".equals(p[2].getName())
                    || !COMPOSER.equals(p[3].getName()) || p[4] != int.class || p[5] != int.class) {
                continue;
            }
            if (found != null) return null;
            found = method;
        }
        return found;
    }
}
