package cn.qaiu.nfd.share;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Official web-login pages and the cookie/token rules used by the Android and
 * desktop clients. Keep this as the single source of truth so the two UIs
 * cannot drift on URL, host allowlists, or credential keys.
 */
public enum WebLogin {

    QUARK("qk", "https://pan.quark.cn/?fr=pc&platform=pc", "pan.quark.cn", "quark.cn", "cookie"),
    UC("uc", "https://drive.uc.cn/", "drive.uc.cn", "uc.cn", "cookie"),
    PAN123("ye", "https://yun.123pan.cn/", "yun.123pan.cn", "123pan.cn", "token");

    public static final List<WebLogin> PROVIDERS = List.of(values());

    /** JS read of 123's login token; only from the drive origin, never the SSO host. */
    public static final String PAN123_TOKEN_SCRIPT =
            "location.origin === 'https://yun.123pan.cn' ? localStorage.getItem('authorToken') : null";

    /** Clears the current origin's localStorage and sessionStorage; storage blocked by the page is ignored. */
    public static final String CLEAR_WEB_STORAGE_SCRIPT =
            "try { localStorage.clear(); sessionStorage.clear(); } catch (e) {}";

    /** Shown after the "clear login info" button removed the built-in browser's login state. */
    public static final String WEB_LOGIN_CLEARED_MESSAGE = "已清除内置浏览器登录信息，不影响其他浏览器";

    private static final Pattern JWT =
            Pattern.compile("[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+");
    private static final Pattern CHROME_VERSION = Pattern.compile("Chrome/[0-9.]+");
    private static final String FALLBACK_CHROME = "Chrome/131.0.0.0";

    private final String type;
    private final String url;
    private final String credentialHost;
    private final String domain;
    private final String field;

    WebLogin(String type, String url, String credentialHost, String domain, String field) {
        this.type = type;
        this.url = url;
        this.credentialHost = credentialHost;
        this.domain = domain;
        this.field = field;
    }

    public String type() {
        return type;
    }

    public String url() {
        return url;
    }

    public String credentialHost() {
        return credentialHost;
    }

    public String domain() {
        return domain;
    }

    /** AuthStore field written after a successful login: {@code cookie} or {@code token}. */
    public String field() {
        return field;
    }

    public static WebLogin forType(String type) {
        if (type == null) {
            return null;
        }
        for (WebLogin login : values()) {
            if (login.type.equals(type)) {
                return login;
            }
        }
        return null;
    }

    /**
     * Spoofs a desktop Chrome UA. The default JavaFX WebKit UA contains
     * {@code JavaFX/21} and {@code AppleWebKit/625.1}, which makes Quark and UC
     * serve a mobile download landing page instead of the official login page.
     * If {@code current} already reports a Chrome version, that version is kept.
     */
    public static String desktopChromeUserAgent(String current) {
        String chrome = FALLBACK_CHROME;
        if (current != null) {
            Matcher matcher = CHROME_VERSION.matcher(current);
            if (matcher.find()) {
                chrome = matcher.group();
            }
        }
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                + chrome + " Safari/537.36";
    }

    public boolean allowsNavigation(String url) {
        String host = secureHost(url);
        if (host == null) {
            return false;
        }
        return host.equals(domain) || host.endsWith("." + domain)
                || (this == QUARK && (host.equals("uc.cn") || host.endsWith(".uc.cn")));
    }

    public boolean canRead(String url) {
        return credentialHost.equals(secureHost(url));
    }

    static String secureHost(String url) {
        if (url == null) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException ex) {
            return null;
        }
        String host = uri.getHost();
        if (host == null) {
            return null;
        }
        host = host.toLowerCase(Locale.ROOT);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null) {
            return null;
        }
        if (uri.getPort() != -1 && uri.getPort() != 443) {
            return null;
        }
        return host;
    }

    /** True when a Cookie header includes the Quark/UC session pair {@code __pus} and {@code __puus}. */
    public boolean hasSession(String cookie) {
        Set<String> keys = new LinkedHashSet<>();
        if (cookie == null) {
            return false;
        }
        for (String pair : cookie.split(";")) {
            String[] parts = pair.trim().split("=", 2);
            if (parts.length == 2 && !parts[1].isBlank()) {
                keys.add(parts[0]);
            }
        }
        return keys.contains("__pus") && keys.contains("__puus");
    }

    public static String pan123Token(String value) {
        if (value == null) {
            return null;
        }
        String token = value.trim();
        if (token.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = token.substring(7).trim();
        }
        return token.length() <= 8192 && JWT.matcher(token).matches() ? token : null;
    }

    /** Joins a CookieHandler's {@code Cookie} header values, including HttpOnly cookies. */
    public static String cookieHeader(Map<String, List<String>> headers) {
        if (headers == null || headers.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() == null || !"Cookie".equalsIgnoreCase(entry.getKey())
                    || entry.getValue() == null) {
                continue;
            }
            for (String value : entry.getValue()) {
                if (value == null || value.isBlank()) {
                    continue;
                }
                if (out.length() > 0) {
                    out.append("; ");
                }
                out.append(value.trim());
            }
        }
        return out.toString();
    }
}
