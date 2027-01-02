package com.yiran.friendlyschool.targets.jmcomic;

import android.webkit.ValueCallback;
import android.webkit.WebView;
import com.yiran.friendlyschool.core.HookGroup;
import org.json.JSONObject;

/** 只记录布尔值与计数，采样结束时通知签到流程。 */
final class JMComicDiagnostics extends HookGroup {
    private static final String[] FIELDS = {"patched", "adsKeys", "adFree", "jwt", "covers",
            "closeHint", "ageBtn", "adIframes", "adTags", "adImgs", "domAd", "adLinks", "blkFetch", "authHits"};
    private final JMComicCheckIn checkIn;

    JMComicDiagnostics(JMComicCheckIn checkIn) {
        super(JMComicTarget.NAME);
        this.checkIn = checkIn;
    }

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
    /**
     * 解析 localStorage.jwttoken（兼容 JSON 编码空串 "" / null / 裸串）并计算不落日志的短指纹，
     * 供诊断脚本与签到取会话脚本复用，确保两次 3s 采样之间完成清会话与重登也能识别换 token。
     */
    static final String JWT_EXTRACT_JS =
            "var jr=l.getItem('jwttoken');var jw='';"
            + "if(jr&&jr!=='null'&&jr!=='\"\"'){try{var jp=JSON.parse(jr);jw=(typeof jp==='string')?jp:''}catch(e){jw=jr}}"
            + "var jf='';if(jw){var h1=2166136261,h2=5381;"
            + "for(var k=0;k<jw.length;k++){var ch=jw.charCodeAt(k);h1=Math.imul(h1^ch,16777619);h2=((h2<<5)+h2)^ch}"
            + "jf=(h1>>>0).toString(16)+':'+(h2>>>0).toString(16)}";

    private static final String DIAG_JS =
            "(function(){try{var l=window.localStorage;"
            + "var raw=l.getItem('adsList');var rc=l.getItem('adsContent');"
            + "var nk=0;try{nk=Object.keys(JSON.parse(raw||'{}')).length}catch(e){nk=-1}"
            + "var mi=null;try{mi=JSON.parse(l.getItem('memberInfo')||'null')}catch(e){}"
            + JWT_EXTRACT_JS
            + "var bt='';try{bt=(document.body&&document.body.innerText)||''}catch(e){}"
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
            + "adFree:!!(mi&&mi.ad_free),realAdFree:window.__jmRealAdFree,jwt:!!jw,jwtFp:jf,"
            + "covers:cd,closeHint:ch,ageBtn:ab,adsListLen:(raw?raw.length:0),"
            + "adsContentLen:(rc?rc.length:0),adIframes:ifr,adTags:tg,adImgs:ci,domAd:db,adLinks:cl,"
            + "blkFetch:(window.__jmBlk||0),authHits:(window.__jmAuthAdFreeHits||0),"
            + "home:location.pathname==='/'});"
            + "}catch(e){return JSON.stringify({err:String(e)})}})()";

    /** 采样：每 3s 一次，最多 100 次（约 5 分钟），只在结论变化时落日志（diagnose 用 logOnce）。 */
    private static final long SAMPLE_INTERVAL_MS = 3000L;
    private static final int SAMPLE_MAX = 100;
    private volatile int samplesLeft = 0;
    private volatile boolean samplingChain = false;
    /**
     * 回读页面事实并写进模块日志。
     *
     * 页面加载次数很少（本机实测一次启动 1–3 次），每次打一行不会刷屏；
     * 同一份结论只打一次（logOnce），避免重复状态把日志顶掉。
     */
    void diagnose(final WebView wv) {
        if (wv == null) {
            return;
        }
        try {
            wv.evaluateJavascript(DIAG_JS, new ValueCallback<String>() {
                @Override
                public void onReceiveValue(String value) {
                    // 顺便用同一个回读结果判断「同意18岁」位是否已置位（不额外开通道）
                    JSONObject d = checkIn.parseJsResult(value, "diag");
                    if (d != null) {
                        JSONObject safe = new JSONObject();
                        try {
                            for (String key : FIELDS) {
                                Object valueAtKey = d.opt(key);
                                if (valueAtKey instanceof Boolean || valueAtKey instanceof Number)
                                    safe.put(key, valueAtKey);
                            }
                            logOnce("diag: " + safe);
                        } catch (org.json.JSONException ignored) {
                            logOnce("diag: 非法采样值");
                        }
                    }
                    if (d != null && d.optBoolean("covers")) {
                        checkIn.onCoversDone(wv, "diag 报 state 已置位");
                    }
                    // 同时跟踪 clearAuth(jwt=false) 与自动重登换 token(jwt=true + jwtFp 变化)：
                    // 既覆盖采样命中 jwt=false，也覆盖 clearAuth 与重登全部发生在两次 3s 采样之间的场景。
                    if (d != null && d.has("jwt")) {
                        checkIn.onDiagJwtState(wv, d.optBoolean("jwt"), d.optString("jwtFp", ""));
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
    void scheduleSampling(final WebView wv) {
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
                            checkIn.onCoversDone(wv, "采样链结束兜底");
                            checkIn.retryIfPending(wv, "采样链结束兜底");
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
}
