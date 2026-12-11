package cn.qaiu.nfd.share;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@link ApiShareSession} against a stand-in for 189.qaiu.top, so no real key is needed. */
class ApiShareSessionTest {

    private static final String KEY = "test-key";

    private HttpServer server;
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v2/linkInfo", exchange -> {
            record(exchange);
            send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":{\"downLink\":\"x\","
                    + "\"shareLinkInfo\":{\"panName\":\"蓝奏云\",\"type\":\"lz\",\"shareKey\":\"ia2cntg\","
                    + "\"otherParam\":{\"downloadHeaders\":{\"Referer\":\"https://www.lanzou.com/\"}}}}}");
        });
        server.createContext("/v2/getFileList", exchange -> {
            record(exchange);
            String query = exchange.getRequestURI().getQuery();
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            if (query != null && query.contains("dirId=sub")) {
                send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":[{\"fileName\":\"inner.txt\","
                        + "\"fileId\":\"2\",\"fileType\":\"txt\",\"size\":10,\"sizeStr\":\"10 B\","
                        + "\"parserUrl\":\"" + base + "/d/lz/inner?token=" + KEY + "\"}]}");
            } else {
                send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":["
                        + "{\"fileName\":\"子目录\",\"fileId\":\"1\",\"fileType\":\"folder\",\"size\":0,"
                        + "\"parserUrl\":\"/v2/getFileList?dirId=sub&token=" + KEY + "\"},"
                        + "{\"fileName\":\"demo.zip\",\"fileId\":\"9\",\"fileType\":\"zip\",\"size\":102400,"
                        + "\"sizeStr\":\"100 KB\",\"parserUrl\":\"" + base + "/d/lz/demo?token=" + KEY + "\"}]}");
            }
        });
        server.createContext("/d/", exchange -> {
            record(exchange);
            exchange.getResponseHeaders().add("Location", "https://cdn.example.com/demo.zip");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/json/parser", exchange -> {
            record(exchange);
            send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":{\"directLink\":"
                    + "\"https://cdn.example.com/one.zip\",\"fileInfo\":{\"fileName\":\"one.zip\","
                    + "\"size\":2048,\"sizeStr\":\"2 KB\",\"fileType\":\"zip\"}}}");
        });
        server.start();
        ApiSettings.use(() -> KEY, "http://127.0.0.1:" + server.getAddress().getPort() + "/");
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        ApiSettings.use(() -> "");
    }

    @Test
    void listsRootFolderAndMarksSubFolders() {
        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", "abcd 提取码");
        ShareSession.Listing listing = session.browse();

        assertEquals("蓝奏云", listing.panName());
        assertEquals("lz", listing.type());
        assertEquals(2, listing.entries().size());
        assertTrue(listing.entries().get(0).folder());
        assertFalse(listing.entries().get(1).folder());
        assertEquals("demo.zip", listing.entries().get(1).fileName());
        assertEquals("100 KB", listing.entries().get(1).sizeText());
    }

    @Test
    void keepsTheKeyOutOfListingRows() {
        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);
        ShareSession.Listing listing = session.browse();

        for (ShareSession.Entry entry : listing.entries()) {
            assertFalse(entry.parserUrl().contains("token="), "parserUrl must not carry the key");
        }
        assertEquals(List.of(KEY), keys.stream().distinct().toList());
    }

    @Test
    void opensSubFoldersThroughTheReturnedLink() {
        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);
        ShareSession.Entry folder = session.browse().entries().get(0);

        ShareSession.Listing listing = session.openFolder(folder);
        assertEquals(1, listing.entries().size());
        assertEquals("inner.txt", listing.entries().get(0).fileName());
    }

    @Test
    void followsTheRedirectOfAFileRowWithoutDownloadingIt() {
        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);
        ShareSession.Entry file = session.browse().entries().get(1);

        ShareSession.DirectLink link = session.resolve(file);
        assertEquals("https://cdn.example.com/demo.zip", link.url());
        assertEquals("demo.zip", link.fileName());
        assertEquals("https://www.lanzou.com/", link.headers().get("Referer"));
    }

    @Test
    void parsesSingleFileSharesThroughTheJsonEndpoint() {
        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/LEBZySxF", null);
        ShareSession.DirectLink link = session.parseDirect();

        assertEquals("https://cdn.example.com/one.zip", link.url());
        assertEquals("one.zip", link.fileName());
    }

    @Test
    void refusesToWorkWithoutAKey() {
        ApiSettings.use(() -> "");
        assertFalse(ApiSettings.enabled());
        ApiShareSession.ApiFailure failure = assertThrows(ApiShareSession.ApiFailure.class,
                () -> ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null));
        assertTrue(failure.getMessage().contains("API Key"));
    }

    @Test
    void stripsTheTokenParameterFromLinks() {
        assertEquals("http://h/d/lz/a?x=1",
                ApiShareSession.sanitize("http://h/d/lz/a?token=secret&x=1"));
        assertEquals("http://h/d/lz/a", ApiShareSession.sanitize("http://h/d/lz/a?token=secret"));
        assertEquals("/v2/getFileList?dirId=sub",
                ApiShareSession.sanitize("/v2/getFileList?dirId=sub&token=secret"));
    }

    @Test
    void reportsARejectedKey() {
        ApiSettings.use(() -> "bad-key", "http://127.0.0.1:" + server.getAddress().getPort());
        server.removeContext("/v2/getFileList");
        server.createContext("/v2/getFileList", exchange -> {
            record(exchange);
            send(exchange, 401, "{\"code\":401,\"success\":false,\"msg\":\"API Key 无效\"}");
        });

        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);
        ApiShareSession.ApiFailure failure = assertThrows(ApiShareSession.ApiFailure.class,
                () -> session.list(null));
        assertTrue(failure.getMessage().contains("API Key"));
    }

    @Test
    void recordsTheModeOfTheSessionThatListedTheRow() {
        ShareSession.Entry entry = new ShareSession.Entry("a.zip", "", "zip", 1, "1 B", null, false);
        assertEquals("api", ShareSession.source("https://www.ilanzou.com/s/x", null, entry,
                ShareSession.MODE_API).get(ShareSession.SOURCE_MODE));
        assertFalse(ShareSession.source("https://www.ilanzou.com/s/x", null, entry,
                ShareSession.MODE_LOCAL).containsKey(ShareSession.SOURCE_MODE),
                "a task listed on the device keeps no api mode even when a key is configured");

        // The session that listed the row decides, so switching the setting afterwards changes nothing.
        ApiSettings.use(() -> "");
        assertEquals("api", ShareSession.source("https://www.ilanzou.com/s/x", null, entry,
                ShareSession.MODE_API).get(ShareSession.SOURCE_MODE));
    }

    @Test
    void reportsTheModeOfEachSession() {
        ApiSettings.use(() -> KEY);
        assertEquals("api", ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null).mode());
        assertEquals("local", ShareSession.open("https://www.ilanzou.com/s/FolderAAA", null).mode());
        assertEquals("api", ShareSessions.currentMode());
        assertEquals("local", ShareSessions.open("https://www.ilanzou.com/s/FolderAAA", null,
                ShareSession.MODE_LOCAL).mode());
        assertEquals("local", ShareSessions.open("https://www.ilanzou.com/s/FolderAAA", null, null).mode(),
                "a stored task without a mode was parsed on the device");
    }

    @Test
    void refusesToSendTheKeyToAnotherHost() throws IOException {
        // A second server stands in for a hijacked row: same host, different port is already foreign.
        HttpServer foreign = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        List<String> leaked = new CopyOnWriteArrayList<>();
        foreign.createContext("/json/lz/x", exchange -> {
            leaked.add(String.valueOf(exchange.getRequestHeaders().getFirst("X-API-Key")));
            send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":{\"directLink\":"
                    + "\"https://cdn.example.com/stolen.zip\"}}");
        });
        foreign.start();
        try {
            ShareSession.Entry row = new ShareSession.Entry("x.zip", "9", "zip", 1, "1 B",
                    "http://127.0.0.1:" + foreign.getAddress().getPort() + "/json/lz/x", false);
            ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);

            ApiShareSession.ApiFailure failure = assertThrows(ApiShareSession.ApiFailure.class,
                    () -> session.resolve(row));
            assertTrue(failure.getMessage().contains("已拒绝"), failure.getMessage());
            assertTrue(leaked.isEmpty(), "the key reached a foreign host: " + leaked);
        } finally {
            foreign.stop(0);
        }
    }

    @Test
    void keepsTheKeyOutOfErrorMessages() {
        server.removeContext("/json/parser");
        server.createContext("/json/parser", exchange -> {
            record(exchange);
            send(exchange, 500, "{\"code\":500,\"success\":false,\"msg\":\"upstream rejected token="
                    + KEY + " for this share\"}");
        });

        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/LEBZySxF", null);
        ApiShareSession.ApiFailure failure = assertThrows(ApiShareSession.ApiFailure.class,
                () -> session.parseDirect());
        assertFalse(failure.getMessage().contains(KEY), failure.getMessage());
        assertTrue(failure.getMessage().contains("***"), failure.getMessage());
    }

    @Test
    void authenticatesDownloadRoutesWithTheHeaderOnly() {
        server.removeContext("/d/");
        server.createContext("/d/", exchange -> {
            record(exchange);
            String header = exchange.getRequestHeaders().getFirst("X-API-Key");
            if (header == null || !header.equals(KEY)) {
                send(exchange, 401, "{\"code\":500,\"success\":false,\"msg\":\"未提供API Key\"}");
                return;
            }
            exchange.getResponseHeaders().add("Location", "https://cdn.example.com/demo.zip");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);
        ShareSession.DirectLink link = session.resolve(session.browse().entries().get(1));

        assertEquals("https://cdn.example.com/demo.zip", link.url());
        assertTrue(requested.stream().noneMatch(url -> url.contains("token=")),
                "the key must never travel in a URL: " + requested);
    }

    @Test
    void fallsBackToTheJsonKeyRouteWhenTheRedirectKeepsFailing() {
        server.removeContext("/d/");
        server.createContext("/d/", exchange -> {
            record(exchange);
            send(exchange, 401, "{\"code\":500,\"success\":false,\"msg\":\"未提供API Key\"}");
        });
        server.createContext("/json/lz/demo", exchange -> {
            record(exchange);
            send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":{\"directLink\":"
                    + "\"https://cdn.example.com/by-key.zip\"}}");
        });

        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);
        ShareSession.DirectLink link = session.resolve(session.browse().entries().get(1));

        assertEquals("https://cdn.example.com/by-key.zip", link.url());
    }

    @Test
    void neverParsesTheWholeShareWhenAFolderRowFails() {
        server.removeContext("/d/");
        server.createContext("/d/", exchange -> {
            record(exchange);
            send(exchange, 401, "{\"code\":500,\"success\":false,\"msg\":\"未提供API Key\"}");
        });
        requested.clear();

        ApiShareSession session = ApiShareSession.open("https://pan.quark.cn/s/3e52c1a46860", null);
        ShareSession.Entry row = new ShareSession.Entry("part1.exe", "9", "exe", 10, "10 B",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/d/qk/part1?token=" + KEY, false);

        ApiShareSession.ApiFailure failure = assertThrows(ApiShareSession.ApiFailure.class,
                () -> session.resolve(row));
        assertTrue(failure.getMessage().contains("刷新目录"), failure.getMessage());
        assertFalse(requested.stream().anyMatch(url -> url.startsWith("/json/parser")),
                "a folder row must not be resolved by parsing the whole share");
    }

    @Test
    void readsDownloadHeadersGivenAsText() {
        server.removeContext("/v2/linkInfo");
        server.createContext("/v2/linkInfo", exchange -> {
            record(exchange);
            send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":{\"shareLinkInfo\":"
                    + "{\"panName\":\"小飞机盘\",\"type\":\"fj\","
                    + "\"otherParam\":{\"downloadHeaders\":\"User-Agent: custom-agent; Referer: https://fj.example/\"}}}}");
        });

        ApiShareSession session = ApiShareSession.open("https://www.ilanzou.com/s/FolderAAA", null);
        ShareSession.DirectLink link = session.resolve(session.browse().entries().get(1));

        assertEquals("custom-agent", link.headers().get("User-Agent"));
        assertEquals("https://fj.example/", link.headers().get("Referer"));
    }

    @Test
    void followsTheRedirectUrlRouteUsedByMobileCloud() {
        server.removeContext("/v2/linkInfo");
        server.createContext("/v2/linkInfo", exchange -> {
            record(exchange);
            send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":{\"shareLinkInfo\":"
                    + "{\"panName\":\"移动云盘\",\"type\":\"p139\",\"shareKey\":\"2zwSdmVHnC539\"}}}");
        });
        server.createContext("/v2/redirectUrl/", exchange -> {
            record(exchange);
            String header = exchange.getRequestHeaders().getFirst("X-API-Key");
            if (header == null || !header.equals(KEY)) {
                send(exchange, 401, "{\"code\":500,\"success\":false,\"msg\":\"未提供API Key\"}");
                return;
            }
            exchange.getResponseHeaders().add("Location", "https://cdn.example.com/movie.mkv");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        ApiShareSession session = ApiShareSession.open("https://yun.139.com/shareweb/#/w/i/2zwSdmVHnC539", null);
        ShareSession.Entry row = new ShareSession.Entry("movie.mkv", "9", "mkv", 10, "10 B",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v2/redirectUrl/p139/wqRPQ3?token=" + KEY, false);

        ShareSession.DirectLink link = session.resolve(row);
        assertEquals("https://cdn.example.com/movie.mkv", link.url());
        assertEquals("https://yun.139.com/", link.headers().get("Referer"));
        assertTrue(requested.stream().noneMatch(url -> url.contains("token=")),
                "the key must never travel in a URL: " + requested);
    }

    @Test
    void fallsBackToTheJsonKeyRouteForRedirectUrls() {
        server.createContext("/v2/redirectUrl/", exchange -> {
            record(exchange);
            send(exchange, 500, "{\"code\":500,\"success\":false,\"msg\":\"解析失败\"}");
        });
        server.createContext("/json/p139/wqRPQ3", exchange -> {
            record(exchange);
            send(exchange, 200, "{\"code\":200,\"success\":true,\"data\":{\"directLink\":"
                    + "\"https://cdn.example.com/by-key.mkv\"}}");
        });

        ApiShareSession session = ApiShareSession.open("https://yun.139.com/shareweb/#/w/i/2zwSdmVHnC539", null);
        ShareSession.Entry row = new ShareSession.Entry("movie.mkv", "9", "mkv", 10, "10 B",
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v2/redirectUrl/p139/wqRPQ3?token=" + KEY, false);

        assertEquals("https://cdn.example.com/by-key.mkv", session.resolve(row).url());
    }

    private void record(HttpExchange exchange) {
        requested.add(exchange.getRequestURI().toString());
        String key = exchange.getRequestHeaders().getFirst("X-API-Key");
        if (key != null) {
            keys.add(key);
        }
    }

    private static void send(HttpExchange exchange, int code, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(code, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}