package com.yiran.friendlyschool.core;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AtomicFile;

import org.luckypray.dexkit.DexKitBridge;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.function.Function;
import java.util.function.Supplier;

/** 主进程读取小型缓存，未命中时在后台预热，结果供下次进程启动使用。 */
public final class DexKitCache {
    private DexKitCache() {}

    public static long versionCode(Context context) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.PackageInfo info = context.getPackageManager()
                .getPackageInfo(context.getPackageName(), 0);
        return android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    public interface Rule {
        /** 空串表示没有唯一匹配。异常表示扫描失败，允许下次重试。 */
        String find(DexKitBridge bridge) throws Exception;
    }

    /** 只在缓存缺失或过期时调用 fallback，已有歧义结果时直接返回 null。 */
    public static <T> T lookup(Context context, String name, int revision, long version,
                               Rule rule, Function<String, T> decode, Supplier<T> fallback) {
        File apk = new File(context.getApplicationInfo().sourceDir);
        String tag = name + " v" + version + " r" + revision;
        String key = "dk2.3.0:" + revision + ":" + version + ":" + apk + ":" + apk.length() + ":" + apk.lastModified();
        AtomicFile file = new AtomicFile(new File(context.getCodeCacheDir(), "friendlyschool-" + name));
        String reason = "版本或文件变更";
        try (DataInputStream in = new DataInputStream(file.openRead())) {
            if (key.equals(in.readUTF())) {
                String value = in.readUTF();
                if (value.isEmpty()) {
                    Xp.log("DexKit " + tag + " 无唯一匹配");
                    return null;
                }
                T decoded = decode.apply(value);
                if (decoded != null) {
                    Xp.log("DexKit " + tag + " 缓存命中");
                    return decoded;
                }
                reason = "缓存签名不匹配";
            }
        } catch (IOException e) {
            reason = e instanceof java.io.FileNotFoundException ? "首次查找" : "缓存不可读";
        }
        Xp.log("DexKit " + tag + " " + reason + "，排队扫描");
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            Thread worker = new Thread(() -> scan(apk, tag, file, key, rule, decode), "FS-DexKit");
            worker.start();
        }, 1500);
        return fallback.get();
    }

    private static void scan(File apk, String tag, AtomicFile file, String key,
                             Rule rule, Function<String, ?> decode) {
        long start = SystemClock.elapsedRealtime();
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            System.loadLibrary("dexkit");
            String result;
            try (DexKitBridge bridge = DexKitBridge.create(apk.getPath())) {
                result = rule.find(bridge);
            }
            if (!result.isEmpty() && decode.apply(result) == null) {
                Xp.log("DexKit " + tag + " 签名校验失败");
                return;
            }
            FileOutputStream stream = file.startWrite();
            try {
                DataOutputStream out = new DataOutputStream(stream);
                out.writeUTF(key);
                out.writeUTF(result);
                out.flush();
                file.finishWrite(stream);
            } catch (Throwable failure) {
                file.failWrite(stream);
                throw failure;
            }
            Xp.log("DexKit " + tag + (result.isEmpty() ? " 无唯一匹配" : " 已缓存")
                    + " 耗时 " + (SystemClock.elapsedRealtime() - start) + "ms");
        } catch (Throwable t) {
            Xp.log("DexKit " + tag + " 扫描失败: " + t);
        }
    }
}
