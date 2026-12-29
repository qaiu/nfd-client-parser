package cn.qaiu.nfd.daemon;

import cn.qaiu.nfd.share.ShareSession;
import cn.qaiu.nfd.share.ShareSessions;
import io.vertx.core.json.JsonObject;

/** Parser operations behind the HTTP API; tests swap in a fake that needs no network. */
interface ShareBackend {

    JsonObject inspect(String link, String password);

    /** {@code folder == null && page == 1} is a fresh parse and may fall back to a single file. */
    ShareSession.Listing list(String link, String password, ShareSession.Entry folder, int page, String cursor);

    /**
     * Same as {@link #list(String, String, ShareSession.Entry, int, String)} with a fixed parser mode.
     * Expanding a queued folder must stay on the parser that listed its rows.
     */
    default ShareSession.Listing list(String link, String password, ShareSession.Entry folder, int page, String cursor,
                                      String mode) {
        return list(link, password, folder, page, cursor);
    }

    /**
     * Resolves with a fixed parser mode ({@code api} or {@code local}). Stored tasks pass the mode
     * they were queued with, so a setting change never moves their share link to the other parser.
     */
    ShareSession.DirectLink resolve(String link, String password, ShareSession.Entry entry, String mode);

    /** Resolves with the parser configured right now. */
    default ShareSession.DirectLink resolve(String link, String password, ShareSession.Entry entry) {
        return resolve(link, password, entry, ShareSessions.currentMode());
    }

    /**
     * Parser mode behind the next {@link #list} call ({@code api} or {@code local}). The HTTP layer
     * returns it with every listing so a client can send the rows back with the same parser.
     */
    default String mode(String link, String password) {
        return ShareSessions.currentMode();
    }

    /** Drops cached sessions, e.g. after login data changed. */
    default void invalidate() {
    }
}
