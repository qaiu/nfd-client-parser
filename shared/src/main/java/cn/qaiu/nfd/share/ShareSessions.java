package cn.qaiu.nfd.share;

/**
 * Picks the parser for a share link: the hosted API when a key is configured, the on-device parser
 * otherwise. Front-ends call this instead of {@link ShareSession#open} so a key edited in the settings
 * takes effect on the next parse.
 */
public final class ShareSessions {

    private ShareSessions() {
    }

    public static ShareBrowser open(String link, String password) {
        return ApiSettings.enabled() ? ApiShareSession.open(link, password) : ShareSession.open(link, password);
    }
}