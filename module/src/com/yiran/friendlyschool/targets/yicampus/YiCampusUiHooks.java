package com.yiran.friendlyschool.targets.yicampus;

import android.view.View;
import android.view.ViewGroup;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.Xp;
import io.github.libxposed.api.XposedInterface.Hooker;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** 首页、个人页和消息列表精简。 */
final class YiCampusUiHooks extends HookGroup {
    YiCampusUiHooks() {
        super(YiCampusTarget.NAME);
    }

    private static final String KW_COURSE = "\u8bfe\u7a0b\u8868";
    private static final String KW_STUDENT = "\u5b66\u751f\u4e13\u4eab";
    private static final String KW_ACTIVITY = "\u6d3b\u52a8\u901a\u77e5";

    void install(ClassLoader cl) {
        installFeature("个人页", () -> installMineFragmentCleaner(cl));
        installFeature("首页", () -> installHomeFragmentCleaner(cl));
        installFeature("消息", () -> installMessageFragmentCleaner(cl));
    }

    private void installMineFragmentCleaner(ClassLoader cl) {
        try {
            Class<?> centerCls = Xp.findClassIfExists("com.yunma.center.ui.CenterFragment", cl);
            if (centerCls == null) {
                centerCls = Xp.findClassIfExists("com.yunma.app.ui.center.CenterFragment", cl);
            }

            if (centerCls != null) {
                hookAllMethodsNoop(centerCls, "pointInfo", "CenterFragment#pointInfo blocked");

                final Class<?> center = centerCls;
                Hooker mineCleanHook = chain -> {
                    Object result = chain.proceed();
                    if (!center.isInstance(chain.getThisObject())) return result;
                    try {
                        View rootView = null;
                        if (!chain.getArgs().isEmpty() && chain.getArg(0) instanceof View) {
                            rootView = (View) chain.getArg(0);
                        } else if (chain.getThisObject() != null) {
                            Method m = chain.getThisObject().getClass().getMethod("getView");
                            rootView = (View) m.invoke(chain.getThisObject());
                        }
                        if (rootView != null) {
                            final View v = rootView;
                            v.post(new Runnable() {
                                @Override
                                public void run() {
                                    hideViewById(v, "cl_coin");
                                    hideViewById(v, "rl_sign");
                                    hideViewById(v, "rl_coin");
                                    hideViewById(v, "rl_gift");
                                    hideViewById(v, "banner");
                                }
                            });
                            logOnce("hit: CenterFragment -> cl_coin hidden");
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                };

                Method created = Xp.findMethod(center, "onViewCreated", View.class, android.os.Bundle.class);
                if (created != null && created.getReturnType() == void.class
                        && (created.getDeclaringClass() == center
                        || created.getDeclaringClass().getName().startsWith("com.yunma."))) {
                    hook(created, mineCleanHook);
                } else logOnce("个人页仅使用 onResume 清理");
                hookAllNamed(center, "onResume", mineCleanHook);
                logOnce("hook installed: CenterFragment cl_coin cleaner");
            }
        } catch (Throwable t) {
            failed("MineFragmentCleaner FAILED: " + t);
        }
    }
    private void installHomeFragmentCleaner(ClassLoader cl) {
        try {
            final Class<?> homeCls = Xp.findClassIfExists("com.yunma.app.ui.home.HomeFragment", cl);
            if (homeCls != null) {
                hookAllMethodsNoop(homeCls, "todayCourseList", "HomeFragment#todayCourseList blocked");
                hookAllMethodsNoop(homeCls, "renderToday", "HomeFragment#renderToday blocked");
                hookAllMethodsNoop(homeCls, "renderBannerCenter", "HomeFragment#renderBannerCenter blocked");
                hookAllMethodsNoop(homeCls, "setTopAdStyle", "HomeFragment#setTopAdStyle blocked");
                hookAllMethodsNoop(homeCls, "handleHomeAd", "HomeFragment#handleHomeAd blocked");
                hookAllMethodsNoop(homeCls, "handlePop", "HomeFragment#handlePop blocked");

                Hooker initAppsHook = chain -> {
                    Object[] args = chain.getArgs().toArray();
                    try {
                        if (args.length > 0 && args[0] instanceof List) {
                            List<?> origList = (List<?>) args[0];
                            List<Object> cleanList = new ArrayList<Object>();
                            boolean filtered = false;
                            for (Object item : origList) {
                                if (item != null && item.toString().contains(KW_COURSE)) {
                                    logOnce("HomeFragment#initAppsAdapter: FILTERED course item");
                                    filtered = true;
                                } else {
                                    cleanList.add(item);
                                }
                            }
                            if (filtered) {
                                args[0] = cleanList;
                                log("HomeFragment#initAppsAdapter: cleaned, remaining: " + cleanList.size());
                            }
                        }
                    } catch (Throwable t) {
                        log("initAppsAdapter filter error: " + t);
                    }
                    return chain.proceed(args);
                };

                for (Method m : homeCls.getDeclaredMethods()) {
                    if ("initAppsAdapter".equals(m.getName()) || "access$initAppsAdapter".equals(m.getName())) {
                        hook(m, initAppsHook);
                        logOnce("hook installed: " + m.getName());
                    }
                }

                // legacy 这里是同一个 XC_MethodHook 的 before + after 两段，合并成一个 interceptor
                Hooker setUIDataHook = chain -> {
                    try {
                        Object fragment = chain.getThisObject();
                        if (fragment != null) {
                            Field areaAppsField = homeCls.getDeclaredField("areaApps");
                            areaAppsField.setAccessible(true);
                            Object val = areaAppsField.get(fragment);
                            if (val instanceof List) {
                                List<?> origList = (List<?>) val;
                                List<Object> cleanList = new ArrayList<Object>();
                                boolean filtered = false;
                                for (Object item : origList) {
                                    if (item != null && item.toString().contains(KW_COURSE)) {
                                        logOnce("HomeFragment.areaApps: FILTERED course item");
                                        filtered = true;
                                    } else {
                                        cleanList.add(item);
                                    }
                                }
                                if (filtered) {
                                    areaAppsField.set(fragment, cleanList);
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    Object result = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        if (self != null) {
                            Method getViewMethod = self.getClass().getMethod("getView");
                            View v = (View) getViewMethod.invoke(self);
                            if (v != null) {
                                adjustTopMenuConstraint(v);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return result;
                };
                for (Method m : homeCls.getDeclaredMethods()) {
                    if ("setUIData".equals(m.getName()) || "access$setUIData".equals(m.getName())) {
                        hook(m, setUIDataHook);
                    }
                }

                Hooker homeUiHook = chain -> {
                    Object result = chain.proceed();
                    try {
                        View rootView = null;
                        if (!chain.getArgs().isEmpty() && chain.getArg(0) instanceof View) {
                            rootView = (View) chain.getArg(0);
                        } else if (chain.getThisObject() != null) {
                            Method getViewMethod = chain.getThisObject().getClass().getMethod("getView");
                            rootView = (View) getViewMethod.invoke(chain.getThisObject());
                        }
                        if (rootView != null) {
                            final View v = rootView;
                            adjustTopMenuConstraint(v);
                            v.post(new Runnable() {
                                @Override
                                public void run() {
                                    hideViewById(v, "ll_today_course");
                                    hideViewById(v, "banner_center");
                                    hideViewById(v, "banner_bottom");
                                    hideViewById(v, "iv_top_ad");
                                    hideViewById(v, "rl_auth_mob");
                                    adjustTopMenuConstraint(v);
                                }
                            });
                        }
                    } catch (Throwable t) {
                        log("homeUiHook error: " + t);
                    }
                    return result;
                };

                for (Class<?> c = homeCls; c != null && c != Object.class; c = c.getSuperclass()) {
                    for (Method m : c.getDeclaredMethods()) {
                        if ("onViewCreated".equals(m.getName()) || "onResume".equals(m.getName())) {
                            hook(m, homeUiHook);
                        }
                    }
                }
                logOnce("hook installed: HomeFragment cleaner");
            }

            Class<?> appReposCls = Xp.findClassIfExists("com.yunma.baseextend.repos.AppRepos", cl);
            if (appReposCls != null) {
                Hooker sortAppHook = chain -> {
                    Object[] args = chain.getArgs().toArray();
                    try {
                        if (args.length >= 3 && args[2] instanceof List) {
                            List<?> origList = (List<?>) args[2];
                            List<Object> cleanList = new ArrayList<Object>();
                            boolean filtered = false;
                            for (Object item : origList) {
                                if (item != null && item.toString().contains(KW_COURSE)) {
                                    logOnce("AppRepos#sortApp: FILTERED course item");
                                    filtered = true;
                                } else {
                                    cleanList.add(item);
                                }
                            }
                            if (filtered) {
                                args[2] = cleanList;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed(args);
                };

                for (Method m : appReposCls.getDeclaredMethods()) {
                    if ("sortApp".equals(m.getName()) || "access$sortApp".equals(m.getName())) {
                        hook(m, sortAppHook);
                        logOnce("hook installed: AppRepos#sortApp cleaner");
                    }
                }
            }

            Class<?> appGridAdapterCls = Xp.findClassIfExists("com.yunma.baseextend.adapter.AppGridAdapter", cl);
            if (appGridAdapterCls != null) {
                for (Method m : appGridAdapterCls.getDeclaredMethods()) {
                    if ("onBindViewHolder".equals(m.getName()) && m.getParameterTypes().length >= 3) {
                        hook(m, chain -> {
                            try {
                                Object itemBean = chain.getArg(2);
                                if (itemBean != null && itemBean.toString().contains(KW_COURSE)) {
                                    Object binding = chain.getArg(0);
                                    Method getRootMethod = binding.getClass().getMethod("getRoot");
                                    View root = (View) getRootMethod.invoke(binding);
                                    if (root != null) {
                                        root.setVisibility(View.GONE);
                                        ViewGroup.LayoutParams lp = root.getLayoutParams();
                                        if (lp != null) {
                                            lp.width = 0;
                                            lp.height = 0;
                                            root.setLayoutParams(lp);
                                        }
                                    }
                                    log("AppGridAdapter#onBindViewHolder: collapsed course itemView");
                                }
                            } catch (Throwable ignored) {
                            }
                            return chain.proceed();
                        });
                        logOnce("hook installed: AppGridAdapter#onBindViewHolder fallback");
                    }
                }
            }
        } catch (Throwable t) {
            failed("HomeFragmentCleaner FAILED: " + t);
        }
    }
    private void installMessageFragmentCleaner(ClassLoader cl) {
        try {
            Class<?> msgCls = Xp.findClassIfExists("com.yunma.app.ui.message.MessageFragment", cl);
            if (msgCls != null) {
                hookAllMethodsNoop(msgCls, "loadBannerData", "MessageFragment#loadBannerData blocked");

                for (Method m : msgCls.getDeclaredMethods()) {
                    if ("bindItemData".equals(m.getName())) {
                        hook(m, chain -> {
                            Object result = chain.proceed();
                            try {
                                Object bean = (chain.getArgs().size() > 1) ? chain.getArg(1) : null;
                                if (bean != null && isAdMessage(bean)) {
                                    Object holder = chain.getArg(0);
                                    Field itemViewField = holder.getClass().getField("itemView");
                                    View itemView = (View) itemViewField.get(holder);
                                    if (itemView != null) {
                                        itemView.setVisibility(View.GONE);
                                        ViewGroup.LayoutParams lp = itemView.getLayoutParams();
                                        if (lp != null) {
                                            lp.height = 0;
                                            itemView.setLayoutParams(lp);
                                        }
                                    }
                                    logOnce("MessageFragment#bindItemData: collapsed ad message");
                                }
                            } catch (Throwable t) {
                                log("MessageFragment#bindItemData error: " + t);
                            }
                            return result;
                        });
                        logOnce("hook installed: MessageFragment#bindItemData cleaner");
                    }
                }
            }

            Class<?> multiListCls = Xp.findClassIfExists("com.yunma.basemodule.mlist.BaseMultiListFragment", cl);
            if (multiListCls != null) {
                for (Method m : multiListCls.getDeclaredMethods()) {
                    if ("handleData".equals(m.getName()) && m.getParameterTypes().length >= 1) {
                        hook(m, chain -> {
                            Object[] args = chain.getArgs().toArray();
                            try {
                                if (args.length > 0 && args[0] instanceof List) {
                                    List<?> origList = (List<?>) args[0];
                                    List<Object> cleanList = new ArrayList<Object>();
                                    boolean filtered = false;
                                    for (Object item : origList) {
                                        if (item != null && isAdMessage(item)) {
                                            logOnce("BaseMultiListFragment#handleData: FILTERED ad message");
                                            filtered = true;
                                        } else {
                                            cleanList.add(item);
                                        }
                                    }
                                    if (filtered) {
                                        args[0] = cleanList;
                                        log("BaseMultiListFragment#handleData: cleaned, remaining: " + cleanList.size());
                                    }
                                }
                            } catch (Throwable t) {
                                log("handleData error: " + t);
                            }
                            return chain.proceed(args);
                        });
                        logOnce("hook installed: BaseMultiListFragment#handleData cleaner");
                    }
                }
            }
        } catch (Throwable t) {
            failed("MessageFragmentCleaner FAILED: " + t);
        }
    }
    private boolean isAdMessage(Object item) {
        if (item == null) return false;
        String s = item.toString();
        if (s.contains(KW_STUDENT) || s.contains(KW_ACTIVITY)) {
            return true;
        }
        return false;
    }

    private void adjustTopMenuConstraint(final View root) {
        if (root == null) return;
        try {
            int inTitleId = root.getResources().getIdentifier("in_title", "id", root.getContext().getPackageName());
            int topMenuId = root.getResources().getIdentifier("ll_top_menu", "id", root.getContext().getPackageName());
            if (inTitleId != 0 && topMenuId != 0) {
                final View inTitle = root.findViewById(inTitleId);
                final View topMenu = root.findViewById(topMenuId);
                if (topMenu != null && inTitle != null) {
                    applyTopMenuConstraint(topMenu, inTitle);
                    topMenu.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                        @Override
                        public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                                   int oldLeft, int oldTop, int oldRight, int oldBottom) {
                            applyTopMenuConstraint(topMenu, inTitle);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            log("adjustTopMenuConstraint error: " + t);
        }
    }

    private void applyTopMenuConstraint(final View topMenu, final View inTitle) {
        if (topMenu == null || inTitle == null) return;
        if (topMenu.isInLayout()) {
            topMenu.post(new Runnable() {
                @Override
                public void run() {
                    applyTopMenuConstraint(topMenu, inTitle);
                }
            });
            return;
        }
        try {
            ViewGroup.LayoutParams lp = topMenu.getLayoutParams();
            if (lp != null) {
                Field topToBottomField = lp.getClass().getField("topToBottom");
                int currentVal = topToBottomField.getInt(lp);
                if (currentVal != inTitle.getId()) {
                    topToBottomField.setInt(lp, inTitle.getId());
                    try {
                        Field topToTopField = lp.getClass().getField("topToTop");
                        topToTopField.setInt(lp, -1);
                    } catch (Throwable ignored) {
                    }
                    topMenu.setLayoutParams(lp);
                    topMenu.requestLayout();
                    logOnce("applyTopMenuConstraint: attached topMenu to inTitle id " + inTitle.getId());
                }
            }
        } catch (Throwable t) {
            log("applyTopMenuConstraint error: " + t);
        }
    }
}
