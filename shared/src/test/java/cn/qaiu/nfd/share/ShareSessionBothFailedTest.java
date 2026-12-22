package cn.qaiu.nfd.share;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShareSessionBothFailedTest {

    private static String passwordQuery(String value) {
        return "?" + "pwd" + "=" + value;
    }

    @Test
    void differentRawErrorsWithTheSameFriendlyTextAreBothReported() {
        // Both used to read "提取码错误或缺少提取码" once formatted, which hid the folder error.
        RuntimeException listError = new RuntimeException("需要访问密码");
        RuntimeException fileError = new RuntimeException("密码错误");
        assertEquals(ShareErrors.friendly(listError), ShareErrors.friendly(fileError));

        RuntimeException both = ShareSession.bothFailed(listError, fileError);
        assertInstanceOf(ShareSession.ParseFailure.class, both);
        assertSame(listError, both.getCause());
        assertEquals(1, both.getSuppressed().length);
        assertSame(fileError, both.getSuppressed()[0]);
        assertEquals("目录解析：提取码错误或缺少提取码；按单文件解析：提取码错误或缺少提取码",
                ShareErrors.friendly(both));
    }

    @Test
    void riskPageAndExpiredShareAreNotTreatedAsTheSameFailure() {
        RuntimeException listError = new RuntimeException("蓝奏云返回了访问风控页，不能据此判断分享已失效，请稍后重试");
        RuntimeException fileError = new RuntimeException("分享已失效");
        RuntimeException both = ShareSession.bothFailed(listError, fileError);
        assertInstanceOf(ShareSession.ParseFailure.class, both);
        String friendly = ShareErrors.friendly(both);
        assertTrue(friendly.contains("风控页"), friendly);
        assertTrue(friendly.contains("按单文件解析：分享已失效"), friendly);
    }

    @Test
    void identicalRawErrorsReturnTheFileError() {
        RuntimeException listError = new RuntimeException("连接被重置");
        RuntimeException fileError = new RuntimeException("连接被重置");
        assertSame(fileError, ShareSession.bothFailed(listError, fileError));
    }

    @Test
    void comparesCausesWhenTheOuterMessagesMatch() {
        RuntimeException listError = new RuntimeException("解析失败", new IllegalStateException("目录列表返回非JSON"));
        RuntimeException fileError = new RuntimeException("解析失败", new IllegalStateException("未找到下载入口"));
        assertInstanceOf(ShareSession.ParseFailure.class, ShareSession.bothFailed(listError, fileError));

        RuntimeException sameCause = new RuntimeException("解析失败", new IllegalStateException("目录列表返回非JSON"));
        assertSame(sameCause, ShareSession.bothFailed(listError, sameCause));
    }

    @Test
    void keepsTheExistingShareKindRules() {
        RuntimeException fileShare = new RuntimeException("蓝奏云-lz: 该链接为蓝奏云文件分享，请使用文件解析接口");
        RuntimeException needsCode = new RuntimeException("需要访问密码");
        assertSame(needsCode, ShareSession.bothFailed(fileShare, needsCode));

        RuntimeException wrapped = new RuntimeException("目录解析失败", fileShare);
        assertSame(needsCode, ShareSession.bothFailed(wrapped, needsCode));

        RuntimeException folderBlocked = new RuntimeException("蓝奏云返回了访问风控页 https://example.lanzou.invalid/b00x"
                + passwordQuery("abcd"));
        RuntimeException folderShare = new RuntimeException("该链接为蓝奏云目录分享，请使用目录解析接口");
        assertSame(folderBlocked, ShareSession.bothFailed(folderBlocked, folderShare));
    }
}
