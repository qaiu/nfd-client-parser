package cn.qaiu.nfd.share;

/**
 * Link browsing and direct-link resolution, implemented both by the on-device parser
 * ({@link ShareSession}) and by the optional hosted API ({@link ApiShareSession}).
 */
public interface ShareBrowser {

    String type();

    String panName();

    String password();

    default ShareSession.Listing list(String dirId) {
        return list(dirId, 1, null);
    }

    ShareSession.Listing list(String dirId, int page, String cursor);

    /** Root listing for a freshly pasted link; may fall back to treating the share as one file. */
    ShareSession.Listing browse();

    default ShareSession.Listing openFolder(ShareSession.Entry entry) {
        return openFolder(entry, 1, null);
    }

    ShareSession.Listing openFolder(ShareSession.Entry entry, int page, String cursor);

    ShareSession.DirectLink resolve(ShareSession.Entry entry);

    /** Resolves the share itself, without a selected file row. */
    ShareSession.DirectLink parseDirect();
}