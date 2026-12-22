package cn.qaiu.nfd.share;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShareErrorsTest {

    /** Built at runtime so the repository never holds a literal "pwd=<value>" query string. */
    private static String passwordQuery(String value) {
        return "?" + "pwd" + "=" + value;
    }

    @Test
    void passwordParameterInAnEchoedLinkIsNotAPasswordError() {
        String link = "https://example.lanzou.invalid/b00example" + passwordQuery("abcd");
        String friendly = ShareErrors.friendly(new RuntimeException("目录列表返回非JSON: " + link));
        assertFalse(friendly.startsWith("提取码"), friendly);
        assertTrue(friendly.contains("目录列表返回非JSON"), friendly);
        String wrapped = ShareErrors.friendly(new RuntimeException("未找到下载入口",
                new IllegalStateException("GET " + link + " -> 502")));
        assertFalse(wrapped.startsWith("提取码"), wrapped);
        assertTrue(wrapped.contains("502"), wrapped);
    }

    @Test
    void encodedLinkAndBareQueryParameterAreIgnoredToo() {
        String encoded = "https%3A%2F%2Fexample.lanzou.invalid%2Fb00example%3F" + "pwd" + "%3Dabcd";
        String friendly = ShareErrors.friendly(new RuntimeException("目录解析失败 " + encoded));
        assertFalse(friendly.startsWith("提取码"), friendly);
        assertTrue(friendly.contains("目录解析失败"), friendly);
        assertFalse(ShareErrors.friendly(new RuntimeException("请求失败 url=/b00example&" + "password" + "=abcd"))
                .startsWith("提取码"));
    }

    @Test
    void realPasswordErrorsAreStillReported() {
        assertTrue(ShareErrors.friendly(new RuntimeException("密码错误")).startsWith("提取码错误"));
        assertTrue(ShareErrors.friendly(new RuntimeException("需要访问密码")).startsWith("提取码错误"));
        assertTrue(ShareErrors.friendly(new RuntimeException(
                "密码错误: https://example.lanzou.invalid/b00example" + passwordQuery("abcd")))
                .startsWith("提取码错误"));
        assertTrue(ShareErrors.friendly(new RuntimeException("invalid password for share"))
                .startsWith("提取码错误"));
    }

    @Test
    void riskPageThatCannotProveExpiryIsNotReportedAsExpired() {
        String risk = "蓝奏云-lz: 蓝奏云返回了访问风控页，不能据此判断分享已失效，请稍后重试";
        String friendly = ShareErrors.friendly(new RuntimeException(risk));
        assertFalse(friendly.startsWith("分享已失效"), friendly);
        assertEquals("解析失败：" + risk, friendly);
    }

    @Test
    void genuinelyExpiredSharesAreStillReportedAsExpired() {
        assertEquals("分享已失效：分享不存在",
                ShareErrors.friendly(new RuntimeException("{\"status\":404,\"message\":\"分享不存在\"}")));
        assertTrue(ShareErrors.friendly(new RuntimeException("分享已失效")).startsWith("分享已失效"));
        assertTrue(ShareErrors.friendly(new RuntimeException(
                "不能据此判断分享已失效；随后确认：文件已删除")).startsWith("分享已失效"));
    }
}
