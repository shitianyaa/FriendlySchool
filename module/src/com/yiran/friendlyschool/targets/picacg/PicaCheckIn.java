package com.yiran.friendlyschool.targets.picacg;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.Xp;
import java.io.Closeable;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * PicACG（com.picacomic.fregata）每日自动打卡。
 *
 * 实现原则：
 *   1. 直接复用宿主自身的 Retrofit 客户端（com.picacomic.fregata.b.d#dO().an(token)），
 *      自动继承选线结果、HttpDns、时间校偏与 libJniTest.so 签名，模块内零硬编码密钥；
 *   2. 优先在 MainActivity$6#onResponse（GET init 返回 200，说明网络与时间校偏均已就绪）触发，
 *      并以 MainActivity#bH 延时 4s 兜底；
 *   3. 遇到瞬时网络异常（IOException）自动重试一次，且网络退避仅驻留内存不落盘，避免冷重启被误锁。
 */
final class PicaCheckIn extends HookGroup {

    private static final String CLS_MAIN_ACTIVITY = "com.picacomic.fregata.activities.MainActivity";
    private static final String CLS_MAIN_INIT_CALLBACK = "com.picacomic.fregata.activities.MainActivity$6";
    private static final String CLS_PREFS = "com.picacomic.fregata.utils.e";
    private static final String CLS_REST_CLIENT = "com.picacomic.fregata.b.d";
    private static final String PREF_FILE = "friendlyschool_picacg";
    private static final String KEY_DATE_PREFIX = "pica_punch_date";
    private static final String KEY_HTTP_FAIL_PREFIX = "pica_punch_http_fail";
    private static final long INIT_READY_DELAY_MS = 300L;
    private static final long FALLBACK_DELAY_MS = 6000L;
    private static final long IO_RETRY_DELAY_MS = 3000L;
    private static final int MAX_IO_ATTEMPTS = 2;

    /** 阿里规约 01-(七)：显式参数线程池，单线程串行执行打卡请求并在空闲后回收。 */
    private static final AtomicInteger WORKER_SEQ = new AtomicInteger(0);
    private static final ExecutorService CHECKIN_EXECUTOR = new ThreadPoolExecutor(
            0, 1, 30L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(2),
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "FriendlySchool-PicACG-Punch-" + WORKER_SEQ.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            },
            new ThreadPoolExecutor.AbortPolicy());

    private static final class PendingPunchTask {
        final WeakReference<Activity> activityRef;
        final Runnable runnable;

        PendingPunchTask(Activity activity, Runnable runnable) {
            this.activityRef = new WeakReference<>(activity);
            this.runnable = runnable;
        }

        boolean isAlive() {
            Activity a = activityRef.get();
            return a != null && !a.isFinishing() && !a.isDestroyed();
        }
    }

    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicBoolean recheckAfterInFlight = new AtomicBoolean(false);
    private final AtomicReference<PendingPunchTask> pendingSchedule = new AtomicReference<>();
    private volatile WeakReference<Activity> latestActivityRef;
    private volatile Handler mainHandler;
    private volatile String inFlightAccountSuffix = "";
    private volatile String lastSuccessMemoryKey = "";
    private volatile long lastNetworkFailMs = 0L;
    private volatile boolean initReadyObserved = false;
    private volatile String preInitFailKey = "";

    PicaCheckIn() {
        super(PicaComicTarget.NAME);
    }

    void install(ClassLoader cl) {
        Class<?> mainClass = Xp.findClassIfExists(CLS_MAIN_ACTIVITY, cl);
        if (mainClass == null) {
            failed("class MISSING: " + CLS_MAIN_ACTIVITY);
            return;
        }
        Method onInitMain = Xp.findMethod(mainClass, "bH");
        if (onInitMain == null) {
            failed("method MISSING: " + CLS_MAIN_ACTIVITY + "#bH()");
            return;
        }
        hook(onInitMain, chain -> {
            Object result = chain.proceed();
            Object self = chain.getThisObject();
            if (self instanceof Activity) {
                scheduleAutoPunch((Activity) self, cl, FALLBACK_DELAY_MS, false);
            }
            return result;
        });
        log("hook installed: 自动打卡兜底入口 " + CLS_MAIN_ACTIVITY + "#bH");

        Class<?> initCallbackClass = Xp.findClassIfExists(CLS_MAIN_INIT_CALLBACK, cl);
        if (initCallbackClass != null) {
            int cbCount = hookAllNamed(initCallbackClass, "onResponse", chain -> {
                Object result = chain.proceed();
                if (chain.getArgs().size() >= 2 && isHttp200(chain.getArg(1))) {
                    initReadyObserved = true;
                    Object self = chain.getThisObject();
                    Object activityObj = self == null ? null : Xp.getObjectField(self, "iO");
                    if (activityObj instanceof Activity) {
                        scheduleAutoPunch((Activity) activityObj, cl, INIT_READY_DELAY_MS, true);
                    }
                }
                return result;
            });
            log("hook installed: 自动打卡就绪入口 " + CLS_MAIN_INIT_CALLBACK + "#onResponse (" + cbCount + ")");
        }
    }

    private void scheduleAutoPunch(Activity activity, ClassLoader cl, long delayMs, boolean fromInitReady) {
        final Context appContext = activity.getApplicationContext();
        if (appContext == null) {
            return;
        }
        latestActivityRef = new WeakReference<>(activity);
        final String token = readHostToken(appContext, cl);
        if (!PicaCheckInPolicy.hasValidToken(token)) {
            logOnce("checkin: 未登录（token 为空），跳过自动打卡");
            return;
        }

        final String suffix = resolveAccountSuffix(appContext, cl, token);
        if (inFlight.get()) {
            // 若在途请求属于旧账号，或慢速 init 刚返回 200，等当前请求结束后自动按最新状态复查一次
            if (!suffix.equals(inFlightAccountSuffix) || fromInitReady) {
                recheckAfterInFlight.set(true);
            }
            return;
        }

        final String today = PicaCheckInPolicy.formatDate(LocalDate.now());
        final String memoryKey = today + suffix;
        if (memoryKey.equals(lastSuccessMemoryKey)) {
            return;
        }

        final Handler handler = getMainHandler();
        final PendingPunchTask[] holder = new PendingPunchTask[1];
        final Runnable runnable = () -> {
            pendingSchedule.compareAndSet(holder[0], null);
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            launchPunchIfEligible(appContext, cl, fromInitReady);
        };
        final PendingPunchTask nextTask = new PendingPunchTask(activity, runnable);
        holder[0] = nextTask;

        if (fromInitReady) {
            PendingPunchTask prev = pendingSchedule.getAndSet(nextTask);
            if (prev != null) {
                handler.removeCallbacks(prev.runnable);
            }
            handler.postDelayed(runnable, delayMs);
            return;
        }

        // 兜底调度：允许活 Activity 替换已销毁旧 Activity 留下的占位任务，仍保持活跃任务单占位
        while (true) {
            PendingPunchTask existing = pendingSchedule.get();
            if (existing != null && existing.isAlive()) {
                return;
            }
            if (pendingSchedule.compareAndSet(existing, nextTask)) {
                if (existing != null) {
                    handler.removeCallbacks(existing.runnable);
                }
                handler.postDelayed(runnable, delayMs);
                return;
            }
        }
    }

    /** 在任务真正执行时刻重读最新登录态与本地日期，避免延时跨零点或切换账号失准。 */
    private void launchPunchIfEligible(Context appContext, ClassLoader cl, boolean fromInitReady) {
        final String token = readHostToken(appContext, cl);
        if (!PicaCheckInPolicy.hasValidToken(token)) {
            logOnce("checkin: 未登录（token 为空），跳过自动打卡");
            return;
        }
        final String today = PicaCheckInPolicy.formatDate(LocalDate.now());
        final String suffix = resolveAccountSuffix(appContext, cl, token);
        final String memoryKey = today + suffix;
        if (memoryKey.equals(lastSuccessMemoryKey)) {
            return;
        }

        final String dateKey = KEY_DATE_PREFIX + suffix;
        final String httpFailKey = KEY_HTTP_FAIL_PREFIX + suffix;
        boolean bypassPreInitCooldown = fromInitReady && httpFailKey.equals(preInitFailKey);
        if (bypassPreInitCooldown) {
            preInitFailKey = "";
            lastNetworkFailMs = 0L;
        }

        final long nowMs = System.currentTimeMillis();
        if (!bypassPreInitCooldown && PicaCheckInPolicy.isInNetworkBackoff(lastNetworkFailMs, nowMs)) {
            logOnce("checkin: 处于进程内网络退避期，暂不重试");
            return;
        }

        final SharedPreferences sp;
        try {
            sp = appContext.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        } catch (Throwable t) {
            logOnce("checkin: 读取 SharedPreferences 失败 -> " + t.getClass().getSimpleName());
            return;
        }

        String lastSuccessDate = sp.getString(dateKey, "");
        long lastHttpFailMs = bypassPreInitCooldown ? 0L : sp.getLong(httpFailKey, 0L);
        if (PicaCheckInPolicy.shouldSkip(today, lastSuccessDate, lastHttpFailMs, nowMs)) {
            if (today.equals(lastSuccessDate)) {
                lastSuccessMemoryKey = memoryKey;
                logOnce("checkin: 今日（" + today + "）已打卡，跳过");
            } else {
                logOnce("checkin: 处于失败冷却期内，暂不重试");
            }
            return;
        }

        if (!inFlight.compareAndSet(false, true)) {
            if (!suffix.equals(inFlightAccountSuffix) || fromInitReady) {
                recheckAfterInFlight.set(true);
            }
            return;
        }
        inFlightAccountSuffix = suffix;
        boolean startedBeforeInit = !fromInitReady && !initReadyObserved;
        submitPunchTask(appContext, cl, sp, token, suffix, dateKey, httpFailKey, startedBeforeInit);
    }

    private Handler getMainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            h = new Handler(Looper.getMainLooper());
            mainHandler = h;
        }
        return h;
    }

    private void submitPunchTask(Context appContext, ClassLoader cl, SharedPreferences sp,
                                 String token, String accountSuffix, String dateKey, String httpFailKey,
                                 boolean startedBeforeInit) {
        try {
            CHECKIN_EXECUTOR.execute(() -> {
                try {
                    executePunchWithRetry(appContext, cl, sp, token, accountSuffix,
                            dateKey, httpFailKey, startedBeforeInit);
                } catch (Throwable t) {
                    handlePunchThrowable(sp, httpFailKey, startedBeforeInit, t);
                } finally {
                    inFlightAccountSuffix = "";
                    inFlight.set(false);
                    if (recheckAfterInFlight.compareAndSet(true, false)) {
                        WeakReference<Activity> ref = latestActivityRef;
                        Activity nextActivity = ref == null ? null : ref.get();
                        if (nextActivity != null && !nextActivity.isFinishing() && !nextActivity.isDestroyed()) {
                            getMainHandler().post(() -> scheduleAutoPunch(
                                    nextActivity, cl, INIT_READY_DELAY_MS, initReadyObserved));
                        }
                    }
                }
            });
        } catch (RejectedExecutionException t) {
            inFlightAccountSuffix = "";
            inFlight.set(false);
            log("checkin: 线程池拒绝提交打卡任务 -> " + t.getClass().getSimpleName());
        }
    }

    private void executePunchWithRetry(Context appContext, ClassLoader cl, SharedPreferences sp,
                                       String token, String accountSuffix, String dateKey, String httpFailKey,
                                       boolean startedBeforeInit) throws Throwable {
        for (int attempt = 1; attempt <= MAX_IO_ATTEMPTS; attempt++) {
            try {
                executePunchOnce(appContext, cl, sp, token, accountSuffix,
                        dateKey, httpFailKey, startedBeforeInit);
                return;
            } catch (IOException ioe) {
                if (attempt < MAX_IO_ATTEMPTS) {
                    log("checkin: 第 " + attempt + " 次请求网络异常 ("
                            + ioe.getClass().getSimpleName() + ": "
                            + PicaCheckInPolicy.sanitizeErrorMessage(ioe.getMessage())
                            + ")，" + (IO_RETRY_DELAY_MS / 1000L) + "s 后重试");
                    try {
                        Thread.sleep(IO_RETRY_DELAY_MS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw ioe;
                    }
                    continue;
                }
                throw ioe;
            }
        }
    }

    private void executePunchOnce(Context appContext, ClassLoader cl, SharedPreferences sp,
                                  String token, String accountSuffix, String dateKey, String httpFailKey,
                                  boolean startedBeforeInit) throws Throwable {
        Class<?> restClientClass = Xp.findClass(CLS_REST_CLIENT, cl);
        Constructor<?> ctor = restClientClass.getConstructor(Context.class);
        Object restClient = ctor.newInstance(appContext);
        Object apiService = Xp.callMethod(restClient, "dO");
        Object call = Xp.callMethod(apiService, "an", token);
        Object response = Xp.callMethod(call, "execute");

        int httpCode = extractInt(Xp.callMethod(response, "code"), -1);
        Object body = Xp.callMethod(response, "body");
        String generalMsg = null;
        String resStatus = null;
        if (body != null) {
            Object msgObj = Xp.getObjectField(body, "message");
            if (msgObj instanceof String) {
                generalMsg = (String) msgObj;
            }
            Object dataObj = Xp.getObjectField(body, "data");
            if (dataObj != null) {
                Object resObj = Xp.callMethod(dataObj, "getRes");
                if (resObj != null) {
                    Object statusObj = Xp.callMethod(resObj, "getStatus");
                    if (statusObj instanceof String) {
                        resStatus = (String) statusObj;
                    }
                }
            }
        } else if (httpCode >= 400) {
            generalMsg = readErrorBodyMessage(response);
        }

        // 若重试等待恰好跨过零点，以请求完成时刻的本地日期记录去重键
        String actualToday = PicaCheckInPolicy.formatDate(LocalDate.now());
        String actualMemoryKey = actualToday + accountSuffix;
        PicaCheckInPolicy.Decision decision = PicaCheckInPolicy.classify(
                httpCode, generalMsg, resStatus);
        log("checkin: punch-in 结果 http=" + httpCode + " status=" + (resStatus == null ? "?" : resStatus)
                + " decision=" + decision);

        if (decision == PicaCheckInPolicy.Decision.SUCCESS_NEW) {
            lastSuccessMemoryKey = actualMemoryKey;
            lastNetworkFailMs = 0L;
            if (httpFailKey.equals(preInitFailKey)) {
                preInitFailKey = "";
            }
            sp.edit().putString(dateKey, actualToday).remove(httpFailKey).apply();
            showToast(appContext, "哔咔自动打卡成功");
        } else if (decision == PicaCheckInPolicy.Decision.ALREADY_PUNCHED) {
            lastSuccessMemoryKey = actualMemoryKey;
            lastNetworkFailMs = 0L;
            if (httpFailKey.equals(preInitFailKey)) {
                preInitFailKey = "";
            }
            sp.edit().putString(dateKey, actualToday).remove(httpFailKey).apply();
        } else {
            recordHttpFailure(sp, httpFailKey, startedBeforeInit);
        }
    }

    private String readErrorBodyMessage(Object response) {
        Object errorBody = null;
        try {
            errorBody = Xp.callMethod(response, "errorBody");
            if (errorBody == null) {
                return null;
            }
            Object rawErr = Xp.callMethod(errorBody, "string");
            return rawErr instanceof String ? PicaCheckInPolicy.extractErrorMessage((String) rawErr) : null;
        } catch (Throwable t) {
            logOnce("checkin: 读取 errorBody 异常 -> " + t.getClass().getSimpleName());
            return null;
        } finally {
            if (errorBody instanceof Closeable) {
                try {
                    ((Closeable) errorBody).close();
                } catch (IOException closeErr) {
                    logOnce("checkin: 关闭 errorBody 异常 -> " + closeErr.getClass().getSimpleName());
                }
            }
        }
    }

    private void recordHttpFailure(SharedPreferences sp, String httpFailKey, boolean startedBeforeInit) {
        if (startedBeforeInit) {
            preInitFailKey = httpFailKey;
        }
        sp.edit().putLong(httpFailKey, System.currentTimeMillis()).apply();
    }

    private void handlePunchThrowable(SharedPreferences sp, String httpFailKey,
                                      boolean startedBeforeInit, Throwable t) {
        String detail = t.getClass().getSimpleName() + ": " + PicaCheckInPolicy.sanitizeErrorMessage(t.getMessage());
        if (t instanceof IOException) {
            lastNetworkFailMs = System.currentTimeMillis();
            if (startedBeforeInit) {
                preInitFailKey = httpFailKey;
            }
            log("checkin: 自动打卡网络异常 -> " + detail);
        } else {
            recordHttpFailure(sp, httpFailKey, startedBeforeInit);
            log("checkin: 自动打卡异常 -> " + detail);
        }
    }

    /** 优先以宿主持久化的登录邮箱（utils.e#u）生成稳定账号键，避免冷启动轮换 token 导致重复打卡请求。 */
    private String resolveAccountSuffix(Context appContext, ClassLoader cl, String fallbackToken) {
        String email = readHostPrefString(appContext, cl, "u");
        String identity = PicaCheckInPolicy.hasValidToken(email) ? email : fallbackToken;
        return PicaCheckInPolicy.accountKeySuffix(identity);
    }

    private String readHostToken(Context appContext, ClassLoader cl) {
        return readHostPrefString(appContext, cl, "z");
    }

    private String readHostPrefString(Context appContext, ClassLoader cl, String methodName) {
        try {
            Class<?> prefsClass = Xp.findClassIfExists(CLS_PREFS, cl);
            if (prefsClass == null) {
                logOnce("checkin: 未找到宿主配置类 " + CLS_PREFS);
                return "";
            }
            Method getter = Xp.findMethod(prefsClass, methodName, Context.class);
            if (getter == null) {
                logOnce("checkin: 未找到宿主配置读取方法 " + CLS_PREFS + "#" + methodName + "(Context)");
                return "";
            }
            Object raw = getter.invoke(null, appContext);
            return raw instanceof String ? (String) raw : "";
        } catch (Throwable t) {
            logOnce("checkin: 读取宿主配置 " + methodName + " 异常 -> " + t.getClass().getSimpleName());
            return "";
        }
    }

    private void showToast(Context appContext, String text) {
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                Toast.makeText(appContext, text, Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                log("checkin: Toast 显示失败 -> " + t.getClass().getSimpleName());
            }
        });
    }

    private static boolean isHttp200(Object response) {
        if (response == null) {
            return false;
        }
        try {
            return extractInt(Xp.callMethod(response, "code"), -1) == 200;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int extractInt(Object value, int fallback) {
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }
}
