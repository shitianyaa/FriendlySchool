package com.yiran.friendlyschool.targets.picacg;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;

/**
 * PicACG 自动打卡的纯 Java 策略层（无 Android 依赖，供离线单元测试直接覆盖）：
 *   1. 账号去重后缀（基于 token SHA-256 前 16 位 hex，避免明文凭据落盘或进日志）；
 *   2. 每日幂等、持久化业务失败冷却与进程内瞬时网络退避判断；
 *   3. 服务端 punch-in 回包分类（今日新打卡 / 今日已打卡 / 失败）与异常信息脱敏。
 */
final class PicaCheckInPolicy {

    /** 持久化业务/HTTP 失败后的最小重试间隔：10 分钟，防止服务端异常时高频重发。 */
    static final long RETRY_COOLDOWN_MS = 10L * 60L * 1000L;

    /** 进程内瞬时网络异常退避间隔：60 秒，不落盘，冷重启后允许立即重试。 */
    static final long NETWORK_BACKOFF_MS = 60L * 1000L;

    /** 阿里规约 01-(九)：线程安全 ISO 日期格式化器。 */
    static final DateTimeFormatter ISO_DAY = DateTimeFormatter.ISO_LOCAL_DATE;

    private static final int MAX_ERROR_MSG_LEN = 120;

    enum Decision {
        /** 首次打卡成功：写今日去重日期并弹一次 Toast。 */
        SUCCESS_NEW,
        /** 当天已打过卡：写今日去重日期，静默不弹窗。 */
        ALREADY_PUNCHED,
        /** 请求失败或未生效：不写去重日期，写失败冷却时间。 */
        FAILED
    }

    private PicaCheckInPolicy() {
    }

    static String formatDate(LocalDate date) {
        Objects.requireNonNull(date, "date 不能为空");
        return date.format(ISO_DAY);
    }

    /** 仅当存在非空登录 token 时才允许触发打卡。 */
    static boolean hasValidToken(String token) {
        return token != null && !token.trim().isEmpty();
    }

    /** 生成稳定的脱敏账号键后缀（SHA-256 前 8 字节），绝不暴露原始 token。 */
    static String accountKeySuffix(String token) {
        if (!hasValidToken(token)) {
            return "";
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(token.trim().getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(17);
            sb.append('_');
            for (int i = 0; i < 8 && i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                sb.append(Character.forDigit((v >>> 4) & 0x0F, 16));
                sb.append(Character.forDigit(v & 0x0F, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return "_" + Integer.toHexString(token.trim().hashCode());
        }
    }

    /** 判断今天是否应当跳过（已打卡，或仍在持久化业务失败冷却期内）。 */
    static boolean shouldSkip(String today, String lastSuccessDate, long lastAttemptMs, long nowMs) {
        if (today == null || today.isEmpty()) {
            return true;
        }
        if (today.equals(lastSuccessDate)) {
            return true;
        }
        return lastAttemptMs > 0L && nowMs >= lastAttemptMs && (nowMs - lastAttemptMs) < RETRY_COOLDOWN_MS;
    }

    /** 判断当前是否仍处于进程内瞬时网络异常退避窗口内。 */
    static boolean isInNetworkBackoff(long lastNetworkFailMs, long nowMs) {
        return lastNetworkFailMs > 0L && nowMs >= lastNetworkFailMs
                && (nowMs - lastNetworkFailMs) < NETWORK_BACKOFF_MS;
    }

    /** 截断并脱敏异常描述，避免把换行或潜在凭据带入 LSPosed 日志。 */
    static String sanitizeErrorMessage(String raw) {
        if (raw == null) {
            return "no-message";
        }
        String compact = raw.replace('\r', ' ').replace('\n', ' ').trim();
        if (compact.isEmpty()) {
            return "no-message";
        }
        String lower = compact.toLowerCase(Locale.ROOT);
        if (lower.contains("authorization") || lower.contains("token=") || lower.contains("password")) {
            return "redacted";
        }
        if (compact.length() > MAX_ERROR_MSG_LEN) {
            return compact.substring(0, MAX_ERROR_MSG_LEN) + "...";
        }
        return compact;
    }

    /**
     * 对官方 POST users/punch-in 回包分类。
     *
     * 典型成功结构：HTTP 200, GeneralResponse.data -> PunchInResponse.res ->
     *   - 首次打卡：status="ok", punchInLastDay="YYYY-MM-DD"
     *   - 重复打卡：status="fail", punchInLastDay="YYYY-MM-DD"（或 HTTP 400/410 且 message 含已打卡）
     */
    static Decision classify(int httpCode, String generalMessage, String resStatus, String punchInLastDay) {
        String statusLower = resStatus == null ? "" : resStatus.trim().toLowerCase(Locale.ROOT);
        String msgLower = generalMessage == null ? "" : generalMessage.trim().toLowerCase(Locale.ROOT);
        boolean hasLastDay = punchInLastDay != null && !punchInLastDay.trim().isEmpty();

        if (httpCode == 200) {
            if ("ok".equals(statusLower)) {
                return Decision.SUCCESS_NEW;
            }
            if ("fail".equals(statusLower) && hasLastDay) {
                return Decision.ALREADY_PUNCHED;
            }
        }
        if (msgLower.contains("already") || msgLower.contains("已签到")
                || msgLower.contains("已簽到") || msgLower.contains("已打卡")) {
            return Decision.ALREADY_PUNCHED;
        }
        return Decision.FAILED;
    }
}
