package com.yiran.friendlyschool.targets;

import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTargetBase;
import com.yiran.friendlyschool.core.Xp;

import io.github.libxposed.api.XposedInterface.Hooker;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 光影边框（GYBK · com.dengziwl.bk）净化 target。
 *
 * <p>同时适配两个架构大版本（按目标类是否存在自动分流）：</p>
 * <ul>
 *   <li>4.0.2+ 原生 Kotlin Compose（{@code com.takeray.nativeapp}）：
 *       广告初始化、冷/热开屏与导出页原生广告统一由 {@code DomesticAdPolicy#getAllowed()}
 *       与 {@code #getMember()} 门控。拦截为 {@code false / true} 后，状态机会主动撤掉启动遮罩，
 *       跳过 TopOn 初始化与广告请求，同时保留开发者隐私合规与账号/支付链路。</li>
 *   <li>3.4.5 旧版 Flutter 宿主（{@code com.dengziwl.bk}）：
 *       拦截 {@code LegacySharedPreferencesPlugin#getAll} 与 {@code #setString}，
 *       将 {@code flutter.vip_type}（及无前缀兼容键）统一改写为 {@code PAID}。</li>
 *   <li>防御性拦截（双版本通用）：no-op {@code com.fl.saas.config.utils.LoadConfigUtil#getRequestData()}，
 *       阻断裸 IP 配置下发与动态代码加载通道。</li>
 * </ul>
 *
 * @author FriendlySchool
 * @date 2026/11/28
 */
public class GybkTarget extends SchoolTargetBase {

    /** 目标应用包名（需与 {@code scope.list} 保持一致）。 */
    private static final String TARGET_PKG = "com.dengziwl.bk";

    /** 日志前缀使用的目标短名称。 */
    private static final String TARGET_NAME = "光影边框";

    /** 避免同一进程重复挂载 hook；使用原子布尔替代非原子的 volatile 读改写（阿里规约 01-(七)17）。 */
    private static final AtomicBoolean HOOKS_INSTALLED = new AtomicBoolean(false);

    // attach 与 onCreate 都会回调，只记录成功的挂点，允许后续补装。
    private final Set<Method> installedMethods = new HashSet<>();

    /** 4.0.2+ 原生广告策略模型类名。 */
    private static final String CLS_AD_POLICY = "com.takeray.nativeapp.model.DomesticAdPolicy";

    /** 4.0.2+ 广告允许总开关方法名。 */
    private static final String METHOD_POLICY_ALLOWED = "getAllowed";

    /** 4.0.2+ 会员免广告判定方法名。 */
    private static final String METHOD_POLICY_MEMBER = "getMember";

    /** 3.4.5 Flutter SharedPreferences 插件类名。 */
    private static final String CLS_SP_PLUGIN =
            "io.flutter.plugins.sharedpreferences.LegacySharedPreferencesPlugin";

    /** 3.4.5 SP 读全量方法名。 */
    private static final String METHOD_GET_ALL = "getAll";

    /** 3.4.5 SP 写字符串方法名。 */
    private static final String METHOD_SET_STRING = "setString";

    /** {@code setString} 方法参数个数。 */
    private static final int SET_STRING_ARG_COUNT = 2;

    /** Java 层带 Flutter 前缀的会员键名。 */
    private static final String KEY_VIP_TYPE = "flutter.vip_type";

    /** Dart 层无前缀兼容会员键名。 */
    private static final String KEY_VIP_TYPE_NO_PREFIX = "vip_type";

    /** 免广告会员状态字面量。 */
    private static final String VALUE_PAID = "PAID";

    /** 期望改写的会员键数量上限（带前缀与无前缀共 2 个）。 */
    private static final int EXPECTED_VIP_KEY_COUNT = 2;

    /** {@code fl.saas} 配置上报工具类名。 */
    private static final String CLS_FL_CONFIG = "com.fl.saas.config.utils.LoadConfigUtil";

    /** {@code fl.saas} 异步配置上报入口方法名。 */
    private static final String METHOD_GET_REQUEST_DATA = "getRequestData";

    @Override
    public String shortName() {
        return TARGET_NAME;
    }

    @Override
    public String packageName() {
        return TARGET_PKG;
    }

    @Override
    public void install(final HookContext ctx) {
        Objects.requireNonNull(ctx, "HookContext 不能为空");
        if (!HOOKS_INSTALLED.compareAndSet(false, true)) {
            return;
        }

        ctx.onAppReady(new HookContext.AppReady() {
            @Override
            public void run(ClassLoader cl) {
                installAllHooks(cl);
            }
        });
    }

    /**
     * 按宿主版本形态安装净化 hook：优先识别 4.0.2 原生广告策略类，并保留 3.4.5 Flutter 兼容路径。
     *
     * @param cl 目标应用运行时 ClassLoader
     */
    private synchronized void installAllHooks(ClassLoader cl) {
        if (cl == null) {
            log("hook FAILED: ClassLoader 为空");
            return;
        }

        Class<?> policyClass = Xp.findClassIfExists(CLS_AD_POLICY, cl);
        Class<?> legacySpClass = Xp.findClassIfExists(CLS_SP_PLUGIN, cl);

        if (policyClass != null) {
            installNativeAdPolicyHooks(policyClass);
            installHomeBannerHook(cl);
        }
        if (legacySpClass != null) {
            installLegacyVipHooks(legacySpClass);
        }
        if (policyClass == null && legacySpClass == null) {
            log("hook FAILED: 未找到 4.0.2 " + CLS_AD_POLICY + " 或 3.4.5 " + CLS_SP_PLUGIN);
        }

        installFlSaasHook(cl);
    }

    /**
     * 4.0.2+ 原生架构：接管 {@code DomesticAdPolicy#getAllowed()} 与 {@code #getMember()}。
     *
     * @param policyClass 已加载的广告策略类
     */
    private void installNativeAdPolicyHooks(Class<?> policyClass) {
        hookBooleanMethod(policyClass, METHOD_POLICY_ALLOWED, "广告策略(allowed)");
        hookBooleanMethod(policyClass, METHOD_POLICY_MEMBER, "广告策略(member)");
    }

    private void hookOnce(Method method, Hooker hooker) {
        if (!installedMethods.contains(method)) {
            Xp.hook(method, hooker);
            installedMethods.add(method);
        }
    }

    /** 4.0.10 的首页轮播有空列表分支，由 Compose 自己完成收尾和重组。 */
    private void installHomeBannerHook(ClassLoader cl) {
        try {
            Class<?> owner = Xp.findClass("com.takeray.nativeapp.feature.banner.HomeBannerCarouselKt", cl);
            Method carousel = owner.getDeclaredMethod("H", List.class,
                    Xp.findClass("kotlin.jvm.functions.Function1", cl),
                    Xp.findClass("kotlin.jvm.functions.Function2", cl),
                    Xp.findClass("androidx.compose.runtime.Composer", cl), int.class, int.class);
            if (carousel.getReturnType() != void.class) {
                return;
            }
            hookOnce(carousel, chain -> {
                Object[] args = chain.getArgs().toArray();
                args[0] = Collections.emptyList();
                logOnce("hit: 首页轮播已收起");
                return chain.proceed(args);
            });
        } catch (Throwable t) {
            logOnce("首页轮播未适配: " + t);
        }
    }

    /**
     * 按方法名挂载布尔返回值的固定覆写 hook，避免静默失效。
     *
     * @param targetClass 目标类
     * @param methodName 目标方法名
     * @param label 日志语义标签
     */
    private void hookBooleanMethod(Class<?> targetClass, String methodName, String label) {
        Boolean fixedValue = resolvePolicyOverride(methodName);
        if (fixedValue == null) {
            log("hook FAILED: " + label + " 未定义策略返回值 " + methodName);
            return;
        }

        try {
            int count = 0;
            for (Method method : targetClass.getDeclaredMethods()) {
                if (!methodName.equals(method.getName())) {
                    continue;
                }
                if (!isBooleanReturnType(method.getReturnType())) {
                    continue;
                }
                hookOnce(method, chain -> {
                    logOnce("hit: " + targetClass.getSimpleName() + "#" + methodName + " -> " + fixedValue);
                    return fixedValue;
                });
                count++;
            }
            if (count == 0) {
                throw new NoSuchMethodException(targetClass.getName() + "#" + methodName);
            }

            logOnce("hook installed: " + label + " " + targetClass.getName()
                    + "#" + methodName + " (" + count + " overloads)");
        } catch (Throwable t) {
            log("hook FAILED: " + label + " " + targetClass.getName() + "#" + methodName + " : " + t);
        }
    }

    /**
     * 3.4.5 旧版 Flutter 兼容路径：读写双侧将 {@code vip_type} 统一改写为 {@code PAID}。
     *
     * @param plugin 已加载的 {@code LegacySharedPreferencesPlugin} 类
     */
    private void installLegacyVipHooks(Class<?> plugin) {
        hookLegacyGetAll(plugin);
        hookLegacySetString(plugin);
    }

    /**
     * 拦截旧版 {@code LegacySharedPreferencesPlugin#getAll}，在读取侧将 {@code vip_type} 改写为 {@code PAID}。
     *
     * @param plugin 已加载的插件类
     */
    private void hookLegacyGetAll(Class<?> plugin) {
        try {
            int count = 0;
            for (Method method : plugin.getDeclaredMethods()) {
                if (!METHOD_GET_ALL.equals(method.getName())) {
                    continue;
                }
                hookOnce(method, chain -> {
                    Object result = chain.proceed();
                    try {
                        if (result instanceof Map) {
                            @SuppressWarnings("unchecked")
                            Map<Object, Object> map = (Map<Object, Object>) result;
                            logOnce("getAll 通路验证，当前 " + KEY_VIP_TYPE + "=" + map.get(KEY_VIP_TYPE));
                            List<String> changes = rewriteLegacyVipMap(map);
                            for (String change : changes) {
                                logOnce("hit: getAll -> " + change);
                            }
                        }
                    } catch (Throwable t) {
                        log("getAll 改写异常: " + t);
                    }

                    return result;
                });
                count++;
            }
            if (count == 0) {
                throw new NoSuchMethodException(CLS_SP_PLUGIN + "#" + METHOD_GET_ALL);
            }

            logOnce("hook installed: 会员判定(读) " + CLS_SP_PLUGIN + "#" + METHOD_GET_ALL
                    + " (" + count + " overloads)");
        } catch (Throwable t) {
            log("hook FAILED: 会员判定(读) " + CLS_SP_PLUGIN + "#" + METHOD_GET_ALL + " : " + t);
        }
    }

    /**
     * 拦截旧版 {@code LegacySharedPreferencesPlugin#setString}，在写入侧将 {@code vip_type} 强制为 {@code PAID}。
     *
     * @param plugin 已加载的插件类
     */
    private void hookLegacySetString(Class<?> plugin) {
        try {
            int count = 0;
            for (Method method : plugin.getDeclaredMethods()) {
                if (!METHOD_SET_STRING.equals(method.getName())
                        || method.getParameterTypes().length != SET_STRING_ARG_COUNT) {
                    continue;
                }
                hookOnce(method, chain -> {
                    try {
                        List<Object> argList = chain.getArgs();
                        if (argList != null && argList.size() == SET_STRING_ARG_COUNT) {
                            Object key = argList.get(0);
                            Object val = argList.get(1);
                            if (shouldRewriteLegacySetString(key, val)) {
                                logOnce("hit: setString -> " + key + " 改写 " + val + " -> " + VALUE_PAID);
                                // 阿里规约 01-(六)9：集合转数组使用类型一致的零长数组
                                Object[] updatedArgs = argList.toArray(new Object[0]);
                                updatedArgs[1] = VALUE_PAID;
                                return chain.proceed(updatedArgs);
                            }
                        }
                    } catch (Throwable t) {
                        log("setString 改写异常: " + t);
                    }

                    return chain.proceed();
                });
                count++;
            }
            if (count == 0) {
                throw new NoSuchMethodException(CLS_SP_PLUGIN + "#" + METHOD_SET_STRING + "(String,String)");
            }

            logOnce("hook installed: 会员判定(写) " + CLS_SP_PLUGIN + "#" + METHOD_SET_STRING
                    + " (" + count + " overloads)");
        } catch (Throwable t) {
            log("hook FAILED: 会员判定(写) " + CLS_SP_PLUGIN + "#" + METHOD_SET_STRING + " : " + t);
        }
    }

    /**
     * 拦截 {@code fl.saas} 异步配置上报，阻断裸 IP 明文下发与反射加载链路（fire-and-forget，不阻塞主流程）。
     *
     * @param cl 目标应用运行时 ClassLoader
     */
    private void installFlSaasHook(ClassLoader cl) {
        try {
            Class<?> cls = Xp.findClassIfExists(CLS_FL_CONFIG, cl);
            if (cls == null) {
                log("hook FAILED: fl.saas 配置 " + CLS_FL_CONFIG + " 类不存在");
                return;
            }

            int count = 0;
            for (Method method : cls.getDeclaredMethods()) {
                if (!METHOD_GET_REQUEST_DATA.equals(method.getName())) {
                    continue;
                }
                hookOnce(method, chain -> {
                    logOnce("noop fl.saas getRequestData（裸 IP 配置/RCE 通道已断）");
                    return null;
                });
                count++;
            }
            if (count == 0) {
                log("hook FAILED: fl.saas 配置 " + CLS_FL_CONFIG + "#" + METHOD_GET_REQUEST_DATA + " 方法不存在");
                return;
            }

            logOnce("hook installed: fl.saas 配置 " + CLS_FL_CONFIG + "#" + METHOD_GET_REQUEST_DATA
                    + " (" + count + " overloads)");
        } catch (Throwable t) {
            log("hook FAILED: fl.saas 配置 " + CLS_FL_CONFIG + "#" + METHOD_GET_REQUEST_DATA + " : " + t);
        }
    }

    /**
     * 解析 4.0.2 广告策略方法的固定布尔覆写值。
     *
     * @param methodName 策略方法名
     * @return {@code Boolean.FALSE} / {@code Boolean.TRUE}；未匹配受控方法时返回 {@code null} 表示不挂载
     */
    static Boolean resolvePolicyOverride(String methodName) {
        if (METHOD_POLICY_ALLOWED.equals(methodName)) {
            return Boolean.FALSE;
        }
        if (METHOD_POLICY_MEMBER.equals(methodName)) {
            return Boolean.TRUE;
        }

        return null;
    }

    /**
     * 判断给定返回类型是否为布尔类型（含基本类型与包装类型）。
     *
     * @param returnType 方法声明返回类型
     * @return {@code true} 表示可安全返回 {@link Boolean}
     */
    static boolean isBooleanReturnType(Class<?> returnType) {
        return returnType == boolean.class || returnType == Boolean.class;
    }

    /**
     * 判断 SP 键是否为旧版 Flutter 会员键（同时兼容带前缀 {@code flutter.vip_type} 与无前缀 {@code vip_type}）。
     *
     * @param key SP 键名对象
     * @return {@code true} 表示命中会员键
     */
    static boolean isVipKey(Object key) {
        return KEY_VIP_TYPE.equals(key) || KEY_VIP_TYPE_NO_PREFIX.equals(key);
    }

    /**
     * 判断旧版 {@code setString} 写入调用是否需要改写为 {@code PAID}。
     *
     * @param key SP 键名
     * @param value 待写入值
     * @return {@code true} 表示命中会员键且当前值非 {@code PAID}
     */
    static boolean shouldRewriteLegacySetString(Object key, Object value) {
        return isVipKey(key) && !VALUE_PAID.equals(value);
    }

    /**
     * 就地改写旧版 {@code getAll} 返回 Map 中已存在的会员键为 {@code PAID}。
     *
     * <p>遵循阿里规约：先判空（{@code isEmpty()}）并复制键集合防止并发修改异常；无命中时不返回 {@code null}。</p>
     *
     * @param map {@code LegacySharedPreferencesPlugin#getAll} 返回的键值映射
     * @return 发生改写的条目描述列表，无改写或入参无效时返回空列表
     */
    static List<String> rewriteLegacyVipMap(Map<Object, Object> map) {
        if (map == null || map.isEmpty()) {
            return Collections.emptyList();
        }

        List<String> changes = new ArrayList<String>(EXPECTED_VIP_KEY_COUNT);
        for (Object key : new ArrayList<Object>(map.keySet())) {
            if (!isVipKey(key)) {
                continue;
            }
            Object current = map.get(key);
            if (!VALUE_PAID.equals(current)) {
                map.put(key, VALUE_PAID);
                changes.add(key + " 重写 " + current + " -> " + VALUE_PAID);
            }
        }

        return changes;
    }
}
