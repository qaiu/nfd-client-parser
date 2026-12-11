package cn.qaiu.nfd.share;

/**
 * Picks the parser for a share link: the hosted API when a key is configured, the on-device parser
 * otherwise. Front-ends call this instead of {@link ShareSession#open} so a key edited in the settings
 * takes effect on the next parse.
 */
public final class ShareSessions {

    private ShareSessions() {
    }

    /** Opens a session with whatever parser is configured right now. */
    public static ShareBrowser open(String link, String password) {
        return open(link, password, currentMode());
    }

    /**
     * Opens a session with a fixed mode ({@link ShareSession#MODE_API} or
     * {@link ShareSession#MODE_LOCAL}); this is how a queued download is re-resolved with the parser
     * that listed it.
     *
     * <p>A blank mode means <em>local</em>, not "current": the only callers that leave it blank are
     * replaying a stored {@code source} map, and tasks stored before the hosted parser existed were
     * all parsed on the device. Reading it as "current" would send their share links to
     * {@code 189.qaiu.top} as soon as the user enables the online parser.
     */
    public static ShareBrowser open(String link, String password, String mode) {
        return ShareSession.MODE_API.equals(mode)
                ? ApiShareSession.open(link, password)
                : ShareSession.open(link, password);
    }

    /** The mode {@link #open(String, String)} would pick: {@code api} with a key, {@code local} without. */
    public static String currentMode() {
        return ApiSettings.enabled() ? ShareSession.MODE_API : ShareSession.MODE_LOCAL;
    }
}
