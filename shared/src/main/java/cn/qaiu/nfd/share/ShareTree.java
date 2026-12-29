package cn.qaiu.nfd.share;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Expands a folder row of a share listing into the files below it, keeping the folder path of each
 * file so downloads can recreate the same tree locally. Both parsers are supported because the
 * caller supplies the listing call (a {@link ShareBrowser} session locally, or a daemon backend
 * bound to a fixed parser mode).
 */
public final class ShareTree {

    /** How deep nested folders are followed before giving up. */
    static final int MAX_DEPTH = 16;

    private ShareTree() {
    }

    /** A file row and the folder path leading to it below the download directory, e.g. {@code "a/b"}. */
    public record File(String relativeDir, ShareSession.Entry entry) {
        public File {
            relativeDir = relativeDir == null ? "" : relativeDir;
        }
    }

    /** Lists one page of a folder; the page starts at 1 and {@code cursor} is the previous page's. */
    @FunctionalInterface
    public interface FolderLister {
        ShareSession.Listing list(ShareSession.Entry folder, int page, String cursor);
    }

    /** Expands {@code folder} using the session that listed it. */
    public static List<File> expand(ShareBrowser session, ShareSession.Entry folder) {
        Objects.requireNonNull(session, "session");
        return expand(session::openFolder, folder);
    }

    /**
     * Walks {@code folder} and every nested folder, returning the files in listing order.
     *
     * <p>The top folder's name is the first path segment, so downloading folder {@code a} of a share
     * lands in {@code <download dir>/a/...}. Each folder's pages are fetched until {@code hasMore}
     * is false; folders already visited are skipped so a looped listing cannot run forever. Errors
     * from the parser are thrown as-is, so callers can show {@link ShareErrors#friendly}.
     */
    public static List<File> expand(FolderLister lister, ShareSession.Entry folder) {
        Objects.requireNonNull(lister, "lister");
        Objects.requireNonNull(folder, "folder");
        if (!folder.folder()) {
            throw new IllegalArgumentException("不是文件夹");
        }
        List<File> files = new ArrayList<>();
        Deque<Pending> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();
        pending.addLast(new Pending(folder, folderName(folder), 1));
        while (!pending.isEmpty()) {
            Pending current = pending.removeFirst();
            String key = key(current.folder);
            if (key != null && !visited.add(key)) {
                continue;
            }
            for (ShareSession.Entry entry : listAll(lister, current.folder)) {
                if (entry == null) {
                    continue;
                }
                if (!entry.folder()) {
                    files.add(new File(current.relativeDir, entry));
                } else if (current.depth >= MAX_DEPTH) {
                    throw new IllegalStateException("文件夹层级超过 " + MAX_DEPTH + " 层，已停止展开");
                } else {
                    pending.addLast(new Pending(entry, current.relativeDir + "/" + folderName(entry), current.depth + 1));
                }
            }
        }
        return files;
    }

    /** Every row of a folder across its pages, dropping rows repeated across page boundaries. */
    public static List<ShareSession.Entry> listAll(FolderLister lister, ShareSession.Entry folder) {
        List<ShareSession.Entry> rows = new ArrayList<>();
        Set<String> known = new HashSet<>();
        String cursor = null;
        for (int page = 1; page <= 1000; page++) {
            ShareSession.Listing listing = lister.list(folder, page, cursor);
            if (listing == null || listing.entries() == null) {
                break;
            }
            int added = 0;
            for (ShareSession.Entry entry : listing.entries()) {
                if (entry == null) {
                    continue;
                }
                String key = key(entry);
                if (key == null || known.add(key)) {
                    rows.add(entry);
                    added++;
                }
            }
            if (!listing.hasMore() || added == 0) {
                break;
            }
            cursor = listing.nextCursor();
        }
        return rows;
    }

    private static String folderName(ShareSession.Entry folder) {
        String name = folder.fileName() == null ? "" : folder.fileName().trim();
        return name.isEmpty() ? "文件夹" : name;
    }

    /** Stable identity of a row for deduplication; {@code null} when the parser gave nothing to go on. */
    private static String key(ShareSession.Entry entry) {
        if (entry.parserUrl() != null && !entry.parserUrl().isBlank()) {
            return entry.parserUrl();
        }
        if (entry.fileId() != null && !entry.fileId().isBlank()) {
            return entry.fileId() + "/" + entry.fileName();
        }
        return null;
    }

    private record Pending(ShareSession.Entry folder, String relativeDir, int depth) {
    }
}