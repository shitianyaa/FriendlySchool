package com.yiran.friendlyschool;

import com.yiran.friendlyschool.core.FsLog;
import com.yiran.friendlyschool.core.HookContext;
import com.yiran.friendlyschool.core.SchoolTarget;
import com.yiran.friendlyschool.core.Targets;
import com.yiran.friendlyschool.core.Xp;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/** 按包名分发目标，模块更新在目标进程下次启动时生效。 */
public class FriendlySchoolHook extends XposedModule {

    private volatile String processName = "?";

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        Xp.bind(this);
        processName = param.getProcessName();
        Xp.log("module loaded: " + processName + " | " + getFrameworkName()
                + " (" + getFrameworkVersionCode() + ") API " + getApiVersion());
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        Xp.bind(this);
        String pkg = param.getPackageName();
        SchoolTarget target = Targets.forPackage(pkg);
        if (target == null) {
            return;
        }

        // 这一行是注入证据：它在目标 App 任何代码之前打印。
        // 缺了它说明是 scope / 启用状态的问题，或者目标进程在改 scope 之后没重启 —— 不是 hook 写错。
        FsLog.log("injected: " + pkg + "/" + processName
                + " -> " + target.shortName()
                + " cl=" + shortCl(param.getClassLoader())
                + " [targets: " + Targets.summary() + "]");

        try {
            target.install(new HookContext(pkg, processName, param.getClassLoader()));
        } catch (Throwable t) {
            FsLog.log(target.shortName() + " | install FAILED: " + t);
        }
    }

    private static String shortCl(ClassLoader cl) {
        try {
            return cl == null ? "null"
                    : cl.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(cl));
        } catch (Throwable t) {
            return "<cl-threw>";
        }
    }
}
