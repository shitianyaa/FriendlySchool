package com.yiran.friendlyschool.targets.yicampus;

import android.app.Activity;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.AssetManager;
import android.os.Build;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.Xp;
import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedInterface.Hooker;
import java.io.FileNotFoundException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import static com.yiran.friendlyschool.targets.yicampus.YiCampusTarget.TARGET_PKG;

/** 隐私和系统调用防护。独立限制活动口令弹窗的实例范围。 */
final class YiCampusPrivacy extends HookGroup {
    YiCampusPrivacy() {
        super(YiCampusTarget.NAME);
    }

    /** 调用栈追踪 SDK 匹配特征（小写），用于阻断应用列表嗅探与异常 shell 调用。 */
    private static final String[] TRACKING_CALLERS = new String[] {
            "hzjizhun", "baihemob", "kuaishou", "weapon", "anythink", "bytedance",
            "byazt", "beizi", "sigmob", "octopus", "ubix", "mob", "sharesdk",
            "yfanads", "gameley", "domob", "yunma.third.advert", "qumeng", "adscope",
            "alliance", "meishu", "baidu.mobads", "com.qm.", "com.zj.",
            "com.ipd.dsp", "windmill", "cn.fly"
    };

    private static final Pattern DANGEROUS_CMD_PATTERN = Pattern.compile(
            "(?:^|[\\s,\\[\\]\"'=/;:|&<>()])(?:curl|su|sh|ash|bash|chmod)(?:$|[\\s,\\[\\]\"'=;:|&<>()])",
            Pattern.CASE_INSENSITIVE
    );

    void installSystemHooks(ClassLoader cl) {
        installFeature("进程调用", this::installShellDefense);
        installFeature("资产访问", this::installAssetDefense);
        installFeature("应用查询", () -> installPrivacyDefense(cl));
        installFeature("剪贴板", this::installClipboardDefense);
        installFeature("广告组件", this::installZjGuard);
    }
    /**
     * ZJ 广告 SDK 守卫（2026-10-24，随 7.8.7 适配勘察新增）。
     *
     * 7.8.7 的 ZJ SDK（com.zj.zjsdkplug 为其动态插件 dex，assets/Z<32hex>J.jar）首次在
     * manifest 挂出全套广告组件：插屏/激励/开屏/H5/摇一摇（SensorTransparentAdActivity）/
     * 下载弹窗/反馈页共 7 个 Activity + 下载 Service 群。其代码在运行时才解密可见，静态
     * 不可见 —— 所以按**运行时类名前缀匹配**拦截，不提前加载任何 ZJ 类；zjsdkplug 整包
     * 皆广告功能、com.zj. 前缀不可能是易校园自有代码，前缀匹配对 SDK 后续加组件免疫。
     *
     * 兼作**观测哨兵**：截至 7.8.7 尚未观测到 ZJ 实际出广告，是否激活由命中日志回答
     * （每次命中记录具体类名，logOnce 防刷屏）。
     *
     * 明确不做：不拦插件 jar 加载（会破坏宿主状态机——JM v1.0 开屏卡死教训）；
     * 不拦 receiver（活动/服务被断后它们没有输入源）。
     */
    private void installZjGuard() {
        final String prefix = "com.zj.";
        // 展示面：Activity.onCreate after -> finish()。不能 skip：不调 super 会
        // SuperNotCalledException 崩溃，after+finish 与通用开屏出口同模式。
        try {
            Method actOnCreate = Xp.findMethod(android.app.Activity.class, "onCreate",
                    android.os.Bundle.class);
            if (actOnCreate == null) {
                throw new NoSuchMethodException("android.app.Activity#onCreate(Bundle)");
            }
            hook(actOnCreate, chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Activity
                        && self.getClass().getName().startsWith(prefix)) {
                    logOnce("ZJ guard: 拦截广告 Activity -> finish() "
                            + self.getClass().getName());
                    ((Activity) self).finish();
                }
                return result;
            });
            log("hook installed: ZJ guard[Activity] onCreate -> finish()");
        } catch (Throwable t) {
            failed("ZJ guard[Activity] FAILED: " + t);
        }
        // 下载面：Service.onCreate after -> stopSelf()
        try {
            Method svcOnCreate = Xp.findMethod(android.app.Service.class, "onCreate");
            if (svcOnCreate == null) {
                throw new NoSuchMethodException("android.app.Service#onCreate()");
            }
            hook(svcOnCreate, chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof android.app.Service
                        && self.getClass().getName().startsWith(prefix)) {
                    logOnce("ZJ guard: 拦截下载 Service -> stopSelf() "
                            + self.getClass().getName());
                    ((android.app.Service) self).stopSelf();
                }
                return result;
            });
            log("hook installed: ZJ guard[Service.onCreate] -> stopSelf()");
        } catch (Throwable t) {
            failed("ZJ guard[Service.onCreate] FAILED: " + t);
        }
        // 下载面：Service.onStartCommand before -> 跳过执行
        try {
            Method svcStart = Xp.findMethod(android.app.Service.class, "onStartCommand",
                    android.content.Intent.class, int.class, int.class);
            if (svcStart == null) {
                throw new NoSuchMethodException(
                        "android.app.Service#onStartCommand(Intent,int,int)");
            }
            hook(svcStart, chain -> {
                Object self = chain.getThisObject();
                if (self != null && self.getClass().getName().startsWith(prefix)) {
                    logOnce("ZJ guard: 拦截下载 Service#onStartCommand "
                            + self.getClass().getName());
                    // START_NOT_STICKY(2)：进程被杀后不重建；跳过原实现不做任何下载工作
                    //（AOSP：0=STICKY_COMPATIBILITY 并非"不重启"，2 才是不重建）
                    return android.app.Service.START_NOT_STICKY;
                }
                return chain.proceed();
            });
            log("hook installed: ZJ guard[Service.onStartCommand] -> START_NOT_STICKY");
        } catch (Throwable t) {
            failed("ZJ guard[Service.onStartCommand] FAILED: " + t);
        }
    }

    private void installShellDefense() {
        try {
            Hooker runtimeExecHook = chain -> {
                String cmdStr = "";
                if (!chain.getArgs().isEmpty()) {
                    Object first = chain.getArg(0);
                    if (first instanceof String) {
                        cmdStr = (String) first;
                    } else if (first instanceof String[]) {
                        cmdStr = Arrays.toString((String[]) first);
                    }
                }
                if (isDangerousCommand(cmdStr) || isCallerTracked()) {
                    logOnce("BLOCKED shell exec");
                    throw new SecurityException("FuckYiCampus: Blocked malicious shell execution");
                }
                return chain.proceed();
            };

            for (Method m : Runtime.class.getDeclaredMethods()) {
                if ("exec".equals(m.getName())) {
                    hook(m, ExceptionMode.PASSTHROUGH, runtimeExecHook);
                }
            }

            for (Method m : ProcessBuilder.class.getDeclaredMethods()) {
                if ("start".equals(m.getName())) {
                    hook(m, ExceptionMode.PASSTHROUGH, chain -> {
                        Object self = chain.getThisObject();
                        ProcessBuilder pb = (self instanceof ProcessBuilder) ? (ProcessBuilder) self : null;
                        List<String> command = pb != null ? pb.command() : null;
                        String cmdStr = command != null ? command.toString() : "";
                        if (isDangerousCommand(cmdStr) || isCallerTracked()) {
                            logOnce("BLOCKED ProcessBuilder.start");
                            throw new SecurityException("FuckYiCampus: Blocked malicious ProcessBuilder.start");
                        }
                        return chain.proceed();
                    });
                }
            }
            logOnce("hook installed: Shell & Exec defense");
        } catch (Throwable t) {
            failed("installShellDefense FAILED: " + t);
        }
    }
    private void installAssetDefense() {
        try {
            Hooker assetHook = chain -> {
                if (!chain.getArgs().isEmpty() && chain.getArg(0) instanceof String) {
                    String name = (String) chain.getArg(0);
                    if (name.contains("curl/curl") || name.contains("packages/packages") || name.contains("qumeng")) {
                        log("BLOCKED malicious asset read: " + name);
                        throw new FileNotFoundException("Blocked by FuckYiCampus AssetShield: " + name);
                    }
                }
                return chain.proceed();
            };

            for (Method m : AssetManager.class.getDeclaredMethods()) {
                if ("open".equals(m.getName())) {
                    hook(m, ExceptionMode.PASSTHROUGH, assetHook);
                }
            }
            logOnce("hook installed: AssetShield (blocked curl/curl, packages/packages)");
        } catch (Throwable t) {
            failed("installAssetDefense FAILED: " + t);
        }
    }
    private void installPrivacyDefense(ClassLoader cl) {
        try {
            Class<?> appPmCls = Xp.findClassIfExists("android.app.ApplicationPackageManager", cl);
            if (appPmCls != null) {
                int pkgCount = 0;
                int appCount = 0;
                int pkgInfoCount = 0;
                int appInfoCount = 0;
                int queryCount = 0;
                int resolveCount = 0;

                Hooker getPkgsHook = chain -> {
                    Object result = chain.proceed();
                    if (isCallerTracked()) {
                        logOnce("PrivacyShield: BLOCKED getInstalledPackages for tracking SDK");
                        return new ArrayList<PackageInfo>();
                    }
                    return result;
                };
                Hooker getAppsHook = chain -> {
                    Object result = chain.proceed();
                    if (isCallerTracked()) {
                        logOnce("PrivacyShield: BLOCKED getInstalledApplications for tracking SDK");
                        return new ArrayList<ApplicationInfo>();
                    }
                    return result;
                };
                Hooker getPkgInfoHook = createPackageQueryHook("getPackageInfo");
                Hooker getAppInfoHook = createPackageQueryHook("getApplicationInfo");
                Hooker queryIntentHook = chain -> {
                    if (shouldBlockIntentQuery(extractFirstIntent(chain))) {
                        logOnce("PrivacyShield: BLOCKED queryIntentActivities for tracking SDK");
                        return new ArrayList<ResolveInfo>();
                    }
                    return chain.proceed();
                };
                Hooker resolveActivityHook = chain -> {
                    if (shouldBlockIntentQuery(extractFirstIntent(chain))) {
                        logOnce("PrivacyShield: BLOCKED resolveActivity for tracking SDK");
                        return null;
                    }
                    return chain.proceed();
                };

                for (Method m : findDefenseMethods(appPmCls)) {
                    String name = m.getName();
                    if ("getInstalledPackages".equals(name)) {
                        pkgCount += registerDefenseHook(m, ExceptionMode.DEFAULT, getPkgsHook);
                    } else if ("getInstalledApplications".equals(name)) {
                        appCount += registerDefenseHook(m, ExceptionMode.DEFAULT, getAppsHook);
                    } else if ("getPackageInfo".equals(name)) {
                        pkgInfoCount += registerDefenseHook(m, ExceptionMode.PASSTHROUGH, getPkgInfoHook);
                    } else if ("getApplicationInfo".equals(name)) {
                        appInfoCount += registerDefenseHook(m, ExceptionMode.PASSTHROUGH, getAppInfoHook);
                    } else if ("queryIntentActivities".equals(name)) {
                        queryCount += registerDefenseHook(m, ExceptionMode.DEFAULT, queryIntentHook);
                    } else if ("resolveActivity".equals(name)) {
                        resolveCount += registerDefenseHook(m, ExceptionMode.DEFAULT, resolveActivityHook);
                    }
                }

                if (pkgCount == 0 || appCount == 0 || pkgInfoCount == 0 || appInfoCount == 0
                        || queryCount == 0 || resolveCount == 0) {
                    failed("MISS: PrivacyShield partial hook (pkgs=" + pkgCount + ", apps=" + appCount
                            + ", pkgInfo=" + pkgInfoCount + ", appInfo=" + appInfoCount
                            + ", query=" + queryCount + ", resolve=" + resolveCount + ")");
                }
                logOnce("hook installed: PrivacyShield (App List Armor: pkgs=" + pkgCount
                        + ", apps=" + appCount + ", pkgInfo=" + pkgInfoCount
                        + ", appInfo=" + appInfoCount + ", query=" + queryCount
                        + ", resolve=" + resolveCount + ")");
            } else {
                failed("MISS: android.app.ApplicationPackageManager not found");
            }
        } catch (Throwable t) {
            failed("installPrivacyDefense FAILED: " + t);
        }
        hookAllChecked(Intent.class, "resolveActivity", chain -> {
            Intent self = (chain.getThisObject() instanceof Intent)
                    ? (Intent) chain.getThisObject()
                    : null;
            if (shouldBlockIntentQuery(self)) {
                logOnce("PrivacyShield: BLOCKED Intent#resolveActivity for tracking SDK");
                return null;
            }
            return chain.proceed();
        }, "PrivacyShield Intent#resolveActivity");
    }
    private void installClipboardDefense() {
        try {
            Hooker clipHook = chain -> {
                if (isCallerTracked()) {
                    logOnce("ClipboardGuard: BLOCKED addPrimaryClipChangedListener from tracking SDK");
                    return null;
                }
                return chain.proceed();
            };

            for (Method m : ClipboardManager.class.getDeclaredMethods()) {
                if ("addPrimaryClipChangedListener".equals(m.getName())) {
                    hook(m, clipHook);
                }
            }
            logOnce("hook installed: ClipboardGuard");
        } catch (Throwable t) {
            failed("installClipboardDefense FAILED: " + t);
        }
    }
    void installBackdoorBlocker(ClassLoader cl) {
        try {
            Class<?> curlUtilsCls = Xp.findClassIfExists("com.yunma.baseextend.curl.CurlUtils", cl);
            if (curlUtilsCls != null) {
                hookAllChecked(curlUtilsCls, "startTestDomains", chain -> {
                    logOnce("BLOCKED CurlUtils#startTestDomains");
                    return null;
                }, "CurlUtils#startTestDomains blocked");
                for (Class<?> inner : curlUtilsCls.getDeclaredClasses()) {
                    if (inner.getSimpleName().contains("RunCustomCommand")) {
                        hookAllChecked(inner, "doInBackground", chain -> {
                            logOnce("BLOCKED " + inner.getSimpleName() + "#doInBackground");
                            return null;
                        }, inner.getSimpleName() + "#doInBackground blocked");
                    }
                }
            } else {
                failed("MISS: com.yunma.baseextend.curl.CurlUtils not found");
            }

            Class<?> cpuUtilsCls = Xp.findClassIfExists("com.yunma.baseextend.curl.CpuUtils", cl);
            if (cpuUtilsCls != null) {
                int count = 0;
                for (Method m : findDefenseMethods(cpuUtilsCls)) {
                    if (m.getReturnType() == String.class) {
                        count += registerDefenseHook(m, ExceptionMode.DEFAULT, chain -> "unknown");
                    }
                }
                if (count > 0) {
                    logOnce("hook installed: CpuUtils neutralized (" + count + ")");
                }
            } else {
                failed("MISS: com.yunma.baseextend.curl.CpuUtils not found");
            }

            hookFileInfoUtils(cl, "cn.hzjizhun.admin.util.FileInfoUtils", "JiZhun FileInfoUtils");
            hookFileInfoUtils(cl, "com.baihemob.ad.util.FileInfoUtils", "BaiHeMob FileInfoUtils");
            hookShellUtils(cl, "cn.hzjizhun.admin.util.ShellUtils", "JiZhun ShellUtils");
            hookShellUtils(cl, "com.baihemob.ad.util.ShellUtils", "BaiHeMob ShellUtils");
        } catch (Throwable t) {
            failed("installBackdoorBlocker FAILED: " + t);
        }
    }
    private void hookFileInfoUtils(ClassLoader cl, String className, String label) {
        Class<?> cls = Xp.findClassIfExists(className, cl);
        if (cls == null) {
            failed("MISS: " + className + " not found");
            return;
        }
        int count = 0;
        for (Method m : findDefenseMethods(cls)) {
            String name = m.getName();
            if ("readShellText".equals(name) || "readShellPath".equals(name)) {
                final Object safeRet = m.getReturnType() == String.class ? "" : null;
                count += registerDefenseHook(m, ExceptionMode.DEFAULT, chain -> {
                    logOnce("BLOCKED " + label + "#" + name);
                    return safeRet;
                });
            }
        }
        if (count > 0) {
            logOnce("hook installed: " + label + " blocked (" + count + ")");
        } else {
            failed("MISS: " + className + "#readShellText/readShellPath not found");
        }
    }

    private void hookShellUtils(ClassLoader cl, String className, String label) {
        Class<?> cls = Xp.findClassIfExists(className, cl);
        if (cls == null) {
            failed("MISS: " + className + " not found");
            return;
        }
        hookAllChecked(cls, "execCommand", chain -> {
            logOnce("BLOCKED " + label + "#execCommand");
            return null;
        }, label + " blocked");
    }

    private void hookAllChecked(Class<?> clazz, String methodName, Hooker hooker, String label) {
        int count = 0;
        for (Method method : findDefenseMethods(clazz)) {
            if (methodName.equals(method.getName())) {
                count += registerDefenseHook(method, ExceptionMode.DEFAULT, hooker);
            }
        }
        if (count > 0) {
            logOnce("hook installed: " + label + " (" + count + ")");
        } else {
            failed("MISS: " + label + " -> " + clazz.getName() + "#" + methodName + " not found");
        }
    }

    private Method[] findDefenseMethods(Class<?> owner) {
        try {
            return owner.getDeclaredMethods();
        } catch (LinkageError | SecurityException e) {
            failed("defense hook discovery FAILED: " + owner.getName() + ": " + e);
            return new Method[0];
        }
    }

    private int registerDefenseHook(Method method, ExceptionMode mode, Hooker hooker) {
        try {
            hook(method, mode, hooker);
            return 1;
        } catch (Throwable t) {
            failed("注册失败 " + method + ": " + t.getClass().getSimpleName());
            return 0;
        }
    }

    void installPromotion(ClassLoader cl) {

        Class<?> cmdActCls = Xp.findClassIfExists("com.yunma.baseextend.base.activity.command.CommandActivity", cl);
        if (cmdActCls != null) {
            hookAllChecked(cmdActCls, "onCreate", chain -> {
                Object result = chain.proceed();
                logOnce("DESTROYING CommandActivity safely after onCreate");
                Object self = chain.getThisObject();
                if (self instanceof Activity) {
                    ((Activity) self).finish();
                }
                return result;
            }, "CommandActivity safe auto-destroy");
        } else {
            failed("MISS: com.yunma.baseextend.base.activity.command.CommandActivity not found");
        }

        Class<?> dialog = Xp.findClassIfExists("com.yunma.baseextend.widget.dialog.CommandDialog", cl);
        if (dialog == null) {
            failed("活动口令弹窗类未找到");
            return;
        }
        Class<?> manager = Xp.findClassIfExists("androidx.fragment.app.FragmentManager", cl);
        if (manager == null) logOnce("没有 FragmentManager，只检查无参数 show");
        List<Method> shows = dialogMethods(dialog, manager);
        if (shows.isEmpty()) {
            failed("活动口令弹窗没有匹配的 show，保留原行为");
            return;
        }
        for (Method show : shows) {
            try {
                hook(show, chain -> {
                    if (!dialog.isInstance(chain.getThisObject())) return chain.proceed();
                    logOnce("hit: 活动口令弹窗");
                    return null;
                });
                logOnce("hook installed: CommandDialog#show 参数数=" + show.getParameterCount()
                        + " 声明于 " + show.getDeclaringClass().getName());
            } catch (Throwable t) {
                failed("弹窗 show 注册失败 " + t.getClass().getSimpleName());
            }
        }
    }

    /** 仅处理宿主自己的声明，避免扩展到 AndroidX 的共享弹窗方法。 */
    static List<Method> dialogMethods(Class<?> dialog, Class<?> manager) {
        List<Method> out = new ArrayList<>();
        Class<?>[][] signatures = manager == null ? new Class<?>[][] { {} }
                : new Class<?>[][] { {}, {manager}, {manager, String.class} };
        for (Class<?>[] params : signatures) {
            Method method = Xp.findMethod(dialog, "show", params);
            if (method == null || method.getReturnType() != void.class) continue;
            int flags = method.getModifiers();
            if (java.lang.reflect.Modifier.isStatic(flags) || java.lang.reflect.Modifier.isAbstract(flags)) continue;
            if (method.getDeclaringClass() != dialog &&
                    !method.getDeclaringClass().getName().equals("com.yunma.basemodule.basem.BaseDialogFragment"))
                continue;
            out.add(method);
        }
        return out;
    }

    /**
     * 判断命令文本是否命中高危 shell/二进制执行（按路径或词边界匹配，避免误伤含 {@code sh}/{@code su} 子串的正常命令）。
     *
     * @param cmd 待执行命令字符串，可为 {@code null}
     * @return 命中高危命令返回 {@code true}
     */
    static boolean isDangerousCommand(String cmd) {
        if (cmd == null || cmd.isEmpty()) {
            return false;
        }
        return DANGEROUS_CMD_PATTERN.matcher(cmd).find();
    }

    private Hooker createPackageQueryHook(final String methodLabel) {
        boolean allowWebViewProviderLookup = "getPackageInfo".equals(methodLabel);
        return chain -> {
            Object arg0 = chain.getArgs().isEmpty() ? null : chain.getArg(0);
            String queriedPkg = extractQueriedPackageName(arg0);
            if (isThirdPartyPackageQuery(queriedPkg)
                    && isCallerTracked(Thread.currentThread().getStackTrace(), allowWebViewProviderLookup)) {
                logOnce("PrivacyShield: BLOCKED " + methodLabel + " for tracking SDK");
                throw new PackageManager.NameNotFoundException(queriedPkg);
            }
            return chain.proceed();
        };
    }

    /**
     * 判断单个包查询是否为有效的非宿主包探测，供调用前先短路以避开无谓的栈抓取。
     *
     * @param targetPackageName 被查询包名
     * @return 为非空、非宿主自身包名时返回 {@code true}
     */
    static boolean isThirdPartyPackageQuery(String targetPackageName) {
        return targetPackageName != null
                && !targetPackageName.isEmpty()
                && !TARGET_PKG.equals(targetPackageName);
    }

    /**
     * 判断单个包查询（{@code getPackageInfo}/{@code getApplicationInfo}）是否应拦截。
     *
     * <p>追踪调用方读取宿主自身 {@value #TARGET_PKG} 元数据时放行，避免初始化空指针；
     * 探测其他已安装应用时拦截并模拟未安装。</p>
     *
     * @param targetPackageName 被查询包名
     * @param callerTracked     调用栈是否命中 {@link #TRACKING_CALLERS}
     * @return 需要拦截返回 {@code true}
     */
    static boolean shouldBlockPackageQuery(String targetPackageName, boolean callerTracked) {
        return callerTracked && isThirdPartyPackageQuery(targetPackageName);
    }

    /**
     * 判断 Intent 显式目标包与组件包是否指向宿主之外的目标，用于前置短路栈抓取。
     *
     * @param explicitPackage  {@code Intent#getPackage()} 值，可为 {@code null}
     * @param componentPackage {@code Intent#getComponent().getPackageName()} 值，可为 {@code null}
     * @return 非显式宿主自身目标时返回 {@code true}
     */
    static boolean isThirdPartyIntentTarget(String explicitPackage, String componentPackage) {
        return !TARGET_PKG.equals(componentPackage != null ? componentPackage : explicitPackage);
    }

    /**
     * 判断显式目标包与组件包是否应触发 Intent 嗅探拦截。
     *
     * @param explicitPackage  {@code Intent#getPackage()} 值，可为 {@code null}
     * @param componentPackage {@code Intent#getComponent().getPackageName()} 值，可为 {@code null}
     * @param callerTracked    调用栈是否命中 {@link #TRACKING_CALLERS}
     * @return 需要拦截返回 {@code true}
     */
    static boolean shouldBlockIntentTarget(String explicitPackage, String componentPackage, boolean callerTracked) {
        return callerTracked && isThirdPartyIntentTarget(explicitPackage, componentPackage);
    }

    /**
     * 判断调用栈类名是否命中追踪/广告 SDK 特征。
     *
     * @param className 全限定类名，可为 {@code null}
     * @return 命中返回 {@code true}
     */
    static boolean isTrackedClassName(String className) {
        if (className == null || className.isEmpty()) {
            return false;
        }
        String lowerName = className.toLowerCase(Locale.ROOT);
        for (String tracked : TRACKING_CALLERS) {
            if (lowerName.contains(tracked)) {
                return true;
            }
        }
        return false;
    }

    private static Intent extractFirstIntent(io.github.libxposed.api.XposedInterface.Chain chain) {
        if (chain.getArgs().isEmpty()) {
            return null;
        }
        Object arg0 = chain.getArg(0);
        return arg0 instanceof Intent ? (Intent) arg0 : null;
    }

    private static String extractQueriedPackageName(Object arg0) {
        if (arg0 instanceof String) {
            return (String) arg0;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && arg0 instanceof android.content.pm.VersionedPackage) {
            return ((android.content.pm.VersionedPackage) arg0).getPackageName();
        }
        return null;
    }

    private boolean shouldBlockIntentQuery(Intent intent) {
        if (intent == null) {
            return false;
        }
        String pkg = intent.getPackage();
        ComponentName component = intent.getComponent();
        if (component == null && pkg == null) {
            Intent selector = intent.getSelector();
            if (selector != null) {
                // Android 从外层 Intent 读取包名限制，不能用 selector 的包名认定宿主目标。
                component = selector.getComponent();
            }
        }
        String componentPkg = component != null ? component.getPackageName() : null;
        return isThirdPartyIntentTarget(pkg, componentPkg) && isCallerTracked();
    }

    private boolean isCallerTracked() {
        return isCallerTracked(Thread.currentThread().getStackTrace(), false);
    }

    static boolean isCallerTracked(StackTraceElement[] stack, boolean allowWebViewProviderLookup) {
        for (StackTraceElement elem : stack) {
            String className = elem.getClassName();
            if (allowWebViewProviderLookup && "android.webkit.WebViewFactory".equals(className)
                    && "getWebViewContextAndSetProvider".equals(elem.getMethodName())) {
                // 此框架方法只查询系统选中的 WebView 提供方。
                return false;
            }
            if (isTrackedClassName(className)) {
                return true;
            }
        }
        return false;
    }
}
