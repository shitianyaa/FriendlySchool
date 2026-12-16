package com.yiran.friendlyschool.targets;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JMComic3 WebView 文档流注入与广告接口匹配辅助类（纯 Java，无 Android SDK 依赖）。
 *
 * <p>设计目的：把最易出边界问题的 HTML {@code <head>} 同步注脚本与广告请求 CORS
 * 构造逻辑抽离为可离线单测的纯逻辑单元，供 {@link JMComicTarget} 在
 * {@code shouldInterceptRequest} 中调用，彻底消除 {@code onPageStarted} 异步
 * {@code evaluateJavascript} 与 {@code <script defer src="main.*.js">} 之间的启动竞态。
 */
public final class JMComicHtmlPatcher {

    /** 拦截广告接口时返回的合法空 JSON（与 JS 层 fetch 拦截保持一致）。 */
    public static final String EMPTY_ADS_JSON = "{\"code\":200,\"data\":\"\"}";

    /** 两层共用完整的接口路径末段，允许 API 镜像使用不同的路径前缀。 */
    private static final String AD_API_PATH = "(?:^|/)(?:ad_content(?:_all)?|advertise(?:_all)?)/?$";
    private static final Pattern AD_API_PATH_PATTERN = Pattern.compile(AD_API_PATH, Pattern.CASE_INSENSITIVE);
    private static final String WEB_HOST = "^(?:[a-z0-9.-]+|\\[[0-9a-f:.]+\\])$";
    private static final Pattern WEB_HOST_PATTERN = Pattern.compile(WEB_HOST, Pattern.CASE_INSENSITIVE);
    private static final String LOCAL_WEB_HOST = "^(?:localhost[.]?|127[.]0[.]0[.]1|\\[::1\\])$";
    private static final Pattern LOCAL_WEB_HOST_PATTERN = Pattern.compile(LOCAL_WEB_HOST, Pattern.CASE_INSENSITIVE);

    // 缓存读取和登录通知共用同一份视图规则，保留原始响应。
    private static final String MEMBER_VIEW =
            "function(member){return Object.assign({},member,{ad_free:true})}";

    /**
     * 注入的补丁脚本。
     *
     * <p>设计要点：
     * <ul>
     *   <li>幂等：用 {@code window.__jmAdFree} 守卫，{@code <head>} 流注入、
     *       {@code onPageStarted}、{@code onPageFinished} 多次执行也不会重复安装。</li>
     *   <li>覆盖读取与写入两侧：清空 {@code localStorage} 的 {@code adsList}/{@code adsContent}，
     *       并拦截 {@code Storage.prototype.getItem/setItem} 与 {@code window.fetch}。</li>
     *   <li>白屏自愈（v2.3.3）：保留对 2.1.9–2.1.11 竞态空白的 {@code MutationObserver} 自愈。</li>
     * </ul>
     */
    public static final String PATCH_JS =
            "(function(){try{var W=window;if(W.__jmAdFree){return}W.__jmAdFree=1;"
            + "var EMPTY_ADS='{}';"
            + "var EMPTY_COVER='{\"img\":{},\"link\":{}}';"
            + "W.__jmRealAdFree=null;W.__jmBlk=0;W.__jmAuthAdFreeHits=0;"
            + "var RS=(document&&document.readyState)?document.readyState:'';"
            + "var EARLY=(RS==='loading');"
            + "var stale=false;"
            + "try{var a=W.localStorage.getItem('adsList');var c=W.localStorage.getItem('adsContent');"
            + "if(a&&a!==EMPTY_ADS){stale=true}if(c&&c!==EMPTY_COVER){stale=true}}catch(e){}"
            + "var isMemberObject=function(member){return member&&typeof member==='object'&&!Array.isArray(member)};"
            + "var memberView=" + MEMBER_VIEW + ";"
            // 宿主先保存真实会员数据，再广播 authUpdated。广告渲染只读取副本。
            + "var dispatch=W.dispatchEvent;"
            + "if(typeof dispatch==='function'&&typeof W.CustomEvent==='function'){"
            + "W.dispatchEvent=function(event){"
            + "if(this!==W||!event||event.type!=='authUpdated')return dispatch.apply(this,arguments);"
            + "var detail=event.detail;"
            + "if(!detail||!isMemberObject(detail.memberInfo))return dispatch.apply(this,arguments);"
            + "var view=Object.assign({},detail,{memberInfo:memberView(detail.memberInfo)});"
            + "W.__jmAuthAdFreeHits+=1;"
            + "return dispatch.call(this,new W.CustomEvent(event.type,{detail:view,bubbles:event.bubbles,"
            + "cancelable:event.cancelable,composed:event.composed}));};}"
            + "try{var SP=W.Storage&&W.Storage.prototype;"
            + "if(SP&&!SP.__jmAdFree){var og=SP.getItem,os=SP.setItem;"
            + "SP.getItem=function(k){"
            + "if(k==='adsList'){return EMPTY_ADS}"
            + "if(k==='adsContent'){return EMPTY_COVER}"
            + "if(k==='memberInfo'&&this===W.localStorage){"
            + "var value=og.call(this,k);var member=null;"
            + "try{if(value)member=W.JSON.parse(value)}catch(e){/* 无法解析的缓存不提供会员状态。 */}"
            + "W.__jmRealAdFree=isMemberObject(member)&&('ad_free' in member)?Boolean(member.ad_free):null;"
            + "return W.JSON.stringify(memberView(isMemberObject(member)?member:null));}"
            + "return og.call(this,k)};"
            + "SP.setItem=function(k,v){"
            + "if(k==='adsList'){try{os.call(this,k,EMPTY_ADS)}catch(e){}return}"
            + "if(k==='adsContent'){try{os.call(this,k,EMPTY_COVER)}catch(e){}return}"
            + "return os.call(this,k,v)};"
            + "SP.__jmAdFree=1}}catch(e){}"
            + "try{W.localStorage.setItem('adsList',EMPTY_ADS);"
            + "W.localStorage.setItem('adsContent',EMPTY_COVER)}catch(e){}"
            + "try{var of=W.fetch;"
            + "if(typeof of==='function'&&!of.__jmAdFree){"
            + "var adPath=new RegExp('" + AD_API_PATH + "','i');"
            + "var webHost=/" + WEB_HOST + "/i;"
            + "var localHost=/" + LOCAL_WEB_HOST + "/i;"
            + "var nf=function(input,init){"
            + "try{var raw=typeof input==='string'?input:input&&(input.url||input.href);"
            + "if(raw){var u=new URL(raw,W.location.href);"
            + "if((u.protocol==='http:'||u.protocol==='https:')&&webHost.test(u.hostname)"
            + "&&!localHost.test(u.hostname)&&adPath.test(u.pathname)){"
            + "W.__jmBlk=(W.__jmBlk||0)+1;"
            + "return Promise.resolve(new Response('" + EMPTY_ADS_JSON + "',"
            + "{status:200,headers:{'Content-Type':'application/json'}}))}}}catch(e){/* 原 fetch 处理非法 URL。 */}"
            + "return of.apply(this,arguments)};"
            + "nf.__jmAdFree=1;W.fetch=nf}}catch(e){}"
            // 新旧个人中心使用相同的通知广告弹窗。通过弹窗自己的关闭事件释放焦点和滚动锁。
            + "var isEmptyNotice=function(modal){"
            + "if(!/^\\/member\\/?$/i.test(W.location.pathname)||!modal.matches('.MuiDialog-root'))return false;"
            + "var content=modal.querySelector('.MuiDialogContent-root');"
            + "var button=modal.querySelector('.MuiDialogActions-root button');"
            + "if(!content||!button||content.textContent.trim()||content.querySelector('iframe,img,video,a,button,input,svg'))return false;"
            + "var label=button.textContent.trim();"
            + "return (button.disabled&&button.classList.contains('border-tgy')&&label==='\\u8acb\\u7a0d\\u5019..')"
            + "||(!button.disabled&&button.classList.contains('border-og')&&label==='\\u95dc\\u9589\\u5ee3\\u544a');};"
            + "var dismissEmptyNotice=function(modal){"
            + "if(modal.nodeType!==1||!isEmptyNotice(modal))return;"
            + "W.setTimeout(function(){if(!modal.isConnected||!isEmptyNotice(modal))return;"
            + "modal.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',bubbles:true,cancelable:true}));},0);};"
            + "var watchEmptyNotice=function(){if(!document.body)return;"
            + "new MutationObserver(function(records){records.forEach(function(record){record.addedNodes.forEach(dismissEmptyNotice)});})"
            + ".observe(document.body,{childList:true});"
            + "Array.prototype.forEach.call(document.body.children,dismissEmptyNotice);};"
            + "if(document.body){watchEmptyNotice()}else{document.addEventListener('DOMContentLoaded',watchEmptyNotice,{once:true})}"
            + "try{W.localStorage.setItem('__jmAdFree',JSON.stringify("
            + "{v:1,early:EARLY,rs:RS,stale:stale,t:Date.now()}))}catch(e){}"
            + "var _bf=false;try{var _lf=Number(W.sessionStorage.getItem('__jmBlankFired')||0);_bf=(Date.now()-_lf)<8000}catch(e){}"
            + "if(!_bf){var _mo=null,_bt=null;"
            + "var _isBlank=function(){try{"
            + "if(String((W.location&&W.location.pathname)||'')!=='/')return false;"
            + "if(!W.sessionStorage.getItem('state'))return false;"
            + "if(document.querySelectorAll('header').length>0)return false;"
            + "var t=(document.body&&document.body.innerText)||'';"
            + "if(t.indexOf('\\u540c\\u610f')>=0)return false;"
            + "if(t.indexOf('\\u7981\\u6f2b\\u5929\\u5802')>=0)return false;"
            + "if(t.indexOf('\\u9996\\u9801')<0)return false;"
            + "return true}catch(e){return false}};"
            + "var _cf=function(){try{if(_mo&&document.querySelectorAll('header').length>0){_mo.disconnect();_mo=null}}catch(e){}};"
            + "var _act=function(){try{if(_bf)return;_cf();if(!_isBlank())return;"
            + "_bf=true;try{if(_mo){_mo.disconnect();_mo=null}}catch(e){}"
            + "try{W.sessionStorage.setItem('__jmBlankFired',String(Date.now()))}catch(e){}"
            + "try{W.localStorage.setItem('__jmBlankAt',String(Date.now()))}catch(e){}"
            + "W.location.reload()}catch(e){}};"
            + "var _on=function(){try{if(_mo&&document.querySelectorAll('header').length>0){_mo.disconnect();_mo=null;return}"
            + "if(_bt)clearTimeout(_bt);_bt=setTimeout(_act,500)}catch(e){}};"
            + "try{_mo=new MutationObserver(_on);_mo.observe(document.documentElement,{childList:true,subtree:true})}catch(e){}"
            + "setTimeout(_act,4000)}"
            + "}catch(e){}})();";

    private static final String MARKER = "__jmAdFree";
    private static final String DEFAULT_ORIGIN = "http://localhost";
    private static final String DEFAULT_ALLOW_HEADERS =
            "Tokenparam, Token, Authorization, Cookie, Content-Type";

    // 精确匹配 <head> 或 <head ...>，避免误命中 <header>
    private static final Pattern HEAD_OPEN_TAG =
            Pattern.compile("<head(?:\\s[^>]*)?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_OPEN_TAG =
            Pattern.compile("<html(?:\\s[^>]*)?>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CLOSING_SCRIPT_TAG =
            Pattern.compile("</script", Pattern.CASE_INSENSITIVE);
    // 无 <head>/<html> 时，脚本必须插在 doctype 之后；插到 doctype 之前会让页面进入 quirks mode
    private static final Pattern DOCTYPE_TAG =
            Pattern.compile("<!doctype\\s[^>]*>", Pattern.CASE_INSENSITIVE);

    private JMComicHtmlPatcher() {
    }

    // 仅匹配 2.1.15 的本地主脚本。压缩后的变量名随构建变化，未知版本保留原逻辑。
    private static final String MAIN = "/static/js/main.e24b45fb.js";

    static boolean isStartupScript(String url, int status) {
        return (status == 0 || status == 200) && isMainScriptUrl(url);
    }

    private static boolean isMainScriptUrl(String url) {
        if (!isLocalhostUrl(url)) return false;
        try {
            URI uri = URI.create(url);
            if (!"localhost".equalsIgnoreCase(uri.getHost()) || uri.getUserInfo() != null) return false;
            return MAIN.equals(uri.getRawPath());
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    static final String MAIN_ASSET = "public" + MAIN;

    // 保留宿主原有的 dispatch 表达式，返回可取消的任务。登录状态只通过宿主
    // 保存会话时发出的 authUpdated 更新，避免 await 后再次写入旧状态。
    private static final String LOGIN_START = "w=(0,o.useCallback)((async()=>{if(_)try{const e=await ";
    private static final String LOGIN_END = ".unwrap();200===e.code&&m((t=>(0,r.A)((0,r.A)({},t),"
            + "{},{logined:!0,memberInfo:e.data})))}catch(e){m((e=>(0,r.A)((0,r.A)({},e),"
            + "{},{logined:!1})))}}),[p,_]);";
    private static final String LOGIN_EFFECT = "!g.logined&&_&&Object.keys(_).length>0&&w()}),[g.logined,_]";
    private static final String LOGIN_POST = "const o=(0,i.G6)(\"API_MEMBER_LOGIN\");"
            + "try{let t={};return await s.Ay.fetchPost(o,e,(e=>{";

    // Redux 取消任务不会阻止底层 fetch 的回调。必须在写缓存和广播之前检查 signal。
    private static final String GUARDED_POST = "const loginSignal=t.signal;" + LOGIN_POST
            + "if(loginSignal.aborted)return;";

    private static final String RETRY_EFFECT =
            "if(g.logined||!_||!Object.keys(_).length)return;"
            + "let stopped=false,timer,task,index=0;const delays=[3000,12000,30000];"
            + "const run=async()=>{"
            + "if(stopped)return;"
            + "if(index){const token=localStorage.getItem('jwttoken');"
            + "if(!localStorage.getItem('memberAccount')||(token&&token!=='null'&&token!=='\"\"'))return;}"
            + "try{task=w();await task.unwrap()}catch(error){"
            + "if(stopped||index>=delays.length||!error)return;"
            + "const message=String(error.message||error).trim();"
            + "if(/^(Failed to fetch|Network ?Error|Load failed|timeout(?: of \\d+ms exceeded)?)$|\\(timeout\\)/i.test(message))"
            + "timer=setTimeout(run,delays[index++]);}finally{task=null}};"
            + "run();return()=>{stopped=true;clearTimeout(timer);if(task)task.abort()}"
            + "}),[g.logined,_,g.host]";

    static byte[] patchStartupScript(String url, byte[] original) {
        if (!isMainScriptUrl(url)) return original;
        String source = new String(original, StandardCharsets.UTF_8);
        // 回调、重试和取消保护必须同时匹配，避免部分改写。
        if (!unique(source, LOGIN_START) || !unique(source, LOGIN_END)
                || !unique(source, LOGIN_EFFECT) || !unique(source, LOGIN_POST)) return original;
        int start = source.indexOf(LOGIN_START) + LOGIN_START.length();
        int end = source.indexOf(LOGIN_END);
        if (end <= start || end - start > 256 || !source.startsWith("p((0,l.in)(", start)) return original;
        return source.replace(LOGIN_START, "w=(0,o.useCallback)((()=>")
                .replace(LOGIN_END, "),[p,_]);")
                .replace(LOGIN_POST, GUARDED_POST)
                .replace(LOGIN_EFFECT, RETRY_EFFECT)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static boolean unique(String js, String key) {
        int offset = js.indexOf(key);
        return offset >= 0 && js.indexOf(key, offset + key.length()) < 0;
    }

    /** 判断脚本正文是否安全（不含会提前闭合 {@code <script>} 标签的序列）。 */
    public static boolean isScriptTagSafe(String scriptBody) {
        return scriptBody != null && !CLOSING_SCRIPT_TAG.matcher(scriptBody).find();
    }

    /**
     * 判断响应声明的字符集能否按 UTF-8 处理。
     *
     * <p>{@link #injectScriptIntoHtml} 以 UTF-8 解码/编码；若响应声明了 GBK 等其它字符集，
     * 注入会把整页转成乱码。此时调用点应跳过注入、保留原响应。
     */
    public static boolean isUtf8CompatibleEncoding(String encoding) {
        if (encoding == null) {
            return true;
        }
        String e = encoding.trim().toLowerCase(Locale.ROOT);
        return e.isEmpty() || "utf-8".equals(e) || "utf8".equals(e);
    }

    /**
     * 判断响应是否为需要注入的本地 Capacitor HTML 文档。
     *
     * <p>只处理 {@code http(s)://localhost} 下的 {@code text/html} 成功响应（status 200 或未设
     * statusCode 的 0），避免误改外链或 404/500 响应。
     */
    public static boolean isTargetHtmlCandidate(String url, String mimeType, int statusCode) {
        if (statusCode != 200 && statusCode != 0) {
            return false;
        }
        if (!isLocalhostUrl(url) || mimeType == null) {
            return false;
        }
        String lowerMime = mimeType.toLowerCase(Locale.ROOT).trim();
        return lowerMime.equals("text/html") || lowerMime.startsWith("text/html;");
    }

    /**
     * 将内联补丁脚本同步插入 HTML 文档的 {@code <head>} 最前端。
     *
     * <p>保证补丁在 Capacitor {@code native-bridge.js} 与 {@code <script defer src="main.*.js">}
     * 之前执行；若文档已含 {@code __jmAdFree} 标记则原样返回（幂等）。
     */
    public static byte[] injectScriptIntoHtml(byte[] htmlBytes, String scriptBody) {
        if (htmlBytes == null || htmlBytes.length == 0 || scriptBody == null || scriptBody.isEmpty()) {
            return htmlBytes;
        }
        if (!isScriptTagSafe(scriptBody)) {
            throw new IllegalArgumentException("scriptBody contains unsafe </script sequence");
        }
        String html = new String(htmlBytes, StandardCharsets.UTF_8);
        if (html.contains(MARKER)) {
            return htmlBytes;
        }

        String tag = "<script type=\"text/javascript\">" + scriptBody + "</script>";
        int insertAt = findInsertionOffset(html);
        String patched = new StringBuilder(html.length() + tag.length())
                .append(html, 0, insertAt)
                .append(tag)
                .append(html, insertAt, html.length())
                .toString();
        return patched.getBytes(StandardCharsets.UTF_8);
    }

    private static int findInsertionOffset(String html) {
        Matcher head = HEAD_OPEN_TAG.matcher(html);
        if (head.find()) {
            return head.end();
        }
        Matcher root = HTML_OPEN_TAG.matcher(html);
        if (root.find()) {
            return root.end();
        }
        // 既无 <head> 也无 <html>：只能插到最前，但必须让出 doctype，否则页面变 quirks mode
        Matcher doctype = DOCTYPE_TAG.matcher(html);
        if (doctype.find() && doctype.start() == 0) {
            return doctype.end();
        }
        return 0;
    }

    /**
     * 判断 URL 是否为需要原生层兜底拦截的 JM 广告接口请求。
     *
     * <p>仅匹配外部 HTTP(S) 的广告接口路径末段。主机名、查询参数和片段不参与路径匹配。
     */
    public static boolean isAdApiUrl(String url) {
        if (url == null || url.isEmpty()) {
            return false;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException invalidUri) {
            // 非法 URL 由原 WebView 请求链处理。
            return false;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        return ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && host != null && WEB_HOST_PATTERN.matcher(host).matches() && !LOCAL_WEB_HOST_PATTERN.matcher(host).matches()
                && AD_API_PATH_PATTERN.matcher(uri.getRawPath()).find();
    }

    /**
     * 构造与 {@code fetch(..., {credentials: "include"})} 兼容的 CORS 响应头。
     *
     * <p>带有凭据模式的跨域请求禁止返回通配符 {@code Access-Control-Allow-Origin: *}，
     * 必须显式回显合法 Origin，否则 Chromium 会以 CORS 错误拒绝响应并触发 App 弹窗重试。
     */
    public static Map<String, String> buildCorsHeaders(
            Map<String, String> requestHeaders, boolean isPreflight) {
        String origin = sanitizeHeaderValue(findHeaderIgnoreCase(requestHeaders, "Origin"));
        if (origin.isEmpty() || "*".equals(origin)) {
            origin = DEFAULT_ORIGIN;
        }

        Map<String, String> headers = new HashMap<String, String>();
        headers.put("Access-Control-Allow-Origin", origin);
        headers.put("Access-Control-Allow-Credentials", "true");
        headers.put("Vary", "Origin");
        headers.put("Cache-Control", "no-store");

        if (isPreflight) {
            String reqHeaders = sanitizeHeaderValue(
                    findHeaderIgnoreCase(requestHeaders, "Access-Control-Request-Headers"));
            headers.put("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            headers.put("Access-Control-Allow-Headers",
                    reqHeaders.isEmpty() ? DEFAULT_ALLOW_HEADERS : reqHeaders);
            headers.put("Access-Control-Max-Age", "86400");
        }
        return Collections.unmodifiableMap(headers);
    }

    /** 日志脱敏：仅保留 scheme + host + path，丢弃 query 中的用户参数或 token。 */
    public static String redactUrl(String url) {
        if (url == null) {
            return "";
        }
        int q = url.indexOf('?');
        return q >= 0 ? url.substring(0, q) : url;
    }

    private static boolean isLocalhostUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        int rest;
        if (lower.startsWith("http://")) {
            rest = 7;
        } else if (lower.startsWith("https://")) {
            rest = 8;
        } else {
            return false;
        }
        if (!lower.startsWith("localhost", rest)) {
            return false;
        }
        int after = rest + "localhost".length();
        if (after == lower.length()) {
            return true;
        }
        char ch = lower.charAt(after);
        return ch == '/' || ch == ':' || ch == '?' || ch == '#';
    }

    private static String findHeaderIgnoreCase(Map<String, String> headers, String target) {
        if (headers == null || target == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(target)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static String sanitizeHeaderValue(String value) {
        if (value == null) {
            return "";
        }
        if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
            return "";
        }
        return value.trim();
    }
}
