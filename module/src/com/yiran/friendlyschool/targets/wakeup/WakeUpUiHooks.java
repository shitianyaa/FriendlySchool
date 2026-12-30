package com.yiran.friendlyschool.targets.wakeup;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.HookRegistry;
import com.yiran.friendlyschool.core.Xp;
import static com.yiran.friendlyschool.targets.wakeup.WakeUpTarget.APP;

/** 按资源核验课表顶栏，按旧版和 6.8.2 各自的布局调整底栏。 */
final class WakeUpUiHooks extends HookGroup {
    WakeUpUiHooks() {
        super(WakeUpTarget.NAME);
    }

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

    void install(ClassLoader cl, WakeUpCompatibility layout) {
        if (TRIM_LEARN_TABS) installFeature("底栏精简", () -> installTabTrimByViewPager(cl, layout));
        if (!layout.known()) return;
        if (HIDE_SCHEDULE_MINE_ICON || HIDE_SCHEDULE_GIFT_ICON)
            installFeature("课表顶栏", () -> installScheduleTopIconHider(cl, layout));
        if (RAISE_TAB_BAR) installFeature("底栏高度", () -> installTabBarHeight(cl, layout));
    }

    private void installScheduleTopIconHider(ClassLoader cl, WakeUpCompatibility layout) {
        final String cls = layout.fragment;
        Class<?> fragCls;
        try {
            fragCls = Xp.findClass(cls, cl);
        } catch (Throwable t) {
            failed("L6/L9 FAILED: " + cls + " 类不存在——" + t);
            return;
        }

        // 1. 生命周期收口：onCreateView 返回后隐藏（首次隐藏点）
        try {
            java.lang.reflect.Method cv = Xp.findMethod(fragCls, "onCreateView",
                    android.view.LayoutInflater.class, android.view.ViewGroup.class, Bundle.class);
            if (cv == null) {
                throw new NoSuchMethodException(cls + "#onCreateView(LayoutInflater,ViewGroup,Bundle)");
            }
            hook(cv, chain -> {
                Object result = chain.proceed();
                if (!fragCls.isInstance(chain.getThisObject())) return result;
                if (result instanceof android.view.View) {
                    hideTopIcons((android.view.View) result);
                }
                return result;
            });
            log("hook installed: L6/L9 onCreateView 收口");
        } catch (Throwable t) {
            failed("L6/L9 onCreateView 收口 FAILED: " + t);
        }

        // 2. onViewCreated 重隐
        try {
            java.lang.reflect.Method vc = Xp.findMethod(fragCls, "onViewCreated",
                    android.view.View.class, Bundle.class);
            if (vc == null) {
                throw new NoSuchMethodException(cls + "#onViewCreated(View,Bundle)");
            }
            hook(vc, chain -> {
                Object result = chain.proceed();
                if (!fragCls.isInstance(chain.getThisObject())) return result;
                if (chain.getArg(0) instanceof android.view.View) {
                    android.view.View root = (android.view.View) chain.getArg(0);
                    hideTopIcons(root);
                    // 7.0 在数据到达后会重新显示空的礼包占位。仅监听本页的目标视图。
                    if (layout == WakeUpCompatibility.V590 && HIDE_SCHEDULE_GIFT_ICON && giftIconId > 0) {
                        android.view.View gift = root.findViewById(giftIconId);
                        if (gift != null) gift.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                            if (v.getVisibility() != android.view.View.GONE) {
                                v.setVisibility(android.view.View.GONE);
                                logOnce("L9 hit: 移除顶栏推广占位");
                            }
                        });
                    }
                }
                return result;
            });
            log("hook installed: L6/L9 onViewCreated 重隐");
        } catch (Throwable t) {
            failed("L6/L9 onViewCreated 重隐 FAILED: " + t);
        }

        // 3. onResume 重隐（覆盖简洁模式切换等导致的视图重建）
        try {
            java.lang.reflect.Method rs = Xp.findMethod(fragCls, "onResume");
            if (rs == null) {
                throw new NoSuchMethodException(cls + "#onResume()");
            }
            hook(rs, chain -> {
                Object result = chain.proceed();
                if (!fragCls.isInstance(chain.getThisObject())) return result;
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
            failed("L6/L9 onResume 重隐 FAILED: " + t);
        }

        if (!HIDE_SCHEDULE_GIFT_ICON) return;
        try {
            Class<?> banner = Xp.findClass(layout.banner, cl);
            java.lang.reflect.Method loader = null;
            for (java.lang.reflect.Method method : fragCls.getDeclaredMethods()) {
                if (method.getReturnType() != void.class || !java.util.Arrays.equals(
                        method.getParameterTypes(), new Class<?>[]{banner, String.class})) continue;
                if (loader != null) {
                    failed("顶栏推广加载器不唯一，仅按资源隐藏");
                    return;
                }
                loader = method;
            }
            if (loader == null) {
                failed("顶栏推广加载器未找到，仅按资源隐藏");
                return;
            }
            hook(loader, chain -> {
                logOnce("hit: 顶栏推广加载器");
                return null;
            });
            logOnce("hook installed: 顶栏推广 " + loader.getName());
        } catch (Throwable t) {
            failed("顶栏推广解析失败 " + t.getClass().getSimpleName());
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

    /** 7.0.0 给底栏本身设固定高度，系统栏间距由父布局处理。 */
    private void installFixedTabHeight(ClassLoader cl) {
        try {
            Class<?> tabs = Xp.findClass(APP + "tab.pages.main.MainAiTitleTabView", cl);
            java.lang.reflect.Method load = HookRegistry.declared(tabs, "loadTabs", void.class, java.util.List.class);
            hook(load, chain -> {
                Object result = chain.proceed();
                android.view.View view = (android.view.View) chain.getThisObject();
                view.post(() -> {
                    try {
                        float density = view.getResources().getDisplayMetrics().density;
                        int initial = Math.round(TAB_BAR_ORIGINAL_DP * density);
                        int target = Math.round(TAB_BAR_MIN_HEIGHT_DP * density);
                        android.view.ViewGroup.LayoutParams params = view.getLayoutParams();
                        if (params == null || (Math.abs(params.height - initial) > 1 && params.height != target)) {
                            logOnce("底栏高度与预期不符，保留当前布局");
                            return;
                        }
                        if (params.height != target) {
                            params.height = target;
                            view.setLayoutParams(params);
                        }
                        // 移动整条标签容器，使触控区跟随文字，避免文字被原高度裁剪。
                        int id = view.getResources().getIdentifier("ll_tab", "id", view.getContext().getPackageName());
                        android.view.View row = id == 0 ? null : view.findViewById(id);
                        if (row instanceof android.widget.LinearLayout && row.getLayoutParams() != null
                                && Math.abs(row.getLayoutParams().height - initial) <= 1) {
                            row.setTranslationY((target - initial) / 2f);
                            logOnce("L8 hit: 底栏 " + target + "px 标签已居中");
                        } else logOnce("底栏标签容器未匹配");
                    } catch (Throwable t) {
                        logOnce("底栏布局调整失败 " + t.getClass().getSimpleName());
                    }
                });
                return result;
            });
        } catch (Throwable t) {
            failed("底栏 loadTabs 不可用 " + t.getClass().getSimpleName());
        }
    }

    /**
     * L8：挂钩底栏的 insets 监听器，把 44dp 换成 TAB_BAR_MIN_HEIGHT_DP。
     * inset 用“当前高度 - 44dp”反推，然后算绝对值，所以重复触发安全。
     */
    private void installTabBarHeight(ClassLoader cl, WakeUpCompatibility layout) {
        if (layout == WakeUpCompatibility.V590) {
            installFixedTabHeight(cl);
            return;
        }
        final String listenerCls = layout.insets;
        try {
            Class<?> listener = Xp.findClass(listenerCls, cl);
            Class<?> viewCls = Xp.findClass("android.view.View", cl);
            Class<?> insetsCls = Xp.findClass("androidx.core.view.WindowInsetsCompat", cl);
            java.lang.reflect.Method m = HookRegistry.declared(listener, "onApplyWindowInsets", insetsCls,
                    viewCls, insetsCls);
            if (m == null) {
                throw new NoSuchMethodException(listenerCls + "#onApplyWindowInsets");
            }
            hook(m, chain -> {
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
                        int shift = (target - inset - original) / 2;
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
            failed("L8 hook FAILED: " + t);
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
    private void installTabTrimByViewPager(ClassLoader cl, WakeUpCompatibility layout) {
        Class<?> vpCls = Xp.findClassIfExists("androidx.viewpager.widget.ViewPager", cl);
        Class<?> paCls = Xp.findClassIfExists("androidx.viewpager.widget.PagerAdapter", cl);
        if (vpCls == null || paCls == null) {
            failed("标签裁剪(ViewPager): 框架类不可用（vp=" + vpCls + ", pa=" + paCls + "）");
            return;
        }
        java.lang.reflect.Method setAdapter = Xp.findMethod(vpCls, "setAdapter", paCls);
        if (setAdapter == null) {
            failed("标签裁剪(ViewPager): setAdapter(PagerAdapter) 未找到");
            return;
        }
        try {
            hook(setAdapter, chain -> {
                try {
                    Object arg0 = chain.getArgs().isEmpty() ? null : chain.getArgs().get(0);
                    trimTabAdapter(chain.getThisObject(), arg0, layout);
                } catch (Throwable t) {
                    // 裁剪是锦上添花，绝不能把宿主自己的 setAdapter 拖崩
                    logOnce("标签裁剪(ViewPager): 裁剪异常 " + t);
                }
                return chain.proceed();
            });
            logOnce("hook installed: 标签裁剪 ViewPager.setAdapter（框架锚点）");
        } catch (Throwable t) {
            failed("标签裁剪(ViewPager): 挂载失败 " + t);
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
    private void trimTabAdapter(Object viewPager, Object adapter, WakeUpCompatibility layout) {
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
                    isScheduleActivity(viewPager, layout));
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
    private boolean isScheduleActivity(Object viewPager, WakeUpCompatibility layout) {
        try {
            java.lang.reflect.Method getCtx = Xp.findMethod(viewPager.getClass(), "getContext");
            if (getCtx == null) {
                return false;
            }
            Object ctx = getCtx.invoke(viewPager);
            for (int guard = 0; ctx != null && guard < 8; guard++) {
                if (layout.activity.equals(ctx.getClass().getName())) {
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
}
