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
    void recordsApiModeInTheDownloadSource() {
        ApiSettings.use(() -> KEY);
        ShareSession.Entry entry = new ShareSession.Entry("a.zip", "", "zip", 1, "1 B", null, false);
        assertEquals("api", ShareSession.source("https://www.ilanzou.com/s/x", null, entry)
                .get(ShareSession.SOURCE_MODE));

        ApiSettings.use(() -> "");
        assertFalse(ShareSession.source("https://www.ilanzou.com/s/x", null, entry)
                .containsKey(ShareSession.SOURCE_MODE));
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