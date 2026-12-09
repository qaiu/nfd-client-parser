package cn.qaiu.nfd.desktop;

import cn.qaiu.nfd.core.DownloadManager;
import cn.qaiu.nfd.core.DownloadRequest;
import cn.qaiu.nfd.core.LinkRefresher;
import cn.qaiu.nfd.share.ApiSettings;
import cn.qaiu.nfd.share.AuthStore;
import cn.qaiu.nfd.share.ParseHistory;
import cn.qaiu.nfd.share.ParserRuntime;
import cn.qaiu.nfd.share.ShareErrors;
import cn.qaiu.nfd.share.ShareSession;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Rectangle2D;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Label;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.text.Font;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.util.Duration;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public final class DesktopApp extends Application {

    private final AtomicInteger threads = new AtomicInteger();
    private final ExecutorService io = Executors.newFixedThreadPool(3, runnable -> {
        Thread thread = new Thread(runnable, "nfd-parse-" + threads.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });
    private final Settings settings = Settings.load();
    private final AuthStore auths = AuthStore.load(AppPaths.dataDir().resolve("auths.json"));
    private final ParseHistory history = new ParseHistory(AppPaths.dataDir().resolve("history.json"));
    private DownloadManager manager;
    private BrowsePane browse;
    private TasksPane tasks;
    private NavRail navigation;
    private Ui.StatusBar status;
    private String lastClipboard = "";

    @Override
    public void init() {
        ShareSession.useCredentials(auths::get);
        ApiSettings.use(settings::effectiveApiKey);
        manager = new DownloadManager(new DownloadManager.Options()
                .stateDir(AppPaths.taskStateDir())
                .maxConcurrent(settings.maxConcurrent())
                .connections(settings.connections())
                .refresher(refresher())
                .resumeOnStart(true));
        io.submit(ParserRuntime::start);
    }

    @Override
    public void start(Stage stage) {
        settings.appearance().apply();
        status = new Ui.StatusBar("v" + Main.version() + "  ·  parser " + ParserRuntime.parserVersion());
        browse = new BrowsePane(io, this::enqueue, settings::downloadDir, status, history);
        tasks = new TasksPane(manager, settings::downloadDir, status);

        Label title = Ui.label("NFD 网盘直链", "title");
        HBox header = Ui.row(12, title, Ui.spacer(),
                Ui.label(ApiSettings.enabled() ? "在线解析" : "本机解析", "runtime-label"));
        header.getStyleClass().add("header");

        HistoryPane historyPane = new HistoryPane(history, item -> {
            showParse();
            browse.reparse(item.link(), item.password());
        }, status);
        SettingsPane settingsPane = new SettingsPane(settings, manager, auths, status);
        StackPane pages = new StackPane(browse);
        navigation = new NavRail();
        navigation.onChange(section -> {
            switch (section) {
                case PARSE -> pages.getChildren().setAll(browse);
                case DOWNLOAD -> pages.getChildren().setAll(tasks);
                case HISTORY -> {
                    historyPane.refresh();
                    pages.getChildren().setAll(historyPane);
                }
                case SETTINGS -> pages.getChildren().setAll(settingsPane);
            }
        });
        BorderPane.setMargin(pages, new Insets(0, 16, 0, 16));
        BorderPane.setMargin(status, new Insets(4, 16, 12, 16));

        BorderPane body = new BorderPane(pages, header, null, status, null);
        BorderPane root = new BorderPane(body, null, null, null, navigation);
        root.getStyleClass().add("app");
        List<String> installedFonts = Font.getFamilies();
        List.of("Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", "Noto Sans CJK SC",
                        "Noto Sans SC", "WenQuanYi Micro Hei").stream()
                .filter(installedFonts::contains)
                .findFirst()
                .ifPresent(family -> root.setStyle("-fx-font-family: \"" + family + "\";"));
        Scene scene = new Scene(root);
        scene.getStylesheets().add(Ui.STYLESHEET);
        installShortcuts(scene);
        installDragAndDrop(scene);

        stage.initStyle(StageStyle.DECORATED);
        stage.setTitle("NFD 网盘直链");
        stage.setScene(scene);
        placeWindow(stage, Screen.getPrimary().getVisualBounds(), settings.window());
        stage.focusedProperty().addListener((observable, was, focused) -> {
            if (focused) {
                prefillFromClipboard();
            }
        });
        stage.setOnCloseRequest(event -> {
            if (!confirmExit(stage)) {
                event.consume();
                return;
            }
            if (!stage.isMaximized() && !stage.isIconified()) {
                settings.window(stage.getWidth(), stage.getHeight());
            }
            settings.lastLink(browse.linkText());
        });
        stage.show();

        String last = settings.lastLink();
        List<String> args = getParameters().getUnnamed();
        String initial = args.stream().filter(arg -> arg.startsWith("http")).findFirst().orElse(last);
        browse.setLink(initial);
        if (!args.isEmpty() && initial.startsWith("http")) {
            browse.parse();
        }
        browse.focusLink();

        Timeline ticker = new Timeline(new KeyFrame(Duration.millis(500), event -> {
            tasks.sync();
            navigation.setDownloadBadge(tasks.activeCount());
            if (navigation.selected() == NavRail.Section.HISTORY) {
                historyPane.refresh();
            }
        }));
        ticker.setCycleCount(Timeline.INDEFINITE);
        ticker.play();
    }

    private static void placeWindow(Stage stage, Rectangle2D workArea, double[] savedSize) {
        // Stage dimensions include the native frame. Scene dimensions leave it outside the budget.
        double minWidth = Math.min(720, workArea.getWidth());
        double minHeight = Math.min(440, workArea.getHeight());
        double width = windowDimension(savedSize[0], 1080, minWidth, workArea.getWidth());
        double height = windowDimension(savedSize[1], 680, minHeight, workArea.getHeight());
        stage.setMinWidth(minWidth);
        stage.setMinHeight(minHeight);
        stage.setWidth(width);
        stage.setHeight(height);
        stage.setX(workArea.getMinX() + (workArea.getWidth() - width) / 2);
        stage.setY(workArea.getMinY() + (workArea.getHeight() - height) / 2);
    }

    private static double windowDimension(double saved, double fallback, double min, double available) {
        double preferred = Double.isFinite(saved) && saved > 0 ? saved : fallback;
        return Math.max(min, Math.min(preferred, available - 24));
    }

    private LinkRefresher refresher() {
        return task -> {
            try {
                ShareSession.DirectLink link = ShareSession.resolveSource(task.source());
                return new LinkRefresher.ResolvedLink(link.url(), link.headers());
            } catch (RuntimeException ex) {
                throw new IllegalStateException(ShareErrors.friendly(ex), ex);
            }
        };
    }

    private void enqueue(List<DownloadRequest> requests) {
        for (DownloadRequest request : requests) {
            manager.enqueue(request);
        }
        tasks.sync();
    }

    private void showParse() {
        navigation.select(NavRail.Section.PARSE);
        browse.focusLink();
    }

    private void installShortcuts(Scene scene) {
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.L, KeyCombination.SHORTCUT_DOWN), () -> {
            showParse();
        });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.F5), () -> {
            showParse();
            browse.parse();
        });
    }

    private void installDragAndDrop(Scene scene) {
        scene.setOnDragOver(event -> {
            if (event.getDragboard().hasString() || event.getDragboard().hasUrl()) {
                event.acceptTransferModes(TransferMode.COPY, TransferMode.LINK);
            }
            event.consume();
        });
        scene.setOnDragDropped(event -> {
            String text = event.getDragboard().hasUrl() ? event.getDragboard().getUrl() : event.getDragboard().getString();
            boolean ok = text != null && ShareSession.extractUrl(text) != null;
            if (ok) {
                showParse();
                browse.setLink(text.trim());
                browse.parse();
            }
            event.setDropCompleted(ok);
            event.consume();
        });
    }

    /** Fills an empty link box from the clipboard once per copied link; never parses on its own. */
    private void prefillFromClipboard() {
        if (!browse.linkText().isBlank()) {
            return;
        }
        String text = Clipboard.getSystemClipboard().getString();
        if (text == null || text.length() > 2000 || text.equals(lastClipboard)) {
            return;
        }
        lastClipboard = text;
        String url = ShareSession.extractUrl(text);
        if (url == null || !url.regionMatches(true, 0, "http", 0, 4)) {
            return;
        }
        if (!ApiSettings.enabled()) {
            try {
                ShareSession.open(url, null);
            } catch (RuntimeException ex) {
                return;
            }
        }
        browse.setLink(text.trim());
        status.info("已从剪贴板填入分享链接，按回车解析");
    }

    private boolean confirmExit(Stage stage) {
        long active = tasks.activeCount();
        if (active == 0) {
            return true;
        }
        Alert alert = Ui.confirmation(stage,
                "还有 " + active + " 个下载未完成。退出后进度会保留，下次打开时自动继续。", Ui.OK, Ui.CANCEL);
        alert.setTitle("退出");
        alert.setHeaderText("确定退出？");
        return alert.showAndWait().orElse(Ui.CANCEL) == Ui.OK;
    }

    @Override
    public void stop() {
        manager.close();
        io.shutdownNow();
        ParserRuntime.stop();
        // Vert.x and parser threads are not all daemons.
        Platform.exit();
        System.exit(0);
    }
}
