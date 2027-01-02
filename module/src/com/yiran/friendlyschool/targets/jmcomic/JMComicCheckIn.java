package com.yiran.friendlyschool.targets.jmcomic;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.util.Base64;
import android.webkit.ValueCallback;
import android.webkit.WebView;
import android.widget.Toast;
import com.yiran.friendlyschool.core.HookGroup;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** 签到会话、回读验证和延迟通知。 */
final class JMComicCheckIn extends HookGroup {
    JMComicCheckIn() {
        super(JMComicTarget.NAME);
    }

    // =======================================================================
    // 自动每日签到（v1.7）
    // =======================================================================

    /** 想要"不自动签到"就把它改成 false。刻意不做配置项：一个常量够用。 */
    private static final boolean AUTO_CHECK_IN = true;

    /**
     * 签到结果要不要弹 Toast。
     *
     * **只在本轮真的做了事（或明确失败）时才弹**，否则每次开 App 都会弹一个
     * 「已签到」，用户第一天就会来投诉：
     *   真签成（或服务端回旧签到保护的原话）-> 弹服务端自己的 msg
     *   领到全签奖励                        -> 弹（带前缀区分）
     *   回读校验失败                        -> 弹（失败必须可见）
     *   今天已签到 / 未登录 / 还没 apiUrl    -> **不弹**（只落模块日志）
     *   读日历就失败（多半是断网）          -> **不弹**（否则离线时每次启动都弹一下）
     *
     * 文案原则：能用服务端返回的 `msg` 就用它（那是 App 自己在 snackbar 里显示的同一句话），
     * 不自编一套；只有 msg 为空时才用固定兜底文案。
     *
     * **排队而非立即弹**（v1.9）：JMComic3 启动要穿过「测线路 → 3s 开屏(带❌) → 同意18岁」
     * 好几层封面（`Main.tsx` 的 coverOpen 1→6），在封面阶段弹会盖在封面页上、用户正在点 ❌/同意，
     * 基本看不到。所以弹窗先排队，等**App 自己的同意位** `sessionStorage.state === 'true'`
     * （`ThreeCover.tsx:79` / `FourCover.tsx:64` 写入）置位后再弹 —— 用 App 的信号，不自己造延时。
     */
    private static final boolean TOAST_CHECKIN = true;

    /**
     * 一次性调试开关（**v1.9 临时加的，验完必须改回 false 并重构**）。
     *
     * 用途：签到成功弹窗只在「当日真的签成」那一天出现，而验收当天早就签过了，
     * 所以拿不到真弹窗。开这个开关会在**封面走完之后**弹一条带【调试】字样的假弹窗，
     * 让你先把样式/长短/位置看一眼。真弹窗内容优先于它（排队时真内容会覆盖它）。
     *
     * 2026-10-01：弹窗样式已由用户目视确认、真弹窗也已实测到（日志 `toast -> …`），
     * 开关**已关闭**；代码与分支保留（不再触发），以后需要看样式时临时打开即可。
     */
    private static final boolean DEBUG_TOAST_ONCE = false;

    /**
     * 模块自己在 App localStorage 里占的诊断键（**App 从不读它**，已有 `__jmAdFree` 先例）。
     * 只用来记「失败弹窗哪天弹过」，以做到「一天只弹一次失败」——
     * 不写这个就只能做到「一进程一次」，重启 App 又会弹。
     */
    private static final String LS_CHECKIN = "__jmCheckin";

    /**
     * 模块自己的「待弹提醒」暂存键（**App 从不读它**，与 `__jmAdFree`/`__jmCheckin` 同性质）。
     *
     * 为什么需要（v2.3.3）：`toast()` 只是**排队**，真正弹出要等 App 自己的同意位
     * `sessionStorage.state` 置位（或采样链兜底）。若进程在置位前就被杀掉（实测有只活
     * **4 秒**的进程），排队内容会随进程一起消失 —— 弹窗静默丢失。这里把排队内容写进
     * 这个键，下次冷启动时**同一天**再补弹一次。
     */
    private static final String LS_TOAST = "__jmToast";

    private static final String FAIL_TOAST_TEXT = "自动签到失败：服务端未记录（详见模块日志）";

    /**
     * 回读校验的有界重试（v2.3.3）。
     *
     * 依据（2026-10-08 实测，n=1）：`daily_chk` 已回 `msg=Jcoin:10 EXP:10`（**成功**），
     * 但 1 秒后回读 `/daily` 仍读不到 `signed:true`，直到 ~13 秒后才变 true ——
     * 服务端签到存在「写后读」传播延迟。原先只回读一次就报 VERIFY_FAIL，会误报失败。
     * 这里最多回读 VERIFY_RETRIES 次、间隔 VERIFY_GAP_MS（最坏 5×4s = 20s），任一读到 true 即通过。
     * **只重读、不重发 `daily_chk`**（不会重复签到）；且只在首读为 false 时才进入重试（成功路径零开销）。
     */
    private static final int VERIFY_RETRIES = 5;
    private static final long VERIFY_GAP_MS = 4000L;

    /**
     * API 的共享密钥，逐字来自 App 自己的 assets/public/static/js（api/apiPaths.ts 的 token 字段）：
     *   Token    = md5(unix_ts + 这个串)
     *   回包 data = AES-256-ECB/PKCS7(base64)，密钥同上是同一个 md5 串的 UTF-8 字节
     * 它随 App 版本理论上可能变；变了本 target 的签到会以「解密失败/401」明确报错，不会静默。
     */
    private static final String API_SECRET = "185Hcomic3PAPP7R";

    /** 只进 Tokenparam 头（`"<ts>,<ver>"`）。优先读宿主包版本，取不到时退回此兜底值。 */
    private static final String DEFAULT_APP_VERSION = "2.1.17";

    private static final int HTTP_TIMEOUT_MS = 15000;

    /** 阿里规约 01-(九)：线程安全日期格式化器（替代 SimpleDateFormat / java.util.Date）。 */
    private static final DateTimeFormatter DAY_FORMATTER = DateTimeFormatter.ofPattern("dd");
    private static final DateTimeFormatter MONTH_FORMATTER = DateTimeFormatter.ofPattern("M");

    /** 阿里规约 01-(七)：显式参数线程池（替代裸 new Thread），串行执行签到网络请求并在空闲后回收线程。 */
    private static final AtomicInteger WORKER_SEQ = new AtomicInteger(0);
    private static final ExecutorService CHECKIN_EXECUTOR = new ThreadPoolExecutor(
            0, 1, 30L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(4),
            new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "FriendlySchool-JM-CheckIn-" + WORKER_SEQ.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            },
            new ThreadPoolExecutor.AbortPolicy());

    /**
     * 取会话：只读 localStorage，不改任何 App 状态。
     *
     * 为什么不把请求也写在 JS 里：签名要 md5、回包还要 AES-ECB 解密，而 webpack 没把
     * CryptoJS / md5 挂到 window 上，等于要在注入脚本里重造这两套；Java 侧有
     * MessageDigest 和 javax.crypto，反而一行都不用造。所以 JS 只负责"把会话捞出来"。
     */
    private static final String CHECKIN_JS =
            "(function(){try{var l=window.localStorage;var mi={};"
            + "try{mi=JSON.parse(l.getItem('memberInfo')||'{}')||{}}catch(e){}"
            + JMComicDiagnostics.JWT_EXTRACT_JS
            + "var fd='';try{var o=JSON.parse(l.getItem('" + LS_CHECKIN + "')||'{}');fd=(o&&o.failDay)||''}catch(e){}"
            + "var td='';var tday='';try{var o2=JSON.parse(l.getItem('" + LS_TOAST + "')||'{}');td=(o2&&o2.text)||'';tday=(o2&&o2.day)||''}catch(e){}"
            + "var cd=false;try{cd=!!window.sessionStorage.getItem('state')}catch(e){}"
            + "return JSON.stringify({apiUrl:l.getItem('apiUrl')||'',jwt:jw,jwtFp:jf,lang:l.getItem('lang')||'TW',"
            + "s:mi.s||'',uid:String(mi.uid||''),name:String(mi.username||''),covers:cd,failDay:fd,toast:td,toastDay:tday});"
            + "}catch(e){return JSON.stringify({err:String(e)})}})()";
    /** 签到每个进程只尝试一次（onPageFinished 会多次触发）。 */
    private final AtomicBoolean checkInStarted = new AtomicBoolean(false);

    /** 待弹内容：排队等「同意18岁」位置位后再弹；用 AtomicReference 避免两个线程重复弹。 */
    private final AtomicReference<String> pendingToast = new AtomicReference<String>();

    /** 封面是否已走完（`sessionStorage.state === 'true'`），或已走兜底路径。 */
    private volatile boolean coversDoneSeen = false;

    /** 会话刷新与单次有界重试状态机（纯 Java，供离线单测直接覆盖）。 */
    private final SessionRetryGuard retryGuard = new SessionRetryGuard();

    /** 首轮 daily_chk 成功后若在回读期因换 token 提前交棒，按 (uid, day) 把提示信息转交补签收尾。 */
    private final AtomicReference<PendingSignNotice> pendingSignNotice = new AtomicReference<>();

    private static final class PendingSignNotice {
        final String uid;
        final String day;
        final String msg;

        PendingSignNotice(String uid, String day, String msg) {
            this.uid = uid;
            this.day = day;
            this.msg = msg;
        }
    }

    /** 调试弹窗只弹一次。 */
    private volatile boolean debugToastShown = false;

    /** 宿主包版本缓存（首次拿到 WebView 上下文后解析，取不到则退回 DEFAULT_APP_VERSION）。 */
    private volatile String resolvedAppVersion = DEFAULT_APP_VERSION;
    /**
     * 在页面加载完成后，用 App 自己的会话去调 App 自己的签到接口。
     *
     * 三条边界，都是刻意的：
     *   1. **不改 App 任何状态**。不碰 localStorage、不 drive DOM、不 no-op App 的方法。
     *      只额外发两个 HTTP 请求（与 App 自身的请求互不相干，不参与它的状态机），
     *      所以没有"掐断 App 收尾"的风险（经验：贴着出口拦，不掐断 App 收尾）。
     *   2. **不猜今天**。先读 /daily 拿 daily_id 与当日格子；本地算出来的日期如果在月度
     *      日历里找不到对应条目（时区/跨月），**不据此跳过**，而是照样发一次签到请求 ——
     *      宁可多一次幂等请求，也不要因为本地时钟错位而静默不签到。
     *   3. **回读才算数**。服务端回包只是"主张"：最后一定再读一次 /daily，看到今天的格子
     *      真的变成 signed=true 才报 VERIFY_OK，否则报 VERIFY_FAIL（禁止静默失效）。
     */
    void autoCheckIn(final WebView wv) {
        if (!AUTO_CHECK_IN) {
            logOnce("checkin: 已由 AUTO_CHECK_IN=false 关闭");
            return;
        }
        if (wv == null || !checkInStarted.compareAndSet(false, true)) {
            return;
        }
        resolveHostVersion(wv);
        harvestAndRun(wv, false);
    }

    private void resolveHostVersion(WebView wv) {
        try {
            Context ctx = wv.getContext();
            if (ctx == null) {
                return;
            }
            PackageInfo info = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (info != null && info.versionName != null && !info.versionName.trim().isEmpty()) {
                resolvedAppVersion = info.versionName.trim();
            }
        } catch (Throwable t) {
            logOnce("checkin: 读取宿主版本失败，沿用 " + DEFAULT_APP_VERSION + " (" + t.getClass().getSimpleName() + ")");
        }
    }

    /**
     * 取会话并开跑。isRetry=true 表示这是「封面走完后」的那次重试（仅一次）。
     *
     * 为什么要重试：实测发现 App 启动时存在一个「先 clearAuth 清掉过期 token →
     * 再用明文账号密码 saveAuthData 自动重登」的窗口（2026-10-01 验收期间实测到
     * diag 的 `jwt:false` 与模块的「未登录」同时出现，而 WAL 里 jwttoken 末次操作是 PUT）。
     * 而本实现只在 onPageFinished 取一次会话，所以有概率落进这个窗口而当次跳过 ——
     * 重试就是为了收窄这个窗口，而不是把「跳过」当正常结果。
     */
    private void harvestAndRun(final WebView wv, final boolean isRetry) {
        try {
            wv.evaluateJavascript(CHECKIN_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    JSONObject sess = parseJsResult(value, "checkin");
                    if (sess == null) {
                        return;
                    }
                    if (sess.has("err")) {
                        log("checkin: 会话读取异常 -> " + "脚本异常");
                        return;
                    }
                    if (isRetry) {
                        log("checkin: 重试取会话成功（covers=" + sess.optBoolean("covers") + "）");
                    }
                    // 上次冷启动排队了弹窗、但进程在「同意18岁」置位前就死了 → 内容还在 localStorage。
                    // 同一天则补弹一次（跨天丢弃：那条提醒说的是过去某天的事，没有意义）。
                    restorePendingToast(sess, wv);
                    // 调试开关：只在没有真内容排队时插一条样例，真弹窗内容优先
                    if (DEBUG_TOAST_ONCE && !debugToastShown && pendingToast.get() == null) {
                        debugToastShown = true;
                        log("checkin: DEBUG 样例弹窗已排队（DEBUG_TOAST_ONCE 临时打开）");
                        toast(wv, "【调试】签到提醒弹窗样式演示（验完请让 Agent 关掉此开关）");
                    }
                    if (sess.optBoolean("covers")) {
                        onCoversDone(wv, "取会话时 state 已置位");
                    }
                    runCheckIn(sess, wv, isRetry);
                }
            });
        } catch (Throwable t) {
            log("checkin: 注入取会话脚本失败: " + t);
        }
    }

    /** 真正干活的线程：网络 + 解密走后台线程池（主线程做网络会直接崩）。 */
    private void runCheckIn(final JSONObject sess, final WebView wv, final boolean isRetry) {
        if (!retryGuard.onRunStart(isRetry, sess.optString("jwtFp", ""))) {
            log("checkin: 已有签到任务执行中或重试已接管，跳过重复投递");
            return;
        }
        try {
            CHECKIN_EXECUTOR.execute(new Runnable() {
                @Override
                public void run() {
                    boolean verified = false;
                    boolean abortedForRefresh = false;
                    try {
                        RunOutcome outcome = checkInBody(sess, wv, isRetry);
                        verified = outcome == RunOutcome.VERIFIED;
                        abortedForRefresh = outcome == RunOutcome.ABORTED_FOR_REFRESH;
                    } catch (Throwable t) {
                        // 任何异常都要出声（一个异常带走一串 / 静默失效）
                        log("checkin: 异常中止 -> " + t);
                    } finally {
                        boolean needRefreshRetry = retryGuard.onRunFinished(verified, abortedForRefresh);
                        if (needRefreshRetry) {
                            log("checkin: 检测到重登完成，立即用新会话重试一次签到");
                            dispatchHarvestOnMain(wv, true);
                        }
                    }
                }
            });
        } catch (RejectedExecutionException t) {
            retryGuard.onRunFinished(false, false);
            log("checkin: 线程池拒绝提交签到任务 -> " + t.getClass().getSimpleName());
        }
    }

    private void dispatchHarvestOnMain(final WebView wv, final boolean isRetry) {
        if (wv == null) {
            return;
        }
        try {
            wv.post(new Runnable() {
                @Override
                public void run() {
                    harvestAndRun(wv, isRetry);
                }
            });
        } catch (Throwable t) {
            log("checkin: 主线程派发重试取会话失败 -> " + t);
        }
    }

    private enum RunOutcome {
        VERIFIED,
        SKIPPED,
        FAILED,
        ABORTED_FOR_REFRESH
    }

    private RunOutcome checkInBody(JSONObject sess, WebView wv, boolean isRetry) {
        String apiUrl = sess.optString("apiUrl");
        String jwt = sess.optString("jwt");
        String uid = sess.optString("uid");
        if (apiUrl.length() == 0) {
            log("checkin: 跳过 —— localStorage 里还没有 apiUrl（App 还没测出线路）"
                    + (isRetry ? "；重试后仍然没有" : "；等封面走完再试一次"));
            if (!isRetry) {
                retryGuard.markRetryPending();
            }
            return RunOutcome.SKIPPED;
        }
        if (jwt.length() == 0 || uid.length() == 0) {
            log("checkin: 跳过 —— 未登录（无 jwttoken/uid）"
                    + (isRetry ? "；重试后仍未登录，本次作罢" : "；等封面走完再试一次"));
            if (!isRetry) {
                retryGuard.markRetryPending();
            }
            return RunOutcome.SKIPPED;
        }
        if (isRetry) {
            log("checkin: 重试时已拿到新会话，继续签到");
        }

        String today = currentDay();

        // 1) 读签到日历
        JSONObject r1 = api(sess, "daily?user_id=" + uid, null);
        JSONObject d1 = asObject(r1 == null ? null : r1.opt("data"));
        if (r1 == null || r1.optInt("code") != 200 || d1 == null) {
            log("checkin: 读取签到日历失败 -> " + brief(r1));
            return RunOutcome.FAILED;
        }

        int dailyId = d1.optInt("daily_id");
        JSONObject entry = findDay(d1.optJSONArray("record"), today);
        boolean signed = entry != null && entry.optBoolean("signed");
        if (entry == null) {
            log("checkin: 本地日期 " + today + " 在月度日历里找不到条目（时区/跨月?），仍继续尝试签到");
        }

        boolean justSigned = false;
        String signedMsg = null;
        if (signed) {
            log("checkin: 今天（" + today + "）已签到，跳过");
        } else if (dailyId <= 0) {
            log("checkin: daily_id 缺失，放弃（不猜）");
            return RunOutcome.SKIPPED;
        } else {
            JSONObject r2 = api(sess, "daily_chk", "user_id=" + uid + "&daily_id=" + dailyId);
            JSONObject d2 = asObject(r2 == null ? null : r2.opt("data"));
            String msg = d2 == null ? "" : d2.optString("msg", "");
            String status = d2 == null ? "" : d2.optString("status", "");
            boolean dup = msg.contains("已經簽到") || msg.contains("已经签到");
            boolean ok = r2 != null && r2.optInt("code") == 200 && !dup;
            log("checkin: 签到回包 code=" + (r2 == null ? "?" : r2.optInt("code"))
                    + " dup=" + dup + " hasMsg=" + (!msg.isEmpty())
                    + (status.isEmpty() ? "" : " status=" + status));
            justSigned = ok;
            if (ok) {
                signedMsg = msg;
            }
        }

        // 2) 回读校验：服务端说的不算，格子变 true 才算。
        //
        //    有界重试（v2.3.3）：服务端存在「写后读」传播延迟（实测端到端 ~13s），
        //    只回读一次会误报 VERIFY_FAIL（见 VERIFY_RETRIES 注释）。这里最多回读
        //    VERIFY_RETRIES 次、每次间隔 VERIFY_GAP_MS；任一读到 signed=true 即通过。
        //    若期间 App 完成了 clearAuth -> 自动重登，则立即中止旧会话回读，交给新会话重签。
        JSONObject r3 = null;
        JSONObject d3 = null;
        boolean verified = false;
        for (int attempt = 0; attempt <= VERIFY_RETRIES; attempt++) {
            if (!isRetry && retryGuard.shouldAbortStaleVerify()) {
                if (justSigned) {
                    pendingSignNotice.set(new PendingSignNotice(uid, today, signedMsg));
                }
                log("checkin: 旧会话回读期间检测到重登完成，提前中止旧回读（不误报失败）");
                return RunOutcome.ABORTED_FOR_REFRESH;
            }
            if (attempt > 0) {
                log("checkin: verify retry " + attempt + "/" + VERIFY_RETRIES
                        + "（服务端可能还没传播，稍后再读）");
                try {
                    Thread.sleep(VERIFY_GAP_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (!isRetry && retryGuard.shouldAbortStaleVerify()) {
                    if (justSigned) {
                        pendingSignNotice.set(new PendingSignNotice(uid, today, signedMsg));
                    }
                    log("checkin: 旧会话回读期间检测到重登完成，提前中止旧回读（不误报失败）");
                    return RunOutcome.ABORTED_FOR_REFRESH;
                }
            }
            r3 = api(sess, "daily?user_id=" + uid, null);
            d3 = asObject(r3 == null ? null : r3.opt("data"));
            JSONObject e3 = d3 == null ? null : findDay(d3.optJSONArray("record"), today);
            if (e3 != null && e3.optBoolean("signed")) {
                verified = true;
                if (attempt > 0) {
                    log("checkin: verify retry 成功（第 " + attempt + " 次重读读到 signed=true）");
                }
                break;
            }
        }

        if (verified) {
            log("checkin: VERIFY_OK 已确认今天（" + today + "）签到，进度=" + d3.optString("currentProgress", "?"));
            boolean clearedQueuedFail = pendingToast.compareAndSet(FAIL_TOAST_TEXT, null);
            if (today.equals(sess.optString("failDay"))) {
                clearFailDay(wv);
            }
            if (clearedQueuedFail || FAIL_TOAST_TEXT.equals(sess.optString("toast"))) {
                clearPendingToast(wv);
            }
            PendingSignNotice carried = pendingSignNotice.getAndSet(null);
            if (!justSigned && carried != null && uid.equals(carried.uid) && today.equals(carried.day)) {
                justSigned = true;
                signedMsg = carried.msg;
            }
            if (justSigned) {
                // 弹窗文案：服务端返回的原文（如 `Jcoin:10 EXP:10`）本身看不出是什么，加前缀
                toast(wv, "签到成功：" + (signedMsg == null || signedMsg.length() == 0 ? "已完成" : signedMsg));
                if (allSigned(d3.optJSONArray("record"))) {
                    claimFullMonth(sess, wv);
                }
            }
            return RunOutcome.VERIFIED;
        }
        if (!isRetry && retryGuard.shouldAbortStaleVerify()) {
            if (justSigned) {
                pendingSignNotice.set(new PendingSignNotice(uid, today, signedMsg));
            }
            log("checkin: 首轮旧会话未读到签到且已发生重登，跳过失败弹窗并交由新会话重试");
            return RunOutcome.ABORTED_FOR_REFRESH;
        }
        if (!isRetry && retryGuard.hasJwtClearedPendingRefresh()) {
            if (justSigned) {
                pendingSignNotice.set(new PendingSignNotice(uid, today, signedMsg));
            }
            log("checkin: 首轮旧会话未确认且已检测到清会话，暂不弹失败提示（等待自动重登后补签）");
            return RunOutcome.FAILED;
        }
        log("checkin: VERIFY_FAIL —— 重试 " + VERIFY_RETRIES + " 次后服务端仍未记录今天签到！回读=" + brief(r3));
        // 失败弹窗一天只弹一次：靠模块自己的 localStorage 键记着（App 不读它）
        if (today.equals(sess.optString("failDay"))) {
            log("checkin: 失败弹窗今天（" + today + "）已弹过，不再重复");
        } else {
            toast(wv, FAIL_TOAST_TEXT);
            markFailDay(wv, today);
        }
        return RunOutcome.FAILED;
    }

    /** 全月签满时的"全签奖励"领取，条件与 App 里那个按钮一致（record 里每一天都 signed=true）。 */
    private void claimFullMonth(JSONObject sess, WebView wv) {
        String month = currentMonth();
        JSONObject r = api(sess, "daily_list/filter", "data=" + month);
        JSONObject d = asObject(r == null ? null : r.opt("data"));
        String msg = d == null ? "" : d.optString("msg", "");
        log("checkin: 全签奖励 code=" + (r == null ? "?" : r.optInt("code"))
                + " status=" + (d == null ? "?" : d.optString("status")));
        // 只有服务端明确说 ok 才弹，避免把失败态误当成领奖成功
        if (d != null && "ok".equals(d.optString("status"))) {
            toast(wv, "全签奖励：" + (msg.length() == 0 ? "已领取" : msg));
        }
    }

    private static String currentDay() {
        return LocalDate.now().format(DAY_FORMATTER);
    }

    private static String currentMonth() {
        return LocalDate.now().format(MONTH_FORMATTER);
    }

    /**
     * 弹一条 Toast —— 但**先排队**，不在调用点直接弹。
     *
     * 为什么排队（v1.9 修正）：JMComic3 启动要穿过「测线路 → 3s 开屏(带❌) → 同意18岁」
     * 好几层封面，在封面阶段弹会盖在封面页上、用户正在点 ❌ 和同意，基本看不到。
     * 所以等 **App 自己的同意位** `sessionStorage.state === 'true'`（ThreeCover.tsx:79 /
     * FourCover.tsx:64 写入）置位后再弹 —— 用 App 的信号，不自己造延时。
     *
     * v2.3.3 追加：排队的同时把内容**持久化**到 {@link #LS_TOAST}。原因是实测有进程
     * 只活 4 秒就死（同意位置位之前），排队内容随进程一起没了 —— 弹窗静默丢失。
     * 落盘后，下次冷启动由 {@link #restorePendingToast} 在同一天补弹。
     */
    private void toast(WebView wv, String text) {
        if (!TOAST_CHECKIN) {
            log("checkin: toast(已关)");
            return;
        }
        pendingToast.set(text);
        log("checkin: toast 排队");
        writePendingToast(wv, text);
        flushToast(wv, coversDoneSeen);
    }

    /**
     * 真正弹出。
     *
     * Toast.show() 必须在有 Looper 的线程上（后台线程直调会抛
     * "Can't create handler inside thread that has not called Looper.prepare()"），
     * 所以用 WebView.post 回主线程。弹窗失败不能影响签到本身，所以单独 try/catch，
     * 失败也出声。无论弹不弹都会落一行日志 —— 本机 logcat 是空的，
     * 「弹了没」必须有文件证据。
     *
     * 弹成功即清除 {@link #LS_TOAST} 的持久化暂存（否则下次冷启动会重复补弹）。
     */
    private void flushToast(final WebView wv, boolean coversDone) {
        if (!TOAST_CHECKIN || wv == null || !coversDone) {
            return;
        }
        final String text = pendingToast.getAndSet(null);
        if (text == null) {
            return;
        }
        try {
            wv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        Context ctx = wv.getContext();
                        Toast.makeText(ctx, text, Toast.LENGTH_LONG).show();
                    } catch (Throwable t) {
                        log("checkin: toast 失败 -> " + t);
                    }
                }
            });
            log("checkin: toast");
            clearPendingToast(wv);
        } catch (Throwable t) {
            pendingToast.set(text);      // 派发失败就放回去，下一次 tick 还会试
            log("checkin: toast 派发失败 -> " + t);
        }
    }

    /**
     * 冷启动恢复：把上次排队、但进程早死没弹出去的提醒补排一次。
     *
     * 只在 `day == 今天` 时恢复（跨天丢弃）—— 那条提醒说的是过去某天的事，补弹没意义。
     * 由 {@link #harvestAndRun} 在取到会话后调用（那里已经 read 过 CHECKIN_JS）。
     */
    private void restorePendingToast(final JSONObject sess, final WebView wv) {
        if (!TOAST_CHECKIN) {
            return;
        }
        String text = sess.optString("toast");
        if (text.length() == 0) {
            return;
        }
        String day = sess.optString("toastDay");
        String today = currentDay();
        if (!today.equals(day)) {
            log("checkin: 发现上次未弹出的提醒（day=" + day + "），非今天（" + today + "），丢弃");
            clearPendingToast(wv);
            return;
        }
        if (pendingToast.get() == null) {
            pendingToast.set(text);
            log("checkin: 恢复上次未弹出的提醒");
            flushToast(wv, coversDoneSeen);
        }
    }

    /** 把排队内容持久化到 {@link #LS_TOAST}（App 不读它）。失败只落日志，不影响签到。 */
    private void writePendingToast(final WebView wv, final String text) {
        if (wv == null) {
            return;
        }
        final String day = currentDay();
        try {
            wv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        wv.evaluateJavascript(
                                "try{localStorage.setItem('" + LS_TOAST + "',JSON.stringify({text:"
                                        + JSONObject.quote(text) + ",day:'" + day + "',t:Date.now()}))}catch(e){}",
                                null);
                    } catch (Throwable t) {
                        log("checkin: 写 " + LS_TOAST + " 失败 -> " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("checkin: 写 " + LS_TOAST + " 派发失败 -> " + t);
        }
    }

    /** 清除持久化暂存（弹过了 / 跨天丢弃）。 */
    private void clearPendingToast(final WebView wv) {
        if (wv == null) {
            return;
        }
        try {
            wv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        wv.evaluateJavascript(
                                "try{localStorage.removeItem('" + LS_TOAST + "')}catch(e){}", null);
                    } catch (Throwable t) {
                        log("checkin: 清 " + LS_TOAST + " 失败 -> " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("checkin: 清 " + LS_TOAST + " 派发失败 -> " + t);
        }
    }

    /**
     * 「同意18岁」位置位时（或采样链兜底）调：把排队的弹窗弹出去。
     *
     * 注意：**重试不在这里**（2026-10-01 改）—— 早做那次若跳过，重试以 diag 回读
     * 报 `jwt=true` 为准触发，见 {@link #retryIfPending}。
     */
    void onCoversDone(final WebView wv, String why) {
        if (!coversDoneSeen) {
            coversDoneSeen = true;
            log("checkin: 封面已走完（" + why + "）");
        }
        flushToast(wv, true);
        // 重试**不在这里**做：以 diag 回读报 `jwt=true` 为准触发（见 diagnose），
        // 采样链跑完时再兜底一次（见 scheduleSampling）。
    }

    /**
     * 接收 diag 回读到的 jwt 布尔状态与脱敏指纹：
     *   - jwt=false：标记启动后曾发生 clearAuth，防止首轮拿旧 token 跑完误报失败；
     *   - jwt=true：若首轮跳过、曾经历 clearAuth，或 jwtFp 相对首轮已发生变化（清会话与重登均发生在两次采样之间），
     *     则触发一次新会话重试（单进程有界 1 次）。
     */
    void onDiagJwtState(final WebView wv, boolean hasJwt, String jwtFp) {
        if (!hasJwt) {
            if (retryGuard.onJwtCleared()) {
                logOnce("checkin: 检测到启动期清空旧 jwt，等待自动重登后用新会话补签");
            }
            return;
        }
        if (retryGuard.consumeImmediateRetryOnJwtReady(jwtFp)) {
            log("checkin: 按计划重试一次取会话（diag 报 jwt=true，新会话已就绪）");
            harvestAndRun(wv, true);
        }
    }

    /** 采样链跑完时的兜底重试（仅当首轮因未就绪跳过且尚未重试时生效）。 */
    void retryIfPending(final WebView wv, String why) {
        if (!retryGuard.consumeFallbackRetry()) {
            return;
        }
        log("checkin: 按计划重试一次取会话（" + why + "）");
        harvestAndRun(wv, true);
    }

    private void clearFailDay(final WebView wv) {
        if (wv == null) {
            return;
        }
        try {
            wv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        wv.evaluateJavascript(
                                "try{localStorage.removeItem('" + LS_CHECKIN + "')}catch(e){}", null);
                    } catch (Throwable t) {
                        log("checkin: 清 " + LS_CHECKIN + " 失败 -> " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("checkin: 清 " + LS_CHECKIN + " 派发失败 -> " + t);
        }
    }

    /**
     * 记下「失败弹窗今天已弹过」。
     *
     * 写的是模块**自己**的 localStorage 键（{@link #LS_CHECKIN}，App 从不读它，
     * 与已有的 `__jmAdFree` 同一性质），不碰 App 的任何业务状态。
     * 不写这个就只能做到「一进程一次」，重启 App 又会弹。
     */
    private void markFailDay(final WebView wv, final String day) {
        if (wv == null) {
            return;
        }
        try {
            wv.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        wv.evaluateJavascript(
                                "try{localStorage.setItem('" + LS_CHECKIN + "',JSON.stringify({failDay:'"
                                        + day + "',t:Date.now()}))}catch(e){}", null);
                        log("checkin: 已记 " + LS_CHECKIN + ".failDay=" + day);
                    } catch (Throwable t) {
                        log("checkin: 写 " + LS_CHECKIN + " 失败 -> " + t);
                    }
                }
            });
        } catch (Throwable t) {
            log("checkin: 写 " + LS_CHECKIN + " 派发失败 -> " + t);
        }
    }

    // ------------------------------------------------------- 网络 / 加解密

    /**
     * 一次 API 调用。form 为 null 时是 GET，否则是表单 POST。
     *
     * 签名与解密口径逐字对齐 api/HttpUtil.ts：
     *   Tokenparam = "<ts>,<ver>"；Token = md5(ts + secret)；回包 data 用同一个 md5 串做 AES-256-ECB 密钥。
     */
    private JSONObject api(JSONObject sess, String pathAndQuery, String form) {
        HttpURLConnection c = null;
        try {
            String base = sess.optString("apiUrl");
            if (!base.endsWith("/")) {
                base = base + "/";
            }
            String lang = sess.optString("lang");
            if (lang.length() == 0) {
                lang = "TW";
            }
            long ts = System.currentTimeMillis() / 1000L;
            String key = md5Hex(ts + API_SECRET);

            URL url = new URL(base + pathAndQuery + (pathAndQuery.indexOf('?') >= 0 ? "&" : "?") + "lang=" + lang);
            c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(HTTP_TIMEOUT_MS);
            c.setReadTimeout(HTTP_TIMEOUT_MS);
            c.setRequestProperty("Tokenparam", ts + "," + resolvedAppVersion);
            c.setRequestProperty("Token", key);
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("User-Agent", UA);
            String jwt = sess.optString("jwt");
            if (jwt.length() > 0) {
                c.setRequestProperty("Authorization", "Bearer " + jwt);
            }
            String avs = sess.optString("s");
            if (avs.length() > 0) {
                c.setRequestProperty("Cookie", "AVS=" + avs);
            }

            if (form != null) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                try (OutputStream os = c.getOutputStream()) {
                    os.write(form.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            }

            int code = c.getResponseCode();
            // 400/401 的业务错误也带 JSON 回包，必须读正文，不能吞
            String text;
            try (InputStream is = (code >= 400) ? c.getErrorStream() : c.getInputStream()) {
                text = is == null ? "" : readAll(is);
            }
            JSONObject o = new JSONObject(text);
            o.put("_http", code);

            Object data = o.opt("data");
            if (data instanceof String) {
                String dec = aesDecrypt((String) data, key);
                if (dec == null) {
                    o.put("_decrypt", false);
                    log("checkin: 回包解密失败（密钥/口径变了？）path=" + pathAndQuery.split("[?]", 2)[0]);
                } else {
                    o.put("_decrypt", true);
                    JSONObject inner = null;
                    try {
                        inner = new JSONObject(dec);
                    } catch (Throwable notJson) {
                        logOnce("checkin: 解密结果非 JSON 对象，保留原文");
                    }
                    o.put("data", inner != null ? inner : dec);
                }
            }
            return o;
        } catch (Throwable t) {
            log("checkin: 请求失败 path=" + pathAndQuery.split("[?]", 2)[0] + " -> " + t.getClass().getSimpleName());
            return null;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable disconnectErr) {
                    logOnce("checkin: 关闭连接异常 -> " + disconnectErr.getClass().getSimpleName());
                }
            }
        }
    }

    /** AES-256-ECB/PKCS5(base64)。密钥 = md5 串的 32 个 UTF-8 字节（CryptoJS 传 WordArray 时不做 KDF）。 */
    private static String aesDecrypt(String b64, String keyHex) {
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyHex.getBytes(StandardCharsets.UTF_8), "AES"));
            byte[] out = cipher.doFinal(Base64.decode(b64, Base64.DEFAULT));
            return new String(out, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String md5Hex(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(32);
        for (byte b : d) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }
    private static String readAll(InputStream is) throws Exception {
        return new String(JMComicTarget.readBytes(is), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------ 小工具

    /**
     * 签到会话刷新与单次有界重试状态机（线程安全，纯 Java，无 Android 依赖）。
     *
     * 覆盖两类启动竞态：
     *   1) 首轮取会话时 jwt/apiUrl 为空 -> 等 diag 报 jwt=true 后重试一次；
     *   2) 首轮抢跑拿到昨天的旧 jwt，几百毫秒后 App clearAuth(jwt=false) 再自动重登(jwt=true)
     *      -> 若旧会话仍在回读则提前中止（避免误报 VERIFY_FAIL），退出后立即用新会话补签一次；
     *         若旧会话已失败则立即补签一次。
     * 单进程最多只允许补签 1 次，且一旦 VERIFY_OK 立即封口。
     */
    static final class SessionRetryGuard {
        private boolean running;
        private boolean verifiedOk;
        private boolean retryPending;
        private boolean retryUsed;
        private boolean jwtClearedAfterStart;
        private boolean refreshedWhileRunning;
        private String initialJwtFp = "";

        synchronized boolean onRunStart(boolean isRetry) {
            return onRunStart(isRetry, "");
        }

        synchronized boolean onRunStart(boolean isRetry, String jwtFp) {
            if (running || verifiedOk || (!isRetry && retryUsed)) {
                return false;
            }
            if (isRetry) {
                retryPending = false;
                refreshedWhileRunning = false;
                retryUsed = true;
            } else if (jwtFp != null && !jwtFp.isEmpty()) {
                initialJwtFp = jwtFp;
            }
            running = true;
            return true;
        }

        synchronized void markRetryPending() {
            if (!verifiedOk && !retryUsed) {
                retryPending = true;
            }
        }

        synchronized boolean onJwtCleared() {
            if (verifiedOk || retryUsed) {
                return false;
            }
            boolean first = !jwtClearedAfterStart;
            jwtClearedAfterStart = true;
            return first;
        }

        synchronized boolean shouldAbortStaleVerify() {
            return refreshedWhileRunning && !verifiedOk && !retryUsed;
        }

        /** 是否已观测到 clearAuth 清空旧会话且尚未消耗补签额度。 */
        synchronized boolean hasJwtClearedPendingRefresh() {
            return jwtClearedAfterStart && !verifiedOk && !retryUsed;
        }

        synchronized boolean consumeImmediateRetryOnJwtReady() {
            return consumeImmediateRetryOnJwtReady("");
        }

        /**
         * diag 报 jwt=true 时调用：返回 true 表示调用方应立即发起重试；若旧任务仍在跑则置接力标记。
         * 当 sampledJwtFp 非空且与首轮运行记录的 initialJwtFp 不同时，即使两次采样之间漏过 jwt=false，
         * 也能直接判定发生了重登换会话。
         */
        synchronized boolean consumeImmediateRetryOnJwtReady(String sampledJwtFp) {
            if (verifiedOk || retryUsed) {
                return false;
            }
            boolean tokenChanged = sampledJwtFp != null && !sampledJwtFp.isEmpty()
                    && !initialJwtFp.isEmpty()
                    && !sampledJwtFp.equals(initialJwtFp);
            if (tokenChanged) {
                jwtClearedAfterStart = true;
            }
            if (running) {
                if (jwtClearedAfterStart || retryPending) {
                    refreshedWhileRunning = true;
                }
                return false;
            }
            if (retryPending || jwtClearedAfterStart) {
                retryPending = false;
                jwtClearedAfterStart = false;
                refreshedWhileRunning = false;
                retryUsed = true;
                return true;
            }
            return false;
        }

        /** 采样链结束兜底：仅在之前标记过待重试且目前空闲时消费。 */
        synchronized boolean consumeFallbackRetry() {
            if (verifiedOk || retryUsed || running || !retryPending) {
                return false;
            }
            retryPending = false;
            retryUsed = true;
            return true;
        }

        /** 任务退出时调用：返回 true 表示执行期间已发生重登，应立即用新会话接力重试一次。 */
        synchronized boolean onRunFinished(boolean verified, boolean abortedForRefresh) {
            running = false;
            if (verified) {
                verifiedOk = true;
                retryPending = false;
                jwtClearedAfterStart = false;
                refreshedWhileRunning = false;
                return false;
            }
            if ((abortedForRefresh || refreshedWhileRunning) && !retryUsed) {
                retryPending = false;
                jwtClearedAfterStart = false;
                refreshedWhileRunning = false;
                retryUsed = true;
                return true;
            }
            return false;
        }
    }

    /** evaluateJavascript 的回调值是"被 JS 字符串字面量包住"的结果，先解一层再当 JSON 用。 */
    JSONObject parseJsResult(String value, String label) {
        if (value == null || "null".equals(value) || value.length() == 0) {
            log(label + ": 页面返回空（脚本没跑或被 CSP 挡了）");
            return null;
        }
        String json = value;
        try {
            Object v = new JSONTokener(value).nextValue();
            if (v instanceof String) {
                json = (String) v;
            }
        } catch (Throwable notQuoted) {
            logOnce(label + ": 回调非引号包裹字符串，直接按 JSON 解析");
        }
        try {
            return new JSONObject(json);
        } catch (Throwable t) {
            log(label + ": 非 JSON 回调，已忽略");
            return null;
        }
    }

    private static JSONObject asObject(Object o) {
        return (o instanceof JSONObject) ? (JSONObject) o : null;
    }

    /** 在 record（[[{date,signed,bonus}...]...]）里找指定日期的那一格。 */
    private static JSONObject findDay(JSONArray record, String dd) {
        if (record == null) {
            return null;
        }
        for (int i = 0; i < record.length(); i++) {
            JSONArray week = record.optJSONArray(i);
            if (week == null) {
                continue;
            }
            for (int j = 0; j < week.length(); j++) {
                JSONObject it = week.optJSONObject(j);
                if (it != null && dd.equals(it.optString("date"))) {
                    return it;
                }
            }
        }
        return null;
    }

    private static boolean allSigned(JSONArray record) {
        if (record == null || record.length() == 0) {
            return false;
        }
        int n = 0;
        for (int i = 0; i < record.length(); i++) {
            JSONArray week = record.optJSONArray(i);
            if (week == null) {
                continue;
            }
            for (int j = 0; j < week.length(); j++) {
                JSONObject it = week.optJSONObject(j);
                if (it == null) {
                    continue;
                }
                n++;
                if (!it.optBoolean("signed")) {
                    return false;
                }
            }
        }
        return n > 0;
    }

    /** 只取足够定位问题的信息，别把整个回包打日志。 */
    private static String brief(JSONObject o) {
        if (o == null) {
            return "null（请求异常，见上一行）";
        }
        return "http=" + o.opt("_http") + " code=" + o.opt("code")
                + " decrypt=" + o.opt("_decrypt");
    }

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";
}
