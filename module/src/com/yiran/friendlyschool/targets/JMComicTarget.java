package com.yiran.friendlyschool.targets;

/*
 * JMComic3（禁漫）去广告 target。
 *
 * 与易校园 / WakeUp 两个 target 的根本差别：JMComic3 是 Capacitor 混合应用，
 * 广告不在 dex 里，而在 WebView 的 JS 层。
 *
 * 事实来源（不是推测）：APK 里 assets/public/static/js/*.js.map 带完整 sourcesContent，
 * 234 个应用源码文件可逐字还原。据此确认的广告数据流只有一条：
 *
 *   localStorage.adsList     -> GlobalContext.config.ads         -> AdComponent(全部广告位) / Banner
 *   localStorage.adsContent  -> GlobalContext.config.adsContent  -> HeaderAds / 开屏封面 / 详情页中部
 *   服务端 ad_content_all / advertise_all -> FETCH_*_ADS_THUNK -> setConfig(prev => ({...prev, ads}))
 *
 * 广告组件会跳过空素材，消息详情的弹窗容器却有独立的显示状态。
 * 该弹窗没有素材时，由补丁触发其自身的关闭事件，释放焦点和滚动锁。
 *
 * 三条纪律：
 *   1. 拦"出口"不拦"请求"。本 target 不 no-op 任何 App 方法、不让任何请求失败；
 *      广告接口被拦时返回的是 `{"code":200,"data":""}` 这个**成功**响应，App 的
 *      successCallback / resolve 照常触发（它自己解密失败就会把 data 置空，是既有分支），
 *      状态机不会被掐断 —— 这正是易校园开屏卡死那个坑的反面。
 *   2. 禁止静默失效。hook 装上要出声、注入要出声、装不上也要出声。
 *   3. 客户端统一在会员信息副本上设置 ad_free，保留原始登录响应和缓存。
 *      FirstCover 沿用宿主的免广告分支跳过 SecondCover，年龄确认仍需手动操作。
 *      补签使用相同分支，避免等待空广告。个人中心和购买页也会读到免广告标志，
 *      可能显示「超級JM人」，余额、到期时间和等级字段保持原值。
 *
 * v2.3.3（三处修复，详见各自常量/方法的注释）：
 *   - 回读校验改有界重试：服务端签到存在「写后读」传播延迟（实测 ~13s），原先只回读一次
 *     会把已成功的签到误报成 VERIFY_FAIL（还会顺带错写 `__jmCheckin.failDay`）。
 *   - 排队弹窗增加持久化：进程若在「同意18岁」置位前死亡（实测有只活 4s 的进程），
 *     排队内容随进程消失 → 现落盘到 `__jmToast`，下次冷启动同一天补弹，跨天丢弃。
 *   - 冷启动首页空白自愈：清空广告抽掉了 App 里 `coverOpen` 5→6 的广告桥，使一处自身竞态
 *     约一半概率卡在空白 → 现由 `PATCH_JS` 里的 `MutationObserver`（事件驱动）检测并 reload 一次。
 */

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.util.Base64;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.ValueCallback;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTargetBase;
import com.yiran.friendlyschool.core.Xp;

import io.github.libxposed.api.XposedInterface;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

public class JMComicTarget extends SchoolTargetBase {

    /** 在模块内再做一次包名收口；真正的门是 LSPosed 的 scope。 */
    private static final String TARGET_PKG = "com.a7m3p9xv.t6qk2z8.app";

    private static final String NAME = "JMComic3";

    /**
     * 注入的补丁脚本（正文定义于 {@link JMComicHtmlPatcher#PATCH_JS}，供离线测试共用）。
     *
     * 设计要点：
     *   - 幂等：用 window.__jmAdFree 守卫，<head> 流注入与 onPageStarted / onPageFinished
     *     重复执行也不会重复安装。
     *   - 覆盖读取与写入两侧：只清空 localStorage 不够 —— FETCH_*_ADS_THUNK 成功后是直接
     *     setConfig(...ads) 进 React state 的（不经过 localStorage），所以还要掐掉广告接口，
     *     否则 React 状态会被服务端重新填满。
     *   - document-start 必达：此前仅在 onPageStarted 调 evaluateJavascript 存在跨进程异步竞态，
     *     本地 index.html + <script defer src="main.*.js"> 偶发抢跑。现改以 shouldInterceptRequest
     *     同步把本脚本插入 <head> 最前，onPageStarted / onPageFinished 保留作离线兜底。
     */
    private static final String PATCH_JS = JMComicHtmlPatcher.PATCH_JS;

    /**
     * 诊断脚本：把"当前文档里补丁状态 / 广告数据大小 / DOM 里真实存在的广告容器数量"回读出来。
     *
     * 为什么需要它：本机 logcat 是空的，而 WebView 的 localStorage 落在 leveldb 里、
     * 且会被 Snappy 压缩，出问题时直接读盘既读不到也读不准。用 evaluateJavascript 的回调把事实
     * 带回 Java 层再走 Xp.log，是一条不受这两者影响的通道。
     *
     * adIframes / adTags 是 DOM 层的事实：AdComponent 每渲染一个广告位就产生一个
     * title="frame-<adKey>" 的 iframe，adTag=true 时还会产生 id="<adKey>_tag" 的 "AD" 角标。
     * 两者都为 0 才算"界面上真的没有广告"。
     */
    private static final String DIAG_JS =
            "(function(){try{var l=window.localStorage;"
            + "var raw=l.getItem('adsList');var rc=l.getItem('adsContent');"
            + "var nk=0;try{nk=Object.keys(JSON.parse(raw||'{}')).length}catch(e){nk=-1}"
            + "var mi=null;try{mi=JSON.parse(l.getItem('memberInfo')||'null')}catch(e){}"
            + "var bt='';try{bt=(document.body&&document.body.innerText)||''}catch(e){}"
            + "var ti=bt.indexOf('JM\u4eba');"
            + "var tier=(ti>=0)?bt.slice(Math.max(0,ti-14),ti+4).replace(/\\s+/g,' '):'';"
            + "var ifr=document.querySelectorAll(\"iframe[title^='frame-']\").length;"
            + "var tg=document.querySelectorAll(\"span[id$='_tag']\").length;"
            + "var ci=0;try{var imgs=document.querySelectorAll('div.z-50 img');"
            + "for(var i=0;i<imgs.length;i++){var sr=imgs[i].getAttribute('src')||'';"
            + "if(sr&&sr.indexOf('/images/')<0&&sr.indexOf('loading.gif')<0){ci++}}}catch(e){}"
            + "var db=0;try{var sp=document.querySelectorAll('span');"
            + "for(var j=0;j<sp.length;j++){if(((sp[j].textContent||'').trim())==='AD'){db++}}}catch(e){}"
            + "var cl=0;try{cl=document.querySelectorAll('div.z-50 a[target=\"_blank\"]').length}catch(e){}"
            + "var ch=(bt.indexOf('\u95dc\u9589\u5ee3\u544a')>=0||bt.indexOf('\u5173\u95ed\u5e7f\u544a')>=0);"
            + "var ab=(bt.indexOf('\u5df2\u6eff18\u6b72')>=0||bt.indexOf('\u5df2\u6ee118\u5c81')>=0);"
            + "var cd=false;try{cd=!!window.sessionStorage.getItem('state')}catch(e){}"
            + "return JSON.stringify({patched:!!window.__jmAdFree,adsKeys:nk,"
            + "adFree:!!(mi&&mi.ad_free),realAdFree:window.__jmRealAdFree,jwt:!!l.getItem('jwttoken'),"
            + "tier:tier,covers:cd,closeHint:ch,ageBtn:ab,adsListLen:(raw?raw.length:0),"
            + "adsContentLen:(rc?rc.length:0),adIframes:ifr,adTags:tg,adImgs:ci,domAd:db,adLinks:cl,"
            + "blkFetch:(window.__jmBlk||0),authHits:(window.__jmAuthAdFreeHits||0),"
            + "url:String(location.href).slice(0,80)});"
            + "}catch(e){return JSON.stringify({err:String(e)})}})()";

    /** 采样：每 3s 一次，最多 100 次（约 5 分钟），只在结论变化时落日志（diagnose 用 logOnce）。 */
    private static final long SAMPLE_INTERVAL_MS = 3000L;
    private static final int SAMPLE_MAX = 100;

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

    /** 只进 Tokenparam 头（`"<ts>,<ver>"`）。取不到 App 版本号，先跟当前样本一致。 */
    private static final String APP_VERSION = "2.1.9";

    private static final int HTTP_TIMEOUT_MS = 15000;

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
            + "var jw='';try{jw=JSON.parse(l.getItem('jwttoken')||'\"\"')||''}catch(e){}"
            + "var fd='';try{var o=JSON.parse(l.getItem('" + LS_CHECKIN + "')||'{}');fd=(o&&o.failDay)||''}catch(e){}"
            + "var td='';var tday='';try{var o2=JSON.parse(l.getItem('" + LS_TOAST + "')||'{}');td=(o2&&o2.text)||'';tday=(o2&&o2.day)||''}catch(e){}"
            + "var cd=false;try{cd=!!window.sessionStorage.getItem('state')}catch(e){}"
            + "return JSON.stringify({apiUrl:l.getItem('apiUrl')||'',jwt:jw,lang:l.getItem('lang')||'TW',"
            + "s:mi.s||'',uid:String(mi.uid||''),name:String(mi.username||''),covers:cd,failDay:fd,toast:td,toastDay:tday});"
            + "}catch(e){return JSON.stringify({err:String(e)})}})()";

    private volatile int samplesLeft = 0;
    private volatile boolean samplingChain = false;

    /** install 在 handleLoadPackage 里只调一次，这里再守一道，防止重复挂。 */
    private volatile boolean hooksInstalled = false;

    /** 去重已挂钩的具体 shouldInterceptRequest / setServiceWorkerClient 方法，避免子类覆盖继承链重复挂载。 */
    private final Set<Method> hookedInterceptMethods =
            Collections.synchronizedSet(new HashSet<Method>());
    private final Set<Method> hookedSwSetters =
            Collections.synchronizedSet(new HashSet<Method>());

    /** 签到每个进程只尝试一次（onPageFinished 会多次触发）。 */
    private final AtomicBoolean checkInStarted = new AtomicBoolean(false);

    /** 待弹内容：排队等「同意18岁」位置位后再弹；用 AtomicReference 避免两个线程重复弹。 */
    private final AtomicReference<String> pendingToast = new AtomicReference<String>();

    /** 封面是否已走完（`sessionStorage.state === 'true'`），或已走兜底路径。 */
    private volatile boolean coversDoneSeen = false;

    /**
     * 早做那次因「未登录 / 还没测出线路」而跳过时，置位表示「还欠一次重试」（仅一次）。
     * 触发点见 {@link #retryIfPending}：以 diag 回读报 `jwt=true` 为准，采样链结束再兜底。
     */
    private volatile boolean retryAfterCovers = false;

    /** 调试弹窗只弹一次。 */
    private volatile boolean debugToastShown = false;

    @Override
    public String shortName() {
        return NAME;
    }

    @Override
    public String packageName() {
        return TARGET_PKG;
    }

    /**
     * 挂 WebView 生命周期出口。
     *
     * 为什么挂 WebViewClient 而不是 Capacitor 自己的类：Capacitor 的类名被 R8 混淆成
     * com.getcapacitor.q 这种，随版本会变；而 com.getcapacitor.q#onPageStarted /
     * onPageFinished 都 **invoke-super**（已 static 确认：q.smali 第 114 行、第 33 行），
     * 所以挂基类 android.webkit.WebViewClient 一定能命中，且不受混淆影响。
     *
     * 注意 AndroidManifest 里 targetSdk 是 35，但 targetSdk 37 的设备上
     * onPageStarted(WebView, String, Bitmap) 仍是 WebViewClient 的公开签名，未变。
     */
    @Override
    public void install(HookContext ctx) {
        if (hooksInstalled) {
            return;
        }
        hooksInstalled = true;

        hookSetWebViewClient();
        hookServiceWorkerController();
        hookPageStarted();
        hookPageFinished();
    }

    private volatile AssetManager hostAssets;

    /**
     * 通过框架公开入口 {@code WebView#setWebViewClient} 捕获运行时实际传入的
     * {@code WebViewClient} 具体类（如 Capacitor 的混淆子类），对其 {@code shouldInterceptRequest}
     * 挂载零竞态 HTML 流注入与原生广告拦截，避免依赖混淆类名或因未调 super 漏钩。
     */
    private void hookSetWebViewClient() {
        try {
            Method m = Xp.findMethod(WebView.class, "setWebViewClient", WebViewClient.class);
            if (m == null) {
                throw new NoSuchMethodException("WebView#setWebViewClient(WebViewClient)");
            }
            Xp.hook(m, chain -> {
                Object arg = chain.getArgs().isEmpty() ? null : chain.getArg(0);
                if (arg instanceof WebViewClient) {
                    hostAssets = ((WebView) chain.getThisObject()).getContext().getAssets();
                    hookShouldIntercept(arg.getClass(), "WebViewClient", 1,
                            WebView.class, WebResourceRequest.class);
                }
                return chain.proceed();
            });
            log("hook installed: WebView#setWebViewClient");
        } catch (Throwable t) {
            log("hook FAILED: WebView#setWebViewClient : " + t);
        }
    }

    /**
     * Capacitor 会为 Service Worker 注册独立拦截器（{@code ServiceWorkerClient}）；
     * {@code ServiceWorkerController#setServiceWorkerClient} 在 SDK 中为 abstract 方法不能直接挂，
     * 因此先挂静态 {@code getInstance()} 拿到具体实现类再挂其 setter。
     */
    private void hookServiceWorkerController() {
        try {
            Method m = Xp.findMethod(ServiceWorkerController.class, "getInstance");
            if (m == null) {
                throw new NoSuchMethodException("ServiceWorkerController#getInstance()");
            }
            Xp.hook(m, chain -> {
                Object ctrl = chain.proceed();
                if (ctrl != null) {
                    hookSetServiceWorkerClient(ctrl.getClass());
                }
                return ctrl;
            });
            log("hook installed: ServiceWorkerController#getInstance");
        } catch (Throwable t) {
            log("hook FAILED: ServiceWorkerController#getInstance : " + t);
        }
    }

    private void hookSetServiceWorkerClient(Class<?> ctrlClass) {
        try {
            Method m = Xp.findMethod(ctrlClass, "setServiceWorkerClient", ServiceWorkerClient.class);
            if (m == null || Modifier.isAbstract(m.getModifiers())) {
                log("hook FAILED: " + ctrlClass.getName() + "#setServiceWorkerClient 不可用");
                return;
            }
            if (!hookedSwSetters.add(m)) {
                return;
            }
            try {
                Xp.hook(m, chain -> {
                    Object arg = chain.getArgs().isEmpty() ? null : chain.getArg(0);
                    if (arg instanceof ServiceWorkerClient) {
                        hookShouldIntercept(arg.getClass(), "ServiceWorkerClient", 0,
                                WebResourceRequest.class);
                    }
                    return chain.proceed();
                });
            } catch (Throwable t) {
                // hook 失败必须把去重占位释放，否则下次 getInstance 会因“已处理”而静默跳过
                hookedSwSetters.remove(m);
                throw t;
            }
            log("hook installed: " + ctrlClass.getName() + "#setServiceWorkerClient");
        } catch (Throwable t) {
            log("hook FAILED: " + ctrlClass.getName() + "#setServiceWorkerClient : " + t);
        }
    }

    private void hookShouldIntercept(final Class<?> clientClass, final String kind,
                                     final int reqArgIndex, Class<?>... params) {
        try {
            Method m = Xp.findMethod(clientClass, "shouldInterceptRequest", params);
            if (m == null || Modifier.isAbstract(m.getModifiers())) {
                log("hook FAILED: " + kind + "#shouldInterceptRequest on " + clientClass.getName());
                return;
            }
            if (!hookedInterceptMethods.add(m)) {
                return;
            }
            try {
                Xp.hook(m, chain -> handleInterceptRequest(chain, reqArgIndex, kind));
            } catch (Throwable t) {
                // hook 失败必须把去重占位释放，否则后续 setWebViewClient 会因“已处理”而静默跳过
                hookedInterceptMethods.remove(m);
                throw t;
            }
            log("hook installed: " + kind + "#shouldInterceptRequest on " + m.getDeclaringClass().getName());
        } catch (Throwable t) {
            log("hook FAILED: " + kind + "#shouldInterceptRequest on " + clientClass.getName() + " : " + t);
        }
    }

    private Object handleInterceptRequest(XposedInterface.Chain chain, int reqArgIndex, String where)
            throws Throwable {
        WebResourceRequest req = null;
        if (chain.getArgs().size() > reqArgIndex) {
            Object raw = chain.getArg(reqArgIndex);
            if (raw instanceof WebResourceRequest) {
                req = (WebResourceRequest) raw;
            }
        }
        if (req != null && req.getUrl() != null) {
            String url = req.getUrl().toString();
            if (!req.isForMainFrame() && JMComicHtmlPatcher.isAdApiUrl(url)) {
                WebResourceResponse blocked = buildBlockedAdResponse(req, url, where);
                if (blocked != null) {
                    return blocked;
                }
            }
        }
        Object res = chain.proceed();
        if (res instanceof WebResourceResponse && req != null && req.getUrl() != null) {
            return patchLocalResponse(req.getUrl().toString(), (WebResourceResponse) res, where);
        }
        return res;
    }

    private WebResourceResponse buildBlockedAdResponse(WebResourceRequest req, String url, String where) {
        try {
            boolean isPreflight = "OPTIONS".equalsIgnoreCase(req.getMethod());
            Map<String, String> headers = JMComicHtmlPatcher.buildCorsHeaders(
                    req.getRequestHeaders(), isPreflight);
            logOnce("native ad blocked at " + where + ": " + JMComicHtmlPatcher.redactUrl(url));
            if (isPreflight) {
                return new WebResourceResponse("text/plain", "UTF-8", 204, "No Content",
                        headers, new ByteArrayInputStream(new byte[0]));
            }
            byte[] payload = JMComicHtmlPatcher.EMPTY_ADS_JSON.getBytes("UTF-8");
            return new WebResourceResponse("application/json", "UTF-8", 200, "OK",
                    headers, new ByteArrayInputStream(payload));
        } catch (Throwable t) {
            log("native ad block FAILED at " + where + " : " + t);
            return null;
        }
    }

    private WebResourceResponse patchLocalResponse(String url, WebResourceResponse resp, String where) {
        boolean script = JMComicHtmlPatcher.isStartupScript(url, resp.getStatusCode());
        if (!script && !JMComicHtmlPatcher.isTargetHtmlCandidate(url, resp.getMimeType(), resp.getStatusCode())) {
            return resp;
        }
        // 注入以 UTF-8 解码/编码；响应声明了其它字符集时宁可跳过，也不能把整页转成乱码。
        // 此分支尚未读取流，直接返回原响应是安全的。
        String encoding = resp.getEncoding();
        if (!JMComicHtmlPatcher.isUtf8CompatibleEncoding(encoding)) {
            logOnce("html inject skipped at " + where + " (non-UTF-8 encoding: " + encoding + ")");
            return resp;
        }
        InputStream data = resp.getData();
        if (data == null) {
            return resp;
        }
        if (script) return patchMainAsset(url, resp, where);
        byte[] original;
        try {
            original = readBytes(data);
        } catch (Throwable t) {
            // 流已被部分消费，无法安全重建；只能返回原响应并出声。
            log("html inject FAILED at " + where + " (read) : " + t);
            return resp;
        }
        byte[] patched = original;
        try {
            patched = JMComicHtmlPatcher.injectScriptIntoHtml(original, PATCH_JS);
        } catch (Throwable t) {
            // 关键：原流已读完并关闭，必须用 original 重建响应，不能返回原 resp（否则白屏）。
            log("html inject FAILED at " + where + " (patch) : " + t);
        }
        if (patched != original) {
            logOnce("patched at " + where + " (" + JMComicHtmlPatcher.redactUrl(url) + ")");
        }
        return rebuildHtmlResponse(resp, patched, where);
    }

    // 独立读取 APK 内同一哈希的资源。读取或改写失败时，WebView 仍可消费原响应。
    private WebResourceResponse patchMainAsset(String url, WebResourceResponse resp, String where) {
        AssetManager assets = hostAssets;
        if (assets == null) return resp;
        WebResourceResponse replacement;
        try {
            byte[] original = readBytes(assets.open(JMComicHtmlPatcher.MAIN_ASSET));
            byte[] patched = JMComicHtmlPatcher.patchStartupScript(url, original);
            if (patched == original) {
                logOnce("startup script unchanged at " + where);
                return resp;
            }
            Map<String, String> headers = new HashMap<>();
            if (resp.getResponseHeaders() != null) headers.putAll(resp.getResponseHeaders());
            headers.keySet().removeIf("Content-Length"::equalsIgnoreCase);
            replacement = new WebResourceResponse(resp.getMimeType(),
                    resp.getEncoding(), 200, "OK", headers, new ByteArrayInputStream(patched));
        } catch (Throwable t) {
            logOnce("startup script skipped at " + where + ": " + t);
            return resp;
        }
        try {
            resp.getData().close();
        } catch (Exception ignored) {
            // 新响应已就绪。
        }
        logOnce("startup script patched at " + where);
        return replacement;
    }

    /** 用已读出的字节重建 HTML 响应；构造失败时保留原响应（此时流已空，属极端情形）。 */
    private WebResourceResponse rebuildHtmlResponse(WebResourceResponse resp, byte[] body, String where) {
        try {
            String encoding = resp.getEncoding();
            if (encoding == null || encoding.trim().isEmpty()) {
                encoding = "UTF-8";
            }
            int status = resp.getStatusCode();
            if (status == 0) {
                status = 200;
            }
            String reason = resp.getReasonPhrase();
            if (reason == null || reason.trim().isEmpty()) {
                reason = "OK";
            }
            return new WebResourceResponse(resp.getMimeType(), encoding, status, reason,
                    resp.getResponseHeaders(), new ByteArrayInputStream(body));
        } catch (Throwable t) {
            log("html rebuild FAILED at " + where + " : " + t);
            return resp;
        }
    }

    private void hookPageStarted() {
        try {
            Method m = Xp.findMethod(WebViewClient.class, "onPageStarted",
                    WebView.class, String.class, Bitmap.class);
            if (m == null) {
                throw new NoSuchMethodException("WebViewClient#onPageStarted(WebView,String,Bitmap)");
            }
            Xp.hook(m, chain -> {
                Object result = chain.proceed();
                inject(asWebView(chain), "onPageStarted");
                return result;
            });
            log("hook installed: WebViewClient#onPageStarted");
        } catch (Throwable t) {
            // 装不上必须出声：这一条静默就等于整个 target 什么都没做。
            log("hook FAILED: WebViewClient#onPageStarted : " + t);
        }
    }

    private void hookPageFinished() {
        try {
            Method m = Xp.findMethod(WebViewClient.class, "onPageFinished",
                    WebView.class, String.class);
            if (m == null) {
                throw new NoSuchMethodException("WebViewClient#onPageFinished(WebView,String)");
            }
            Xp.hook(m, chain -> {
                Object result = chain.proceed();
                WebView wv = asWebView(chain);
                inject(wv, "onPageFinished");
                diagnose(wv);
                scheduleSampling(wv);
                autoCheckIn(wv);
                return result;
            });
            log("hook installed: WebViewClient#onPageFinished");
        } catch (Throwable t) {
            log("hook FAILED: WebViewClient#onPageFinished : " + t);
        }
    }

    private static WebView asWebView(io.github.libxposed.api.XposedInterface.Chain chain) {
        if (chain.getArgs().isEmpty()) {
            return null;
        }
        Object a0 = chain.getArg(0);
        return (a0 instanceof WebView) ? (WebView) a0 : null;
    }

    /**
     * 把补丁脚本送进页面。
     *
     * onPageStarted / onPageFinished 都在主线程回调，evaluateJavascript 要求主线程，所以直接调用。
     */
    private void inject(WebView wv, String where) {
        if (wv == null) {
            logOnce("inject skipped at " + where + ": 第 0 个参数不是 WebView");
            return;
        }
        try {
            wv.evaluateJavascript(PATCH_JS, null);
            logOnce("js injected at " + where);
        } catch (Throwable t) {
            log("js inject FAILED at " + where + " : " + t);
        }
    }

    /**
     * 回读页面事实并写进模块日志。
     *
     * 页面加载次数很少（本机实测一次启动 1–3 次），每次打一行不会刷屏；
     * 同一份结论只打一次（logOnce），避免重复状态把日志顶掉。
     */
    private void diagnose(final WebView wv) {
        if (wv == null) {
            return;
        }
        try {
            wv.evaluateJavascript(DIAG_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    logOnce("diag: " + value);
                    // 顺便用同一个回读结果判断「同意18岁」位是否已置位（不额外开通道）
                    JSONObject d = parseJsResult(value, "diag");
                    if (d != null && d.optBoolean("covers")) {
                        onCoversDone(wv, "diag 报 state 已置位");
                    }
                    // 重试时机以「登录真的回来了」为准，而不是「封面走完」为准：
                    // 实测 App 启动存在 clearAuth → 明文自动重登 的窗口（3~55s 不等），
                    // 封面走完时很可能还落在窗口里，那一刻重试会白废掉唯一一次机会 → 当次漏签。
                    if (d != null && d.optBoolean("jwt")) {
                        retryIfPending(wv, "diag 报 jwt=true（登录已回来）");
                    }
                }
            });
        } catch (Throwable t) {
            log("diag FAILED: " + t);
        }
    }

    /**
     * 有界采样。
     *
     * 为什么需要：JMComic3 是 SPA，react-router 站内跳转**不触发** onPageFinished，
     * 所以只看 onPageFinished 就永远看不到站内任何一页（详情页 / 阅读页 / 「我的」）的真实状态。
     * 这里在每次整页加载后开一条有界的采样链：每 3s 回读一次，最多 100 次
     * （约 5 分钟：每 3s × 100 次）后自行停下；因为 diagnose 内部用 logOnce，同一份结论只会落一行，
     * 所以不会刷屏（探针不得刷爆日志）。
     */
    private void scheduleSampling(final WebView wv) {
        if (wv == null) {
            return;
        }
        samplesLeft = SAMPLE_MAX;
        if (samplingChain) {
            return;
        }
        samplingChain = true;
        try {
            wv.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (samplesLeft > 0) {
                            samplesLeft--;
                            diagnose(wv);
                            wv.postDelayed(this, SAMPLE_INTERVAL_MS);
                        } else {
                            samplingChain = false;
                            // 兜底：采样链跑完还没等到同意位（用户一直停在封面 / 没点同意），
                            // 就把排队的弹窗按边界弹一次 —— 宁可弹得晚，也不能静默丢掉。
                            onCoversDone(wv, "采样链结束兜底");
                            retryIfPending(wv, "采样链结束兜底");
                        }
                    } catch (Throwable t) {
                        samplingChain = false;
                        log("sampling stopped: " + t);
                    }
                }
            }, SAMPLE_INTERVAL_MS);
        } catch (Throwable t) {
            samplingChain = false;
            log("scheduleSampling FAILED: " + t);
        }
    }

    // =======================================================================
    // 自动每日签到
    // =======================================================================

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
    private void autoCheckIn(final WebView wv) {
        if (!AUTO_CHECK_IN) {
            logOnce("checkin: 已由 AUTO_CHECK_IN=false 关闭");
            return;
        }
        if (wv == null || !checkInStarted.compareAndSet(false, true)) {
            return;
        }
        harvestAndRun(wv, false);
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
                        log("checkin: 会话读取异常 -> " + sess.optString("err"));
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

    /** 真正干活的线程：网络 + 解密走后台线程（主线程做网络会直接崩）。 */
    private void runCheckIn(final JSONObject sess, final WebView wv, final boolean isRetry) {
        Thread th = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    checkInBody(sess, wv, isRetry);
                } catch (Throwable t) {
                    // 任何异常都要出声（一个异常带走一串 / 静默失效）
                    log("checkin: 异常中止 -> " + t);
                }
            }
        }, "FriendlySchool-CheckIn");
        th.setDaemon(true);
        th.start();
    }

    private void checkInBody(JSONObject sess, WebView wv, boolean isRetry) {
        String apiUrl = sess.optString("apiUrl");
        String jwt = sess.optString("jwt");
        String uid = sess.optString("uid");
        if (apiUrl.length() == 0) {
            log("checkin: 跳过 —— localStorage 里还没有 apiUrl（App 还没测出线路）"
                    + (isRetry ? "；重试后仍然没有" : "；等封面走完再试一次"));
            if (!isRetry) {
                retryAfterCovers = true;
            }
            return;
        }
        if (jwt.length() == 0 || uid.length() == 0) {
            log("checkin: 跳过 —— 未登录（无 jwttoken/uid）"
                    + (isRetry ? "；重试后仍未登录，本次作吧" : "；等封面走完再试一次"));
            if (!isRetry) {
                retryAfterCovers = true;
            }
            return;
        }
        if (isRetry) {
            log("checkin: 重试时已登录，继续签到");
        }

        String today = new SimpleDateFormat("dd", Locale.US).format(new Date());

        // 1) 读签到日历
        JSONObject r1 = api(sess, "daily?user_id=" + uid, null);
        JSONObject d1 = asObject(r1 == null ? null : r1.opt("data"));
        if (r1 == null || r1.optInt("code") != 200 || d1 == null) {
            log("checkin: 读取签到日历失败 -> " + brief(r1));
            return;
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
            return;
        } else {
            JSONObject r2 = api(sess, "daily_chk", "user_id=" + uid + "&daily_id=" + dailyId);
            JSONObject d2 = asObject(r2 == null ? null : r2.opt("data"));
            String msg = d2 == null ? "" : d2.optString("msg", "");
            boolean dup = msg.contains("已經簽到") || msg.contains("已经签到");
            boolean ok = r2 != null && r2.optInt("code") == 200 && !dup;
            log("checkin: 签到回包 code=" + (r2 == null ? "?" : r2.optInt("code"))
                    + " dup=" + dup + " msg=" + msg);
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
        //    只在首读为 false 时才进入重试 —— 成功路径零额外开销。
        JSONObject r3 = null;
        JSONObject d3 = null;
        boolean verified = false;
        for (int attempt = 0; attempt <= VERIFY_RETRIES; attempt++) {
            if (attempt > 0) {
                log("checkin: verify retry " + attempt + "/" + VERIFY_RETRIES
                        + "（服务端可能还没传播，稍后再读）");
                try {
                    Thread.sleep(VERIFY_GAP_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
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
            if (justSigned) {
                // 弹窗文案：服务端返回的原文（如 `Jcoin:10 EXP:10`）本身看不出是什么，加前缀
                toast(wv, "签到成功：" + (signedMsg == null || signedMsg.length() == 0 ? "已完成" : signedMsg));
                if (allSigned(d3.optJSONArray("record"))) {
                    claimFullMonth(sess, wv);
                }
            }
        } else {
            log("checkin: VERIFY_FAIL —— 重试 " + VERIFY_RETRIES + " 次后服务端仍未记录今天签到！回读=" + brief(r3));
            // 失败弹窗一天只弹一次：靠模块自己的 localStorage 键记着（App 不读它）
            if (today.equals(sess.optString("failDay"))) {
                log("checkin: 失败弹窗今天（" + today + "）已弹过，不再重复");
            } else {
                toast(wv, "自动签到失败：服务端未记录（详见模块日志）");
                markFailDay(wv, today);
            }
        }
    }

    /** 全月签满时的"全签奖励"领取，条件与 App 里那个按钮一致（record 里每一天都 signed=true）。 */
    private void claimFullMonth(JSONObject sess, WebView wv) {
        String month = new SimpleDateFormat("M", Locale.US).format(new Date());
        JSONObject r = api(sess, "daily_list/filter", "data=" + month);
        JSONObject d = asObject(r == null ? null : r.opt("data"));
        String msg = d == null ? "" : d.optString("msg", "");
        log("checkin: 全签奖励 code=" + (r == null ? "?" : r.optInt("code"))
                + " status=" + (d == null ? "?" : d.optString("status"))
                + " msg=" + msg);
        // 只有服务端明确说 ok 才弹，避免把失败态误当成领奖成功
        if (d != null && "ok".equals(d.optString("status"))) {
            toast(wv, "全签奖励：" + (msg.length() == 0 ? "已领取" : msg));
        }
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
            log("checkin: toast(已关) -> " + text);
            return;
        }
        pendingToast.set(text);
        log("checkin: toast 排队 -> " + text);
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
            log("checkin: toast -> " + text);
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
        String today = new SimpleDateFormat("dd", Locale.US).format(new Date());
        if (!today.equals(day)) {
            log("checkin: 发现上次未弹出的提醒（day=" + day + "），非今天（" + today + "），丢弃");
            clearPendingToast(wv);
            return;
        }
        if (pendingToast.get() == null) {
            pendingToast.set(text);
            log("checkin: 恢复上次未弹出的提醒 -> " + text);
            flushToast(wv, coversDoneSeen);
        }
    }

    /** 把排队内容持久化到 {@link #LS_TOAST}（App 不读它）。失败只落日志，不影响签到。 */
    private void writePendingToast(final WebView wv, final String text) {
        if (wv == null) {
            return;
        }
        final String day = new SimpleDateFormat("dd", Locale.US).format(new Date());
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
    private void onCoversDone(final WebView wv, String why) {
        if (!coversDoneSeen) {
            coversDoneSeen = true;
            log("checkin: 封面已走完（" + why + "）");
        }
        flushToast(wv, true);
        // 重试**不在这里**做：以 diag 回读报 `jwt=true` 为准触发（见 diagnose），
        // 采样链跑完时再兜底一次（见 scheduleSampling）。
    }

    /**
     * 早做那次因「未登录 / 还没测出线路」而跳过时，重试一次取会话（**仅一次**，不是轮询）。
     *
     * 调用点两处，优先级从高到低：
     *   1. diag 回读报 `jwt:true` —— 登录真的回来了，立刻做；
     *   2. 采样链跑完（约 5 分钟）—— 兜底，宁可晚也不能静默不试。
     */
    private void retryIfPending(final WebView wv, String why) {
        if (!retryAfterCovers) {
            return;
        }
        retryAfterCovers = false;
        log("checkin: 按计划重试一次取会话（" + why + "）");
        harvestAndRun(wv, true);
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
            c.setRequestProperty("Tokenparam", ts + "," + APP_VERSION);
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
                OutputStream os = c.getOutputStream();
                os.write(form.getBytes("UTF-8"));
                os.flush();
                os.close();
            }

            int code = c.getResponseCode();
            // 400/401 的业务错误也带 JSON 回包，必须读正文，不能吞
            InputStream is = (code >= 400) ? c.getErrorStream() : c.getInputStream();
            String text = is == null ? "" : readAll(is);
            JSONObject o = new JSONObject(text);
            o.put("_http", code);

            Object data = o.opt("data");
            if (data instanceof String) {
                String dec = aesDecrypt((String) data, key);
                if (dec == null) {
                    o.put("_decrypt", false);
                    log("checkin: 回包解密失败（密钥/口径变了？）path=" + pathAndQuery);
                } else {
                    o.put("_decrypt", true);
                    JSONObject inner = null;
                    try {
                        inner = new JSONObject(dec);
                    } catch (Throwable ignored) {
                    }
                    o.put("data", inner != null ? inner : dec);
                }
            }
            return o;
        } catch (Throwable t) {
            log("checkin: 请求失败 path=" + pathAndQuery + " -> " + t);
            return null;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** AES-256-ECB/PKCS5(base64)。密钥 = md5 串的 32 个 UTF-8 字节（CryptoJS 传 WordArray 时不做 KDF）。 */
    private static String aesDecrypt(String b64, String keyHex) {
        try {
            Cipher cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyHex.getBytes("UTF-8"), "AES"));
            byte[] out = cipher.doFinal(Base64.decode(b64, Base64.DEFAULT));
            return new String(out, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    private static String md5Hex(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder(32);
        for (byte b : d) {
            sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        }
        return sb.toString();
    }

    private static byte[] readBytes(InputStream is) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = is.read(buf)) != -1) {
                if (n > 0) {
                    bos.write(buf, 0, n);
                }
            }
        } finally {
            try {
                is.close();
            } catch (Throwable ignored) {
            }
        }
        return bos.toByteArray();
    }

    private static String readAll(InputStream is) throws Exception {
        return new String(readBytes(is), "UTF-8");
    }

    // ------------------------------------------------------------ 小工具

    /** evaluateJavascript 的回调值是"被 JS 字符串字面量包住"的结果，先解一层再当 JSON 用。 */
    private JSONObject parseJsResult(String value, String label) {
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
        } catch (Throwable ignored) {
        }
        try {
            return new JSONObject(json);
        } catch (Throwable t) {
            log(label + ": 结果不是 JSON -> " + value);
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
                + " decrypt=" + o.opt("_decrypt") + " data=" + String.valueOf(o.opt("data")).substring(0, Math.min(120, String.valueOf(o.opt("data")).length()));
    }

    private static final String UA =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/120.0.0.0 Mobile Safari/537.36";
}
