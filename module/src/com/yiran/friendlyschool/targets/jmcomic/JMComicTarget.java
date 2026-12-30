package com.yiran.friendlyschool.targets.jmcomic;

import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerController;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTargetBase;
import com.yiran.friendlyschool.core.Xp;
import io.github.libxposed.api.XposedInterface;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.Map;

/** WebView 文档注入、广告请求过滤和页面生命周期接线。 */
public final class JMComicTarget extends SchoolTargetBase {
    /** 在模块内再做一次包名收口；真正的门是 LSPosed 的 scope。 */
    private static final String TARGET_PKG = "com.a7m3p9xv.t6qk2z8.app";

    static final String NAME = "JMComic3";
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
    private final JMComicCheckIn checkIn = new JMComicCheckIn();
    private final JMComicDiagnostics diagnostics = new JMComicDiagnostics(checkIn);

    public JMComicTarget() {
        super(NAME, TARGET_PKG);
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
        installFeature("WebView", this::hookSetWebViewClient);
        installFeature("ServiceWorker", this::hookServiceWorkerController);
        installFeature("页面开始", this::hookPageStarted);
        installFeature("页面结束", this::hookPageFinished);
        logOnce("安装摘要 " + status());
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
            hook(m, chain -> {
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
            failed("hook FAILED: WebView#setWebViewClient : " + t);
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
            hook(m, chain -> {
                Object ctrl = chain.proceed();
                if (ctrl != null) {
                    hookSetServiceWorkerClient(ctrl.getClass());
                }
                return ctrl;
            });
            log("hook installed: ServiceWorkerController#getInstance");
        } catch (Throwable t) {
            failed("hook FAILED: ServiceWorkerController#getInstance : " + t);
        }
    }

    private void hookSetServiceWorkerClient(Class<?> ctrlClass) {
        try {
            Method m = Xp.findMethod(ctrlClass, "setServiceWorkerClient", ServiceWorkerClient.class);
            if (m == null || Modifier.isAbstract(m.getModifiers())) {
                failed("hook FAILED: " + ctrlClass.getName() + "#setServiceWorkerClient 不可用");
                return;
            }
            hook(m, chain -> {
                Object arg = chain.getArgs().isEmpty() ? null : chain.getArg(0);
                if (arg instanceof ServiceWorkerClient) {
                    hookShouldIntercept(arg.getClass(), "ServiceWorkerClient", 0,
                            WebResourceRequest.class);
                }
                return chain.proceed();
            });
            logOnce("hook installed: " + ctrlClass.getName() + "#setServiceWorkerClient");
        } catch (Throwable t) {
            failed("hook FAILED: " + ctrlClass.getName() + "#setServiceWorkerClient : " + t);
        }
    }

    private void hookShouldIntercept(final Class<?> clientClass, final String kind,
                                     final int reqArgIndex, Class<?>... params) {
        try {
            Method m = Xp.findMethod(clientClass, "shouldInterceptRequest", params);
            if (m == null || Modifier.isAbstract(m.getModifiers())) {
                failed("hook FAILED: " + kind + "#shouldInterceptRequest on " + clientClass.getName());
                return;
            }
            hook(m, chain -> handleInterceptRequest(chain, reqArgIndex, kind));
            logOnce("hook installed: " + kind + "#shouldInterceptRequest on " + m.getDeclaringClass().getName());
        } catch (Throwable t) {
            failed("hook FAILED: " + kind + "#shouldInterceptRequest on " + clientClass.getName() + " : " + t);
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
            failed("native ad block FAILED at " + where + " : " + t);
            return null;
        }
    }

    private WebResourceResponse patchLocalResponse(String url, WebResourceResponse resp, String where) {
        String script = JMComicStartupPatcher.startupAsset(url, resp.getStatusCode());
        if (script == null && !JMComicHtmlPatcher.isTargetHtmlCandidate(url, resp.getMimeType(), resp.getStatusCode())) {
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
        if (script != null) return patchMainAsset(script, resp, where);
        byte[] original;
        try {
            original = readBytes(data);
        } catch (Throwable t) {
            // 流已被部分消费，无法安全重建；只能返回原响应并出声。
            failed("html inject FAILED at " + where + " (read) : " + t);
            return resp;
        }
        byte[] patched = original;
        try {
            patched = JMComicHtmlPatcher.injectScriptIntoHtml(original, PATCH_JS);
        } catch (Throwable t) {
            // 关键：原流已读完并关闭，必须用 original 重建响应，不能返回原 resp（否则白屏）。
            failed("html inject FAILED at " + where + " (patch) : " + t);
        }
        if (patched != original) {
            logOnce("patched at " + where + " (" + JMComicHtmlPatcher.redactUrl(url) + ")");
        }
        return rebuildHtmlResponse(resp, patched, where);
    }

    // 独立读取 APK 内同一哈希的资源。读取或改写失败时，WebView 仍可消费原响应。
    private WebResourceResponse patchMainAsset(String assetPath, WebResourceResponse resp, String where) {
        AssetManager assets = hostAssets;
        if (assets == null) return resp;
        WebResourceResponse replacement;
        try {
            byte[] original = readBytes(assets.open(assetPath));
            byte[] patched = JMComicStartupPatcher.patchStartupScript(original);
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
            failed("html rebuild FAILED at " + where + " : " + t);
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
            hook(m, chain -> {
                Object result = chain.proceed();
                inject(asWebView(chain), "onPageStarted");
                return result;
            });
            log("hook installed: WebViewClient#onPageStarted");
        } catch (Throwable t) {
            // 装不上必须出声：这一条静默就等于整个 target 什么都没做。
            failed("hook FAILED: WebViewClient#onPageStarted : " + t);
        }
    }

    private void hookPageFinished() {
        try {
            Method m = Xp.findMethod(WebViewClient.class, "onPageFinished",
                    WebView.class, String.class);
            if (m == null) {
                throw new NoSuchMethodException("WebViewClient#onPageFinished(WebView,String)");
            }
            hook(m, chain -> {
                Object result = chain.proceed();
                WebView wv = asWebView(chain);
                inject(wv, "onPageFinished");
                diagnostics.diagnose(wv);
                diagnostics.scheduleSampling(wv);
                checkIn.autoCheckIn(wv);
                return result;
            });
            log("hook installed: WebViewClient#onPageFinished");
        } catch (Throwable t) {
            failed("hook FAILED: WebViewClient#onPageFinished : " + t);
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
            failed("js inject FAILED at " + where + " : " + t);
        }
    }
    static byte[] readBytes(InputStream is) throws Exception {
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
}
