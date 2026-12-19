package cn.qaiu.nfd.android.ui

import cn.qaiu.nfd.android.daemon.Endpoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WebLoginTest {
    @Test
    fun allowsProviderRedirectsButReadsOnlyTheDriveOrigin() {
        assertTrue(WebLogin.QUARK.allowsNavigation("https://account.uc.cn/"))
        assertFalse(WebLogin.QUARK.canRead("https://account.uc.cn/"))
        assertTrue(WebLogin.QUARK.canRead("https://pan.quark.cn:443/"))
        for (url in listOf(
            "http://pan.quark.cn/",
            "https://pan.quark.cn:8443/",
            "https://pan.quark.cn.example.org/",
            "https://example.org@pan.quark.cn/",
        )) {
            assertFalse(WebLogin.QUARK.allowsNavigation(url))
            assertFalse(WebLogin.QUARK.canRead(url))
        }
        assertTrue(WebLogin.PAN123.canRead("https://yun.123pan.cn/"))
        assertFalse(WebLogin.PAN123.canRead("https://user.123pan.cn/"))
    }

    @Test
    fun checksCookieNamesAnd123TokenShape() {
        assertTrue(WebLogin.UC.hasSession("__pus=one; __puus=two; foo=x"))
        assertFalse(WebLogin.UC.hasSession("not__pus=one; __puus=two"))
        assertFalse(WebLogin.UC.hasSession("__pus=one; __puus="))
        assertEquals("one.two.three", pan123Token("Bearer one.two.three"))
        assertNull(pan123Token("undefined"))
    }

    @Test
    fun importsCredentialsOnlyIntoLoopbackDaemon() {
        assertEquals("127.0.0.1", Endpoint("localhost", 17891, "test").localLoginEndpoint()?.host)
        assertEquals("::1", Endpoint("::1", 17891, "test").localLoginEndpoint()?.host)
        assertNull(Endpoint("192.168.1.2", 17891, "test").localLoginEndpoint())
    }

    @Test
    fun usesMobileChromeOnlyFor123AndDesktopChromeForQuarkAndUc() {
        val webViewUa = "Mozilla/5.0 (Linux; Android 14; 23127PN0CC Build/UKQ1; wv) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Version/4.0 Chrome/131.0.6778.135 Mobile Safari/537.36"
        val desktop = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/131.0.6778.135 Safari/537.36"
        assertEquals(
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.6778.135 Mobile Safari/537.36",
            webLoginUserAgent(WebLogin.PAN123, webViewUa),
        )
        assertFalse(webLoginUserAgent(WebLogin.PAN123, webViewUa).contains("; wv"))
        assertEquals(desktop, webLoginUserAgent(WebLogin.QUARK, webViewUa))
        assertEquals(desktop, webLoginUserAgent(WebLogin.UC, webViewUa))
        assertTrue(webLoginUserAgent(WebLogin.PAN123, null).contains("Chrome/131.0.0.0 Mobile Safari/537.36"))
        assertEquals("已清除内置浏览器登录信息，不影响其他浏览器", WEB_LOGIN_CLEARED_MESSAGE)
    }
}
