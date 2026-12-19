package cn.qaiu.nfd.share;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WebLoginTest {

    @Test
    void allowsProviderRedirectsButReadsOnlyTheDriveOrigin() {
        assertTrue(WebLogin.QUARK.allowsNavigation("https://account.uc.cn/"));
        assertFalse(WebLogin.QUARK.canRead("https://account.uc.cn/"));
        assertTrue(WebLogin.QUARK.canRead("https://pan.quark.cn:443/"));
        for (String url : List.of(
                "http://pan.quark.cn/",
                "https://pan.quark.cn:8443/",
                "https://pan.quark.cn.example.org/",
                "https://example.org@pan.quark.cn/")) {
            assertFalse(WebLogin.QUARK.allowsNavigation(url));
            assertFalse(WebLogin.QUARK.canRead(url));
        }
        assertTrue(WebLogin.PAN123.canRead("https://yun.123pan.cn/"));
        assertFalse(WebLogin.PAN123.canRead("https://user.123pan.cn/"));
        assertTrue(WebLogin.PAN123.allowsNavigation("https://user.123pan.cn/centerlogin"));
        assertEquals(WebLogin.QUARK, WebLogin.forType("qk"));
        assertNull(WebLogin.forType("ct"));
    }

    @Test
    void checksCookieNamesAnd123TokenShape() {
        assertTrue(WebLogin.UC.hasSession("__pus=one; __puus=two; foo=x"));
        assertFalse(WebLogin.UC.hasSession("not__pus=one; __puus=two"));
        assertFalse(WebLogin.UC.hasSession("__pus=one; __puus="));
        assertEquals("one.two.three", WebLogin.pan123Token("Bearer one.two.three"));
        assertNull(WebLogin.pan123Token("undefined"));
        assertEquals("__pus=one; __puus=two",
                WebLogin.cookieHeader(Map.of("Cookie", List.of("__pus=one", "__puus=two"))));
    }

    @Test
    void spoofsDesktopChromeAndKeepsAnExistingChromeVersion() {
        assertEquals(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/131.0.0.0 Safari/537.36",
                WebLogin.desktopChromeUserAgent(
                        "Mozilla/5.0 (Linux x86_64) AppleWebKit/625.1 (KHTML, like Gecko) JavaFX/21 Version/18.4 Safari/625.1"));
        assertEquals(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/120.0.6099.1 Safari/537.36",
                WebLogin.desktopChromeUserAgent("Mozilla/5.0 Chrome/120.0.6099.1 Safari/537.36"));
    }

    @Test
    void clearsOnlyBrowserStorageScriptAndReportsIt() {
        assertEquals("try { localStorage.clear(); sessionStorage.clear(); } catch (e) {}",
                WebLogin.CLEAR_WEB_STORAGE_SCRIPT);
        assertEquals("已清除内置浏览器登录信息，不影响其他浏览器", WebLogin.WEB_LOGIN_CLEARED_MESSAGE);
    }
}
