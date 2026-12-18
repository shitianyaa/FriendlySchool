package com.yiran.friendlyschool.targets;

/*
 * WakeUp课程表（com.suda.yzune.wakeupschedule）target。
 *
 * 代码来自独立的 WakeUpClean 模块（com.yiran.wakeupclean，已随本次合并下线），
 * 逐行移植、hook 调用点未改；日志与 hook 工具的公共部分在 core.SchoolTargetBase，
 * Application.attach/onCreate 的双挂钩在 core.HookContext，分发在 core.Targets。
 * 移植来源与逐点 diff 由开发记录保存（未随本仓库发布）。
 */

import com.yiran.friendlyschool.core.DexKitCache;
import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTargetBase;
import com.yiran.friendlyschool.core.Xp;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.Toast;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serializable;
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
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WakeUp课程表 (com.suda.yzune.wakeupschedule) 净化模块。
 *
 * 设计原则：只关掉 App 自己的“要不要展示”决策，不替换数据、不伪造账号状态、不碰 SDK 内部。
 * 唯一例外是下方的 V 组：本地把会员判断放行（夜间模式、简洁模式、皮肤预览在 6.5.0 里都是
 * 会员功能，不放行就没法用）。放行只作用于**本地展示与本地偏好**，服务端账号字段一律不修改。
 * 每一处 hook 的锚点都已在样本 6.5.0 (versionCode 540) 与 6.6.0 (550) 上静态确认过。
 * 6.6.0 的 R8 把混淆名整体重排（同名方法被换给别的实现），所以凡是必须落在
 * 混淆符号上的 hook 都改成了按稳定锚点动态发现，锚点稳定性从高到低：
 * 资源名（arsc 不被 R8 重排）> 可读类名/框架方法名 > 字符串常量 > 签名形状 > 混淆名（仅兜底）。
 *
 *   E1 aaa.utils.OooOOOO.OooO0OO()Z   ← 仅被 SplashActivity 调用          → 开屏广告
 *   E2 aaa.utils.OooOOOO.OooO00o()Z   ← 仅被 aaa.utils.OooOO0$OooO00o 调用 → 热启动插播广告
 *   E3 aaa.utils.OooOOOO.OooO0O0()Z   ← 仅被 widget.StoreLayout 调用      → 商城位广告
 *   E4 schedule.home.HomeBannerController.OooOo00()V   ← ScheduleActivity.onCreate 构造后调用 → 首页 banner
 *   E5 manage.HomeDialogHelper.OooOOO0(ComponentActivity, Function0)V     → 首页弹窗（服务端 Bannerconf.homePopupBanner）
 *   E6 Activity.onCreate + Intent extra "HybridParamsInfo".inputUrl       → 卖课/会员/收银台 H5 全部入口
 *   E7 同一个 Activity.onCreate 钩子里的类名判定 (mine.VipExclusiveActivity) → 会员专区
 *   L1 同一个 Activity.onCreate 钩子里的类名判定 (aaa.activity.login.*)      → 免登录（不弹登录页）
 *   L2 aaa.widget.MineNewUserLoginView.refreshLoginUI/refreshUnLoginUI      → 隐藏“我的”页登录卡片
 *   L3 com.dx.common.ui.dialog.CommonDialog.show + 文案匹配                → 会员/登录提示弹窗（单点覆盖全部，含课表页“简洁模式为VIP权益…去开通”）
 *   L4 底部标签 adapter 全构造器 + List 过滤（6.6.0 为 o0OO00Oo.OooOOO0，6.5.0 为
 *      o0O0OOoo.OooOOO，双名回退；tab 构建在 ScheduleActivity.onCreate L2088-2131）
 *      → 剪掉“学习/表助手/我的”底部标签
 *   L5 mine.MineActivity                                                  → 堵死“我的”页的其它入口（简洁模式右上角那个图标开的就是它）
 *   L6/L9 顶栏图标改走**资源 id**：ScheduleFragment 生命周期收口（onCreateView/
 *      onViewCreated/onResume 三点重隐）+ getIdentifier("scheduleMine"/"scheduleIcon")
 *      + oo0O 访问器兜底（6.6.0 语义已核实；下版本换名只损失这一条兜底）
 *      + 礼包加载器按签名 (HomeSourceBanner, String)→void 动态发现并 no-op
 *        （6.6.0 实名 o00oOOo、650 实名 o00O0Ooo——不再按混淆方法名挂钩，
 *         不 no-op 它则服务端 banner 到达时图标会被 setVisibility(VISIBLE) 翻回）
 *      → 隐掉简洁模式右上角“我的”人形图标与顶栏礼包/营销图标
 *   L7 settings.ScheduleNotifyActivity                                    → 隐掉“普通提醒”（实为推送提醒 pushNotifyLayout，需登录）
 *   L8 widget.MainAiTitleTabView$OooO0OO.onApplyWindowInsets              → 把底栏调高（高度由这个 insets 监听器写死为 44dp+inset）
 *   V1 aaa.utils.o00O0000.OooOOO0()Z   （isVip，21 个调用点）            → 本地解锁会员门禁
 *   V2 utils.ScheduleSpUtils.OooO0Oo()Z （isDarkModel 读）               → 改读本地键（原键带 uid，未登录存不下来）
 *   V3 utils.ScheduleSpUtils.OooO0oo(I)V（dark_model 写）               → 改写本地键
 *   V4 utils.ScheduleSpUtils.OooO0o()Z  （isSimpleModel 读）             → 改读本地键
 *   V5 utils.ScheduleSpUtils.OooO(Z)V   （simple_model 写）              → 改写本地键
 *   C组 launchmanager 基类 Task 构造器挂钩（install() 的 attach 相位，早于任何任务构造）
 *      + 任务名字符串黑名单（App 自有语义，R8 不动字符串常量；660 实测 10 个全在）
 *      → 动态 no-op 命中任务的 run()：广告SDK/广告配置/OAID/设备指纹/埋点/远程日志/
 *        内部日志/支付/推送/DProtect 共 10 项（6.5.0 的 C1-C12 按混淆类名的挂钩全部退役）
 *   C3 com.kuaishou.weapon.p0.{dg, WeaponHI} 全方法置空（类名两版本一致）
 *   C7 com.fastad.* 四网盟 init（可读方法名）
 *   C8 com.kwad.sdk.api.KsAdSDK init/start（可读方法名）
 *
 * 明确不做的三件事，以及原因：
 *   - 不改 UserInfo.vipStatus / vipEndTime / isPermanentVip。这些字段来自服务端
 *     (HYWakeup_getuserinfoModel$Result)，本地改只会得到“显示会员但点进去没权限”的坏状态。
 *   - 不让 isLogin (aaa.utils.o00O0000.OooOO0) 返回 true。那是伪造会话：UserInfo 仍为 null，
 *     所有服务端接口照样失败，但界面以为自己已登录——比未登录更糟。
 *   - 不改 ShowLoginAction 的返回值。它给 H5 回的是 success 标志，回成功等于对 H5 诈称已登录，
 *     回失败语义不明；而会调它的那几个 H5 页（学习/AI/会员/课程）已经被 E6 拦掉了。
 *     这里只在 Activity 层拦住登录页本身，对调用方不做任何欺骗。
 *
 * V 组（V1）与上面第 1、2 条的关系：V1 只让“本地会员判断”返回真，不改 UserInfo 里的任何字段，
 * 也不让 isLogin 返回真 —— 服务端是否下发数据仍由服务端决定，本地不替它做决定。
 *
 * 免登录的代价（必须知道）：不上作业帮账号 = 课表只存在本机。卸载、清数据、换设备都拿不回来，
 * 云同步用不了。课表本身的导入/增删课/提醒/小组件不依赖登录（已确认 SplashActivity 与
 * ScheduleActivity 都不引用登录页）。
 *
 * 作用范围：LSPosed Manager 里把 scope 只勾 com.suda.yzune.wakeupschedule。
 */
public class WakeUpTarget extends SchoolTargetBase {

    /** 在模块内再做一次包名收口；真正的门是 LSPosed 的 scope。 */
    private static final String TARGET_PKG = "com.suda.yzune.wakeupschedule";

    /** 每次 hook 命中都打日志，用来在设备上逐条确认行为确实变了。 */

    /** 应用自身类名前缀。 */
    private static final String APP = "com.suda.yzune.wakeupschedule.";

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
     * L6：简洁模式右上角的“我的”人形图标（资源名 scheduleMine）。
     * 6.6.0 起不再按混淆方法名挂钩（6.5.0 的访问器 oo0O 在 6.6.0 虽语义未变，
     * 但同名换人是常态）：改为资源 id 隐藏 —— R8 不重排 arsc 资源名，
     * 两版本实测 scheduleMine 都在。可见 installScheduleTopIconHider。
     */
    private static final boolean HIDE_SCHEDULE_MINE_ICON = true;

    /**
     * L9：顶栏礼包/营销图标（资源名 scheduleIcon）。
     * 6.5.0 曾按访问器 o00OO0o / 数据装载 o00O0Ooo / 营销入口 o00oO0O0 按名挂钩；
     * 6.6.0 里 o00OO0o 这个名字已被混淆器换给了 scheduleAdd（功能按钮，绝不能再挂），
     * o00O0Ooo/o00oO0O0/o00O0OO0/o00O00e0 签名全变。改为：资源 id 隐藏 + 礼包加载器
     * 按签名 (HomeSourceBanner, String)→void 动态发现 no-op（不 no-op 它，
     * 服务端 banner 到达时图标会被 setVisibility(VISIBLE) 翻回）。
     * 浮窗商城（StoreLayout）广告由仍存活的 E3 门禁把守。
     */
    private static final boolean HIDE_SCHEDULE_GIFT_ICON = true;

    /** 顶栏图标的资源名（arsc 里的名字，R8 不重排；两版本实测均在）。 */
    private static final String MINE_RES_NAME = "scheduleMine";
    private static final String GIFT_RES_NAME = "scheduleIcon";

    /** 解析后的资源 id：-1 = 还没解析，0 = 解析过但 arsc 里没有（自检告警）。 */
    private volatile int mineIconId = -1;
    private volatile int giftIconId = -1;

    /**
     * L7：上课提醒页里的“普通提醒”——它就是推送提醒（布局 id `pushNotifyLayout`，
     * 子开关 `switch_push_notify`），走服务端推送，所以处理器 o0000OO 里有 isLogin 门禁。
     * 不开作业帮账号就用不了，所以干脆把整行隐掉，而不是留一个点了没反应的开关。
     * 倒计时提醒（switch_notify / course_reminder）是本地提醒，保留不动。
     */
    private static final boolean HIDE_PUSH_NOTIFY_ROW = true;

    /**
     * L8：底栏高度。
     *
     * 耗时点在这里：底栏高度不是 layout 里的 wrap_content 决定的，而是
     * `MainAiTitleTabView$OooO0OO.onApplyWindowInsets` 写死的：
     *     lp.height = dp(0x2c = 44) + (ownsNavigationInsets ? 导航栏底部inset : 0)
     * 它在 insets 派发时（attach 之后）执行，所以先挂 setViewPager、
     * setMinimumHeight 或直接改 LayoutParams 都会被它盖回去（实测目标 192px、实际 132px）。
     *
     * 所以挂它本身，并在算目标值时把 inset 保留下来（绝对计算，
     * 重复触发也不会越加越大）。
     */
    private static final boolean RAISE_TAB_BAR = true;

    private static final int TAB_BAR_MIN_HEIGHT_DP = 64;

    /** App 自己写在 insets 监听器里的基础高度（dex 里的 0x2c）。 */
    private static final int TAB_BAR_ORIGINAL_DP = 44;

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

    /**
     * V组：本地解锁外观功能（夜间模式 / 简洁模式 / 皮肤预览）。
     *
     * 这三样在 6.5.0 里都挂在同一个门禁后面：aaa.utils.o00O0000.OooOOO0()（isVip）。
     * 未登录时它恒为 false，于是：
     *   - ScheduleFragment.o00ooo0()（夜间开关）：未登录分支读的是“dark_model_<uid>”SP 键
     *     （未登录恒 false），而不是当前会话状态，所以日间→夜间能进、夜间→日间永远切不回来；
     *   - ScheduleFragment.oo0o0O0()（onResume 持久化）/ o00O0OO()（简洁模式保存）：
     *     未登录时不写 SP 还把会话状态清零，所以夜间/简洁一退出 App 就打回原形；
     *   - MainStyleFragment.o0Oo0oo()（返回键拦截）：预览皮肤后未登录会弹“开通VIP”
     *     CommonDialog，而它的“取消”回调才是清预览标志的出口 —— 该弹窗已被 L3 按文案拦掉，
     *     回调永远不执行，返回键被永久吃掉（皮肤设置页卡死的直接原因）。
     *
     * V1 把门禁本身放行：上面三处的登录分支会自然走通（模式切换、退出重进保持、
     * 皮肤返回不再卡死），比逐个改 UI 方法稳 —— 那样要同时对抗 21 个调用点里的每一个分支。
     *
     * V2–V5 是配套：夜间/简洁的持久化键是“dark_model_<uid>”“simple_model_<uid>”，
     * uid 取自登录信息，未登录为 null，App 自己的读写会直接跳过。把 ScheduleSpUtils 的
     * 四个读写方法重定向到模块自有键（fs_ 后缀、独立 SP 文件），未登录也能记住状态；
     * 将来登录真实账号也不会和真实 uid 键冲突。
     *
     * 边界（必须知道）：
     *   - 账号字段未修改：V1 只影响本地判断，UserInfo.vipStatus / vipEndTime / uid 保持服务端原值。
     *   - 存储语义：夜间/简洁存放在当前安装的目标 App 数据内（模块自有键 fs_wakeup_prefs），
     *     **不随账号切换**；新键不存在时按当前账号的原方法值初始化，已存在则以本地值为准
     *     （用户显式保存的 false 也以本地为准，不会被当成“尚未迁移”）；不覆盖 App 的账号键；
     *     清除目标 App 数据或卸载后本地设置丢失。
     *   - 付费皮肤：样式数据与权限仍受服务端限制，未购买皮肤的实际行为**待真机验证**。
     */
    private static final boolean UNLOCK_APPEARANCE = true;

    /** 模块自有 SP 文件与键：与 App 自己的“<功能>_<uid>”键空间隔离。 */
    private static final String FS_PREFS_FILE = "fs_wakeup_prefs";
    private static final String FS_KEY_DARK = "dark_model_fs_local";
    private static final String FS_KEY_SIMPLE = "simple_model_fs_local";

    /** V6/V7 皮肤缓存持久化目录及资源/类锚点（见 installSkinPersistenceHooks）。 */
    private static final String FS_SKINS_DIR = "fs_skins";
    private static final String TMP_FILE_SUFFIX = ".tmp";
    private static final String PATH_CACHE_GLIDE = "/cache/glide/";
    private static final String PATH_CACHE_IMAGE_DISK = "/cache/image_manager_disk_cache/";
    private static final String CLS_SKIN_BEAN = APP + "bean.SkinBean";
    private static final String CLS_TABLE_CONFIG = APP + "bean.TableConfig";
    private static final String CLS_SCHEDULE_FRAGMENT = APP + "schedule.ScheduleFragment";
    private static final String CLS_SCHEDULE_BG_TARGET_HINT = APP + "schedule.ScheduleFragment$OooOO0O";
    private static final String CLS_GLIDE_CUSTOM_TARGET = "com.bumptech.glide.request.target.CustomTarget";
    private static final String METHOD_SET_BG_LOCAL = "setBackgroundLocalPath";
    private static final String METHOD_SET_BACKGROUND = "setBackground";
    private static final String METHOD_GET_BACKGROUND = "getBackground";
    private static final String METHOD_ON_LOAD_FAILED = "onLoadFailed";
    private static final String RES_ID_MAIN_ROOT = "main_activity_root_view";
    private static final String RES_ID_SCHEDULE_BG = "scheduleBackground";
    private static final String RES_DRAWABLE_DEFAULT_BG = "main_gradient_background";
    private static final int SKIN_COPY_BUFFER_SIZE = 8192;

    /**
     * 保留清单——写在这里是为了让“别拦什么”变成可审查的代码，而不是注释里的口头承诺。
     * 小组件设置、学校/年级设置、协议与政策页、权限中心都是课表流程的一部分。
     */
    @SuppressWarnings("unused")
    private static final String[] KEPT_URL_PARTS = new String[] {
            "pages/widget/index", "schoolSetting", "agreement", "policy",
            "serviceProtocol", "permission-center", "user-info-export",
    };

    /** 拦到卖课/会员页时给一次 Toast，避免用户以为点坏了。 */
    private static final boolean TOAST_ON_BLOCK = true;

    private static final String TOAST_TEXT = "该功能已移除";

    /**
     * 剪标签之前曾经把这一项默认关掉，理由是“担心 ScheduleActivity.onCreate 里有硬编码的
     * setCurrentItem 索引”。已实测不成立：整个 ScheduleActivity 只有一处 setCurrentItem，
     * 参数是方法参数；索引由 adapter.OooO00o(tabId) 线性查找算出；
     * 且所有 o0000oO0(tabId) 调用点传的都是 "schedule"，没有流程跳向 learn/assistant/mine。
     */
    private static final boolean TRIM_LEARN_TABS = true;

    /**
     * 要从底部标签里剔掉的 Fragment：
     *   aaa.learn.Oooo000            学习（卖课 hub）—— 6.7.0 已不存在，靠标题判据覆盖
     *   aaa.learn.AssistantFragment  表助手
     *   aaa.fragment.MineFragment    我的
     *
     * 注意：这个数组是“第二道”判据，类名每版都被 R8 重排，不能当唯一依据。
     * 6.7.0 的学习页 Fragment 已经变成 o0OoOO.o00O0O，就是靠标题候选才删掉的。
     *
     * “我的”页整页都是 Compose 顺序调用（没有 LazyColumn、没有可过滤的 item 列表，
     * 已查 MineFragment$OooO0OO 与 o0O0oO0o.o0000OO0）。里面的会员卡片 / 9.9元包年 /
     * 会员专属 / 我购买的课程 / 电脑端扫码 / 我的收藏 在 LSPosed 路线下没法单项剪除，
     * 只能整页去掉。
     * 去掉不丢功能：课表页（ScheduleFragment）自己就能进 SettingsActivity、
     * ScheduleSettingsActivity、ScheduleManageActivity、TimeSettingsActivity（已逐一核实）。
     * 想恢复“我的”只需从下面这个数组里删掉那一行。
     */
    private static final String[] REMOVED_TABS = new String[] {
            APP + "aaa.learn.Oooo000",
            APP + "aaa.learn.AssistantFragment",
            APP + "aaa.fragment.MineFragment",
    };

    /**
     * 靠右两项的标题（“学习” / “我的”）—— 比类名硬得多的锚点。
     *
     * `"学习"` 与 `"我的"` 这两个字符串常量在 6.7.0 全 dex 中**只有**
     * ScheduleActivity.onCreate 引用（`ddc findrefs string` 实测，引用点各一处），
     * 就是构造底栏 tab 项的那两行。R8 重排类名与方法名，但不动业务字符串常量；
     * 改文案等于改产品功能，概率极低。因此判据顺序是：标题 > Fragment 类名 > 位置。
     */
    private static final String[] REMOVED_TAB_TITLES = new String[] {"学习", "我的"};

    /** 底栏宿主 Activity —— manifest 注册名，R8 不混淆，用作位置兜底的作用域门禁。 */
    private static final String SCHEDULE_ACTIVITY = APP + "schedule.ScheduleActivity";

    // ------------------------------------------------------------ C组：launchmanager 任务拦截

    /** launchmanager 任务基类（框架类名 6.5.0/6.6.0 一致）。 */
    private static final String LAUNCH_TASK_BASE = "com.homework.launchmanager.task.Task";

    /**
     * C组任务名黑名单 —— 都是 App 自己写的任务标识字符串（6.5.0 各任务构造器
     * super("…") 逐一实读；R8 不动字符串常量，6.6.0 实测 10 个全在），
     * 不依赖任何混淆类名/方法名。
     */
    private static final String[] LAUNCH_TASK_KILL = new String[] {
            "AdvertisementSdkInitTask",   // C1  FastAd 广告聚合初始化
            "AdConfigTask",               // C2  广告配置拉取
            "OaidInitTask",               // C4  OAID 采集
            "DeviceIdTask",               // C9  设备唯一指纹
            "TrackerInitTask",            // C5  nlog.daxuesoutijiang.com 行为埋点
            "RLogInitTask",               // C6  远程日志上报
            "LoggerInitTask",             // C6  内部日志上报
            "PayTask",                    // C11 支付 SDK 初始化
            "PushInitDelayTask",          // C12 推送 SDK 延迟初始化
            "DpSdkTask",                  // C10 DProtect 风控/设备指纹
    };

    // ------------------------------------------------------------ target 声明

    private static final String NAME = "WakeUp课程表";

    @Override
    public String shortName() {
        return NAME;
    }

    @Override
    public String packageName() {
        return TARGET_PKG;
    }

    /**
     * 原 WakeUpClean 的 handleLoadPackage 内容，只是去掉了包名门禁
     * （分发已经由 FriendlySchoolHook + Targets 做完）。
     */
    @Override
    public void install(final HookContext ctx) {
        // E6/E7/L1 的 Activity.onCreate 收口点必须在 App 起 Activity 之前挂好
        hookHybridBlocker();

        // C组：launchmanager 任务拦截挂在这里（PackageReady/attach 相位）——
        // 任务实例的构造必然在 Application 初始化之后，即必然在本挂钩之后。
        installLaunchTaskKill(ctx.classLoader);

        ctx.onAppReadyWithContext((cl, context) -> installAppHooks(ctx.classLoader,
                context, TARGET_PKG.equals(ctx.processName)));
    }

    // ------------------------------------------------------- 广告门禁（E1-E3）

    /** 原来只从 attach 进来一次；合并后 attach/onCreate 两条路径都会回调，这里用原子标记保证幂等。 */
    private final AtomicBoolean appHooksInstalled = new AtomicBoolean(false);

    private void installSplashGate(ClassLoader cl, Context context, boolean mainProcess) {
        String legacy = APP + "aaa.utils.OooOOOO";
        java.lang.reflect.Method cold = Xp.findMethod(Xp.findClassIfExists(legacy, cl), "OooO0OO");
        if (cold != null && cold.getReturnType() == boolean.class
                && java.lang.reflect.Modifier.isStatic(cold.getModifiers())) {
            hookFalse(cl, legacy, "OooO0OO", "开屏广告");
            hookFalse(cl, legacy, "OooO00o", "插播广告");
            hookFalse(cl, legacy, "OooO0O0", "商城位广告");
            hookNoop(cl, APP + "schedule.home.HomeBannerController", "OooOo00",
                    new Object[0], "首页 banner");
            hookNoop(cl, APP + "manage.HomeDialogHelper", "OooOOO0",
                    new Object[] { "androidx.activity.ComponentActivity", "kotlin.jvm.functions.Function0" },
                    "首页弹窗");
            return;
        }
        if (!mainProcess) return;
        if (context == null) {
            log("开屏门禁缺少上下文，保留原行为");
            return;
        }
        try {
            long version = DexKitCache.versionCode(context);
            if (version == 572) {
                hookNoop(cl, APP + "tab.pages.main.banner.HomeBannerController", "OooOo00",
                        new Object[0], "首页 banner");
                // 只让广告弹窗查询返回空结果，保留初始化和后续回调。
                hookNoop(cl, APP + "launch.popup.HomeDialogHelper", "OooO0oO",
                        new Object[] { "androidx.activity.ComponentActivity",
                                APP + "promotion.data.dto.Bannerconf", "oO0OOoO0.OooOo00" }, "首页弹窗");
            }
            WakeUpSplashGate gate = WakeUpSplashGate.resolve(context, cl, version);
            if (gate == null) {
                log("开屏门禁暂不可用，保留原行为");
                return;
            }
            String owner = gate.method.getDeclaringClass().getName();
            if (!gate.hot.isEmpty()) hookFalse(cl, owner, gate.hot, "插播广告");
            else log("插播广告无唯一匹配");
            if (!gate.store.isEmpty()) hookFalse(cl, owner, gate.store, "商城位广告");
            else log("商城位广告无唯一匹配");
            Xp.hook(gate.method, chain -> {
                if (!gate.fromSplash()) return chain.proceed();
                logOnce("gate 开屏广告 -> false (SplashActivity)");
                return Boolean.FALSE;
            });
        } catch (Throwable t) {
            log("hook FAILED: 开屏广告 " + t);
        }
    }

    private void installAppHooks(ClassLoader cl, Context context, boolean mainProcess) {
        if (!appHooksInstalled.compareAndSet(false, true)) {
            return;
        }
        // E1 开屏广告：SplashActivity 检查 !OooO0OO() 时走它自带的 "not showAd,jumpMainPage" 分支。
        installSplashGate(cl, context, mainProcess);
        if (mainProcess) {
            installPullDownBlocker(cl);
            installAutomaticUpdateBlocker(cl);
        }

        // E7 会员专区：不单独 findAndHookMethod 加载 Activity 类（那会在 Application.attach 阶段
        // 提前装载 Compose 依赖），而是在 E6 的 Activity.onCreate 钩子里按类名判断。
        // L2 隐藏“我的”页登录卡片
        if (HIDE_LOGIN_CARD) {
            installLoginCardHider(cl);
        }

        // L3 会员/登录提示弹窗
        if (SUPPRESS_MEMBER_PROMPTS) {
            installPromptSuppressor(cl);
        }

        // V组：本地解锁外观功能（夜间/简洁/皮肤）及主题缓存持久/灰底兜底
        if (UNLOCK_APPEARANCE) {
            boolean appearanceInstalled = installAppearanceUnlock(cl);
            installSkinPersistenceHooks(cl, appearanceInstalled);
        }

        // L6/L9 顶栏图标：资源 id + 生命周期收口 + 访问器兜底 + 礼包加载器签名发现
        if (HIDE_SCHEDULE_MINE_ICON || HIDE_SCHEDULE_GIFT_ICON) {
            installScheduleTopIconHider(cl);
        }

        // L8 底栏高度
        if (RAISE_TAB_BAR) {
            installTabBarHeight(cl);
        }

        if (TRIM_LEARN_TABS) {
            installTabTrimByViewPager(cl);
        }

        // C组：底层广告子系统与隐私数据收集彻底灭活
        installSubsystemHooks(cl);
    }

    /** 关闭课表下拉推广，宿主在禁用时会重置已展开的区域。 */
    private void installPullDownBlocker(ClassLoader cl) {
        try {
            Class<?> cls = Xp.findClassIfExists(APP + "schedule.pages.main.pulldown.PullDownBehavior", cl);
            if (cls == null) {
                cls = Xp.findClass(APP + "behavior.PullDownBehavior", cl);
            }
            java.lang.reflect.Method method = cls.getDeclaredMethod("setPullDownEnabled", boolean.class);
            if (method.getReturnType() != void.class || java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                throw new NoSuchMethodException(cls.getName() + "#setPullDownEnabled(boolean)");
            }
            Xp.hook(method, chain -> {
                logOnce("gate 课表下拉推广 -> false");
                return chain.proceed(new Object[] { Boolean.FALSE });
            });
            log("hook installed: 课表下拉推广 " + cls.getName());
        } catch (Throwable t) {
            log("hook FAILED: 课表下拉推广 " + t);
        }
    }

    /** 首页自动更新任务以 null 表示没有待展示的弹窗，弹窗队列会继续处理。 */
    private void installAutomaticUpdateBlocker(ClassLoader cl) {
        try {
            String job = "HomeDialogHelper$initData$2$checkUpdateJob$1";
            Class<?> cls = Xp.findClassIfExists(APP + "launch.popup." + job, cl);
            if (cls == null) {
                cls = Xp.findClass(APP + "manage." + job, cl);
            }
            java.lang.reflect.Method method = cls.getDeclaredMethod("invokeSuspend", Object.class);
            if (method.getReturnType() != Object.class || java.lang.reflect.Modifier.isStatic(method.getModifiers())) {
                throw new NoSuchMethodException(cls.getName() + "#invokeSuspend(Object)");
            }
            Xp.hook(method, chain -> {
                logOnce("noop 自动更新提示");
                return null;
            });
            log("hook installed: 自动更新提示 " + cls.getName());
        } catch (Throwable t) {
            log("hook FAILED: 自动更新提示 " + t);
        }
    }

    /**
     * C3/C7/C8：底层广告与反作弊子系统的直挂钩（类名/方法名可读且两版本一致）。
     *
     * 原 C1/C1b/C2/C4/C5/C6/C9/C10/C11/C12（按混淆类名挂钩的启动任务）已全部退役——
     * 6.6.0 里 o0O0Ooo.o00Ooo 这个类名甚至被混淆器换给了广告渲染回调类。统一改由
     * {@link #installLaunchTaskKill} 按任务名字符串拦截（见 {@link #install}），
     * 黑名单见 {@link #LAUNCH_TASK_KILL}。
     */
    private void installSubsystemHooks(ClassLoader cl) {
        // C3: 快手反作弊武器库与僵尸进程探测彻底阻断 (WeaponHI & dg)
        try {
            Class<?> dgCls = Xp.findClassIfExists("com.kuaishou.weapon.p0.dg", cl);
            if (dgCls != null) {
                for (java.lang.reflect.Method m : dgCls.getDeclaredMethods()) {
                    Class<?> ret = m.getReturnType();
                    if (ret == String.class) {
                        Xp.hook(m, chain -> "");
                    } else if (ret == int.class || ret == Integer.class) {
                        Xp.hook(m, chain -> 0);
                    } else if (ret == java.util.Set.class) {
                        Xp.hook(m, chain -> java.util.Collections.emptySet());
                    } else if (ret == org.json.JSONObject.class) {
                        Xp.hook(m, chain -> new org.json.JSONObject());
                    } else {
                        Xp.hook(m, chain -> null);
                    }
                }
                logOnce("hook installed: C3 快手武器库 dg#allMethods 探测置空");
            }
        } catch (Throwable t) {
            log("C3 dg hook FAILED: " + t);
        }

        try {
            Class<?> weaponCls = Xp.findClassIfExists("com.kuaishou.weapon.p0.WeaponHI", cl);
            if (weaponCls != null) {
                for (java.lang.reflect.Method m : weaponCls.getDeclaredMethods()) {
                    Class<?> ret = m.getReturnType();
                    if (ret == void.class) {
                        Xp.hook(m, chain -> null);
                    } else if (ret == boolean.class || ret == Boolean.class) {
                        Xp.hook(m, chain -> Boolean.FALSE);
                    } else if (ret == String.class) {
                        Xp.hook(m, chain -> "");
                    } else {
                        Xp.hook(m, chain -> null);
                    }
                }
                logOnce("hook installed: C3 快手武器库 WeaponHI 全部方法置空");
            }
        } catch (Throwable t) {
            log("C3 WeaponHI hook FAILED: " + t);
        }

        // C7: FastAd 四大网盟聚合子入口彻底灭活 (百度, 穿山甲, 快手, 优量汇)
        hookReplaceAllNamed(cl, "com.fastad.baidu.FastAdBDManager", "initBaiduSDK", "C7 百度广告初始化");
        hookReplaceAllNamed(cl, "com.fastad.csj.FastAdCsjManager", "initCsjSDK", "C7 穿山甲广告初始化");
        hookReplaceAllNamed(cl, "com.fastad.ks.FastAdKsManager", "initKsSdk", "C7 快手广告初始化");
        hookReplaceAllNamed(cl, "com.fastad.ylh.FastAdYlhManager", "initYlhSDK", "C7 优量汇广告初始化");

        // C8: 快手原生 KsAdSDK 灭活
        try {
            Class<?> ksSdkCls = Xp.findClassIfExists("com.kwad.sdk.api.KsAdSDK", cl);
            if (ksSdkCls != null) {
                for (java.lang.reflect.Method m : ksSdkCls.getDeclaredMethods()) {
                    if ("init".equals(m.getName())) {
                        Xp.hook(m, chain -> Boolean.TRUE);
                    } else if ("start".equals(m.getName())) {
                        Xp.hook(m, chain -> null);
                    }
                }
                logOnce("hook installed: C8 KsAdSDK init/start 置空");
            }
        } catch (Throwable t) {
            log("C8 KsAdSDK hook FAILED: " + t);
        }
    }

    /**
     * C组任务拦截：launchmanager（com.homework.launchmanager，框架类名两版本一致）
     * 的每个启动任务都会把**任务名字符串**传进基类构造器——
     * Task 唯一构造器是 Task(String)，两条继承链（直接 extends Task / 经
     * OooO0o(String)→super(str)）都把名字原样传入（6.6.0 反编译实证）。
     * 所以挂 Task 的全部构造器，getArg(0) 就是任务名，proceed 前即可判定，
     * 不依赖任何混淆类名；命中黑名单再对该实例的具体类动态 no-op 其 run()。
     *
     * 挂在 install() 的 attach 相位：任务实例的构造必然在 Application 初始化之后，
     * 即必然晚于本挂钩；构造先于 run，拦截才成立。
     */
    private void installLaunchTaskKill(ClassLoader cl) {
        try {
            Class<?> taskCls = Xp.findClass(LAUNCH_TASK_BASE, cl);
            int ctorCount = Xp.hookAllConstructors(taskCls, chain -> {
                String taskName = null;
                try {
                    for (Object a : chain.getArgs().toArray()) {
                        if (a instanceof String && isKillTask((String) a)) {
                            taskName = (String) a;
                            break;
                        }
                    }
                    if (taskName == null) {
                        return chain.proceed();
                    }
                } catch (Throwable t) {
                    log("C组 task 检查 FAILED: " + t);
                    return chain.proceed();
                }
                // 先让构造完成（字段写入、内部状态就绪），再取实例挂 run()
                Object result = chain.proceed();
                try {
                    Object self = chain.getThisObject();
                    if (self != null) {
                        hookTaskRunNoop(taskName, self.getClass());
                    } else {
                        logOnce("C组 告警: 任务 " + taskName
                                + " 构造完成但拿不到实例（getThisObject=null），本条未拦截");
                    }
                } catch (Throwable t) {
                    log("C组 task kill FAILED (" + taskName + "): " + t);
                }
                return result;
            }).size();

            log("hook installed: C组 Task 构造器挂钩 " + ctorCount
                    + " 个，任务名黑名单 " + LAUNCH_TASK_KILL.length + " 项");
        } catch (Throwable t) {
            log("C组 task kill 挂钩 FAILED: " + t);
        }
    }

    /** 已挂 no-op 的任务键（任务名@类名）：重复构造不重复挂，避免 Xp.HOOKS 堆积死句柄。 */
    private final java.util.Set<String> taskKillHooked =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    /** 对具体任务类的无参 run() 挂 no-op；带 id（同 id 原子替换），重复构造不会重复挂。 */
    private void hookTaskRunNoop(String taskName, Class<?> taskClass) {
        try {
            String key = taskName + "@" + taskClass.getName();
            synchronized (taskKillHooked) {
                if (!taskKillHooked.add(key)) {
                    return;
                }
            }
            for (java.lang.reflect.Method m : taskClass.getDeclaredMethods()) {
                if (!"run".equals(m.getName()) || m.getParameterTypes().length != 0) {
                    continue;
                }
                // id 用完整键：同名任务换实现类时，同 id 挂不同方法的行为未定义
                Xp.hook(m, "C-task-kill:" + key, chain -> {
                    logOnce("C组 task kill: " + taskName + " -> " + taskClass.getName() + "#run");
                    return null;
                });
                log("hook installed: C组 " + taskName + " -> " + taskClass.getName() + "#run no-op");
                return;
            }
            log("C组 告警: " + taskName + " (" + taskClass.getName()
                    + ") 没有声明无参 run()，未拦截");
        } catch (Throwable t) {
            log("C组 task kill FAILED (" + taskName + "): " + t);
        }
    }

    private boolean isKillTask(String name) {
        for (String s : LAUNCH_TASK_KILL) {
            if (s.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * L6/L9：顶栏图标净化（简洁模式右上角“我的”scheduleMine + 顶栏礼包/营销 scheduleIcon）。
     *
     * 6.6.0 起混淆名不可再依赖（o00OO0o 这个名字已被换给 scheduleAdd），方案全部落在稳定锚点：
     *
     * 1. 资源 id：getIdentifier 解析 scheduleMine/scheduleIcon（arsc 不被 R8 重排，
     *    两版本实测都在；解析结果缓存 + 自检日志，解析为 0 出声）。
     * 2. 生命周期收口：onCreateView 返回后隐藏；onViewCreated / onResume 重隐
     *    （覆盖简洁模式切换等导致的视图重建；若真机验证发现未覆盖的原地翻回路径再补）。
     * 3. oo0O 访问器兜底（带身份核验）：6.6.0 真机实测 oo0O 返回的是
     *    scheduleImport（0x7f0908c0）而非 scheduleMine（0x7f0908c4）——早前
     *    「scheduleMine 的 Lazy 访问器」判断系误读，未核验版本因此真把导入
     *    按钮藏了（2026-10-24 设备日志实证）。现在返回视图与 scheduleMine 资源
     *    id 一致才隐藏，不一致告警跳过；下版本彻底换名时这条打「访问器不存在」。
     * 4. 礼包加载器按签名动态发现：扫 ScheduleFragment 声明方法里参数恰为
     *    (Bannerconf$HomeSourceBanner, String)、返回 void 的候选，全部 no-op。
     *    650/660 实测都恰有 1 个（650=o00O0Ooo / 660=o00oOOo）——它会在服务端 banner
     *    到达时 setVisibility(VISIBLE) 并装载 Lottie/zip，不 no-op 则图标翻回。
     *    候选数必须打日志：0 = FAILED，>1 = 告警人工核对。
     */
    private void installScheduleTopIconHider(ClassLoader cl) {
        final String cls = APP + "schedule.ScheduleFragment";
        Class<?> fragCls;
        try {
            fragCls = Xp.findClass(cls, cl);
        } catch (Throwable t) {
            log("L6/L9 FAILED: " + cls + " 类不存在——" + t);
            return;
        }

        // 1. 生命周期收口：onCreateView 返回后隐藏（首次隐藏点）
        try {
            java.lang.reflect.Method cv = Xp.findMethod(fragCls, "onCreateView",
                    android.view.LayoutInflater.class, android.view.ViewGroup.class, Bundle.class);
            if (cv == null) {
                throw new NoSuchMethodException(cls + "#onCreateView(LayoutInflater,ViewGroup,Bundle)");
            }
            Xp.hook(cv, chain -> {
                Object result = chain.proceed();
                if (result instanceof android.view.View) {
                    hideTopIcons((android.view.View) result);
                }
                return result;
            });
            log("hook installed: L6/L9 onCreateView 收口");
        } catch (Throwable t) {
            log("L6/L9 onCreateView 收口 FAILED: " + t);
        }

        // 2. onViewCreated 重隐
        try {
            java.lang.reflect.Method vc = Xp.findMethod(fragCls, "onViewCreated",
                    android.view.View.class, Bundle.class);
            if (vc == null) {
                throw new NoSuchMethodException(cls + "#onViewCreated(View,Bundle)");
            }
            Xp.hook(vc, chain -> {
                Object result = chain.proceed();
                if (chain.getArg(0) instanceof android.view.View) {
                    hideTopIcons((android.view.View) chain.getArg(0));
                }
                return result;
            });
            log("hook installed: L6/L9 onViewCreated 重隐");
        } catch (Throwable t) {
            log("L6/L9 onViewCreated 重隐 FAILED: " + t);
        }

        // 3. onResume 重隐（覆盖简洁模式切换等导致的视图重建）
        try {
            java.lang.reflect.Method rs = Xp.findMethod(fragCls, "onResume");
            if (rs == null) {
                throw new NoSuchMethodException(cls + "#onResume()");
            }
            Xp.hook(rs, chain -> {
                Object result = chain.proceed();
                try {
                    Object root = Xp.callMethod(chain.getThisObject(), "getView");
                    if (root instanceof android.view.View) {
                        hideTopIcons((android.view.View) root);
                    }
                } catch (Throwable t) {
                    logOnce("L6/L9 onResume 重隐失败: " + t);
                }
                return result;
            });
            log("hook installed: L6/L9 onResume 重隐");
        } catch (Throwable t) {
            log("L6/L9 onResume 重隐 FAILED: " + t);
        }

        // 3. oo0O 访问器兜底（失败不致命：资源 id 方案仍在）
        try {
            java.lang.reflect.Method mine = Xp.findMethod(Xp.findClass(cls, cl), "oo0O");
            if (mine == null) {
                log("L6 兜底: oo0O 访问器不存在（下版本换名了？）——资源 id 方案仍在，跳过此条");
            } else {
                Xp.hook(mine, chain -> {
                    Object result = chain.proceed();
                    if (result instanceof android.view.View) {
                        final android.view.View v = (android.view.View) result;
                        // 身份核验：oo0O 是混淆名，同名可能换给别的视图访问器；
                        // 与 scheduleMine 资源 id 一致才隐藏，否则告警跳过（防静默藏掉功能按钮）
                        int id = mineIconId;
                        if (id <= 0) { // 与主路径 hideTopIconById 同款重试语义
                            id = v.getResources().getIdentifier(
                                    MINE_RES_NAME, "id", v.getContext().getPackageName());
                            mineIconId = id;
                            if (id != 0) {
                                log("L6/L9 自检: " + MINE_RES_NAME + " id=0x"
                                        + Integer.toHexString(id));
                            }
                        }
                        if (id == 0) {
                            logOnce("L6 兜底: scheduleMine id 解析为 0，无法核验 oo0O 返回视图身份，本条不隐藏");
                        } else if (v.getId() == id) {
                            v.setVisibility(android.view.View.GONE);
                            v.post(new Runnable() {
                                @Override
                                public void run() {
                                    v.setVisibility(android.view.View.GONE);
                                }
                            });
                            logOnce("L6 hit: oo0O 访问器兜底（id 已核验=scheduleMine）-> GONE");
                        } else {
                            logOnce("L6 告警: oo0O 返回视图 id=0x" + Integer.toHexString(v.getId())
                                    + " ≠ scheduleMine(0x" + Integer.toHexString(id)
                                    + ")，疑似同名换人，跳过隐藏");
                        }
                    }
                    return result;
                });
                log("hook installed: L6 oo0O 访问器兜底");
            }
        } catch (Throwable t) {
            log("L6 oo0O 兜底 FAILED: " + t);
        }

        // 4. 礼包加载器：签名 (HomeSourceBanner, String) -> void 动态发现
        try {
            Class<?> bannerItem = Xp.findClass(APP + "aaa.model.Bannerconf$HomeSourceBanner", cl);
            int candidates = 0;
            StringBuilder names = new StringBuilder();
            for (java.lang.reflect.Method m : fragCls.getDeclaredMethods()) {
                Class<?>[] pt = m.getParameterTypes();
                if (m.getReturnType() != void.class || pt.length != 2
                        || pt[0] != bannerItem || pt[1] != String.class) {
                    continue;
                }
                final String methodName = m.getName();
                Xp.hook(m, chain -> {
                    logOnce("L9 hit: 礼包加载器 no-op（" + methodName + "）");
                    return null;
                });
                candidates++;
                names.append(methodName).append(' ');
            }
            if (candidates == 1) {
                log("hook installed: L9 礼包加载器动态发现（1 候选: " + names + "）");
            } else if (candidates == 0) {
                log("L9 hook FAILED: 签名 (HomeSourceBanner, String)→void 零候选——图标会被服务端 banner 翻回");
            } else {
                log("L9 告警: 礼包加载器签名命中 " + candidates + " 个候选（" + names
                        + "）已全部 no-op，需人工核对是否误伤");
            }
        } catch (Throwable t) {
            log("L9 礼包加载器发现 FAILED: " + t);
        }
    }

    /** 两个顶栏图标各按自己的开关隐藏。 */
    private void hideTopIcons(android.view.View root) {
        if (root == null) {
            return;
        }
        if (HIDE_SCHEDULE_MINE_ICON) {
            hideTopIconById(root, MINE_RES_NAME);
        }
        if (HIDE_SCHEDULE_GIFT_ICON) {
            hideTopIconById(root, GIFT_RES_NAME);
        }
    }

    /** 按资源名取缓存 id（没解析过则解析 + 自检日志），在 root 子树里 GONE。 */
    private void hideTopIconById(android.view.View root, String resName) {
        try {
            boolean isMine = MINE_RES_NAME.equals(resName);
            int id = isMine ? mineIconId : giftIconId;
            if (id <= 0) {
                id = root.getResources().getIdentifier(
                        resName, "id", root.getContext().getPackageName());
                if (isMine) {
                    mineIconId = id;
                } else {
                    giftIconId = id;
                }
                if (id == 0) {
                    logOnce("L6/L9 自检: 资源 id " + resName + " 解析为 0（资源名变了？）");
                    return;
                }
                log("L6/L9 自检: " + resName + " id=0x" + Integer.toHexString(id));
            }
            android.view.View v = root.findViewById(id);
            if (v != null && v.getVisibility() != android.view.View.GONE) {
                v.setVisibility(android.view.View.GONE);
                logOnce("L6/L9 hit: " + resName + " -> GONE");
            }
        } catch (Throwable t) {
            logOnce("L6/L9 FAILED (" + resName + "): " + t);
        }
    }

    /**
     * L8：挂钩底栏的 insets 监听器，把 44dp 换成 TAB_BAR_MIN_HEIGHT_DP。
     * inset 用“当前高度 - 44dp”反推，然后算绝对值，所以重复触发安全。
     */
    private void installTabBarHeight(ClassLoader cl) {
        final String listenerCls = APP + "widget.MainAiTitleTabView$OooO0OO";
        try {
            Class<?> listener = Xp.findClass(listenerCls, cl);
            Class<?> viewCls = Xp.findClass("android.view.View", cl);
            Class<?> insetsCls = Xp.findClass("androidx.core.view.WindowInsetsCompat", cl);
            java.lang.reflect.Method m = Xp.findMethod(listener, "onApplyWindowInsets",
                    viewCls, insetsCls);
            if (m == null) {
                throw new NoSuchMethodException(listenerCls + "#onApplyWindowInsets");
            }
            Xp.hook(m, chain -> {
                Object result = chain.proceed();
                if (!(chain.getArg(0) instanceof android.view.View)) {
                    return result;
                }
                android.view.View v = (android.view.View) chain.getArg(0);
                android.view.ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp == null || lp.height <= 0) {
                    return result;
                }
                float density = v.getResources().getDisplayMetrics().density;
                int original = Math.round(TAB_BAR_ORIGINAL_DP * density);
                // 保住 app 自己的导航栏 inset 处理
                int inset = Math.max(0, lp.height - original);
                int target = Math.round(TAB_BAR_MIN_HEIGHT_DP * density) + inset;
                if (lp.height != target) {
                    lp.height = target;
                    v.setLayoutParams(lp);
                }
                // 只把高度改了的话，tab 文字会停在顶部的 44dp 里、下面留白。
                // 底栏内部是 ConstraintLayout（实测），在它里面把子视图 height 改成
                // MATCH_PARENT 语义会变成 MATCH_CONSTRAINT，需要拓扑约束配合，风险大。
                // 所以不动布局，只给 TextView 加一个垂直位移，把文字推到居中。
                v.post(new Runnable() {
                    @Override
                    public void run() {
                        int shift = (target - original) / 2;
                        int n = shiftTexts(v, shift);
                        logOnce("L8 子视图处理: 找到 " + n + " 个 TextView，位移 "
                                + shift + "px | 底栏=" + v.getHeight() + "px");
                    }
                });
                logOnce("L8 hit: 底栏 " + TAB_BAR_ORIGINAL_DP + "dp+inset(" + inset
                        + "px) -> " + TAB_BAR_MIN_HEIGHT_DP + "dp+inset = "
                        + lp.height + "px");
                return result;
            });
            logOnce("hook installed: L8 " + listenerCls + "#onApplyWindowInsets");
        } catch (Throwable t) {
            log("L8 hook FAILED: " + t);
        }
    }

    /**
     * 把底栏里的 TextView 往下移 shift 像素，使文字在加高后的条里垂直居中。
     * 用 translationY 而不是 LayoutParams：不参与布局计算，不会把 ConstraintLayout
     * 的约束拓扑弄乱，也不影响背景/marker 的 ImageView（它们不是 TextView）。
     * 返回碰到的 TextView 个数，供日志验证。
     */
    private int shiftTexts(android.view.View root, int shift) {
        if (shift == 0 || !(root instanceof android.view.ViewGroup)) {
            return 0;
        }
        int n = 0;
        android.view.ViewGroup g = (android.view.ViewGroup) root;
        for (int i = 0; i < g.getChildCount(); i++) {
            android.view.View c = g.getChildAt(i);
            if (c instanceof android.widget.TextView) {
                c.setTranslationY(shift);
                n++;
            }
            if (c instanceof android.view.ViewGroup) {
                n += shiftTexts(c, shift);
            }
        }
        return n;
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
            log("L7 FAILED: " + t);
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
            Xp.hook(m, chain -> {
                Object self = chain.getThisObject();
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
            log("L3 hook FAILED: " + t);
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
    private void hookHybridBlocker() {
        try {
            java.lang.reflect.Method m = Xp.findMethod(Activity.class, "onCreate", Bundle.class);
            if (m == null) {
                throw new NoSuchMethodException("android.app.Activity#onCreate(Bundle)");
            }
            Xp.hook(m, chain -> {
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
                        && (APP + "settings.ScheduleNotifyActivity").equals(cls)) {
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
                logOnce("E6 hit: BLOCK " + cls + " -> " + url);
                if (TOAST_ON_BLOCK) {
                    toast(act, TOAST_TEXT);
                }
                act.finish();
                return result;
            });
            log("hook installed: E6/E7/L1 Activity.onCreate 收口点");
        } catch (Throwable t) {
            log("E6/E7/L1 hook FAILED: " + t);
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
    private void installLoginCardHider(ClassLoader cl) {
        String cls = APP + "aaa.widget.MineNewUserLoginView";
        for (String m : new String[] { "refreshLoginUI", "refreshUnLoginUI" }) {
            try {
                Class<?> viewCls = Xp.findClass(cls, cl);
                java.lang.reflect.Method target = Xp.findMethod(viewCls, m);
                if (target == null) {
                    throw new NoSuchMethodException(cls + "#" + m);
                }
                Xp.hook(target, chain -> {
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
                log("L2 hook FAILED: " + m + " : " + t);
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

    // ------------------------------------------- V组：本地解锁外观功能

    /**
     * V组安装：先把 V1–V5 的方法**全部查齐**，再装；任何一项查不到就一条都不装。
     *
     * 为什么必须先查齐：V2/V4 是“读本地键”、V3/V5 是“写本地键”、V1 是门禁。只装上其中一半
     * （例如读接管了、写没装）就会停在“读数取自本地、写数落回账号键”的不配对状态，而且日志上
     * 完全看不出来 —— 这正是本轮修掉的缺陷。
     *
     * 安装顺序：存储读写（V2–V5）在前，V1 在后。V1 一旦生效，夜间/简洁/皮肤会立刻走“已登录”
     * 分支；此时若存储接管没装上，切换结果就写进没人读的账号键。任一步抛错则撤销本组本次已装的
     * 全部 hook 并逐条记录；其他广告/界面 hook 不受影响。
     */
    private boolean installAppearanceUnlock(ClassLoader cl) {
        final java.lang.reflect.Method mIsVip;
        final java.lang.reflect.Method mReadDark;
        final java.lang.reflect.Method mWriteDark;
        final java.lang.reflect.Method mReadSimple;
        final java.lang.reflect.Method mWriteSimple;
        try {
            Class<?> vipCls = Xp.findClass(APP + "aaa.utils.o00O0000", cl);
            Class<?> spuCls = Xp.findClass(APP + "utils.ScheduleSpUtils", cl);
            mIsVip = Xp.findMethod(vipCls, "OooOOO0");
            mReadDark = Xp.findMethod(spuCls, "OooO0Oo");
            mWriteDark = Xp.findMethod(spuCls, "OooO0oo", int.class);
            mReadSimple = Xp.findMethod(spuCls, "OooO0o");
            mWriteSimple = Xp.findMethod(spuCls, "OooO", boolean.class);
        } catch (Throwable t) {
            log("V组未安装：查方法失败，一条都不装（保持原逻辑）: " + t);
            return false;
        }
        StringBuilder missing = new StringBuilder();
        if (mIsVip == null) {
            missing.append(" o00O0000#OooOOO0");
        }
        if (mReadDark == null) {
            missing.append(" ScheduleSpUtils#OooO0Oo");
        }
        if (mWriteDark == null) {
            missing.append(" ScheduleSpUtils#OooO0oo(int)");
        }
        if (mReadSimple == null) {
            missing.append(" ScheduleSpUtils#OooO0o");
        }
        if (mWriteSimple == null) {
            missing.append(" ScheduleSpUtils#OooO(boolean)");
        }
        if (missing.length() > 0) {
            log("V组未安装：缺少" + missing + "，一条都不装（保持原逻辑）");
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

            // V1 最后装：本地放行会员判断
            installed.add(Xp.hook(mIsVip, chain -> {
                logOnce("V1 hit: isVip -> true");
                return Boolean.TRUE;
            }));
            log("hook installed: V1 会员门禁 o00O0000#OooOOO0 -> true");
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

    // -------------------------------- V6/V7：会员主题缓存持久化与加载失败灰底兜底

    /**
     * 修复开启 V1 会员解锁后“隔很久启动画面发暗灰（并非深色模式）”的根因：
     * 1) V6：应用皮肤与读取 TableConfig 时，将 Glide 临时目录（/cache/glide/ 等）内的壁纸文件
     *    原子复制到 App 持久目录 files/fs_skins/。设置皮肤时保存持久路径；
     *    读取历史配置时只返回持久路径，避免覆盖期间发生的新设置。
     * 2) V7：按框架基类 Glide CustomTarget 动态发现 ScheduleFragment 的背景加载目标，
     *    在非深色模式下拦截其 onLoadFailed 写死 -7829368 (#888888) 灰块的逻辑，
     *    改为恢复官方浅色默认背景 main_gradient_background（兜底纯白）。
     */
    private void installSkinPersistenceHooks(ClassLoader cl, boolean appearanceInstalled) {
        if (cl == null) {
            logOnce("V6/V7 未安装：ClassLoader 为空");
            return;
        }
        hookSkinPathSetter(cl, CLS_SKIN_BEAN, METHOD_SET_BG_LOCAL,
                "V6 SkinBean 缓存路径持久化");
        hookSkinPathSetter(cl, CLS_TABLE_CONFIG, METHOD_SET_BACKGROUND,
                "V6 TableConfig 背景写入持久化");
        hookTableConfigGetBackground(cl);
        if (appearanceInstalled) {
            hookScheduleBgLoadFailed(cl);
        }
    }

    private void hookSkinPathSetter(ClassLoader cl, String className, String methodName,
            final String label) {
        try {
            Class<?> targetCls = Xp.findClass(className, cl);
            java.lang.reflect.Method m = Xp.findMethod(targetCls, methodName, String.class);
            if (m == null) {
                throw new NoSuchMethodException(className + "#" + methodName + "(String)");
            }
            Xp.hook(m, chain -> {
                Object arg0 = chain.getArg(0);
                if (arg0 instanceof String) {
                    String raw = (String) arg0;
                    if (isCacheSkinPath(raw)) {
                        String persisted = persistCacheSkinFile(raw, appFilesDir());
                        if (!raw.equals(persisted)) {
                            logOnce("V6 hit: " + label + " -> " + persisted);
                            return chain.proceed(new Object[] { persisted });
                        }
                    }
                }
                return chain.proceed();
            });
            log("hook installed: " + label);
        } catch (Throwable t) {
            log(label + " hook FAILED: " + t);
        }
    }

    private void hookTableConfigGetBackground(ClassLoader cl) {
        try {
            Class<?> tcCls = Xp.findClass(CLS_TABLE_CONFIG, cl);
            java.lang.reflect.Method m = Xp.findMethod(tcCls, METHOD_GET_BACKGROUND);
            if (m == null) {
                throw new NoSuchMethodException(CLS_TABLE_CONFIG + "#" + METHOD_GET_BACKGROUND + "()");
            }
            Xp.hook(m, chain -> {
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
                    logOnce("V6 hit: 历史主题缓存已迁移 -> " + healed);
                }
                return healed;
            });
            log("hook installed: V6 TableConfig#getBackground 缓存自愈");
        } catch (Throwable t) {
            log("V6 TableConfig#getBackground hook FAILED: " + t);
        }
    }

    private void hookScheduleBgLoadFailed(ClassLoader cl) {
        try {
            final Class<?> fragCls = Xp.findClass(CLS_SCHEDULE_FRAGMENT, cl);
            Class<?> customTargetCls = Xp.findClass(CLS_GLIDE_CUSTOM_TARGET, cl);
            Class<?> hintCls = Xp.findClassIfExists(CLS_SCHEDULE_BG_TARGET_HINT, cl);
            List<Class<?>> candidates = findScheduleBgTargetClasses(fragCls, customTargetCls, hintCls);
            if (candidates.isEmpty()) {
                throw new ClassNotFoundException(
                        "未在 ScheduleFragment 中找到 Glide CustomTarget 子类");
            }
            if (candidates.size() > 1) {
                log("V7 未安装：无法在 " + candidates.size() + " 个 CustomTarget 中确定背景目标");
                return;
            }
            Class<?> targetCls = candidates.get(0);
            // 只挂目标自己的回调，避免将继承自 Glide 的共享实现挂到所有图片请求上。
            java.lang.reflect.Method onFailed = targetCls.getDeclaredMethod(
                    METHOD_ON_LOAD_FAILED, Drawable.class);
            Xp.hook(onFailed, chain -> handleScheduleBgLoadFailed(chain, fragCls));
            log("hook installed: V7 主题图加载失败灰底拦截 (" + targetCls.getSimpleName() + ")");
        } catch (Throwable t) {
            log("V7 主题图灰底拦截 hook FAILED: " + t);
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

    // ------------------------------------------- 第二阶段：剪标签（由 TRIM_LEARN_TABS 控制，当前启用）

    // 历史上这里还有一条“按 adapter 混淆类名 + 构造器形状”的快路径。已于 2026-11-03 删除：
    // 它比框架锚点先执行，删掉“我的”后把列表从 4 项缩到 3 项，直接造成 setAdapter 路径的
    // 长度门禁失效，“学习”因此漏删（6.7.0 真机复现）。两条路径互相踩，只能留一条——
    // 而类名每版都被 R8 重排（6.5.0 o0O0OOoo.OooOOO / 6.6.0 o0OO00Oo.OooOOO0 /
    // 6.7.0 o0OOoO0o.o00oO0o），留它就得每次升级改代码，与“不追类名”的目标相反。
    // 现在唯一路径是下面的 installTabTrimByViewPager。

    // ------------------------------------- 框架锚点：ViewPager.setAdapter（跨版本稳定）

    /**
     * 标签裁剪的稳定路径：挂 {@code androidx.viewpager.widget.ViewPager#setAdapter}。
     *
     * 为什么换到这个锚点：6.5.0 → 6.6.0 → 6.7.0 连续三个大版本，adapter 类名
     * （o0O0OOoo.OooOOO / o0OO00Oo.OooOOO0 / o0OOoO0o.o00oO0o）与 tab 项类名全被 R8
     * 重排，按名挂钩是必输的；而 setAdapter 是 androidx 框架 API，R8 不动框架签名。
     * 三个版本的 ScheduleActivity.onCreate 都是 {@code new <adapter>(fm, list)} 之后
     * 紧接 {@code NoScrollViewPager.setAdapter(...)}，且 NoScrollViewPager 未 override
     * setAdapter（只 override setCurrentItem/setNoScroll/触摸），子类实例调用照样命中。
     *
     * 判定见 {@link TabTrimPolicy}：标题 > Fragment 类名 > 位置，三道任一命中即删。
     */
    private void installTabTrimByViewPager(ClassLoader cl) {
        Class<?> vpCls = Xp.findClassIfExists("androidx.viewpager.widget.ViewPager", cl);
        Class<?> paCls = Xp.findClassIfExists("androidx.viewpager.widget.PagerAdapter", cl);
        if (vpCls == null || paCls == null) {
            log("标签裁剪(ViewPager): 框架类不可用（vp=" + vpCls + ", pa=" + paCls + "）");
            return;
        }
        java.lang.reflect.Method setAdapter = Xp.findMethod(vpCls, "setAdapter", paCls);
        if (setAdapter == null) {
            log("标签裁剪(ViewPager): setAdapter(PagerAdapter) 未找到");
            return;
        }
        try {
            Xp.hook(setAdapter, chain -> {
                try {
                    Object arg0 = chain.getArgs().isEmpty() ? null : chain.getArgs().get(0);
                    trimTabAdapter(chain.getThisObject(), arg0);
                } catch (Throwable t) {
                    // 裁剪是锦上添花，绝不能把宿主自己的 setAdapter 拖崩
                    logOnce("标签裁剪(ViewPager): 裁剪异常 " + t);
                }
                return chain.proceed();
            });
            logOnce("hook installed: 标签裁剪 ViewPager.setAdapter（框架锚点）");
        } catch (Throwable t) {
            log("标签裁剪(ViewPager): 挂载失败 " + t);
        }
    }

    /**
     * 就地裁剪 adapter 持有的 tab 列表。
     *
     * 前置门禁（防误伤）：
     *   1) adapter 必须持有 List 字段 —— CalendarFragment 里那个日期 ViewPager 的 adapter 是
     *      {@code <init>(FragmentManager, int)}、字段是 int + Fragment，无 List 字段，自动排除；
     *   2) 列表长度 ≥ 3 —— 底栏至少是「课表 / 日程 / 学习」三项（6.7.0 实测 4 项）。
     * 广告 SDK（kwad interstitial）与图片浏览页的 ViewPager 不满足这两条。
     */
    private void trimTabAdapter(Object viewPager, Object adapter) {
        if (adapter == null) {
            return;
        }
        java.util.List<Object> items = findListField(adapter);
        if (items == null) {
            // 不持有 List 字段：日期翻页 / 广告 / 图片浏览的 adapter，正常跳过
            return;
        }
        if (items.size() < 3) {
            // 空列表是广告 / 图片浏览 adapter 未装载时的常态，不吐日志；
            // 1~2 项才值得提醒（可能是 App 改了底栏结构）。
            if (!items.isEmpty()) {
                logOnce("标签裁剪: 跳过 ViewPager（列表仅 " + items.size() + " 项）");
            }
            return;
        }
        int n = items.size();
        java.util.List<java.util.List<String>> candidates =
                new java.util.ArrayList<java.util.List<String>>(n);
        for (int i = 0; i < n; i++) {
            // tab 项形如 ("learn", "学习", Fragment)：两个字符串都在字段里，
            // 而 6.7.0 的 getPageTitle() 直接返回 null，所以以字段扫描为主。
            java.util.List<String> cands = tabItemStrings(items.get(i));
            String pageTitle = pageTitleAt(adapter, i);
            if (pageTitle != null && !cands.contains(pageTitle)) {
                cands.add(pageTitle);
            }
            candidates.add(cands);
        }
        // 标题判据优先：命中就不碰 getItem —— PagerAdapter#getItem 会真的构造 Fragment
        // （工厂里可能读 Context/SP/注册监听），而我们只需要类名。6.5.0–6.7.0 三个版本的
        // tab 项都带「学习」/「我的」字符串，正常路径永远走不到下面的兜底分支。
        int[] drop = TabTrimPolicy.decide(candidates, null, REMOVED_TAB_TITLES, REMOVED_TABS, false);
        boolean byTitle = drop.length > 0;
        java.util.List<String> fragments = null;
        if (!byTitle) {
            fragments = new java.util.ArrayList<String>(n);
            for (int i = 0; i < n; i++) {
                fragments.add(fragmentClassAt(adapter, i));
            }
            drop = TabTrimPolicy.decide(candidates, fragments, REMOVED_TAB_TITLES, REMOVED_TABS,
                    isScheduleActivity(viewPager));
        }
        if (drop.length == 0) {
            // 列表非空却没命中：要么底栏结构变了，要么这不是底栏。留一行可诊断的痕迹，
            // 否则「hook installed 但无 tab removed」无法区分原因。
            if (!items.isEmpty()) {
                logOnce("标签裁剪: 未命中（" + n + " 项，宿主 " + hostName(viewPager) + "）");
            }
            return;
        }
        // 从后往前删，避免下标漂移
        for (int k = drop.length - 1; k >= 0; k--) {
            int idx = drop[k];
            if (idx < 0 || idx >= items.size()) {
                continue;
            }
            logOnce("tab removed: cands=" + candidates.get(idx)
                    + (fragments == null ? "" : " frag=" + fragments.get(idx))
                    + " @index " + idx + (byTitle ? "（标题判据）" : "（兜底判据）"));
            items.remove(idx);
        }
        logOnce("标签裁剪完成: " + n + " -> " + items.size() + " 项");
    }

    /**
     * 取一个 tab 项对象里所有 String 实例字段的值。
     *
     * 不调 {@code OooO0O0()} / {@code OooO0OO()} 这类混淆方法名，也不靠 getPageTitle
     * （6.7.0 直接返回 null）——只按字段类型扫描。tab 项字段固定是
     * {@code String id + String 显示名 + Fragment}，所以能拿到 "learn" 与 "学习" 两个值。
     */
    private java.util.List<String> tabItemStrings(Object item) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        if (item == null) {
            return out;
        }
        try {
            for (Class<?> c = item.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (f.getType() != String.class) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object v = f.get(item);
                    if (v instanceof String) {
                        out.add((String) v);
                    }
                }
            }
        } catch (Throwable ignored) {
            // 字段不可读就当没有候选，交由类名/位置判据
        }
        return out;
    }

    /** 取 adapter 里第一个 List 类型实例字段的值（字段名被混淆，按类型找）。 */
    private java.util.List<Object> findListField(Object adapter) {
        try {
            for (Class<?> c = adapter.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (java.lang.reflect.Field f : c.getDeclaredFields()) {
                    if (!java.util.List.class.isAssignableFrom(f.getType())) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object v = f.get(adapter);
                    if (v instanceof java.util.List) {
                        @SuppressWarnings("unchecked")
                        java.util.List<Object> l = (java.util.List<Object>) v;
                        return l;
                    }
                }
            }
        } catch (Throwable ignored) {
            // 字段不可读就当没有，调用方原样放行
        }
        return null;
    }

    /** {@code PagerAdapter.getPageTitle(i)} 的字符串形式；取不到返回 null。 */
    private String pageTitleAt(Object adapter, int index) {
        try {
            java.lang.reflect.Method m = Xp.findMethod(adapter.getClass(), "getPageTitle", int.class);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            Object v = m.invoke(adapter, index);
            return v == null ? null : v.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** {@code PagerAdapter.getItem(i)} 的类名；取不到返回 null。 */
    private String fragmentClassAt(Object adapter, int index) {
        try {
            java.lang.reflect.Method m = Xp.findMethod(adapter.getClass(), "getItem", int.class);
            if (m == null) {
                return null;
            }
            m.setAccessible(true);
            Object v = m.invoke(adapter, index);
            return v == null ? null : v.getClass().getName();
        } catch (Throwable t) {
            return null;
        }
    }

    /** ViewPager 宿主 Activity 的类名，仅用于诊断日志。 */
    private String hostName(Object viewPager) {
        try {
            java.lang.reflect.Method getCtx = Xp.findMethod(viewPager.getClass(), "getContext");
            if (getCtx == null) {
                return "?";
            }
            Object ctx = getCtx.invoke(viewPager);
            for (int guard = 0; ctx != null && guard < 8; guard++) {
                if (ctx instanceof android.app.Activity) {
                    return ctx.getClass().getName();
                }
                if (ctx instanceof android.content.ContextWrapper) {
                    ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
                } else {
                    break;
                }
            }
        } catch (Throwable ignored) {
            // 诊断日志取不到宿主就算了，不影响裁剪
        }
        return "?";
    }

    /** ViewPager 的 context 是否就是底栏宿主 Activity（沿 ContextWrapper 链上找）。 */
    private boolean isScheduleActivity(Object viewPager) {
        try {
            java.lang.reflect.Method getCtx = Xp.findMethod(viewPager.getClass(), "getContext");
            if (getCtx == null) {
                return false;
            }
            Object ctx = getCtx.invoke(viewPager);
            for (int guard = 0; ctx != null && guard < 8; guard++) {
                if (SCHEDULE_ACTIVITY.equals(ctx.getClass().getName())) {
                    return true;
                }
                if (ctx instanceof android.content.ContextWrapper) {
                    ctx = ((android.content.ContextWrapper) ctx).getBaseContext();
                } else {
                    break;
                }
            }
        } catch (Throwable ignored) {
            // 拿不到 context 就不做位置兜底，宁可少删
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

    /** 只打一次的消息，用于高频命中路径。 */

}
