package cn.qaiu.nfd.desktop;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import javafx.application.Application;

import java.nio.file.Path;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;

/** User settings in {@link Preferences} (registry on Windows, plist on macOS, ~/.java on Linux). */
final class Settings {

    enum Appearance {
        LIGHT("浅色", new PrimerLight().getUserAgentStylesheet()),
        DARK("深色", new PrimerDark().getUserAgentStylesheet());

        private final String label;
        private final String stylesheet;

        Appearance(String label, String stylesheet) {
            this.label = label;
            this.stylesheet = stylesheet;
        }

        void apply() {
            Application.setUserAgentStylesheet(stylesheet);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private final Preferences prefs;

    Settings(Preferences prefs) {
        this.prefs = prefs;
    }

    static Settings load() {
        return new Settings(Preferences.userRoot().node("cn/qaiu/nfd-client"));
    }

    Path downloadDir() {
        String value = prefs.get("downloadDir", "");
        return value.isBlank() ? AppPaths.defaultDownloadDir() : Path.of(value);
    }

    void downloadDir(Path dir) {
        prefs.put("downloadDir", dir.toAbsolutePath().toString());
        flush();
    }

    int maxConcurrent() {
        return clamp(prefs.getInt("maxConcurrent", 3), 1, 8);
    }

    int connections() {
        return clamp(prefs.getInt("connections", 4), 1, 16);
    }

    void downloads(int maxConcurrent, int connections) {
        prefs.putInt("maxConcurrent", clamp(maxConcurrent, 1, 8));
        prefs.putInt("connections", clamp(connections, 1, 16));
        flush();
    }

    boolean apiMode() {
        return prefs.getBoolean("apiMode", false);
    }

    String apiKey() {
        return prefs.get("apiKey", "");
    }

    void api(boolean mode, String key) {
        prefs.putBoolean("apiMode", mode);
        prefs.put("apiKey", key == null ? "" : key.trim());
        flush();
    }

    /** Key handed to the hosted parser, or empty when the hosted API is switched off. */
    String effectiveApiKey() {
        return apiMode() ? apiKey() : "";
    }

    String lastLink() {
        return prefs.get("lastLink", "");
    }

    void lastLink(String link) {
        prefs.put("lastLink", link == null ? "" : link);
    }

    Appearance appearance() {
        return "dark".equals(prefs.get("appearance", "")) ? Appearance.DARK : Appearance.LIGHT;
    }

    void appearance(Appearance appearance) {
        prefs.put("appearance", appearance == Appearance.DARK ? "dark" : "light");
        flush();
    }

    double[] window() {
        return new double[] {prefs.getDouble("width", Double.NaN), prefs.getDouble("height", Double.NaN)};
    }

    void window(double width, double height) {
        prefs.putDouble("width", width);
        prefs.putDouble("height", height);
        flush();
    }

    private void flush() {
        try {
            prefs.flush();
        } catch (BackingStoreException ignored) {
            // Settings are a convenience; a read-only preference store must not break downloads.
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
