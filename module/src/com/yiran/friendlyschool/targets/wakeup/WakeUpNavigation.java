package com.yiran.friendlyschool.targets.wakeup;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.HookRegistry;
import com.yiran.friendlyschool.core.Xp;
import java.io.Serializable;
import java.lang.reflect.Field;
import static com.yiran.friendlyschool.targets.wakeup.WakeUpTarget.APP;

/** 页面路由、登录卡和通用弹窗。 */
final class WakeUpNavigation extends HookGroup {
    WakeUpNavigation() {
        super(WakeUpTarget.NAME);
    }

    /** 被拦截的 H5 路由片段（App 自身代码 + assets/router_v3.json 里的实测取值）。 */
    private static final String[] BLOCKED_URL_PARTS = new String[] {
            // 会员 / 收银台 / 续费 / 微信签约代扣  (router_v3.json 模块 vip-wakeup)
            "vip-wakeup", "vip.wakeup.fun",
            // 课程售卖与付费内容 (router_v3.json 模块 wakeup-core)
            "pages/buy/", "course-buy-dialog", "course-order-payment",
            "course-paid-qbank", "course-paid-video", "course-docs-preview",
            "course-my", "courseMaterial", "materialDetail",
            "studyHome", "studySpecialMaterial", "purchase-list",
            // 拉新返利
            "inviteRecord", "wakeupInvitation",
            // 搜题 / AI / 收藏
            "aiAssistant", "singleResult", "fullResult", "searchHistory", "myCollection",
            // 用户画像采集
            "personaInfoCollect",
            // 作业帮“更多”页
            "pages/more/index",
    };

    /** E7：会员专区页。按类名判断，不提前加载这个类。 */
    private static final String VipExclusive = APP + "mine.VipExclusiveActivity";

    /**
     * L5："我的"页的 Activity 宿主。
     * 剪掉底部标签后仍有两个入口能进来：简洁模式右上角的人形图标，以及外部 Intent。
     * 实测 activity 栈顶确实是 `com.suda.yzune.wakeupschedule/.mine.MineActivity`。
     * 课表设置/时间设置/课表管理都能从课表页的 ••• 菜单进，所以堵掉它不丢功能。
     */
    private static final boolean BLOCK_MINE_ACTIVITY = true;

    private static final String MineActivity = APP + "mine.MineActivity";
    /**
     * L7：上课提醒页里的“普通提醒”——它就是推送提醒（布局 id `pushNotifyLayout`，
     * 子开关 `switch_push_notify`），走服务端推送，所以处理器 o0000OO 里有 isLogin 门禁。
     * 不开作业帮账号就用不了，所以干脆把整行隐掉，而不是留一个点了没反应的开关。
     * 倒计时提醒（switch_notify / course_reminder）是本地提醒，保留不动。
     */
    private static final boolean HIDE_PUSH_NOTIFY_ROW = true;
    /**
     * 免登录：不让作业帮账号登录页弹出来。
     * 只拦这三个精确类名——课表导入用的 schedule_import.LoginWebActivity（学校教务系统登录）
     * 名字里也有 Login，必须不能用子串匹配。
     * 实测全库只有 aaa.utils.o00O0000 引用这三个类，拦在 Activity 层可覆盖全部入口。
     */
    private static final boolean NO_LOGIN_PROMPT = true;

    private static final String[] LOGIN_ACTIVITIES = new String[] {
            APP + "aaa.activity.login.LoginActivity",
            APP + "aaa.activity.login.SYLoginActivity",
            APP + "aaa.activity.login.VerificationCodeLoginActivity",
    };

    /** 是否隐藏“我的”页里的登录/换绑卡片。 */
    private static final boolean HIDE_LOGIN_CARD = true;

    private static final String TOAST_LOGIN_TEXT = "已禁用登录";

    /**
     * L3：会员/登录提示弹窗统一拦截。
     *
     * App 里这类提示都走同一个弹窗框架 com.dx.common.ui.dialog.CommonDialog：
     * 实例构造好文案后再调 show()。所以把 show() 里读自己的 String 字段、按文案匹配，
     * 一个点就能盖掉：“我的”页的“请先登录”、下课提醒的“请先登录”、
     * 课表页“简洁模式为VIP权益…去开通”（ScheduleFragment.o0O0o）。
     *
     * 不能直接封 CommonDialog.show()：课表核心也在用它（AddCalendarActivity、
     * AddCourseFragment、EditTimeSettingActivity、清缓存确认…）。实测这些核心弹窗的文案是
     * “退出日程编辑”“上课时间未填写完整”“需要重新登录才可查看”等，与下面三个标记均不匹配。
     */
    private static final boolean SUPPRESS_MEMBER_PROMPTS = true;

    private static final String[] PROMPT_MARKERS = new String[] {
            "请先登录",     // 该功能需要登录后使用，请先登录
            "VIP权益",      // 简洁模式为VIP权益，开通VIP…
            "开通VIP",
    };

    private static final String TOAST_MEMBER_TEXT = "该功能已移除";
    /** 拦到卖课/会员页时给一次 Toast，避免用户以为点坏了。 */
    private static final boolean TOAST_ON_BLOCK = true;

    private static final String TOAST_TEXT = "该功能已移除";

    void install(ClassLoader cl, WakeUpCompatibility layout) {
        if (!layout.known()) return;
        if (HIDE_LOGIN_CARD) installFeature("登录卡片", () -> installLoginCardHider(cl, layout));
        if (SUPPRESS_MEMBER_PROMPTS) installFeature("通用弹窗", () -> installPromptSuppressor(cl));
    }

    /**
     * L7：上课提醒页隐掉“普通提醒”（推送提醒）那一行。
     * 资源 id 用 getIdentifier 反查，比硬编码 0x7f090830 更抗版本变动。
     */
    private void hidePushNotifyRow(Activity act) {
        try {
            int id = act.getResources().getIdentifier(
                    "pushNotifyLayout", "id", act.getPackageName());
            if (id == 0) {
                logOnce("L7: 找不到 pushNotifyLayout 资源");
                return;
            }
            android.view.View v = act.findViewById(id);
            if (v == null) {
                // 不再静默：上一版就是因为这里没日志，才看不出它其实没生效
                logOnce("L7: findViewById 没拿到 pushNotifyLayout（时机或布局变了）");
                return;
            }
            v.setVisibility(android.view.View.GONE);
            logOnce("L7 hit: 隐掉“普通提醒”（推送提醒）整行");
        } catch (Throwable t) {
            failed("L7 FAILED: " + t);
        }
    }

    /**
     * L3：CommonDialog.show() 里按文案匹配。命中就不展示（setResult(null) 跳过原方法），
     * 调用方继续执行，不会因为弹窗被抽掉而卡住。
     *
     * 不去猜哪个字段是正文：直接扫这个实例（含父类）的所有 String 字段。
     * 字段数很少，开销可忽略，且不怕版本里字段改名。
     */
    private void installPromptSuppressor(ClassLoader cl) {
        try {
            Class<?> dialogCls = Xp.findClass("com.dx.common.ui.dialog.CommonDialog", cl);
            java.lang.reflect.Method m = Xp.findMethod(dialogCls, "show");
            if (m == null) {
                throw new NoSuchMethodException("com.dx.common.ui.dialog.CommonDialog#show");
            }
            hook(m, chain -> {
                Object self = chain.getThisObject();
                if (!dialogCls.isInstance(self)) return chain.proceed();
                String hit = matchMarker(self);
                if (hit == null) {
                    return chain.proceed();
                }
                logOnce("L3 hit: 拦弹窗（命中 \"" + hit + "\"）");
                // 只对“请先登录”给提示；“VIP权益”类弹窗背后的开关
                // （简洁模式）本身还是会生效，弹“已移除”会误导。
                if (TOAST_ON_BLOCK && "请先登录".equals(hit)
                        && self instanceof android.app.Dialog) {
                    toast((android.app.Dialog) self, TOAST_MEMBER_TEXT);
                }
                return null;
            });
            log("hook installed: L3 会员/登录提示弹窗 CommonDialog#show");
        } catch (Throwable t) {
            failed("L3 hook FAILED: " + t);
        }
    }

    /** 扫描对象及其父类上所有 String 字段，返回命中的标记；没命中返回 null。 */
    private String matchMarker(Object target) {
        if (target == null) {
            return null;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fields;
            try {
                fields = c.getDeclaredFields();
            } catch (Throwable t) {
                continue;
            }
            for (Field f : fields) {
                try {
                    if (f.getType() != String.class) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object v = f.get(target);
                    if (!(v instanceof String)) {
                        continue;
                    }
                    String s = (String) v;
                    for (String marker : PROMPT_MARKERS) {
                        if (s.contains(marker)) {
                            return marker;
                        }
                    }
                } catch (Throwable ignored) {
                    // 单个字段读失败不影响其他字段
                }
            }
        }
        return null;
    }

    /** Toast 重载：给 Dialog 用。 */
    private void toast(final android.app.Dialog dialog, final String text) {
        try {
            final Context ctx = dialog.getContext();
            if (ctx == null) {
                return;
            }
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(ctx, text, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Throwable ignored) {
            // 只是提示，失败不影响拦截
        }
    }

    // --------------------------------------------- 卖课/会员 H5 拦截（E6）

    /**
     * E6 + E7 + L1 共用一个收口点：Activity.onCreate。
     * E6：所有 Hybrid 页面都是 BaseCacheHybridActivity 的子类，params 通过 Intent extra
     *     "HybridParamsInfo" 传入（见 BaseCacheHybridActivity$OooOO0.OooO0OO / OooO00o）。
     *     只有带这个 extra 的 Intent 才可能是 H5 页面。
     * E7：会员专区按类名直接关掉，不额外加载它的类。
     * L1：作业帮登录页按类名直接关掉，不额外加载它们的类。
     */
    void hookHybridBlocker() {
        try {
            java.lang.reflect.Method m = Xp.findMethod(Activity.class, "onCreate", Bundle.class);
            if (m == null) {
                throw new NoSuchMethodException("android.app.Activity#onCreate(Bundle)");
            }
            hook(m, chain -> {
                Object result = chain.proceed();
                Activity act = (Activity) chain.getThisObject();
                String cls = act.getClass().getName();

                if (VipExclusive.equals(cls)) {
                    logOnce("E7 hit: 会员专区 -> finish()");
                    act.finish();
                    return result;
                }

                if (BLOCK_MINE_ACTIVITY && MineActivity.equals(cls)) {
                    logOnce("L5 hit: 拦“我的”页 " + cls + " -> finish()");
                    if (TOAST_ON_BLOCK) {
                        toast(act, TOAST_MEMBER_TEXT);
                    }
                    act.finish();
                    return result;
                }

                if (HIDE_PUSH_NOTIFY_ROW
                        && ((APP + "settings.ScheduleNotifyActivity").equals(cls)
                            || (APP + "reminders.pages.settings.ScheduleNotifyActivity").equals(cls))) {
                    // 时机关键：Activity.onCreate 的 after 钩子在 super.onCreate() 返回时
                    // 就触发，而子类的 setContentView 还没跑，此时 pushNotifyLayout
                    // 还不存在（findViewById 返回 null）。所以丢到 decor view 的
                    // 消息队列里，等这一轮 onCreate 跑完再隐。
                    final Activity target = act;
                    try {
                        act.getWindow().getDecorView().post(new Runnable() {
                            @Override
                            public void run() {
                                hidePushNotifyRow(target);
                            }
                        });
                    } catch (Throwable t) {
                        log("L7 投递失败: " + t);
                    }
                    // 不 return：这一页本身要继续正常显示，只隐它里面那一行
                }

                if (NO_LOGIN_PROMPT && isLoginActivity(cls)) {
                    logOnce("L1 hit: 拦登录页 " + cls + " -> finish()");
                    if (TOAST_ON_BLOCK) {
                        toast(act, TOAST_LOGIN_TEXT);
                    }
                    act.finish();
                    return result;
                }

                String url = hybridRoute(act.getIntent());
                if (url == null || !isBlocked(url)) {
                    return result;
                }
                logOnce("E6 hit: BLOCK " + cls);
                if (TOAST_ON_BLOCK) {
                    toast(act, TOAST_TEXT);
                }
                act.finish();
                return result;
            });
            log("hook installed: E6/E7/L1 Activity.onCreate 收口点");
        } catch (Throwable t) {
            failed("E6/E7/L1 hook FAILED: " + t);
        }
    }

    private boolean isLoginActivity(String cls) {
        for (String c : LOGIN_ACTIVITIES) {
            if (c.equals(cls)) {
                return true;
            }
        }
        return false;
    }

    /**
     * L2："我的"页顶部登录/换绑卡片。两个 refresh 方法都要挂，否则另一个会把可见性改回去。
     * 用 GONE 而不是移除：保留布局结构，不会影响同容器其他子 View。
     */
    private void installLoginCardHider(ClassLoader cl, WakeUpCompatibility layout) {
        String cls = layout.loginCard;
        for (String m : new String[] { "refreshLoginUI", "refreshUnLoginUI" }) {
            try {
                Class<?> viewCls = Xp.findClass(cls, cl);
                java.lang.reflect.Method target = HookRegistry.declared(viewCls, m, void.class);
                if (target == null) {
                    throw new NoSuchMethodException(cls + "#" + m);
                }
                hook(target, chain -> {
                    Object result = chain.proceed();
                    Object self = chain.getThisObject();
                    if (self instanceof android.view.View) {
                        ((android.view.View) self).setVisibility(android.view.View.GONE);
                        logOnce("L2 hit: 隐藏登录卡片 (" + m + ")");
                    }
                    return result;
                });
                log("hook installed: L2 登录卡片 " + m);
            } catch (Throwable t) {
                failed("L2 hook FAILED: " + m + " : " + t);
            }
        }
    }

    /** 从 Intent 里取出混合页面的路由；拿不到就返回 null（不是 H5 页面）。 */
    private String hybridRoute(Intent intent) {
        if (intent == null) {
            return null;
        }
        Serializable info;
        try {
            info = intent.getSerializableExtra("HybridParamsInfo");
        } catch (Throwable t) {
            return null;
        }
        if (info == null) {
            return null;
        }
        // BaseHybridParamsInfo 上同时有 inputUrl / sourceUrl / mRouterScheme，按优先级取。
        String v = readString(info, "inputUrl");
        if (v == null) {
            v = readString(info, "sourceUrl");
        }
        if (v == null) {
            v = readString(info, "mRouterScheme");
        }
        return v;
    }

    private String readString(Object target, String fieldName) {
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                if (f.getType() != String.class) {
                    return null;
                }
                f.setAccessible(true);
                Object v = f.get(target);
                if (v instanceof String && !((String) v).isEmpty()) {
                    return (String) v;
                }
                return null;
            } catch (NoSuchFieldException ignored) {
                // 往父类继续找
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    private boolean isBlocked(String url) {
        for (String part : BLOCKED_URL_PARTS) {
            if (url.contains(part)) {
                return true;
            }
        }
        return false;
    }
    // ---------------------------------------------------------------- 工具

    private void toast(final Activity act, final String text) {
        try {
            act.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    Toast.makeText(act, text, Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Throwable ignored) {
            // Toast 只是提示，失败不影响拦截本身
        }
    }
}
