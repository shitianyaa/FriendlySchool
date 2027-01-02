package com.yiran.friendlyschool.targets.picacg;

import android.content.Context;
import android.os.CountDownTimer;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.AbsListView;
import android.widget.TextView;
import com.yiran.friendlyschool.core.HookGroup;
import com.yiran.friendlyschool.core.Xp;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * PicACG（com.picacomic.fregata）全量 WebView 广告纯净化与反 Xposed 兜底。
 *
 * 覆盖 6 类广告位：
 *   1. 主页底部横幅（MainActivity#F + BannerWebview）；
 *   2. 2 小时全屏弹窗（MainActivity#G / bW + PopupWebview）；
 *   3. 聊天室横幅（ChatroomWebview）；
 *   4. 首页顶部轮播广告（BannersResponse / HomeFragment / BannerPagerAdapter）与支持页广告；
 *   5. 漫画列表 / 阅读页插播（ComicListRecyclerViewAdapter / ComicPageRecyclerViewAdapter / adapters.a
 *      与 AdvertisementListViewHolder / AdvertisementListSimpleViewHolder）；
 *   6. 分类页 3 列宫格广告位（CategoryRecyclerViewAdapter / CategoryFragment 无空洞移除 + CategoryWebViewHolder 兜底）。
 */
final class PicaAdHooks extends HookGroup {

    private static final String CLS_MAIN_ACTIVITY = "com.picacomic.fregata.activities.MainActivity";
    private static final String CLS_BANNER_WEBVIEW = "com.picacomic.fregata.utils.views.BannerWebview";
    private static final String CLS_POPUP_WEBVIEW = "com.picacomic.fregata.utils.views.PopupWebview";
    private static final String CLS_CHATROOM_WEBVIEW = "com.picacomic.fregata.utils.views.ChatroomWebview";
    private static final String CLS_BANNERS_RESPONSE = "com.picacomic.fregata.objects.responses.BannersResponse";
    private static final String CLS_HOME_FRAGMENT = "com.picacomic.fregata.fragments.HomeFragment";
    private static final String CLS_HOME_BANNER_CALLBACK = "com.picacomic.fregata.fragments.HomeFragment$8";
    private static final String CLS_BANNER_PAGER_ADAPTER = "com.picacomic.fregata.adapters.BannerPagerAdapter";
    private static final String CLS_SUPPORT_ADS_FRAGMENT = "com.picacomic.fregata.fragments.SupportUsAdsGameFragment";
    private static final String CLS_ALERT_DIALOG_CENTER = "com.picacomic.fregata.utils.views.AlertDialogCenter";
    private static final String CLS_AD_VH = "com.picacomic.fregata.holders.AdvertisementListViewHolder";
    private static final String CLS_AD_SIMPLE_VH = "com.picacomic.fregata.holders.AdvertisementListSimpleViewHolder";
    private static final String CLS_EMPTY_VH = "com.picacomic.fregata.holders.ComicListEmptyHolder";
    private static final String CLS_CATEGORY_WEB_VH = "com.picacomic.fregata.holders.CategoryWebViewHolder";
    private static final String CLS_CATEGORY_ADAPTER = "com.picacomic.fregata.adapters.CategoryRecyclerViewAdapter";
    private static final String CLS_CATEGORY_FRAGMENT = "com.picacomic.fregata.fragments.CategoryFragment";
    private static final String CLS_COMIC_LIST_ADAPTER = "com.picacomic.fregata.adapters.ComicListRecyclerViewAdapter";
    private static final String CLS_COMIC_PAGE_ADAPTER = "com.picacomic.fregata.adapters.ComicPageRecyclerViewAdapter";
    private static final String CLS_COMIC_PAGE_LIST_ADAPTER = "com.picacomic.fregata.adapters.a";
    private static final String CLS_TOOLS = "com.picacomic.fregata.utils.g";

    /** 列表 / 阅读页适配器中广告条目的固定视图类型常量。 */
    private static final int AD_VIEW_TYPE = 2;

    /**
     * 防止 CategoryRecyclerViewAdapter#onBindViewHolder 内部再次调用 this.getItemViewType(p2)
     * 时对已映射位置二次偏移。阿里规约 01-(七)：每次使用必须在 finally 中 remove()。
     */
    private static final ThreadLocal<Boolean> IN_CATEGORY_REMAPPED_BIND = new ThreadLocal<>();

    PicaAdHooks() {
        super(PicaComicTarget.NAME);
    }

    void installMainAndWebViewAds(ClassLoader cl) {
        hookMainActivityAdEntry(cl);
        hookAdWebViewContainer(cl, CLS_BANNER_WEBVIEW, "底部横幅");
        hookAdWebViewContainer(cl, CLS_POPUP_WEBVIEW, "全屏弹窗");
        hookAdWebViewContainer(cl, CLS_CHATROOM_WEBVIEW, "聊天室横幅");
    }

    void installHomeBannerAndSupportAds(ClassLoader cl) {
        hookBannersResponse(cl);
        hookHomeFragmentBanners(cl);
        hookHomeAnnouncements(cl);
        hookBannerPagerAdapter(cl);
        hookSupportUsAdsGameFragment(cl);
    }

    void installListAndCategoryAds(ClassLoader cl) {
        hookAdViewHolderConstructor(cl, CLS_AD_VH, "列表插播广告");
        hookAdViewHolderConstructor(cl, CLS_AD_SIMPLE_VH, "旧列表插播广告");
        hookRecyclerAdapterAdSlots(cl, CLS_COMIC_LIST_ADAPTER, "漫画列表广告");
        hookRecyclerAdapterAdSlots(cl, CLS_COMIC_PAGE_ADAPTER, "漫画阅读页广告");
        hookListViewAdapterAdSlot(cl);
        hookCategoryGridAds(cl);
        hookCategoryWebViewHolder(cl);
    }

    void installAntiXposedBypass(ClassLoader cl) {
        Class<?> toolsClass = Xp.findClassIfExists(CLS_TOOLS, cl);
        if (toolsClass == null) {
            failed("class MISSING: " + CLS_TOOLS);
            return;
        }
        Method checkMethod = Xp.findMethod(toolsClass, "ar", Context.class);
        if (checkMethod == null) {
            failed("method MISSING: " + CLS_TOOLS + "#ar(Context)");
            return;
        }
        hook(checkMethod, chain -> {
            logOnce("hit: 反 Xposed 堆栈检查已放行 (" + CLS_TOOLS + "#ar -> true)");
            return Boolean.TRUE;
        });
        log("hook installed: 反调试兜底 " + CLS_TOOLS + "#ar");
    }

    private void hookMainActivityAdEntry(ClassLoader cl) {
        Class<?> mainClass = Xp.findClassIfExists(CLS_MAIN_ACTIVITY, cl);
        if (mainClass == null) {
            failed("class MISSING: " + CLS_MAIN_ACTIVITY);
            return;
        }
        hookMainAdMethod(mainClass, "F", new Class<?>[]{String.class}, "bannerWebview", "主页底部横幅入口");
        hookMainAdMethod(mainClass, "G", new Class<?>[]{String.class}, "popupWebview", "主页定时弹窗入口");
        hookMainAdMethod(mainClass, "bW", new Class<?>[0], "popupWebview", "主页无参弹窗入口");
    }

    private void hookMainAdMethod(Class<?> mainClass, String methodName, Class<?>[] params,
                                  String fieldName, String label) {
        Method target = Xp.findMethod(mainClass, methodName, params);
        if (target == null) {
            failed("method MISSING: " + CLS_MAIN_ACTIVITY + "#" + methodName);
            return;
        }
        hook(target, chain -> {
            Object self = chain.getThisObject();
            if (self != null) {
                Object adView = Xp.getObjectField(self, fieldName);
                if (adView instanceof View) {
                    collapseView((View) adView);
                }
            }
            logOnce("hit: 已拦截 " + label + " (" + methodName + ")");
            return null;
        });
        log("hook installed: " + label + " " + CLS_MAIN_ACTIVITY + "#" + methodName);
    }

    private void hookAdWebViewContainer(ClassLoader cl, String className, String label) {
        Class<?> viewClass = Xp.findClassIfExists(className, cl);
        if (viewClass == null) {
            failed("class MISSING: " + className + " (" + label + ")");
            return;
        }
        Method initMethod = Xp.findMethod(viewClass, "init", Context.class);
        if (initMethod == null) {
            failed("method MISSING: " + className + "#init(Context)");
        } else {
            hook(initMethod, chain -> {
                Object self = chain.getThisObject();
                if (self instanceof View) {
                    collapseView((View) self);
                }
                logOnce("hit: 阻断广告容器初始化 " + label);
                return null;
            });
        }
        int showCount = hookAllNamed(viewClass, "show", chain -> {
            Object self = chain.getThisObject();
            if (self instanceof View) {
                collapseView((View) self);
            }
            logOnce("hit: 阻断广告容器展示 " + label);
            return null;
        });
        Method setUrlMethod = Xp.findMethod(viewClass, "setBannerUrl", String.class);
        if (setUrlMethod == null) {
            failed("method MISSING: " + className + "#setBannerUrl(String)");
        } else {
            hook(setUrlMethod, chain -> {
                Object self = chain.getThisObject();
                if (self instanceof View) {
                    collapseView((View) self);
                }
                logOnce("hit: 阻断广告容器加载 URL " + label);
                return null;
            });
        }
        log("hook installed: " + label + " " + className + " (show=" + showCount + ")");
    }

    private void hookBannersResponse(ClassLoader cl) {
        Class<?> respClass = Xp.findClassIfExists(CLS_BANNERS_RESPONSE, cl);
        if (respClass == null) {
            failed("class MISSING: " + CLS_BANNERS_RESPONSE);
            return;
        }
        Method getBanners = Xp.findMethod(respClass, "getBanners");
        if (getBanners == null) {
            failed("method MISSING: " + CLS_BANNERS_RESPONSE + "#getBanners()");
            return;
        }
        hook(getBanners, chain -> {
            Object raw = chain.proceed();
            if (!(raw instanceof List)) {
                return raw;
            }
            List<?> rawList = (List<?>) raw;
            ArrayList<Object> filtered = new ArrayList<>(rawList.size());
            int removed = 0;
            for (Object item : rawList) {
                if (isAdBannerObject(item)) {
                    removed++;
                } else {
                    filtered.add(item);
                }
            }
            if (removed > 0) {
                logOnce("hit: 已过滤首页轮播广告条 (removed=" + removed + ", remain=" + filtered.size() + ")");
            }
            return filtered;
        });
        log("hook installed: 首页轮播回包过滤 " + CLS_BANNERS_RESPONSE + "#getBanners");
    }

    private void hookHomeFragmentBanners(ClassLoader cl) {
        Class<?> homeClass = Xp.findClassIfExists(CLS_HOME_FRAGMENT, cl);
        if (homeClass == null) {
            failed("class MISSING: " + CLS_HOME_FRAGMENT);
            return;
        }
        Method onInitHome = Xp.findMethod(homeClass, "bH");
        if (onInitHome == null) {
            failed("method MISSING: " + CLS_HOME_FRAGMENT + "#bH()");
        } else {
            hook(onInitHome, chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                sanitizeHomeFragmentBanners(self);
                hideHomeAnnouncementsView(self);
                return result;
            });
            log("hook installed: 首页轮播缓存与公告清理 " + CLS_HOME_FRAGMENT + "#bH");
        }

        Method startTimer = Xp.findMethod(homeClass, "dm");
        if (startTimer == null) {
            failed("method MISSING: " + CLS_HOME_FRAGMENT + "#dm()");
        } else {
            hook(startTimer, chain -> {
                Object self = chain.getThisObject();
                if (self != null && !hasNonAdBanners(self)) {
                    cancelHomeBannerTimer(self);
                    return null;
                }
                return chain.proceed();
            });
            log("hook installed: 首页轮播空队列停表 " + CLS_HOME_FRAGMENT + "#dm");
        }

        Class<?> callbackClass = Xp.findClassIfExists(CLS_HOME_BANNER_CALLBACK, cl);
        if (callbackClass != null) {
            int cbCount = hookAllNamed(callbackClass, "onResponse", chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self != null) {
                    Object homeFragment = Xp.getObjectField(self, "py");
                    if (homeFragment != null) {
                        sanitizeHomeFragmentBanners(homeFragment);
                    }
                }
                return result;
            });
            log("hook installed: 首页轮播刷新回调 " + CLS_HOME_BANNER_CALLBACK + "#onResponse (" + cbCount + ")");
        }
    }

    private void hookHomeAnnouncements(ClassLoader cl) {
        Class<?> homeClass = Xp.findClassIfExists(CLS_HOME_FRAGMENT, cl);
        if (homeClass != null) {
            Method fetchAnnouncements = Xp.findMethod(homeClass, "dk");
            if (fetchAnnouncements == null) {
                failed("method MISSING: " + CLS_HOME_FRAGMENT + "#dk()");
            } else {
                hook(fetchAnnouncements, chain -> {
                    hideHomeAnnouncementsView(chain.getThisObject());
                    logOnce("hit: 已跳过首页公告列表请求 (dk)");
                    return null;
                });
                log("hook installed: 首页公告请求拦截 " + CLS_HOME_FRAGMENT + "#dk");
            }
        }

        Class<?> dialogClass = Xp.findClassIfExists(CLS_ALERT_DIALOG_CENTER, cl);
        if (dialogClass == null) {
            failed("class MISSING: " + CLS_ALERT_DIALOG_CENTER);
            return;
        }
        int dialogCount = hookAllNamed(dialogClass, "showAnnouncementAlertDialog", chain -> {
            logOnce("hit: 已拦截首页新公告弹窗");
            return null;
        });
        log("hook installed: 首页公告弹窗拦截 " + CLS_ALERT_DIALOG_CENTER + "#showAnnouncementAlertDialog (" + dialogCount + ")");
    }

    private void hideHomeAnnouncementsView(Object homeFragment) {
        if (homeFragment == null) {
            return;
        }
        Object announcementsObj = Xp.getObjectField(homeFragment, "linearLayout_announcements");
        if (announcementsObj instanceof View) {
            collapseView((View) announcementsObj);
            logOnce("hit: 已隐藏首页公告区块");
        }
    }

    private void hookBannerPagerAdapter(ClassLoader cl) {
        Class<?> adapterClass = Xp.findClassIfExists(CLS_BANNER_PAGER_ADAPTER, cl);
        if (adapterClass == null) {
            failed("class MISSING: " + CLS_BANNER_PAGER_ADAPTER);
            return;
        }
        Method instantiate = Xp.findMethod(adapterClass, "instantiateItem", ViewGroup.class, int.class);
        if (instantiate == null) {
            failed("method MISSING: " + CLS_BANNER_PAGER_ADAPTER + "#instantiateItem(ViewGroup,int)");
            return;
        }
        hook(instantiate, chain -> {
            Object self = chain.getThisObject();
            Object posObj = chain.getArg(1);
            if (self != null && posObj instanceof Integer) {
                Object listObj = Xp.getObjectField(self, "ja");
                int pos = (Integer) posObj;
                if (listObj instanceof List) {
                    List<?> list = (List<?>) listObj;
                    if (pos >= 0 && pos < list.size() && isAdBannerObject(list.get(pos))) {
                        ViewGroup container = chain.getArg(0) instanceof ViewGroup
                                ? (ViewGroup) chain.getArg(0) : null;
                        Context ctx = container != null ? container.getContext() : null;
                        if (ctx != null) {
                            View placeholder = new View(ctx);
                            placeholder.setVisibility(View.GONE);
                            container.addView(placeholder);
                            logOnce("hit: 兜底阻断首页轮播 WebView 广告");
                            return placeholder;
                        }
                    }
                }
            }
            return chain.proceed();
        });
        log("hook installed: 首页轮播兜底拦截 " + CLS_BANNER_PAGER_ADAPTER + "#instantiateItem");
    }

    private void hookSupportUsAdsGameFragment(ClassLoader cl) {
        Class<?> supportClass = Xp.findClassIfExists(CLS_SUPPORT_ADS_FRAGMENT, cl);
        if (supportClass == null) {
            return;
        }
        Method onLoad = Xp.findMethod(supportClass, "bH");
        if (onLoad == null) {
            return;
        }
        hook(onLoad, chain -> {
            Object self = chain.getThisObject();
            if (self != null) {
                Object web = Xp.getObjectField(self, "webView_ads");
                if (web instanceof View) {
                    collapseView((View) web);
                }
            }
            logOnce("hit: 已阻断支持页广告 WebView");
            return null;
        });
        log("hook installed: 支持页广告 " + CLS_SUPPORT_ADS_FRAGMENT + "#bH");
    }

    private void sanitizeHomeFragmentBanners(Object homeFragment) {
        if (homeFragment == null) {
            return;
        }
        try {
            Object psObj = Xp.getObjectField(homeFragment, "ps");
            int remain = 0;
            int removed = 0;
            if (psObj instanceof List) {
                @SuppressWarnings("unchecked")
                List<Object> list = (List<Object>) psObj;
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (isAdBannerObject(list.get(i))) {
                        list.remove(i);
                        removed++;
                    }
                }
                remain = list.size();
            }

            Object indicator = Xp.getObjectField(homeFragment, "pp");
            if (indicator != null) {
                Xp.callMethod(indicator, "setSize", remain);
            }
            Object adapter = Xp.getObjectField(homeFragment, "pq");
            if (adapter != null) {
                Xp.callMethod(adapter, "notifyDataSetChanged");
            }

            Object viewPagerObj = Xp.getObjectField(homeFragment, "viewPager_banner");
            View bannerContainer = null;
            if (viewPagerObj instanceof View) {
                ViewParent parent = ((View) viewPagerObj).getParent();
                if (parent instanceof View) {
                    bannerContainer = (View) parent;
                }
            }

            if (remain == 0) {
                cancelHomeBannerTimer(homeFragment);
                if (bannerContainer != null) {
                    bannerContainer.setVisibility(View.GONE);
                }
                if (removed > 0) {
                    logOnce("hit: 首页轮播全为广告，已收起轮播容器并停止轮播计时器");
                }
            } else {
                if (bannerContainer != null) {
                    bannerContainer.setVisibility(View.VISIBLE);
                }
                updateFirstBannerTitle(homeFragment, (List<?>) psObj);
                if (remain > 1 && Xp.getObjectField(homeFragment, "pr") == null) {
                    Xp.callMethod(homeFragment, "dm");
                }
            }
        } catch (Throwable t) {
            logOnce("首页轮播清理异常: " + t.getClass().getSimpleName());
        }
    }

    private void updateFirstBannerTitle(Object homeFragment, List<?> list) {
        if (list == null || list.isEmpty()) {
            return;
        }
        try {
            Object titleViewObj = Xp.getObjectField(homeFragment, "textView_bannerTitle");
            if (!(titleViewObj instanceof TextView)) {
                return;
            }
            Object first = list.get(0);
            Object title = Xp.callMethod(first, "getTitle");
            Object desc = Xp.callMethod(first, "getShortDescription");
            String text = (title == null ? "" : title.toString()) + " - " + (desc == null ? "" : desc.toString());
            ((TextView) titleViewObj).setText(text);
        } catch (Throwable t) {
            logOnce("更新首页轮播标题异常: " + t.getClass().getSimpleName());
        }
    }

    private boolean hasNonAdBanners(Object homeFragment) {
        Object psObj = Xp.getObjectField(homeFragment, "ps");
        if (!(psObj instanceof List)) {
            return false;
        }
        List<?> list = (List<?>) psObj;
        for (Object item : list) {
            if (!isAdBannerObject(item)) {
                return true;
            }
        }
        return false;
    }

    private void cancelHomeBannerTimer(Object homeFragment) {
        Object timerObj = Xp.getObjectField(homeFragment, "pr");
        if (timerObj instanceof CountDownTimer) {
            ((CountDownTimer) timerObj).cancel();
        }
    }

    private static boolean isAdBannerObject(Object item) {
        if (item == null) {
            return false;
        }
        try {
            Object typeObj = Xp.callMethod(item, "getType");
            return typeObj instanceof String && PicaAdPolicy.isAdBannerType((String) typeObj);
        } catch (Throwable t) {
            return false;
        }
    }

    private void hookAdViewHolderConstructor(ClassLoader cl, String className, String label) {
        Class<?> holderClass = Xp.findClassIfExists(className, cl);
        if (holderClass == null) {
            failed("class MISSING: " + className + " (" + label + ")");
            return;
        }
        int hooked = hookConstructors(holderClass, chain -> {
            Object result = chain.proceed();
            if (!chain.getArgs().isEmpty() && chain.getArg(0) instanceof View) {
                collapseView((View) chain.getArg(0));
            }
            Object self = chain.getThisObject();
            if (self != null) {
                Object web = Xp.getObjectField(self, "webView_ads");
                if (web instanceof View) {
                    collapseView((View) web);
                }
            }
            logOnce("hit: 已折叠 " + label + " ViewHolder");
            return result;
        });
        log("hook installed: " + label + " " + className + " 构造器=" + hooked);
    }

    private void hookRecyclerAdapterAdSlots(ClassLoader cl, String adapterClassName, String label) {
        Class<?> adapterClass = Xp.findClassIfExists(adapterClassName, cl);
        if (adapterClass == null) {
            failed("class MISSING: " + adapterClassName + " (" + label + ")");
            return;
        }
        final Class<?> adHolderClass = Xp.findClassIfExists(CLS_AD_VH, cl);
        if (adHolderClass == null) {
            failed("class MISSING: " + CLS_AD_VH);
            return;
        }
        final Class<?> emptyHolderClass = Xp.findClassIfExists(CLS_EMPTY_VH, cl);
        Constructor<?> emptyHolderCtor = null;
        if (emptyHolderClass != null) {
            try {
                emptyHolderCtor = emptyHolderClass.getConstructor(View.class);
            } catch (NoSuchMethodException e) {
                failed("ctor MISSING: " + CLS_EMPTY_VH + "(View)");
            }
        } else {
            failed("class MISSING: " + CLS_EMPTY_VH);
        }

        final Constructor<?> resolvedEmptyCtor = emptyHolderCtor;
        int createCount = 0;
        if (resolvedEmptyCtor != null) {
            createCount = hookAllNamed(adapterClass, "onCreateViewHolder", chain -> {
                if (chain.getArgs().size() >= 2 && Integer.valueOf(AD_VIEW_TYPE).equals(chain.getArg(1))) {
                    ViewGroup parent = chain.getArg(0) instanceof ViewGroup ? (ViewGroup) chain.getArg(0) : null;
                    Context ctx = parent != null ? parent.getContext() : null;
                    if (ctx != null) {
                        View placeholder = new View(ctx);
                        placeholder.setVisibility(View.GONE);
                        placeholder.setLayoutParams(new ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, 0));
                        logOnce("hit: 已跳过 " + label + " WebView 实例化");
                        return resolvedEmptyCtor.newInstance(placeholder);
                    }
                }
                return chain.proceed();
            });
        }

        int bindCount = hookAllNamed(adapterClass, "onBindViewHolder", chain -> {
            if (!chain.getArgs().isEmpty()) {
                Object holder = chain.getArg(0);
                if (adHolderClass.isInstance(holder)) {
                    Object itemView = Xp.getObjectField(holder, "itemView");
                    if (itemView instanceof View) {
                        collapseView((View) itemView);
                    }
                    logOnce("hit: 已跳过 " + label + " 绑定 loadUrl");
                    return null;
                }
            }
            return chain.proceed();
        });
        log("hook installed: " + label + " " + adapterClassName
                + " (create=" + createCount + ", bind=" + bindCount + ")");
    }

    private void hookListViewAdapterAdSlot(ClassLoader cl) {
        Class<?> adapterClass = Xp.findClassIfExists(CLS_COMIC_PAGE_LIST_ADAPTER, cl);
        if (adapterClass == null) {
            failed("class MISSING: " + CLS_COMIC_PAGE_LIST_ADAPTER);
            return;
        }
        Method getView = Xp.findMethod(adapterClass, "getView", int.class, View.class, ViewGroup.class);
        Method getItemViewType = Xp.findMethod(adapterClass, "getItemViewType", int.class);
        if (getView == null || getItemViewType == null) {
            failed("method MISSING: " + CLS_COMIC_PAGE_LIST_ADAPTER + "#getView/getItemViewType");
            return;
        }
        hook(getView, chain -> {
            Object self = chain.getThisObject();
            Object posArg = chain.getArg(0);
            if (self != null && posArg instanceof Integer) {
                Object type = getItemViewType.invoke(self, posArg);
                if (Integer.valueOf(AD_VIEW_TYPE).equals(type)) {
                    ViewGroup parent = chain.getArg(2) instanceof ViewGroup ? (ViewGroup) chain.getArg(2) : null;
                    Context ctx = parent != null ? parent.getContext() : null;
                    if (ctx == null && chain.getArg(1) instanceof View) {
                        ctx = ((View) chain.getArg(1)).getContext();
                    }
                    if (ctx != null) {
                        View empty = new View(ctx);
                        empty.setVisibility(View.GONE);
                        empty.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0));
                        logOnce("hit: 已拦截旧列表广告槽 getView");
                        return empty;
                    }
                }
            }
            return chain.proceed();
        });
        log("hook installed: 旧列表插播广告 " + CLS_COMIC_PAGE_LIST_ADAPTER + "#getView");
    }

    private void hookCategoryGridAds(ClassLoader cl) {
        Class<?> adapterClass = Xp.findClassIfExists(CLS_CATEGORY_ADAPTER, cl);
        Class<?> fragmentClass = Xp.findClassIfExists(CLS_CATEGORY_FRAGMENT, cl);
        if (adapterClass == null || fragmentClass == null) {
            failed("class MISSING: " + CLS_CATEGORY_ADAPTER + "/" + CLS_CATEGORY_FRAGMENT);
            return;
        }
        Method getItemCount = Xp.findMethod(adapterClass, "getItemCount");
        Method getItemViewType = Xp.findMethod(adapterClass, "getItemViewType", int.class);
        Method onClickItem = Xp.findMethod(fragmentClass, "C", int.class);
        if (getItemCount == null || getItemViewType == null || onClickItem == null) {
            failed("method MISSING: CategoryRecyclerViewAdapter/CategoryFragment");
            return;
        }

        hook(getItemCount, chain -> {
            Object raw = chain.proceed();
            if (!(raw instanceof Integer)) {
                return raw;
            }
            int defaultSize = listSizeOfField(chain.getThisObject(), "jg");
            int remapped = PicaAdPolicy.remapCategoryCount((Integer) raw, defaultSize);
            if (remapped != (Integer) raw) {
                logOnce("hit: 分类页宫格已无空洞移除两处内置广告槽");
            }
            return remapped;
        });

        hook(getItemViewType, chain -> {
            if (Boolean.TRUE.equals(IN_CATEGORY_REMAPPED_BIND.get())) {
                return chain.proceed();
            }
            Object posObj = chain.getArg(0);
            if (posObj instanceof Integer) {
                int defaultSize = listSizeOfField(chain.getThisObject(), "jg");
                int origPos = PicaAdPolicy.remapCategoryPosition((Integer) posObj, defaultSize);
                if (origPos != (Integer) posObj) {
                    return chain.proceed(new Object[]{origPos});
                }
            }
            return chain.proceed();
        });

        int bindCount = hookAllNamed(adapterClass, "onBindViewHolder", chain -> {
            if (chain.getArgs().size() >= 2 && chain.getArg(1) instanceof Integer) {
                int displayPos = (Integer) chain.getArg(1);
                int defaultSize = listSizeOfField(chain.getThisObject(), "jg");
                int origPos = PicaAdPolicy.remapCategoryPosition(displayPos, defaultSize);
                if (origPos != displayPos) {
                    Object[] updated = chain.getArgs().toArray(new Object[0]);
                    updated[1] = origPos;
                    IN_CATEGORY_REMAPPED_BIND.set(Boolean.TRUE);
                    try {
                        return chain.proceed(updated);
                    } finally {
                        IN_CATEGORY_REMAPPED_BIND.remove();
                    }
                }
            }
            return chain.proceed();
        });

        hook(onClickItem, chain -> {
            Object posObj = chain.getArg(0);
            if (posObj instanceof Integer) {
                int defaultSize = listSizeOfField(chain.getThisObject(), "kD");
                int origPos = PicaAdPolicy.remapCategoryPosition((Integer) posObj, defaultSize);
                if (origPos != (Integer) posObj) {
                    return chain.proceed(new Object[]{origPos});
                }
            }
            return chain.proceed();
        });

        log("hook installed: 分类页宫格去广告重排 (bind=" + bindCount + ")");
    }

    private void hookCategoryWebViewHolder(ClassLoader cl) {
        Class<?> holderClass = Xp.findClassIfExists(CLS_CATEGORY_WEB_VH, cl);
        if (holderClass == null) {
            failed("class MISSING: " + CLS_CATEGORY_WEB_VH);
            return;
        }
        int count = hookAllNamed(holderClass, "a", chain -> {
            Object self = chain.getThisObject();
            if (self != null) {
                Object itemView = Xp.getObjectField(self, "itemView");
                if (itemView instanceof View) {
                    collapseView((View) itemView);
                }
                Object webview = Xp.getObjectField(self, "webview");
                if (webview instanceof View) {
                    collapseView((View) webview);
                }
            }
            logOnce("hit: 已兜底阻断分类页正方形广告位");
            return null;
        });
        log("hook installed: 分类页广告兜底 " + CLS_CATEGORY_WEB_VH + "#a (" + count + ")");
    }

    private static int listSizeOfField(Object target, String fieldName) {
        if (target == null) {
            return 0;
        }
        Object obj = Xp.getObjectField(target, fieldName);
        return obj instanceof List ? ((List<?>) obj).size() : 0;
    }

    private static void collapseView(View view) {
        if (view == null) {
            return;
        }
        view.setVisibility(View.GONE);
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp != null) {
            lp.height = 0;
            view.setLayoutParams(lp);
        }
    }
}
