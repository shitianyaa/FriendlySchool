package com.yiran.friendlyschool.targets;

import android.content.Context;

import com.yiran.friendlyschool.core.DexKitCache;
import com.yiran.friendlyschool.core.Xp;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;

import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.List;

/** 光影边框国内首页的 Compose 轮播。仅替换首参，保留原函数的空列表分支。 */
final class GybkHomeBanner {
    private static final String OWNER = "com.takeray.nativeapp.feature.banner.HomeBannerCarouselKt";
    private static final String TRACE = "com.takeray.nativeapp.feature.banner.HomeBannerCarousel (HomeBannerCarousel.kt:";
    private static final String PREFIX = "L" + OWNER.replace('.', '/') + ";->";
    private static final String START = "(Ljava/util/List;Lkotlin/jvm/functions/Function1;";
    private static final String SHORT = START + "Landroidx/compose/runtime/Composer;I)V";
    private static final String LONG = START + "Lkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;II)V";

    private GybkHomeBanner() {}

    static Method resolve(Context context, ClassLoader cl) throws Exception {
        long version = DexKitCache.versionCode(context);
        Class<?> owner = Xp.findClass(OWNER, cl);
        return DexKitCache.lookup(context, "gybk-home", 2, version,
                GybkHomeBanner::discover, descriptor -> decode(owner, descriptor),
                () -> version == 400010 ? decode(owner, PREFIX + "H" + LONG)
                        : version == 400002 ? decode(owner, PREFIX + "D" + SHORT) : null);
    }

    private static String discover(DexKitBridge bridge) {
        List<MethodData> candidates = bridge.findMethod(FindMethod.create().matcher(
                MethodMatcher.create().declaredClass(OWNER).returnType("void")
                        .usingStrings(Collections.singletonList(TRACE), StringMatchType.StartsWith)));
        String match = "";
        for (MethodData candidate : candidates) {
            String descriptor = candidate.getDescriptor();
            if (!Modifier.isStatic(candidate.getModifiers()) || !supported(descriptor)) continue;
            for (MethodData call : candidate.getInvokes()) {
                if ("java.util.List".equals(call.getClassName()) && "isEmpty".equals(call.getName())
                        && call.getParamCount() == 0 && "boolean".equals(call.getReturnTypeName())) {
                    if (!match.isEmpty() && !match.equals(descriptor)) return "";
                    match = descriptor;
                    break;
                }
            }
        }
        return match;
    }

    private static boolean supported(String descriptor) {
        return descriptor.startsWith(PREFIX) && (descriptor.endsWith(SHORT) || descriptor.endsWith(LONG));
    }

    private static Method decode(Class<?> owner, String descriptor) {
        if (!supported(descriptor)) return null;
        for (Method method : owner.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != void.class
                    || !descriptor.startsWith(PREFIX + method.getName() + "(")) continue;
            String signature = MethodType.methodType(void.class, method.getParameterTypes()).toMethodDescriptorString();
            if (descriptor.equals(PREFIX + method.getName() + signature)) return method;
        }
        return null;
    }
}
