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
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** 主进程读取小型缓存，未命中时在后台预热，结果供下次进程启动使用。 */
public final class DexKitCache {
    private DexKitCache() {}

    // 只在读写小记录和登记任务时持锁，主线程不等扫描。
    private static final Object IO_LOCK = new Object();
    private static final Set<File> PENDING = new HashSet<>();

    public static long versionCode(Context context) throws android.content.pm.PackageManager.NameNotFoundException {
        android.content.pm.PackageInfo info = context.getPackageManager()
                .getPackageInfo(context.getPackageName(), 0);
        return android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    public interface Rule {
        /** 空串表示没有唯一匹配。异常表示扫描失败，允许下次重试。 */
        String find(DexKitBridge bridge) throws Exception;
    }

    /** 无唯一匹配时仍允许已知版本使用经过校验的映射，不重复扫描。 */
    public static <T> T lookup(Context context, String name, int revision, long version,
                               Rule rule, Function<String, T> decode, Supplier<T> fallback) {
        File apk = new File(context.getApplicationInfo().sourceDir);
        String tag = name + " v" + version + " r" + revision;
        String key = "dk2.3.0:" + revision + ":" + version + ":" + apk + ":" + apk.length() + ":" + apk.lastModified();
        File path = new File(context.getCodeCacheDir(), "friendlyschool-" + name);
        AtomicFile file = new AtomicFile(path);
        String reason = "版本或文件变更";
        try {
            String value = read(file, key);
            if (value != null) {
                if (value.isEmpty()) {
                    Xp.log("DexKit " + tag + " 无唯一匹配");
                    return fallback.get();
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
        boolean schedule;
        synchronized (IO_LOCK) {
            schedule = PENDING.add(path);
        }
        if (schedule) {
            Xp.log("DexKit " + tag + " " + reason + "，排队扫描");
            enqueue(path, tag, () -> scan(apk, tag, file, key, rule, decode));
        }
        return fallback.get();
    }

    private static void enqueue(File path, String tag, Runnable scan) {
        Runnable worker = () -> {
            try {
                scan.run();
            } finally {
                finished(path);
            }
        };
        boolean posted = new Handler(Looper.getMainLooper()).postDelayed(() -> {
            try {
                new Thread(worker, "FS-DexKit").start();
            } catch (Throwable error) {
                finished(path);
                Xp.log("DexKit " + tag + " 无法启动扫描: " + error);
            }
        }, 1500);
        if (!posted) finished(path);
    }

    private static void finished(File path) {
        synchronized (IO_LOCK) {
            PENDING.remove(path);
        }
    }

    private static String read(AtomicFile file, String key) throws IOException {
        synchronized (IO_LOCK) {
            try (DataInputStream in = new DataInputStream(file.openRead())) {
                return key.equals(in.readUTF()) ? in.readUTF() : null;
            }
        }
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
            write(file, key, result);
            Xp.log("DexKit " + tag + (result.isEmpty() ? " 无唯一匹配" : " 已缓存")
                    + " 耗时 " + (SystemClock.elapsedRealtime() - start) + "ms");
        } catch (Throwable t) {
            Xp.log("DexKit " + tag + " 扫描失败: " + t);
        }
    }

    private static void write(AtomicFile file, String key, String result) throws IOException {
        synchronized (IO_LOCK) {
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
        }
    }
}
