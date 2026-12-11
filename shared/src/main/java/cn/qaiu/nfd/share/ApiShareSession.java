package cn.qaiu.nfd.share;

import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Share session on top of the hosted parser at {@code 189.qaiu.top} (API docs:
 * {@code https://nfd189.apifox.cn/}), used when the user configured their own API key.
 *
 * <p>Listing and link details do not consume quota ({@code /v2/getFileList}, {@code /v2/linkInfo});
 * parsing a file ({@code /json/parser} or a {@code /d|/f} redirect) consumes one call per request.
 *
 * <p>The key travels only in the {@code X-API-Key} header of requests to the configured API origin,
 * never in a URL and never to any other host: listings, download tasks, server access logs and
 * reverse-proxy logs thus stay free of the key. Redirects are followed by hand so a row that points
 * elsewhere cannot carry the header along, and every message shown to the user is redacted first.
 */
public final class ApiShareSession implements ShareBrowser {

    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 30_000;
    private static final String USER_AGENT = "nfd-client";
    /** Used for the pan itself when the API does not spell out a downloader UA. */
    private static final String BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    /** Public single-file share used only to check a key; link details do not consume quota. */
    static final String SAMPLE_LINK = "https://www.ilanzou.com/s/LEBZySxF";

    private final String shareUrl;
    private final String password;
    private volatile String panName = "";
    private volatile String type = "";
    private volatile Map<String, String> headers = Map.of();
    /** Why the last {@code /d} or {@code /json} attempt failed; shown verbatim so bugs are diagnosable. */
    private volatile String detail = "";
    private volatile boolean detailsLoaded;

    private ApiShareSession(String shareUrl, String password) {
        this.shareUrl = shareUrl;
        this.password = password == null ? "" : password.trim();
    }

    public static ApiShareSession open(String shareUrl, String password) {
        ApiSettings.requireKey();
        String url = ShareSession.extractUrl(shareUrl);
        if (url.isEmpty()) {
            throw new ApiFailure("分享链接为空");
        }
        if (!isHttp(url)) {
            throw new ApiFailure("分享链接格式不正确：" + url);
        }
        return new ApiShareSession(url, password);
    }

    @Override
    public String type() {
        loadDetails();
        return type;
    }

    @Override
    public String panName() {
        loadDetails();
        return panName;
    }

    @Override
    public String password() {
        return password;
    }

    @Override
    public String mode() {
        return ShareSession.MODE_API;
    }

    @Override
    public synchronized ShareSession.Listing list(String dirId, int page, String cursor) {
        loadDetails();
        JsonArray files = listFiles(dirId);
        List<ShareSession.Entry> entries = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            JsonObject file = files.getJsonObject(i);
            if (file != null) {
                entries.add(toEntry(file));
            }
        }
        return new ShareSession.Listing(panName, type, List.copyOf(entries), Math.max(1, page), false, null, false, "");
    }

    @Override
    public synchronized ShareSession.Listing browse() {
        ShareSession.Listing listing = null;
        RuntimeException listError = null;
        try {
            listing = list(null);
        } catch (RuntimeException ex) {
            listError = ex;
        }
        if (listing != null && !listing.entries().isEmpty()) {
            return listing;
        }
        try {
            ShareSession.Entry file = singleFileEntry();
            String note;
            if (listError == null) {
                note = "目录接口没有返回文件，已按单文件分享解析";
            } else {
                note = "目录解析失败（" + ShareErrors.friendly(listError) + "），已按单文件分享解析";
            }
            return new ShareSession.Listing(panName, type, List.of(file), 1, false, null, true, note);
        } catch (RuntimeException fileError) {
            if (listError == null) {
                return listing;
            }
            throw ShareSession.bothFailed(listError, fileError);
        }
    }

    @Override
    public synchronized ShareSession.Listing openFolder(ShareSession.Entry entry, int page, String cursor) {
        if (entry == null || !entry.folder()) {
            throw new IllegalArgumentException("不是文件夹");
        }
        return list(entry.parserUrl(), page, cursor);
    }

    @Override
    public synchronized ShareSession.DirectLink resolve(ShareSession.Entry entry) {
        loadDetails();
        String fallbackName = entry == null || entry.fileName() == null || entry.fileName().isBlank()
                ? "download"
                : entry.fileName();
        if (entry != null && entry.parserUrl() != null && !entry.parserUrl().isBlank()) {
            detail = "";
            String direct = followRedirect(entry.parserUrl());
            if (direct == null) {
                direct = parseByKey(entry.parserUrl());
            }
            if (direct != null) {
                return new ShareSession.DirectLink(direct, fallbackName, headers);
            }
            // A row inside a folder must never fall back to a share-level parse: the server answers
            // "该分享包含 N 个文件夹，无法直接解析为单个文件", which reads like the download itself failed.
            String reason = detail.isBlank() ? "接口没有返回 Location 或直链" : detail;
            throw new ApiFailure("在线解析没有返回这个文件的下载地址（" + reason + "；该行 "
                    + snippet(pathOf(entry.parserUrl())) + "），请刷新目录后重试");
        }
        // No API link on the row (a single-file share): parse the share again so the link is fresh.
        ShareSession.DirectLink direct = parseDirect();
        String name = direct.fileName() == null || direct.fileName().isBlank() ? fallbackName : direct.fileName();
        return new ShareSession.DirectLink(direct.url(), name, direct.headers());
    }

    @Override
    public synchronized ShareSession.DirectLink parseDirect() {
        loadDetails();
        JsonObject data = data(fetch(query("/json/parser", null)));
        String direct = data.getString("directLink");
        if (!isHttp(direct)) {
            String message = redact(data.getString("msg"));
            throw new ApiFailure(message == null || message.isBlank() ? "没有解析到下载地址" : message);
        }
        String name = "";
        long size = -1;
        String sizeText = "";
        JsonObject info = data.getJsonObject("fileInfo");
        if (info != null) {
            name = info.getString("fileName", "");
            Object raw = info.getValue("size");
            size = raw instanceof Number number ? number.longValue() : -1;
            sizeText = info.getString("sizeStr", "");
        }
        if (sizeText.isBlank() && size >= 0) {
            sizeText = ShareSession.formatSize(size);
        }
        return new ShareSession.DirectLink(direct, name.isBlank() ? "download" : name, headers);
    }

    /** {@code /v2/linkInfo} is free and tells us the pan name plus any required download headers. */
    private void loadDetails() {
        if (detailsLoaded) {
            return;
        }
        synchronized (this) {
            if (detailsLoaded) {
                return;
            }
            try {
                JsonObject data = data(fetch(query("/v2/linkInfo", null)));
                JsonObject share = data.getJsonObject("shareLinkInfo");
                if (share != null) {
                    String name = share.getString("panName", "");
                    String kind = share.getString("type", "");
                    panName = name == null ? "" : name;
                    type = kind == null ? "" : kind;
                    headers = headerMap(share);
                }
            } catch (RuntimeException ignored) {
                // Details are decoration; listing and parsing still work without them.
            } finally {
                detailsLoaded = true;
            }
        }
    }

    private JsonArray listFiles(String dirId) {
        String url;
        if (dirId != null && !dirId.isBlank()) {
            url = absolute(dirId);
            if (!isHttp(url)) {
                url = query("/v2/getFileList", "dirId=" + encode(dirId));
            }
        } else {
            url = query("/v2/getFileList", null);
        }
        Object payload = fetch(url).getValue("data");
        if (payload instanceof JsonArray array) {
            return array;
        }
        if (payload instanceof JsonObject object) {
            for (String key : List.of("list", "files", "entries")) {
                JsonArray nested = object.getJsonArray(key);
                if (nested != null) {
                    return nested;
                }
            }
        }
        return new JsonArray();
    }

    private ShareSession.Entry singleFileEntry() {
        ShareSession.DirectLink direct = parseDirect();
        String name = direct.fileName();
        String ext = "";
        int dot = name == null ? -1 : name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        }
        // parserUrl stays empty so an expired link is parsed again instead of being reused.
        return new ShareSession.Entry(name, "", ext, -1, "", null, false);
    }

    private ShareSession.Entry toEntry(JsonObject file) {
        String name = file.getString("fileName", "");
        String fileType = file.getString("fileType", "");
        String parserUrl = file.getString("parserUrl");
        boolean folder = isFolder(fileType, parserUrl);
        Object raw = file.getValue("size");
        long size = raw instanceof Number number ? number.longValue() : -1;
        String sizeText = file.getString("sizeStr", "");
        if (sizeText == null || sizeText.isBlank()) {
            sizeText = size >= 0 && !folder ? ShareSession.formatSize(size) : "";
        }
        return new ShareSession.Entry(name, file.getString("fileId", ""), fileType, size, sizeText,
                parserUrl == null ? null : absolute(sanitize(parserUrl)), folder);
    }

    /** File rows expose a {@code /d|/f} redirect; following it without reading the body yields the link. */
    private String followRedirect(String parserUrl) {
        String url = absolute(sanitize(parserUrl));
        if (!isHttp(url)) {
            return null;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (!sameOrigin(url, ApiSettings.base())) {
            detail = "该行的下载链接不在 " + hostOf(ApiSettings.base()) + " 上，已拒绝向它发送 API Key";
            return null;
        }
        if (lower.contains("/json/")) {
            try {
                return directLinkOf(url);
            } catch (RuntimeException ex) {
                return null;
            }
        }
        if (isMetadataRoute(lower)) {
            detail = "该行的下载链接指向接口地址而不是文件：" + snippet(pathOf(url));
            return null;
        }
        // /d, /f and /v2/redirectUrl/<type>/<key> all answer with a redirect that carries the direct link.
        HttpURLConnection connection = null;
        try {
            connection = connect(url);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("GET");
            int code = connection.getResponseCode();
            if (code >= 300 && code < 400) {
                String location = connection.getHeaderField("Location");
                if (isHttp(location)) {
                    return location.trim();
                }
                if (location != null && location.startsWith("/")) {
                    return ApiSettings.base() + location;
                }
                detail = "下载路由返回 " + code + "，Location 不是直链";
                return null;
            }
            // Some deployments answer with JSON instead of a redirect; accept that shape too.
            String body = read(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
            String direct = directLinkOf(body);
            if (direct == null) {
                detail = "下载路由返回 HTTP " + code + " " + snippet(body);
            }
            return direct;
        } catch (IOException ex) {
            detail = "下载路由请求失败：" + ex.getClass().getSimpleName();
            return null;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    /** {@code /v2/linkInfo} and friends describe the share; they never serve a file. */
    private static boolean isMetadataRoute(String url) {
        for (String route : List.of("/v2/linkinfo", "/v2/getfilelist", "/v2/statisticsinfo", "/v2/view/", "/v2/check")) {
            if (url.contains(route)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Second attempt that asks the JSON endpoint for the same file key, for deployments where the
     * {@code /d/{type}/{key}} route needs more than the API key header (for example a password).
     */
    private String parseByKey(String parserUrl) {
        String path = pathOf(parserUrl);
        String[] parts = typeAndKeyOf(path);
        if (parts == null) {
            return null;
        }
        String jsonPath = "/json/" + parts[0] + "/" + parts[1];
        try {
            return directLinkOf(ApiSettings.base() + jsonPath);
        } catch (RuntimeException ex) {
            detail = (detail.isBlank() ? "" : detail + "；") + "/json 失败：" + snippet(ex.getMessage());
            return null;
        }
    }

    /**
     * Takes the {@code <type>/<key>} pair out of every link shape the API hands out:
     * {@code /d/lz/x}, {@code /f/lz/x} and {@code /v2/redirectUrl/p139/x}.
     */
    private static String[] typeAndKeyOf(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        for (String marker : List.of("/v2/redirecturl/", "/d/", "/f/")) {
            int index = path.toLowerCase(Locale.ROOT).indexOf(marker);
            if (index < 0) {
                continue;
            }
            String rest = path.substring(index + marker.length());
            String[] parts = rest.split("/");
            if (parts.length == 2 && !parts[0].isBlank() && !parts[1].isBlank()) {
                return new String[] {parts[0], parts[1]};
            }
        }
        return null;
    }

    /** One-line, length-capped form of a server body so error text stays readable in the task list. */
    private static String snippet(String text) {
        if (text == null) {
            return "";
        }
        String flat = redact(text).replaceAll("\\s+", " ").trim();
        return flat.length() <= 120 ? flat : flat.substring(0, 120) + "…";
    }

    private static String pathOf(String url) {
        if (url == null) {
            return "";
        }
        int query = url.indexOf('?');
        return query < 0 ? url : url.substring(0, query);
    }

    /** Pulls {@code data.directLink} out of a URL or a JSON body; returns {@code null} when absent. */
    private String directLinkOf(String urlOrBody) {
        if (urlOrBody == null || urlOrBody.isBlank()) {
            return null;
        }
        String text = urlOrBody.trim();
        if (isHttp(text)) {
            JsonObject json = fetch(text);
            return directLinkOf(json);
        }
        JsonObject json = parse(text);
        return directLinkOf(json);
    }

    private static String directLinkOf(JsonObject json) {
        if (json == null) {
            return null;
        }
        Object payload = json.getValue("data");
        String direct = null;
        if (payload instanceof JsonObject object) {
            direct = object.getString("directLink");
        } else if (payload instanceof String value) {
            direct = value;
        }
        if (direct == null || direct.isBlank()) {
            direct = json.getString("directLink");
        }
        return isHttp(direct) ? direct.trim() : null;
    }

    /**
     * Removes secrets from text before it reaches a task row, the history file or the log: the key
     * itself (it may echo back in a server message) and any {@code token=} style query parameter.
     */
    static String redact(String text) {
        if (text == null || text.isBlank()) {
            return text;
        }
        String out = text.replaceAll("(?i)([?&](?:token|api[_-]?key|key)=)[^&\\s\"']*", "$1***");
        String key = ApiSettings.key();
        if (!key.isEmpty()) {
            out = out.replace(key, "***");
        }
        return out;
    }

    private String query(String path, String extra) {
        StringBuilder url = new StringBuilder(ApiSettings.base()).append(path)
                .append("?url=").append(encode(shareUrl));
        if (!password.isEmpty()) {
            url.append("&pwd=").append(encode(password));
        }
        if (extra != null && !extra.isBlank()) {
            url.append('&').append(extra);
        }
        return url.toString();
    }

    private JsonObject fetch(String url) {
        return fetch(url, ApiSettings.key());
    }

    private static JsonObject fetch(String url, String key) {
        String target = url;
        for (int hop = 0; hop <= 3; hop++) {
            HttpURLConnection connection = null;
            try {
                connection = connect(target, key);
                // Redirects are not followed automatically: a 302 must never carry the key elsewhere.
                connection.setInstanceFollowRedirects(false);
                connection.setRequestMethod("GET");
                int code = connection.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = connection.getHeaderField("Location");
                    if (!isHttp(location)) {
                        throw new ApiFailure("接口返回了 " + code + "，但没有给出可用的跳转地址");
                    }
                    target = location.trim();
                    continue;
                }
                String body = read(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
                JsonObject json = parse(body);
                if (json == null) {
                    throw new ApiFailure("189 接口返回了无法识别的数据（HTTP " + code + "）");
                }
                Boolean success = json.getBoolean("success");
                Integer apiCode = json.getInteger("code");
                String message = redact(json.getString("msg", ""));
                if (code == 401 || code == 403 || apiCode != null && (apiCode == 401 || apiCode == 403)) {
                    throw new ApiFailure("API Key 无效或额度不足" + (message.isBlank() ? "" : "：" + message));
                }
                if (Boolean.FALSE.equals(success) || apiCode != null && apiCode != 200 || code >= 400) {
                    throw new ApiFailure(message.isBlank() ? "解析失败（HTTP " + code + "）" : message);
                }
                return json;
            } catch (IOException ex) {
                throw new IllegalStateException("连接 189 解析接口失败：" + ex.getClass().getSimpleName()
                        + (ex.getMessage() == null ? "" : " " + redact(ex.getMessage())), ex);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw new ApiFailure("189 接口重定向次数过多，已停止请求");
    }

    /**
     * Checks a key against a public sample link ({@code /v2/linkInfo} costs no quota) and returns a
     * short message for the settings screen. Throws {@link ApiFailure} with the server's message.
     */
    public static String testKey(String key) {
        String value = key == null ? "" : key.trim();
        if (value.isEmpty()) {
            throw new ApiFailure("请先填写 API Key");
        }
        String url = ApiSettings.base() + "/v2/linkInfo?url=" + encode(SAMPLE_LINK);
        JsonObject data = data(fetch(url, value));
        JsonObject share = data.getJsonObject("shareLinkInfo");
        String pan = share == null ? "" : share.getString("panName", "");
        return pan == null || pan.isBlank() ? "API Key 可用" : "API Key 可用（" + pan + "）";
    }

    private static JsonObject data(JsonObject json) {
        JsonObject data = json.getJsonObject("data");
        if (data == null) {
            throw new ApiFailure(redact(json.getString("msg", "接口没有返回数据")));
        }
        return data;
    }

    private static HttpURLConnection connect(String url) throws IOException {
        return connect(url, ApiSettings.key());
    }

    private static HttpURLConnection connect(String url, String key) throws IOException {
        requireApiOrigin(url);
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        connection.setRequestProperty("X-API-Key", key == null ? "" : key);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", USER_AGENT);
        return connection;
    }

    /**
     * Refuses to attach the key to anything but the configured API origin. Rows come from the server
     * and are plain strings, so scheme, host and effective port are compared on every request.
     */
    private static void requireApiOrigin(String url) throws IOException {
        if (!sameOrigin(url, ApiSettings.base())) {
            throw new IOException("已拒绝向非 189 API 域名（" + hostOf(url) + "）发送 API Key");
        }
    }

    private static boolean sameOrigin(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        try {
            URL a = new URL(left.trim());
            URL b = new URL(right.trim());
            return a.getProtocol().equalsIgnoreCase(b.getProtocol())
                    && a.getHost().equalsIgnoreCase(b.getHost())
                    && effectivePort(a) == effectivePort(b);
        } catch (IOException ex) {
            return false;
        }
    }

    private static int effectivePort(URL url) {
        if (url.getPort() != -1) {
            return url.getPort();
        }
        return "https".equalsIgnoreCase(url.getProtocol()) ? 443 : 80;
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (IOException ex) {
            return "未知地址";
        }
    }

    /** Expands a relative {@code /d/...} path returned by the API. */
    static String absolute(String url) {
        if (url == null) {
            return null;
        }
        String value = url.trim();
        if (value.startsWith("/")) {
            return ApiSettings.base() + value;
        }
        return value;
    }

    /** Drops the {@code token} query parameter so the key never reaches listings or task files. */
    static String sanitize(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }
        String value = url.trim();
        int query = value.indexOf('?');
        if (query < 0) {
            return value;
        }
        String head = value.substring(0, query);
        String tail = value.substring(query + 1);
        StringBuilder kept = new StringBuilder();
        for (String part : tail.split("&")) {
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            String key = eq >= 0 ? part.substring(0, eq) : part;
            if (key.equalsIgnoreCase("token")) {
                continue;
            }
            if (kept.length() > 0) {
                kept.append('&');
            }
            kept.append(part);
        }
        return kept.length() == 0 ? head : head + "?" + kept;
    }

    private Map<String, String> headerMap(JsonObject share) {
        Map<String, String> result = new LinkedHashMap<>();
        JsonObject other = share.getJsonObject("otherParam");
        if (other != null) {
            mergeHeaders(result, other.getValue("downloadHeaders"));
            for (String field : other.fieldNames()) {
                if (field.equalsIgnoreCase("downloadHeaders")) {
                    continue;
                }
                Object value = other.getValue(field);
                if (!(value instanceof String text) || text.isBlank()) {
                    continue;
                }
                String header = headerName(field);
                if (header != null) {
                    result.putIfAbsent(header, text.trim());
                }
            }
        }
        if (!result.containsKey("User-Agent")) {
            // Several pans answer 403 to anything that is not a browser; the API's own UA wins if given.
            result.put("User-Agent", BROWSER_UA);
        }
        if (!result.containsKey("Referer")) {
            String referer = refererFor(type);
            if (referer != null) {
                result.put("Referer", referer);
            }
        }
        return Map.copyOf(result);
    }

    /** Accepts {@code {"K":"V"}} objects as well as the string form some pans hand out. */
    private static void mergeHeaders(Map<String, String> target, Object raw) {
        if (raw == null) {
            return;
        }
        if (raw instanceof JsonObject nested) {
            for (String key : nested.fieldNames()) {
                Object value = nested.getValue(key);
                if (value != null) {
                    target.put(key, String.valueOf(value));
                }
            }
            return;
        }
        if (!(raw instanceof String text) || text.isBlank()) {
            return;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("{")) {
            try {
                mergeHeaders(target, new JsonObject(trimmed));
                return;
            } catch (RuntimeException ignored) {
                // fall through to the "K: V" form
            }
        }
        for (String line : trimmed.split("[\\r\\n,;]+")) {
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = line.substring(0, colon).trim().replace("\"", "");
            String value = line.substring(colon + 1).trim().replace("\"", "");
            String header = headerName(name);
            if (header != null && !value.isEmpty()) {
                target.put(header, value);
            }
        }
    }

    /** Normalises the aliases pans use for the two headers that actually matter. */
    private static String headerName(String field) {
        if (field == null) {
            return null;
        }
        String name = field.trim();
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("ua") || lower.equals("useragent") || lower.equals("user-agent")) {
            return "User-Agent";
        }
        if (lower.equals("referer") || lower.equals("referrer")) {
            return "Referer";
        }
        if (lower.equals("cookie")) {
            return "Cookie";
        }
        if (lower.equals("origin")) {
            return "Origin";
        }
        if (name.indexOf('-') > 0 && name.indexOf(' ') < 0) {
            return name;
        }
        return null;
    }

    private static String refererFor(String type) {
        if (type == null) {
            return null;
        }
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "qk", "quark" -> "https://pan.quark.cn/";
            case "uc" -> "https://drive.uc.cn/";
            case "189", "ty" -> "https://cloud.189.cn/";
            case "123" -> "https://www.123pan.com/";
            case "ali", "alipan" -> "https://www.alipan.com/";
            case "cow" -> "https://cowtransfer.com/";
            case "pcx" -> "https://pan-yz.chaoxing.com/";
            case "p139", "139", "cmcc" -> "https://yun.139.com/";
            default -> null;
        };
    }

    private static JsonObject parse(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return new JsonObject(body);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) >= 0) {
                out.write(buffer, 0, count);
            }
            return out.toString(StandardCharsets.UTF_8);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static boolean isFolder(String fileType, String parserUrl) {
        if (parserUrl != null && parserUrl.contains("/v2/getFileList")) {
            return true;
        }
        if (fileType == null) {
            return false;
        }
        String type = fileType.trim().toLowerCase(Locale.ROOT);
        return type.equals("folder") || type.equals("dir") || type.equals("directory");
    }

    private static boolean isHttp(String url) {
        if (url == null) {
            return false;
        }
        String trimmed = url.trim();
        return trimmed.regionMatches(true, 0, "http://", 0, 7)
                || trimmed.regionMatches(true, 0, "https://", 0, 8);
    }

    /** Failure reported by the hosted API; the message already reads well in the UI. */
    public static final class ApiFailure extends RuntimeException {
        public ApiFailure(String message) {
            super(message);
        }
    }
}