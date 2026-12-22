package cn.qaiu.nfd.share;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Turns parser exceptions into one-line Chinese messages for the UI. */
public final class ShareErrors {

    private static final Pattern JSON_MESSAGE =
            Pattern.compile("\"(?:message|msg|info|errmsg|error_msg)\"\\s*:\\s*\"([^\"]{1,120})\"");
    private static final int MAX_LENGTH = 160;
    /**
     * Links echoed in error messages. Their query string (for example a password parameter) says
     * nothing about why parsing failed, so it is dropped before the message is classified.
     */
    private static final Pattern URL = Pattern.compile("(?i)https?(?::|%3a)(?:/|%2f){2}[^\\s\"'<>]+");
    /** A password query parameter outside a recognisable URL, e.g. {@code url=x&pwd=...}. */
    private static final Pattern PASSWORD_QUERY =
            Pattern.compile("(?i)(?<=[?&])(?:pwd|password|passwd)(?:=|%3d)[^&\\s\"'<>]*");
    /** Wording such as 不能据此判断分享已失效 says the share may well still be valid. */
    private static final Pattern NOT_EXPIRED_EVIDENCE = Pattern.compile(
            "(?:不能|无法|不足以|不可|不要|未必|不一定)[^，。；;,.\\n]{0,8}?(?:判断|说明|认为|确定|代表|表示|意味着)[^，。；;,.\\n]{0,8}?失效");

    private ShareErrors() {
    }

    public static String friendly(Throwable error) {
        if (error == null) {
            return "未知错误";
        }
        ShareSession.ParseFailure both = find(error, ShareSession.ParseFailure.class);
        if (both != null) {
            return both.getMessage();
        }
        ApiShareSession.ApiFailure api = find(error, ApiShareSession.ApiFailure.class);
        if (api != null) {
            String message = api.getMessage() == null ? "" : api.getMessage().trim();
            return message.isEmpty() ? "在线解析失败" : message;
        }
        String all = withoutLinkParameters(collectMessages(error));
        String lower = all.toLowerCase(Locale.ROOT);
        if (has(error, UnknownHostException.class) || lower.contains("failed to resolve") || lower.contains("unknownhost")) {
            return "网络不可用或无法解析网盘域名";
        }
        if (has(error, TimeoutException.class) || lower.contains("timeout") || lower.contains("timed out") || all.contains("超时")) {
            return "解析超时，网盘服务器响应过慢，请稍后重试";
        }
        if (has(error, ConnectException.class) || lower.contains("connection refused")) {
            return "无法连接网盘服务器";
        }
        if (lower.contains("unsupported share url") || all.contains("不支持")) {
            return "暂不支持该分享链接";
        }
        if (all.contains("分享链接为空")) {
            return "请先粘贴分享链接";
        }
        String detail = providerMessage(all);
        if (!all.contains("提取码") && (all.contains("登录") || lower.contains("auths.")
                || lower.contains("refresh_token"))) {
            return "该网盘需要登录信息，请在「设置 → 网盘账号」中填写"
                    + (detail.isEmpty() ? "" : "：" + detail);
        }
        if (all.contains("密码") || all.contains("提取码") || lower.contains("pwd") || lower.contains("password")) {
            return "提取码错误或缺少提取码" + (detail.isEmpty() ? "" : "：" + detail);
        }
        String expiry = NOT_EXPIRED_EVIDENCE.matcher(all).replaceAll(" ");
        if (expiry.contains("不存在") || expiry.contains("取消") || expiry.contains("失效") || expiry.contains("过期")
                || expiry.contains("违规") || expiry.contains("删除")) {
            return "分享已失效" + (detail.isEmpty() ? "" : "：" + detail);
        }
        if (!detail.isEmpty()) {
            return "解析失败：" + detail;
        }
        return "解析失败：" + shorten(rootMessage(error));
    }

    static String withoutLinkParameters(String text) {
        String stripped = URL.matcher(text).replaceAll(match -> {
            String url = match.group();
            int query = url.indexOf('?');
            int encoded = url.toLowerCase(Locale.ROOT).indexOf("%3f");
            if (query < 0 || (encoded >= 0 && encoded < query)) {
                query = encoded;
            }
            return query < 0 ? url : url.substring(0, query);
        });
        return PASSWORD_QUERY.matcher(stripped).replaceAll(" ");
    }

    private static String providerMessage(String all) {
        Matcher matcher = JSON_MESSAGE.matcher(all);
        return matcher.find() ? matcher.group(1).trim() : "";
    }

    private static String collectMessages(Throwable error) {
        StringBuilder out = new StringBuilder();
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 10) {
            if (current.getMessage() != null) {
                out.append(current.getMessage()).append('\n');
            }
            current = current.getCause();
        }
        return out.toString();
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        String message = null;
        int depth = 0;
        while (current != null && depth++ < 10) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage();
            }
            current = current.getCause();
        }
        if (message == null) {
            return error.getClass().getSimpleName();
        }
        int marker = message.indexOf(" - ");
        return marker > 0 && marker < 80 ? message.substring(marker + 3) : message;
    }

    private static String shorten(String message) {
        String single = message.replaceAll("\\s+", " ").trim();
        return single.length() > MAX_LENGTH ? single.substring(0, MAX_LENGTH) + "…" : single;
    }

    private static boolean has(Throwable error, Class<? extends Throwable> type) {
        return find(error, type) != null;
    }

    private static <T extends Throwable> T find(Throwable error, Class<T> type) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth++ < 10) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }
}
