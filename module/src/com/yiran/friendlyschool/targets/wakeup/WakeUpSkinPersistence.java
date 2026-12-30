package com.yiran.friendlyschool.targets.wakeup;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.HookRegistry;
import com.yiran.friendlyschool.core.Xp;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import static com.yiran.friendlyschool.targets.wakeup.WakeUpTarget.APP;
import static com.yiran.friendlyschool.targets.wakeup.WakeUpTarget.TARGET_PKG;

/** 外观偏好、主题缓存持久化和浅色模式背景恢复。 */
final class WakeUpSkinPersistence extends HookGroup {
    WakeUpSkinPersistence() {
        super(WakeUpTarget.NAME);
    }

    /** 模块自有 SP 文件与键：与 App 自己的“<功能>_<uid>”键空间隔离。 */
    private static final String FS_PREFS_FILE = "fs_wakeup_prefs";
    private static final String FS_KEY_DARK = "dark_model_fs_local";
    private static final String FS_KEY_SIMPLE = "simple_model_fs_local";

    /** V6/V7 皮肤缓存持久化目录及资源/类锚点（见 installSkinPersistenceHooks）。 */
    private static final String FS_SKINS_DIR = "fs_skins";
    private static final String TMP_FILE_SUFFIX = ".tmp";
    private static final String PATH_CACHE_GLIDE = "/cache/glide/";
    private static final String PATH_CACHE_IMAGE_DISK = "/cache/image_manager_disk_cache/";
    private static final String CLS_GLIDE_CUSTOM_TARGET = "com.bumptech.glide.request.target.CustomTarget";
    private static final String METHOD_SET_BG_LOCAL = "setBackgroundLocalPath";
    private static final String METHOD_SET_BACKGROUND = "setBackground";
    private static final String METHOD_GET_BACKGROUND = "getBackground";
    private static final String METHOD_ON_LOAD_FAILED = "onLoadFailed";
    private static final String RES_ID_MAIN_ROOT = "main_activity_root_view";
    private static final String RES_ID_SCHEDULE_BG = "scheduleBackground";
    private static final String RES_DRAWABLE_DEFAULT_BG = "main_gradient_background";
    private static final int SKIN_COPY_BUFFER_SIZE = 8192;

    void install(ClassLoader cl, WakeUpCompatibility layout) {
        installFeature("外观偏好", () -> {
            if (!installPreferences(cl, layout)) failed("外观偏好回退到宿主");
        });
        installFeature("主题缓存", () -> {
            hookSkinPathSetter(cl, layout.skin, METHOD_SET_BG_LOCAL, "皮肤缓存");
            hookSkinPathSetter(cl, layout.table, METHOD_SET_BACKGROUND, "背景写入");
            hookTableConfigGetBackground(cl, layout);
        });
        installFeature("主题加载失败恢复", () -> hookScheduleBgLoadFailed(cl, layout));
    }

    // 6.8.2 和 7.0.0 只接入已确认的四个偏好读写方法。旧版的一组挂钩仍按原顺序整体安装和撤销。
    private boolean installPreferences(ClassLoader cl, WakeUpCompatibility layout) {
        final java.lang.reflect.Method mIsVip;
        final java.lang.reflect.Method mReadDark;
        final java.lang.reflect.Method mWriteDark;
        final java.lang.reflect.Method mReadSimple;
        final java.lang.reflect.Method mWriteSimple;
        try {

            mIsVip = layout == WakeUpCompatibility.LEGACY
                    ? HookRegistry.declared(Xp.findClass(APP + "aaa.utils.o00O0000", cl), "OooOOO0", boolean.class)
                    : null;
            Class<?> prefs = Xp.findClass(layout.settings, cl);
            mReadDark = HookRegistry.declared(prefs, "OooO0Oo", boolean.class);
            mWriteDark = HookRegistry.declared(prefs, "OooO0oo", void.class, int.class);
            mReadSimple = HookRegistry.declared(prefs, "OooO0o", boolean.class);
            mWriteSimple = HookRegistry.declared(prefs, "OooO", void.class, boolean.class);
        } catch (Throwable t) {
            log("V组未安装：查方法失败，一条都不装（保持原逻辑）: " + t);
            return false;
        }
        final java.util.List<io.github.libxposed.api.XposedInterface.HookHandle> installed =
                new java.util.ArrayList<io.github.libxposed.api.XposedInterface.HookHandle>();
        try {
            // V2 夜间读：本地键在 → 用本地值；不在 → 取原方法（账号）值并落盘迁移
            installed.add(Xp.hook(mReadDark, chain -> {
                android.content.SharedPreferences prefs = localPrefs();
                if (prefs == null) {
                    logOnce("V2 偏好不可用，读退回原逻辑");
                    return chain.proceed();
                }
                boolean has;
                int local = 0;
                try {
                    has = prefs.contains(FS_KEY_DARK);
                    if (has) {
                        local = prefs.getInt(FS_KEY_DARK, 0);
                    }
                } catch (Throwable t) {
                    logOnce("V2 读取失败，退回原逻辑: " + t);
                    return chain.proceed();
                }
                int account = has ? 0 : ((Boolean) chain.proceed() ? 1 : 0);
                int value = resolveLocalInt(has, local, account);
                if (!has && !putInt(prefs, FS_KEY_DARK, value)) {
                    logOnce("V2 旧账号值迁移写入失败，下次读取重试");
                }
                logOnce("V2 hit: isDarkModel -> " + (value == 1) + (has ? "" : "（迁移自账号值）"));
                return value == 1;
            }));

            // V3 夜间写：只写本地键，不碰账号键
            installed.add(Xp.hook(mWriteDark, chain -> {
                int v = (Integer) chain.getArg(0);
                android.content.SharedPreferences prefs = localPrefs();
                if (prefs == null || !putInt(prefs, FS_KEY_DARK, v)) {
                    logOnce("V3 写入失败，写退回原逻辑（未登录用户可能无法保存）");
                    return chain.proceed();
                }
                logOnce("V3 hit: dark_model -> " + v);
                return null;
            }));

            // V4 简洁读：同 V2
            installed.add(Xp.hook(mReadSimple, chain -> {
                android.content.SharedPreferences prefs = localPrefs();
                if (prefs == null) {
                    logOnce("V4 偏好不可用，读退回原逻辑");
                    return chain.proceed();
                }
                boolean has;
                boolean local = false;
                try {
                    has = prefs.contains(FS_KEY_SIMPLE);
                    if (has) {
                        local = prefs.getBoolean(FS_KEY_SIMPLE, false);
                    }
                } catch (Throwable t) {
                    logOnce("V4 读取失败，退回原逻辑: " + t);
                    return chain.proceed();
                }
                boolean account = has ? false : (Boolean) chain.proceed();
                boolean value = resolveLocalBool(has, local, account);
                if (!has && !putBool(prefs, FS_KEY_SIMPLE, value)) {
                    logOnce("V4 旧账号值迁移写入失败，下次读取重试");
                }
                logOnce("V4 hit: isSimpleModel -> " + value + (has ? "" : "（迁移自账号值）"));
                return value;
            }));

            // V5 简洁写：同 V3
            installed.add(Xp.hook(mWriteSimple, chain -> {
                boolean v = (Boolean) chain.getArg(0);
                android.content.SharedPreferences prefs = localPrefs();
                if (prefs == null || !putBool(prefs, FS_KEY_SIMPLE, v)) {
                    logOnce("V5 写入失败，写退回原逻辑（未登录用户可能无法保存）");
                    return chain.proceed();
                }
                logOnce("V5 hit: simple_model -> " + v);
                return null;
            }));
            log("hook installed: V2-V5 ScheduleSpUtils 夜间/简洁读写 -> 本地键");

            if (mIsVip != null) {
                // V1 最后装：本地放行会员判断
                installed.add(Xp.hook(mIsVip, chain -> {
                    logOnce("V1 hit: isVip -> true");
                    return Boolean.TRUE;
                }));
                log("hook installed: V1 会员门禁 o00O0000#OooOOO0 -> true");
            }
            recordMatches(installed.size());
            return true;
        } catch (Throwable t) {
            log("V组安装失败，撤销本次已装的 " + installed.size() + " 条: " + t);
            for (int i = installed.size() - 1; i >= 0; i--) {
                try {
                    installed.get(i).unhook();
                    log("V组已撤销第 " + (i + 1) + " 条");
                } catch (Throwable u) {
                    log("V组撤消失败: " + u);
                }
            }
        }
        return false;
    }

    /**
     * 模块自有的偏好对象：成功取得后缓存，失败一律返回 null 让调用方退回原方法。
     * **不缓存失败** —— 拿不到 Application Context 的时机是暂时的，下次调用要能重试。
     */
    private android.content.SharedPreferences localPrefs() {
        android.content.SharedPreferences cached = localPrefs;
        if (cached != null) {
            return cached;
        }
        android.content.Context c = HookContext.currentApplication();
        if (c == null) {
            logOnce("V组：拿不到 Application Context，偏好读写退回原方法（未登录用户可能无法保存）");
            return null;
        }
        try {
            android.content.SharedPreferences p =
                    c.getSharedPreferences(FS_PREFS_FILE, Context.MODE_PRIVATE);
            if (p == null) {
                logOnce("V组：getSharedPreferences 返回 null，偏好读写退回原方法");
                return null;
            }
            localPrefs = p;
            return p;
        } catch (Throwable t) {
            logOnce("V组：偏好获取失败，退回原方法: " + t);
            return null;
        }
    }

    /** 写 int；失败返回 false，调用方据此退回原方法（不许“记录了命中却把写入丢掉”）。 */
    private boolean putInt(android.content.SharedPreferences prefs, String key, int value) {
        try {
            prefs.edit().putInt(key, value).apply();
            return true;
        } catch (Throwable t) {
            logOnce("V组：写 int 失败（" + key + "）: " + t);
            return false;
        }
    }

    /** 写 boolean；失败返回 false，语义同 putInt。 */
    private boolean putBool(android.content.SharedPreferences prefs, String key, boolean value) {
        try {
            prefs.edit().putBoolean(key, value).apply();
            return true;
        } catch (Throwable t) {
            logOnce("V组：写 boolean 失败（" + key + "）: " + t);
            return false;
        }
    }

    /**
     * 迁移判定（纯函数）：本地键存在就用本地值，不存在才取原方法（账号）值。
     * 桌面测试用反射直接调这两个方法（TestMain#wakeUpVGroupTests）。
     *
     * 存在性只能靠 contains 判定，不能靠值判定 —— 用户明确保存的 false/0 与“从未写过”
     * 在值上无法区分，把前者当成待迁移会覆盖用户的选择。
     */
    private static int resolveLocalInt(boolean hasLocalKey, int localValue, int accountValue) {
        return hasLocalKey ? localValue : accountValue;
    }

    private static boolean resolveLocalBool(boolean hasLocalKey, boolean localValue, boolean accountValue) {
        return hasLocalKey ? localValue : accountValue;
    }

    /** 只在成功取得后赋值；失败保持 null 以便下次重试。 */
    private volatile android.content.SharedPreferences localPrefs;
    private void hookSkinPathSetter(ClassLoader cl, String className, String methodName,
            final String label) {
        try {
            Class<?> targetCls = Xp.findClass(className, cl);
            java.lang.reflect.Method m = HookRegistry.declared(targetCls, methodName, void.class, String.class);
            if (m == null) {
                throw new NoSuchMethodException(className + "#" + methodName + "(String)");
            }
            hook(m, chain -> {
                Object arg0 = chain.getArg(0);
                if (arg0 instanceof String) {
                    String raw = (String) arg0;
                    if (isCacheSkinPath(raw)) {
                        String persisted = persistCacheSkinFile(raw, appFilesDir());
                        if (!raw.equals(persisted)) {
                            logOnce("V6 hit: " + label);
                            return chain.proceed(new Object[] { persisted });
                        }
                    }
                }
                return chain.proceed();
            });
            log("hook installed: " + label);
        } catch (Throwable t) {
            failed(label + " hook FAILED: " + t);
        }
    }

    private void hookTableConfigGetBackground(ClassLoader cl, WakeUpCompatibility layout) {
        try {
            Class<?> tcCls = Xp.findClass(layout.table, cl);
            java.lang.reflect.Method m = HookRegistry.declared(tcCls, METHOD_GET_BACKGROUND, String.class);
            if (m == null) {
                throw new NoSuchMethodException(layout.table + "#" + METHOD_GET_BACKGROUND + "()");
            }
            hook(m, chain -> {
                Object res = chain.proceed();
                if (!(res instanceof String)) {
                    return res;
                }
                String bg = (String) res;
                if (!isCacheSkinPath(bg)) {
                    return bg;
                }
                String healed = persistCacheSkinFile(bg, appFilesDir());
                if (!bg.equals(healed)) {
                    logOnce("V6 hit: 历史主题缓存已迁移");
                }
                return healed;
            });
            log("hook installed: V6 TableConfig#getBackground 缓存自愈");
        } catch (Throwable t) {
            failed("V6 TableConfig#getBackground hook FAILED: " + t);
        }
    }

    private void hookScheduleBgLoadFailed(ClassLoader cl, WakeUpCompatibility layout) {
        try {
            final Class<?> fragCls = Xp.findClass(layout.fragment, cl);
            Class<?> customTargetCls = Xp.findClass(CLS_GLIDE_CUSTOM_TARGET, cl);
            Class<?> hintCls = Xp.findClassIfExists(layout.fragment + (layout == WakeUpCompatibility.V590 ? "$OooOO0" : "$OooOO0O"), cl);
            List<Class<?>> candidates = findScheduleBgTargetClasses(fragCls, customTargetCls, hintCls);
            if (candidates.isEmpty()) {
                throw new ClassNotFoundException(
                        "未在 ScheduleFragment 中找到 Glide CustomTarget 子类");
            }
            if (candidates.size() > 1) {
                failed("V7 未安装：无法在 " + candidates.size() + " 个 CustomTarget 中确定背景目标");
                return;
            }
            Class<?> targetCls = candidates.get(0);
            // 只挂目标自己的回调，避免将继承自 Glide 的共享实现挂到所有图片请求上。
            java.lang.reflect.Method onFailed = HookRegistry.declared(
                    targetCls, METHOD_ON_LOAD_FAILED, void.class, Drawable.class);
            hook(onFailed, chain -> handleScheduleBgLoadFailed(chain, fragCls));
            log("hook installed: V7 主题图加载失败灰底拦截 (" + targetCls.getName() + ")");
        } catch (Throwable t) {
            failed("V7 主题图灰底拦截 hook FAILED: " + t);
        }
    }

    private Object handleScheduleBgLoadFailed(
            io.github.libxposed.api.XposedInterface.Chain chain, Class<?> fragCls) throws Throwable {
        if (!isLightModeConfirmedForSkinGuard()) {
            return chain.proceed();
        }
        ImageView bgView = findScheduleBgImageView(chain.getThisObject(), fragCls);
        if (bgView == null) {
            return chain.proceed();
        }
        int defId = bgView.getResources().getIdentifier(
                RES_DRAWABLE_DEFAULT_BG, "drawable", TARGET_PKG);
        if (defId != 0) {
            bgView.setImageResource(defId);
        } else {
            bgView.setImageDrawable(new ColorDrawable(Color.WHITE));
        }
        logOnce("V7 hit: 拦截主题加载失败灰底 (#888888) -> 回退浅色默认背景"
                + (defId != 0 ? " (" + RES_DRAWABLE_DEFAULT_BG + ")" : " (white)"));
        return null;
    }

    private boolean isLightModeConfirmedForSkinGuard() {
        android.content.SharedPreferences prefs = localPrefs();
        if (prefs == null) {
            return false;
        }
        try {
            return prefs.getInt(FS_KEY_DARK, -1) == 0;
        } catch (Throwable t) {
            logOnce("V7 读取深色标记失败，保留宿主处理: " + t);
            return false;
        }
    }

    private ImageView findScheduleBgImageView(Object targetObj, Class<?> fragCls) {
        Object frag = findFieldInstanceOf(targetObj, fragCls);
        if (frag == null) {
            return null;
        }
        try {
            Object actObj = Xp.callMethod(frag, "getActivity");
            if (actObj instanceof Activity) {
                Activity act = (Activity) actObj;
                int rootId = act.getResources().getIdentifier(
                        RES_ID_MAIN_ROOT, "id", act.getPackageName());
                if (rootId != 0) {
                    View root = act.findViewById(rootId);
                    if (root instanceof ViewGroup) {
                        ViewGroup vg = (ViewGroup) root;
                        if (vg.getChildCount() > 0 && vg.getChildAt(0) instanceof ImageView) {
                            return (ImageView) vg.getChildAt(0);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            logOnce("V7 查找 Activity 根背景失败，尝试 Fragment 视图: " + t);
        }
        try {
            Object viewObj = Xp.callMethod(frag, "getView");
            if (viewObj instanceof View) {
                View fragView = (View) viewObj;
                int bgId = fragView.getResources().getIdentifier(
                        RES_ID_SCHEDULE_BG, "id", fragView.getContext().getPackageName());
                if (bgId != 0) {
                    View bg = fragView.findViewById(bgId);
                    if (bg instanceof ImageView) {
                        return (ImageView) bg;
                    }
                }
            }
        } catch (Throwable t) {
            logOnce("V7 查找 Fragment 背景视图失败: " + t);
        }
        return null;
    }

    private Object findFieldInstanceOf(Object holder, Class<?> wantedType) {
        if (holder == null || wantedType == null) {
            return null;
        }
        for (Class<?> c = holder.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!wantedType.isAssignableFrom(f.getType())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object v = f.get(holder);
                    if (wantedType.isInstance(v)) {
                        return v;
                    }
                } catch (Throwable t) {
                    logOnce("V7 反射读取字段失败 (" + f.getName() + "): " + t);
                }
            }
        }
        return null;
    }

    static List<Class<?>> findScheduleBgTargetClasses(
            Class<?> fragCls, Class<?> customTargetCls, Class<?> hintCls) {
        if (fragCls == null || customTargetCls == null) {
            return Collections.emptyList();
        }
        if (hintCls != null && hintCls.getEnclosingClass() == fragCls
                && customTargetCls.isAssignableFrom(hintCls)) {
            List<Class<?>> hinted = new ArrayList<Class<?>>(1);
            hinted.add(hintCls);
            return hinted;
        }
        Class<?>[] declared = fragCls.getDeclaredClasses();
        if (declared == null || declared.length == 0) {
            return Collections.emptyList();
        }
        List<Class<?>> matched = new ArrayList<Class<?>>(2);
        for (Class<?> inner : declared) {
            if (inner != null && customTargetCls.isAssignableFrom(inner)) {
                matched.add(inner);
            }
        }
        return matched.isEmpty() ? Collections.<Class<?>>emptyList() : matched;
    }

    private static File appFilesDir() {
        Context ctx = HookContext.currentApplication();
        return ctx == null ? null : ctx.getFilesDir();
    }

    /** 判断路径是否为 Glide 缓存目录下的本地文件路径（排除颜色串、网络 URL 与持久化目录）。 */
    static boolean isCacheSkinPath(String path) {
        if (path == null || path.isEmpty() || path.contains("://")) {
            return false;
        }
        String normalized = path.replace('\\', '/');
        if (!isLocalAbsolutePath(normalized)) {
            return false;
        }
        return normalized.contains(PATH_CACHE_GLIDE)
                || normalized.contains(PATH_CACHE_IMAGE_DISK);
    }

    private static boolean isLocalAbsolutePath(String normalized) {
        if (normalized.startsWith("/")) {
            return true;
        }
        return normalized.length() >= 3
                && Character.isLetter(normalized.charAt(0))
                && normalized.charAt(1) == ':'
                && normalized.charAt(2) == '/';
    }

    /** 根据缓存文件路径生成持久化目标 File；路径不合法或不在缓存目录时返回 null。 */
    static File resolvePersistentSkinFile(String cachePath, File filesDir) {
        if (!isCacheSkinPath(cachePath) || filesDir == null) {
            return null;
        }
        String normalized = cachePath.replace('\\', '/');
        if (normalized.endsWith("/")) {
            return null;
        }
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            return null;
        }
        // 同名 Glide 条目可来自不同缓存目录。路径摘要在缓存被清理后仍能定位副本。
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8));
            String sourceId = Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
            return new File(new File(new File(filesDir, FS_SKINS_DIR), sourceId), name);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * 将临时缓存中的主题图片复制到持久目录 {@code files/fs_skins/}；
     * 若源文件已缺失但持久副本存在，则直接返回持久副本路径以完成自愈；两者皆无则原样返回。
     */
    static String persistCacheSkinFile(String rawPath, File filesDir) {
        File dst = resolvePersistentSkinFile(rawPath, filesDir);
        if (dst == null) {
            return rawPath;
        }
        File src = new File(rawPath);
        if (src.isFile() && src.length() > 0L) {
            if (hasSameSkinContent(src, dst) || copyFileAtomically(src, dst)) {
                if (dst.isFile() && dst.length() > 0L) {
                    return dst.getAbsolutePath();
                }
            }
            return rawPath;
        }
        if (dst.isFile() && dst.length() > 0L) {
            return dst.getAbsolutePath();
        }
        return rawPath;
    }

    private static boolean hasSameSkinContent(File src, File dst) {
        if (!dst.isFile() || src.length() != dst.length()) {
            return false;
        }
        try (InputStream source = new FileInputStream(src);
             DataInputStream saved = new DataInputStream(new FileInputStream(dst))) {
            byte[] sourceBytes = new byte[SKIN_COPY_BUFFER_SIZE];
            byte[] savedBytes = new byte[SKIN_COPY_BUFFER_SIZE];
            int read;
            while ((read = source.read(sourceBytes)) != -1) {
                saved.readFully(savedBytes, 0, read);
                for (int i = 0; i < read; i++) {
                    if (sourceBytes[i] != savedBytes[i]) {
                        return false;
                    }
                }
            }
            return saved.read() == -1;
        } catch (IOException e) {
            Xp.log("V6 比较壁纸副本失败，将尝试重新复制: " + e);
            return false;
        }
    }

    private static boolean copyFileAtomically(File src, File dst) {
        File parent = dst.getParentFile();
        File tmp = null;
        try {
            Files.createDirectories(parent.toPath());
            tmp = File.createTempFile("skin-", TMP_FILE_SUFFIX, parent);
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[SKIN_COPY_BUFFER_SIZE];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
            if (tmp.length() == 0L) {
                Xp.log("V6 壁纸复制结果为空，保留原副本");
                return false;
            }
            Files.move(tmp.toPath(), dst.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            return true;
        } catch (IOException e) {
            Xp.log("V6 持久化壁纸失败: " + e);
            return false;
        } finally {
            cleanupTempFile(tmp);
        }
    }

    private static void cleanupTempFile(File tmp) {
        if (tmp != null && tmp.exists() && !tmp.delete()) {
            tmp.deleteOnExit();
        }
    }
}
