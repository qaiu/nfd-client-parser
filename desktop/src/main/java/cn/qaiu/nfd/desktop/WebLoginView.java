package cn.qaiu.nfd.desktop;

import cn.qaiu.nfd.share.WebLogin;
import javafx.concurrent.Worker;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.web.WebEngine;
import javafx.scene.web.WebView;
import javafx.stage.Modality;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.io.IOException;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.util.Map;

/**
 * Official login page. Cookie capture goes through
 * {@link CookieHandler} so HttpOnly cookies are included; 123 reads
 * {@code localStorage.authorToken} the same way Android does.
 */
final class WebLoginView extends BorderPane {

    private final WebLogin login;
    private final CredentialSaver credentialSaver;
    private final WebView view = new WebView();
    private final WebEngine engine = view.getEngine();
    private final TextField address = new TextField();
    private final Label error = Ui.label("", "error-text");
    private final CookieHandler previous;
    private final CookieManager cookies;
    private Stage window;
    private boolean closed;

    WebLoginView(WebLogin login, String name, CredentialSaver credentialSaver) {
        this.login = login;
        this.credentialSaver = credentialSaver;

        previous = CookieHandler.getDefault();
        cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        CookieHandler.setDefault(cookies);

        engine.setJavaScriptEnabled(true);
        engine.setUserAgent(WebLogin.desktopChromeUserAgent(engine.getUserAgent()));
        engine.setCreatePopupHandler(features -> null);
        engine.locationProperty().addListener((observable, from, url) -> {
            if (!closed) {
                onLocation(url);
            }
        });
        engine.getLoadWorker().stateProperty().addListener((observable, from, state) -> {
            if (closed) {
                return;
            }
            if (state == Worker.State.FAILED) {
                Throwable failure = engine.getLoadWorker().getException();
                showError("页面加载失败" + (failure == null || failure.getMessage() == null
                        ? "。" : "：" + failure.getMessage()));
            }
        });

        Button close = Ui.button("关闭", "关闭网页登录", this::close);
        Label title = Ui.label(name, "web-login-title");
        title.setMaxWidth(Double.MAX_VALUE);
        title.setAlignment(Pos.CENTER);
        HBox.setHgrow(title, Priority.ALWAYS);
        Button saveButton = Ui.accent(Ui.button("保存登录", "从已登录的网盘主页读取 Cookie 或 Token", this::save));
        HBox toolbar = Ui.row(8, close, title, saveButton);
        toolbar.getStyleClass().add("web-login-toolbar");

        address.setEditable(false);
        address.setFocusTraversable(false);
        address.getStyleClass().add("web-login-address");
        address.setPromptText("https://");

        error.setWrapText(true);
        error.setManaged(false);
        error.setVisible(false);

        String credentialLabel = "token".equals(login.field()) ? "Token" : "Cookie";
        Label hint = Ui.label("登录完成后回到网盘主页，点「保存登录」即可自动获取 " + credentialLabel + "。", "muted");
        hint.setWrapText(true);
        hint.setMinHeight(Region.USE_PREF_SIZE);
        hint.setMaxWidth(Double.MAX_VALUE);
        hint.setPadding(new Insets(8, 12, 8, 12));

        view.setMinHeight(200);
        view.setContextMenuEnabled(true);
        VBox.setVgrow(view, Priority.ALWAYS);

        VBox chrome = new VBox(6, toolbar, address, error);
        chrome.setPadding(new Insets(8, 12, 0, 12));
        setTop(chrome);
        setCenter(view);
        setBottom(hint);
        getStyleClass().add("web-login");
    }

    void showInWindow(Window owner, String name) {
        Rectangle2D bounds = Screen.getScreensForRectangle(owner.getX() + owner.getWidth() / 2,
                        owner.getY() + owner.getHeight() / 2, 1, 1).stream()
                .findFirst().orElseGet(Screen::getPrimary).getVisualBounds();
        double width = Math.min(1200, bounds.getWidth() - 40);
        double height = Math.min(850, bounds.getHeight() - 40);

        window = new Stage();
        window.initOwner(owner);
        window.initModality(Modality.WINDOW_MODAL);
        window.setTitle(name + "登录");
        setStyle(owner.getScene().getRoot().getStyle());
        Scene scene = new Scene(this);
        scene.getStylesheets().add(Ui.STYLESHEET);
        window.setScene(scene);
        window.setMinWidth(Math.min(640, width));
        window.setMinHeight(Math.min(480, height));
        window.setWidth(width);
        window.setHeight(height);
        window.setX(bounds.getMinX() + (bounds.getWidth() - width) / 2);
        window.setY(bounds.getMinY() + (bounds.getHeight() - height) / 2);
        window.setOnHidden(event -> close());

        // Keep enough of the login page in view on small displays and when the window is resized.
        view.widthProperty().addListener(observable -> adjustZoom());
        view.heightProperty().addListener(observable -> adjustZoom());
        window.show();
        engine.load(login.url());
    }

    private void adjustZoom() {
        if (view.getWidth() > 0 && view.getHeight() > 0) {
            view.setZoom(Math.min(1.0, Math.min(view.getWidth() / 1024, view.getHeight() / 640)));
        }
    }

    private void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            engine.getLoadWorker().cancel();
            engine.load(null);
        } catch (RuntimeException ignored) {
            // Engine may already be tearing down.
        }
        if (CookieHandler.getDefault() == cookies) {
            CookieHandler.setDefault(previous);
        }
        if (window != null) {
            window.hide();
        }
    }

    private void onLocation(String url) {
        if (url == null || url.isBlank() || "about:blank".equals(url)) {
            return;
        }
        address.setText(url);
        if (!login.allowsNavigation(url)) {
            engine.getLoadWorker().cancel();
            showError("已阻止跳转到网盘登录域名之外。");
        }
    }

    private void save() {
        String url = engine.getLocation();
        if (!login.canRead(url)) {
            showError("请先完成登录并回到网盘主页。");
            return;
        }
        clearError();
        if ("token".equals(login.field())) {
            Object value;
            try {
                value = engine.executeScript(WebLogin.PAN123_TOKEN_SCRIPT);
            } catch (RuntimeException ex) {
                showError("尚未取得登录信息。请完成官网登录后重试。");
                return;
            }
            String token = WebLogin.pan123Token(value instanceof String ? (String) value : null);
            accept(token);
            return;
        }
        accept(readCookies(url));
    }

    private String readCookies(String url) {
        try {
            String header = WebLogin.cookieHeader(cookies.get(URI.create(url), Map.of()));
            return login.hasSession(header) ? header : null;
        } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
            return null;
        }
    }

    private void accept(String credential) {
        if (credential == null || credential.isBlank()) {
            showError("尚未取得登录信息。请完成官网登录后重试。");
            return;
        }
        try {
            credentialSaver.save(credential);
            close();
        } catch (IOException | IllegalArgumentException ex) {
            showError("保存失败：" + ex.getMessage());
        }
    }

    private void showError(String text) {
        error.setText(text);
        error.setVisible(true);
        error.setManaged(true);
    }

    private void clearError() {
        error.setText("");
        error.setVisible(false);
        error.setManaged(false);
    }

    @FunctionalInterface
    interface CredentialSaver {
        void save(String credential) throws IOException;
    }
}
