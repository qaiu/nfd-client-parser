package cn.qaiu.nfd.share;

import java.util.function.Supplier;

/**
 * Runtime switch for the hosted parser at {@code 189.qaiu.top}.
 *
 * <p>The hosted API is optional: when no key is configured everything stays on {@code cn.qaiu:parser}
 * and no share link leaves the device. Front-ends register a supplier so an edited key takes effect
 * on the next parse without restarting, similar to {@link ShareSession#useCredentials}.
 */
public final class ApiSettings {

    public static final String DEFAULT_BASE = "https://189.qaiu.top";

    private static volatile Supplier<String> keySource = () -> "";
    private static volatile String base = DEFAULT_BASE;

    private ApiSettings() {
    }

    /** Empty or blank key disables the hosted API and restores local parsing. */
    public static void use(Supplier<String> keys) {
        use(keys, DEFAULT_BASE);
    }

    public static void use(Supplier<String> keys, String baseUrl) {
        keySource = keys == null ? () -> "" : keys;
        base = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE : trimSlash(baseUrl.trim());
    }

    public static boolean enabled() {
        return !key().isEmpty();
    }

    public static String key() {
        String value = keySource.get();
        return value == null ? "" : value.trim();
    }

    public static String base() {
        return base;
    }

    /** Throws the message the UI should show when the hosted API is selected without a key. */
    public static void requireKey() {
        if (!enabled()) {
            throw new ApiShareSession.ApiFailure("请先在「设置 → 在线解析」中填写 API Key");
        }
    }

    static String trimSlash(String url) {
        String value = url;
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }
}