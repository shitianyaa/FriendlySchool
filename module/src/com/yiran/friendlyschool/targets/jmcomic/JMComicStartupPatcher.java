package com.yiran.friendlyschool.targets.jmcomic;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 本地登录脚本的路径、结构与原子替换规则。任一关键锚点不唯一时返回原文。 */
final class JMComicStartupPatcher {
    private JMComicStartupPatcher() {}

    private static final Pattern MAIN_PATH = Pattern.compile("/static/js/main\\.[a-f0-9]{8}\\.js");

    // 只读取请求对应的 APK 资源。URL 的查询参数、片段不参与资源路径拼接。
    static String startupAsset(String url, int status) {
        if ((status != 0 && status != 200) || !JMComicHtmlPatcher.isLocalhostUrl(url)) return null;
        try {
            URI uri = URI.create(url);
            if (!"localhost".equalsIgnoreCase(uri.getHost()) || uri.getRawUserInfo() != null) return null;
            String path = uri.getRawPath();
            return MAIN_PATH.matcher(path).matches() ? "public" + path : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    // 从同一个 Provider 取状态和 setter。压缩器可能在新版本中交换两者的名字。
    private static final Pattern PROVIDER = Pattern.compile(
            "value:\\{config:([a-zA-Z_$]),setConfig:([a-zA-Z_$])\\}");
    private static final String LOGIN_DISPATCH = "p((0,l.in)({username:_.username,password:_.password}))";
    private static final String LOGIN_CALLBACK = "w=(0,o.useCallback)((async()=>{if(_)try{const e=await "
            + LOGIN_DISPATCH + ".unwrap();200===e.code&&@set((t=>(0,r.A)((0,r.A)({},t),"
            + "{},{logined:!0,memberInfo:e.data})))}catch(e){@set((e=>(0,r.A)((0,r.A)({},e),"
            + "{},{logined:!1})))}}),[p,_]);return(0,o.useEffect)((()=>{";
    private static final String LOGIN_EFFECT = "!@cfg.logined&&_&&Object.keys(_).length>0&&w()}),[@cfg.logined,_]";
    private static final String LOGIN_THUNK = "\"login/fetch\",(async(e,t)=>{let{dispatch:n,rejectWithValue:r}=t;";
    private static final String LOGIN_POST = "const o=(0,i.G6)(\"API_MEMBER_LOGIN\");"
            + "try{let t={};return await s.Ay.fetchPost(o,e,(e=>{";
    private static final String LOGIN_SAVE = "if(t=e,200===e.code){const t=e.data;(0,a.Qu)(t.jwttoken,t)}";
    private static final String AUTH_EVENT = "window.dispatchEvent(new CustomEvent(\"authUpdated\","
            + "{detail:{logined:!0,memberInfo:t}}))";

    // Redux 取消任务不会阻止底层 fetch 的回调。必须在写缓存和广播之前检查 signal。
    private static final String GUARDED_POST = "const loginSignal=t.signal;" + LOGIN_POST
            + "if(loginSignal.aborted)return;";

    private static final String RETRY_EFFECT =
            "if(@cfg.logined||!_||!Object.keys(_).length)return;"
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
            + "}),[@cfg.logined,_,@cfg.host]";

    static byte[] patchStartupScript(byte[] original) {
        String source = new String(original, StandardCharsets.UTF_8);
        Matcher provider = PROVIDER.matcher(source);
        if (!provider.find()) return original;
        String config = provider.group(1), setter = provider.group(2);
        if (provider.find() || config.equals(setter)) return original;
        String login = LOGIN_CALLBACK.replace("@set", setter) + LOGIN_EFFECT.replace("@cfg", config);
        String post = LOGIN_THUNK + LOGIN_POST + LOGIN_SAVE;
        if (!unique(source, login) || !unique(source, post) || !unique(source, AUTH_EVENT)
                || !unique(source, "window.addEventListener(\"authUpdated\",t)")) return original;
        // 只由 authUpdated 更新状态，防止 await 后的原响应覆盖选线时看到的会员副本。
        String retry = "w=(0,o.useCallback)((()=>" + LOGIN_DISPATCH + "),[p,_]);return(0,o.useEffect)((()=>{"
                + RETRY_EFFECT.replace("@cfg", config);
        return source.replace(login, retry)
                .replace(post, LOGIN_THUNK + GUARDED_POST + LOGIN_SAVE)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static boolean unique(String js, String key) {
        int offset = js.indexOf(key);
        return offset >= 0 && js.indexOf(key, offset + key.length()) < 0;
    }
}
