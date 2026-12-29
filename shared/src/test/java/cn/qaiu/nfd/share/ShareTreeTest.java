package cn.qaiu.nfd.share;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;

class ShareTreeTest {

    private static ShareSession.Entry folder(String name) {
        return new ShareSession.Entry(name, "id-" + name, "folder", -1, "", "/v2/getFileList?dirId=" + name, true);
    }

    private static ShareSession.Entry file(String name) {
        return new ShareSession.Entry(name, "id-" + name, "bin", 10, "10 B", "/v2/redirectUrl/fake/" + name, false);
    }

    private static ShareSession.Listing listing(List<ShareSession.Entry> entries, int page, boolean hasMore,
                                                String nextCursor) {
        return new ShareSession.Listing("Fake", "fake", entries, page, hasMore, nextCursor, false, "");
    }

    @Test
    void expandsNestedFoldersAndKeepsEachFilePath() {
        Fake browser = new Fake();
        // a/ has two pages; b/ and b/c/ are nested below it.
        browser.pages.put("a", (page, cursor) -> page == 1
                ? listing(List.of(file("f1.bin"), folder("b")), 1, true, "c2")
                : listing(List.of(file("f2.bin")), 2, false, null));
        browser.pages.put("b", (page, cursor) -> listing(List.of(file("g1.bin"), folder("c")), 1, false, null));
        browser.pages.put("c", (page, cursor) -> listing(List.of(file("h1.bin")), 1, false, null));

        List<ShareTree.File> files = ShareTree.expand(browser, folder("a"));

        assertEquals(List.of("a/f1.bin", "a/f2.bin", "a/b/g1.bin", "a/b/c/h1.bin"), paths(files));
        assertEquals("a/b/c", files.get(3).relativeDir());
        assertEquals("h1.bin", files.get(3).entry().fileName());
    }

    @Test
    void ignoresFoldersAlreadyVisited() {
        Fake browser = new Fake();
        ShareSession.Entry loop = folder("loop");
        // A provider that answers a folder's listing with the very same folder again.
        browser.pages.put("loop", (page, cursor) -> listing(List.of(file("once.bin"), loop), 1, false, null));

        List<ShareTree.File> files = ShareTree.expand(browser, loop);

        assertEquals(List.of("loop/once.bin"), paths(files));
        assertEquals(1, browser.calls, "the looped folder must only be listed once");
    }

    @Test
    void emptyFolderExpandsToNothing() {
        Fake browser = new Fake();
        browser.pages.put("empty", (page, cursor) -> listing(List.of(), 1, false, null));

        assertTrue(ShareTree.expand(browser, folder("empty")).isEmpty());
    }

    @Test
    void fileRowIsNotAFolder() {
        Fake browser = new Fake();

        assertThrows(IllegalArgumentException.class, () -> ShareTree.expand(browser, file("a.bin")));
    }

    @Test
    void listAllDropsRowsRepeatedAcrossPages() {
        ShareSession.Entry shared = file("same.bin");
        ShareSession.Listing first = listing(List.of(shared, file("one.bin")), 1, true, "c2");
        ShareSession.Listing second = listing(List.of(shared, file("two.bin")), 2, false, null);
        ShareTree.FolderLister lister = (dir, page, cursor) -> page == 1 ? first : second;

        List<ShareSession.Entry> rows = ShareTree.listAll(lister, folder("x"));

        assertEquals(List.of("same.bin", "one.bin", "two.bin"), rows.stream().map(ShareSession.Entry::fileName).toList());
    }

    private static List<String> paths(List<ShareTree.File> files) {
        return files.stream().map(f -> f.relativeDir() + "/" + f.entry().fileName()).toList();
    }

    private static final class Fake implements ShareBrowser {
        final Map<String, BiFunction<Integer, String, ShareSession.Listing>> pages = new LinkedHashMap<>();
        int calls;

        @Override
        public String type() {
            return "fake";
        }

        @Override
        public String panName() {
            return "Fake";
        }

        @Override
        public String password() {
            return "";
        }

        @Override
        public String mode() {
            return ShareSession.MODE_LOCAL;
        }

        @Override
        public ShareSession.Listing list(String dirId, int page, String cursor) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ShareSession.Listing browse() {
            throw new UnsupportedOperationException();
        }

        @Override
        public ShareSession.Listing openFolder(ShareSession.Entry entry, int page, String cursor) {
            calls++;
            BiFunction<Integer, String, ShareSession.Listing> pageSource = pages.get(entry.fileName());
            if (pageSource == null) {
                throw new IllegalStateException("没有这个文件夹：" + entry.fileName());
            }
            return pageSource.apply(page, cursor);
        }

        @Override
        public ShareSession.DirectLink resolve(ShareSession.Entry entry) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ShareSession.DirectLink parseDirect() {
            throw new UnsupportedOperationException();
        }
    }
}