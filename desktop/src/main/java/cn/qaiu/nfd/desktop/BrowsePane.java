package cn.qaiu.nfd.desktop;

import cn.qaiu.nfd.core.DownloadRequest;
import cn.qaiu.nfd.share.ApiSettings;
import cn.qaiu.nfd.share.ParseHistory;
import cn.qaiu.nfd.share.ShareBrowser;
import cn.qaiu.nfd.share.ShareErrors;
import cn.qaiu.nfd.share.ShareSession;
import cn.qaiu.nfd.share.ShareSessions;
import cn.qaiu.nfd.share.ShareTree;
import javafx.application.Platform;
import cn.qaiu.nfd.core.FileKind;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Hyperlink;
import javafx.scene.control.Label;
import javafx.scene.control.MenuItem;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Link input plus the share's file browser. */
final class BrowsePane extends VBox {

    private final ExecutorService io;
    private final Consumer<List<DownloadRequest>> enqueue;
    private final Supplier<Path> downloadDir;
    private final Ui.StatusBar status;
    private final ParseHistory history;

    private final TextField linkField = new TextField();
    private final PasswordField passwordField = new PasswordField();
    private final Button parseButton;
    private final Button directButton;
    private final ProgressIndicator busy = new ProgressIndicator();
    private final Label panLabel = Ui.label("", "pan");
    private final FlowPane crumbs = new FlowPane(2, 2);
    private final ObservableList<ShareSession.Entry> entries = FXCollections.observableArrayList();
    private final TableView<ShareSession.Entry> table = new TableView<>(entries);
    private final Button upButton;
    private final Button selectedButton;
    private final Button allButton;
    private final Button moreButton;
    private final Label noteLabel = Ui.label("", "muted");

    /** Every navigation bumps the generation, so a slow response for an older request is dropped. */
    private int generation;
    private ShareBrowser session;
    private String link = "";
    private String password = "";
    private final List<Level> levels = new ArrayList<>();

    BrowsePane(ExecutorService io, Consumer<List<DownloadRequest>> enqueue, Supplier<Path> downloadDir,
               Ui.StatusBar status, ParseHistory history) {
        super(14);
        this.io = io;
        this.enqueue = enqueue;
        this.downloadDir = downloadDir;
        this.status = status;
        this.history = history;

        linkField.setPromptText("粘贴分享链接或整段分享文本，回车解析");
        linkField.getStyleClass().add("hero-input");
        linkField.setTooltip(new Tooltip(parseTarget()));
        HBox.setHgrow(linkField, Priority.ALWAYS);
        linkField.setOnAction(event -> parse());
        passwordField.setPromptText("提取码（可空）");
        passwordField.setPrefWidth(130);
        passwordField.setOnAction(event -> parse());
        parseButton = Ui.accent(Ui.button("解析", "列出分享里的文件", this::parse));
        directButton = Ui.button("直接下载", "不列目录，直接解析并下载单文件分享", this::downloadDirect);
        busy.setPrefSize(18, 18);
        busy.setVisible(false);
        Button paste = Ui.button("粘贴", "从剪贴板提取分享链接和提取码", () -> {
            String text = Clipboard.getSystemClipboard().getString();
            if (text != null && !text.isBlank()) {
                fill(text);
            }
        });
        Ui.withIcon(parseButton, Icons.search());
        Label linkLabel = Ui.label("分享链接", "field-label");
        linkLabel.setLabelFor(linkField);
        Label passwordLabel = Ui.label("提取码", "field-label");
        passwordLabel.setLabelFor(passwordField);
        VBox input = new VBox(10, Ui.row(10, linkLabel, linkField, paste),
                Ui.row(10, passwordLabel, passwordField, parseButton, directButton, busy));

        upButton = Ui.button("上一级", null, this::up);
        upButton.setDisable(true);
        Button refresh = Ui.button("刷新", "重新获取当前目录", this::refresh);
        crumbs.setAlignment(Pos.CENTER_LEFT);
        crumbs.setPrefWrapLength(320);
        HBox.setHgrow(crumbs, Priority.ALWAYS);
        HBox nav = Ui.row(8, upButton, refresh, crumbs, panLabel);

        configureTable();
        selectedButton = Ui.accent(Ui.button("下载所选", "Ctrl/Shift 可多选", this::downloadSelected));
        allButton = Ui.button("全部下载", "下载当前目录里的全部文件和子文件夹，按网盘里的目录结构保存", this::downloadAll);
        moreButton = Ui.button("加载更多", "这个目录还有更多文件，获取下一页", this::loadMore);
        moreButton.setVisible(false);
        moreButton.managedProperty().bind(moreButton.visibleProperty());
        Label hint = Ui.label("双击文件夹进入，双击文件下载", "muted");
        hint.setMinWidth(0);
        HBox actions = Ui.row(8, hint, Ui.spacer(), moreButton, allButton, selectedButton);
        updateButtons();

        noteLabel.setWrapText(true);
        noteLabel.getStyleClass().add("listing-note");
        noteLabel.setMaxWidth(Double.MAX_VALUE);
        noteLabel.managedProperty().bind(noteLabel.visibleProperty());
        noteLabel.setVisible(false);
        VBox.setVgrow(table, Priority.ALWAYS);
        input.getStyleClass().addAll("card", "input-card");
        VBox files = new VBox(10, nav, noteLabel, table, actions);
        files.getStyleClass().addAll("card", "list-card");
        VBox.setVgrow(files, Priority.ALWAYS);
        getChildren().addAll(input, files);
    }

    /** The privacy hint follows the parse mode picked in the header or in settings. */
    void parseModeChanged() {
        linkField.setTooltip(new Tooltip(parseTarget()));
    }

    void setLink(String text) {
        fill(text);
    }

    /**
     * Splits pasted share text into the two boxes: the link goes to the link field, the code to the
     * password field. Promo blobs such as the 139/移动云盘 one ("链接: … 提取码: … 复制本段信息…")
     * only contribute those two values, and a URL that carries {@code ?pwd=} keeps working.
     */
    void fill(String raw) {
        String text = raw == null ? "" : raw.trim();
        String url = ShareSession.extractUrl(text);
        if (url != null && url.regionMatches(true, 0, "http", 0, 4)) {
            linkField.setText(url);
        } else {
            linkField.setText(text);
        }
        // Set it even when empty: "粘贴" replaces the previous share, and a stale code would be used
        // ahead of the new link that has none.
        passwordField.setText(ShareSession.extractPassword(text));
    }

    String linkText() {
        return linkField.getText();
    }

    void focusLink() {
        linkField.requestFocus();
    }

    void parse() {
        String raw = linkField.getText() == null ? "" : linkField.getText().trim();
        String url = ShareSession.extractUrl(raw);
        if (url == null || url.isBlank()) {
            status.error("请先粘贴分享链接");
            linkField.requestFocus();
            return;
        }
        String pwd = passwordField.getText() == null ? "" : passwordField.getText().trim();
        if (pwd.isEmpty()) {
            pwd = ShareSession.extractPassword(raw);
            passwordField.setText(pwd);
        }
        String finalPwd = pwd;
        run("正在解析…", () -> {
            ShareSession.Listing listing;
            ShareBrowser opened;
            try {
                opened = ShareSessions.open(url, finalPwd);
                listing = opened.browse();
            } catch (RuntimeException ex) {
                remember(ParseHistory.Item.failed(url, finalPwd, ShareErrors.friendly(ex), System.currentTimeMillis()));
                throw ex;
            }
            remember(ParseHistory.Item.succeeded(url, finalPwd, listing, System.currentTimeMillis()));
            return () -> {
                session = opened;
                link = url;
                password = finalPwd;
                levels.clear();
                levels.add(new Level("全部文件", listing));
                show();
            };
        });
    }

    /** Fills in a link from the history and parses it again. */
    void reparse(String historyLink, String historyPassword) {
        linkField.setText(historyLink);
        passwordField.setText(historyPassword == null ? "" : historyPassword);
        parse();
    }

    private void loadMore() {
        if (session == null || levels.isEmpty()) {
            return;
        }
        ShareBrowser current = session;
        Level level = levels.get(levels.size() - 1);
        ShareSession.Listing shown = level.listing;
        if (!shown.hasMore()) {
            return;
        }
        boolean root = levels.size() == 1;
        String shareLink = link;
        String sharePassword = password;
        run("正在加载第 " + (shown.page() + 1) + " 页…", () -> {
            ShareSession.Listing next = level.folder == null
                    ? current.list(null, shown.page() + 1, shown.nextCursor())
                    : current.openFolder(level.folder, shown.page() + 1, shown.nextCursor());
            ShareSession.Listing merged = append(shown, next);
            if (root) {
                try {
                    history.update(shareLink, sharePassword, merged);
                } catch (IOException ignored) {
                    // History is a convenience; a read-only data dir must not break browsing.
                }
            }
            return () -> {
                levels.set(levels.size() - 1, new Level(level.label, merged, level.folder));
                int keep = table.getItems().size();
                show();
                table.scrollTo(Math.max(0, keep - 1));
            };
        });
    }

    private static ShareSession.Listing append(ShareSession.Listing shown, ShareSession.Listing next) {
        List<ShareSession.Entry> rows = new ArrayList<>(shown.entries());
        Set<String> known = new HashSet<>();
        rows.forEach(entry -> known.add(key(entry)));
        for (ShareSession.Entry entry : next.entries()) {
            if (known.add(key(entry))) {
                rows.add(entry);
            }
        }
        return new ShareSession.Listing(shown.panName(), shown.type(), rows, next.page(), next.hasMore(),
                next.nextCursor(), shown.singleFile(), shown.note());
    }

    private static String key(ShareSession.Entry entry) {
        return entry.parserUrl() != null && !entry.parserUrl().isBlank()
                ? entry.parserUrl() : entry.fileId() + "/" + entry.fileName();
    }

    private void remember(ParseHistory.Item item) {
        try {
            history.record(item);
        } catch (IOException ignored) {
            // History is a convenience; a read-only data dir must not break parsing.
        }
    }

    private void open(ShareSession.Entry folder) {
        ShareBrowser current = session;
        run("正在打开 " + folder.fileName() + "…", () -> {
            ShareSession.Listing listing = current.openFolder(folder);
            return () -> {
                levels.add(new Level(folder.fileName(), listing, folder));
                show();
            };
        });
    }

    private void refresh() {
        if (session == null || levels.isEmpty()) {
            parse();
            return;
        }
        ShareBrowser current = session;
        Level level = levels.get(levels.size() - 1);
        run("正在刷新…", () -> {
            ShareSession.Listing listing = level.folder == null
                    ? (levels.size() == 1 ? current.browse() : current.list(null))
                    : current.openFolder(level.folder);
            return () -> {
                levels.set(levels.size() - 1, new Level(level.label, listing, level.folder));
                show();
            };
        });
    }

    boolean up() {
        if (levels.size() <= 1) {
            return false;
        }
        jumpTo(levels.size() - 2);
        return true;
    }

    private void jumpTo(int index) {
        generation++;
        busy.setVisible(false);
        while (levels.size() > index + 1) {
            levels.remove(levels.size() - 1);
        }
        show();
    }

    private void show() {
        Level level = levels.get(levels.size() - 1);
        entries.setAll(level.listing.entries());
        table.getSelectionModel().clearSelection();
        table.scrollTo(0);
        String note = level.listing.note();
        noteLabel.setText(note == null ? "" : note);
        noteLabel.setVisible(note != null && !note.isBlank());
        moreButton.setVisible(level.listing.hasMore());
        allButton.setText(level.listing.hasMore() ? "下载已加载" : "全部下载");
        moreButton.setText("加载更多（已加载 " + level.listing.entries().size() + " 项）");
        panLabel.setText(level.listing.panName() == null ? "" : level.listing.panName());
        crumbs.getChildren().clear();
        for (int i = 0; i < levels.size(); i++) {
            if (i > 0) {
                crumbs.getChildren().add(Ui.label("›", "muted"));
            }
            int target = i;
            String name = levels.get(i).label;
            if (i == levels.size() - 1) {
                Label current = Ui.label(name, "crumb-current");
                current.setMaxWidth(180);
                current.setTooltip(new Tooltip(name));
                crumbs.getChildren().add(current);
            } else {
                Hyperlink crumb = new Hyperlink(name);
                crumb.setMaxWidth(180);
                crumb.setTooltip(new Tooltip(name));
                crumb.setOnAction(event -> jumpTo(target));
                crumbs.getChildren().add(crumb);
            }
        }
        upButton.setDisable(levels.size() <= 1);
        long files = level.listing.entries().stream().filter(entry -> !entry.folder()).count();
        long folders = level.listing.entries().size() - files;
        status.info(level.label + "：" + files + " 个文件" + (folders > 0 ? "，" + folders + " 个文件夹" : "")
                + (level.listing.hasMore() ? "（还有更多，点“加载更多”）" : ""));
        updateButtons();
    }

    private void downloadSelected() {
        download(new ArrayList<>(table.getSelectionModel().getSelectedItems()));
    }

    private void downloadAll() {
        download(new ArrayList<>(entries));
    }

    private void download(List<ShareSession.Entry> picked) {
        if (session == null || picked.isEmpty()) {
            return;
        }
        Path dir = downloadDir.get();
        ShareBrowser owner = session;
        String shareLink = link;
        String sharePassword = password;
        String mode = owner.mode();
        List<ShareSession.Entry> rows = new ArrayList<>(picked);
        if (rows.stream().noneMatch(ShareSession.Entry::folder)) {
            // Files only: the URL is resolved when the task starts, so queued links cannot expire
            // while waiting. The mode comes from the session that listed the row, not the setting.
            List<DownloadRequest> requests = new ArrayList<>(rows.size());
            for (ShareSession.Entry entry : rows) {
                requests.add(new DownloadRequest(entry.fileName(), "", Map.of(), dir,
                        ShareSession.source(shareLink, sharePassword, entry, mode)));
            }
            enqueue.accept(requests);
            status.info("已加入 " + requests.size() + " 个下载");
            return;
        }
        // Folder expansion talks to the netdisk, so it runs off the UI thread. It deliberately skips
        // run(): browsing to another folder must not cancel a download that is already being prepared.
        status.info("正在展开文件夹…");
        io.submit(() -> {
            List<DownloadRequest> requests = new ArrayList<>();
            List<String> failures = new ArrayList<>();
            int folders = 0;
            for (ShareSession.Entry entry : rows) {
                try {
                    if (!entry.folder()) {
                        requests.add(new DownloadRequest(entry.fileName(), "", Map.of(), dir,
                                ShareSession.source(shareLink, sharePassword, entry, mode)));
                        continue;
                    }
                    folders++;
                    // Each file keeps its folder path (a/…) so the download recreates the netdisk tree.
                    for (ShareTree.File file : ShareTree.expand(owner, entry)) {
                        requests.add(new DownloadRequest(file.entry().fileName(), "", Map.of(), dir,
                                ShareSession.source(shareLink, sharePassword, file.entry(), mode), file.relativeDir()));
                    }
                } catch (RuntimeException ex) {
                    failures.add(entry.fileName() + "：" + ShareErrors.friendly(ex));
                }
            }
            int folderCount = folders;
            Platform.runLater(() -> {
                if (!requests.isEmpty()) {
                    enqueue.accept(requests);
                }
                String added = "已加入 " + requests.size() + " 个下载"
                        + (folderCount > 0 ? "（含 " + folderCount + " 个文件夹，按原目录结构保存）" : "");
                if (failures.isEmpty()) {
                    status.info(added);
                } else {
                    status.error(added + "；" + failures.size() + " 个文件夹展开失败：" + String.join("；", failures));
                }
            });
        });
    }

    private void downloadDirect() {
        String raw = linkField.getText() == null ? "" : linkField.getText().trim();
        String url = ShareSession.extractUrl(raw);
        if (url == null || url.isBlank()) {
            status.error("请先粘贴分享链接");
            return;
        }
        String pwd = passwordField.getText() == null || passwordField.getText().isBlank()
                ? ShareSession.extractPassword(raw) : passwordField.getText().trim();
        Path dir = downloadDir.get();
        run("正在解析下载地址…", () -> {
            ShareSession.DirectLink direct;
            ShareBrowser opened = null;
            try {
                opened = ShareSessions.open(url, pwd);
                direct = opened.parseDirect();
            } catch (RuntimeException ex) {
                remember(ParseHistory.Item.failed(url, pwd, ShareErrors.friendly(ex), System.currentTimeMillis()));
                throw ex;
            }
            String name = direct.fileName() == null || direct.fileName().isBlank() ? url : direct.fileName();
            remember(new ParseHistory.Item(url, pwd, System.currentTimeMillis(), true, "", "", name, 1, 0, 0, false,
                    false, true, ""));
            String mode = opened.mode();
            return () -> {
                enqueue.accept(List.of(new DownloadRequest(direct.fileName(), direct.url(), direct.headers(), dir,
                        ShareSession.source(url, pwd, null, mode))));
                status.info("已加入下载：" + (direct.fileName() == null || direct.fileName().isBlank()
                        ? "（文件名以服务器返回为准）" : direct.fileName()));
            };
        });
    }

    private void run(String message, Work work) {
        int ticket = ++generation;
        status.info(message);
        busy.setVisible(true);
        parseButton.setDisable(true);
        directButton.setDisable(true);
        io.submit(() -> {
            Runnable apply;
            try {
                apply = work.call();
            } catch (Throwable ex) {
                String error = ShareErrors.friendly(ex);
                apply = () -> status.error(error);
            }
            Runnable result = apply;
            Platform.runLater(() -> {
                if (ticket != generation) {
                    return;
                }
                busy.setVisible(false);
                parseButton.setDisable(false);
                directButton.setDisable(false);
                result.run();
            });
        });
    }

    private void configureTable() {
        table.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setPlaceholder(Ui.label("粘贴分享链接后点击“解析”，文件会列在这里", "muted"));
        TableColumn<ShareSession.Entry, ShareSession.Entry> name = new TableColumn<>("名称");
        name.setCellValueFactory(cell -> new ReadOnlyObjectWrapper<>(cell.getValue()));
        name.setCellFactory(column -> new NameCell());
        name.setComparator(Comparator.comparing((ShareSession.Entry entry) -> !entry.folder())
                .thenComparing(entry -> entry.fileName() == null ? "" : entry.fileName(), String.CASE_INSENSITIVE_ORDER));
        name.setPrefWidth(320);
        TableColumn<ShareSession.Entry, String> kind = new TableColumn<>("类型");
        kind.setCellValueFactory(cell -> new SimpleStringProperty(kind(cell.getValue())));
        kind.setPrefWidth(80);
        kind.setMaxWidth(110);
        TableColumn<ShareSession.Entry, String> size = new TableColumn<>("大小");
        size.setCellValueFactory(cell -> new SimpleStringProperty(cell.getValue().folder() ? "" : cell.getValue().sizeText()));
        size.setPrefWidth(90);
        size.setMaxWidth(130);
        table.getColumns().add(name);
        table.getColumns().add(kind);
        table.getColumns().add(size);

        MenuItem download = new MenuItem("下载");
        download.setOnAction(event -> downloadSelected());
        MenuItem openFolder = new MenuItem("打开文件夹");
        openFolder.setOnAction(event -> {
            ShareSession.Entry entry = table.getSelectionModel().getSelectedItem();
            if (entry != null && entry.folder()) {
                open(entry);
            }
        });
        table.setContextMenu(new ContextMenu(download, openFolder));
        table.setRowFactory(view -> {
            TableRow<ShareSession.Entry> row = new TableRow<>();
            row.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !row.isEmpty()) {
                    activate(row.getItem());
                }
            });
            return row;
        });
        table.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ENTER) {
                ShareSession.Entry entry = table.getSelectionModel().getSelectedItem();
                if (entry != null) {
                    activate(entry);
                }
            } else if (event.getCode() == KeyCode.BACK_SPACE) {
                up();
            }
        });
        table.getSelectionModel().getSelectedItems()
                .addListener((ListChangeListener<ShareSession.Entry>) change -> updateButtons());
    }

    private void activate(ShareSession.Entry entry) {
        if (entry.folder()) {
            open(entry);
        } else {
            download(List.of(entry));
        }
    }

    private void updateButtons() {
        long selected = table.getSelectionModel().getSelectedItems().stream()
                .filter(Objects::nonNull).count();
        selectedButton.setText(selected > 0 ? "下载所选 (" + selected + ")" : "下载所选");
        selectedButton.setDisable(selected == 0);
        allButton.setDisable(entries.isEmpty());
    }

    /** Tooltip that matches the configured parser, so the privacy hint stays accurate. */
    static String parseTarget() {
        return ApiSettings.enabled()
                ? "解析通过 189.qaiu.top 在线完成，链接会提交给该服务（可在设置中切换为本机解析）"
                : "解析在本机完成，链接不会提交给任何托管服务";
    }

    private static String kind(ShareSession.Entry entry) {
        if (entry.folder()) {
            return "文件夹";
        }
        String type = entry.fileType();
        if (type != null && !type.isBlank() && !"file".equalsIgnoreCase(type)) {
            return type;
        }
        int dot = entry.fileName() == null ? -1 : entry.fileName().lastIndexOf('.');
        return dot > 0 && dot < entry.fileName().length() - 1 ? entry.fileName().substring(dot + 1).toUpperCase() : "文件";
    }

    /** File or folder name behind its type icon. */
    private static final class NameCell extends TableCell<ShareSession.Entry, ShareSession.Entry> {
        NameCell() {
            getStyleClass().add("name-cell");
            setGraphicTextGap(9);
            setContentDisplay(ContentDisplay.LEFT);
        }

        @Override
        protected void updateItem(ShareSession.Entry entry, boolean empty) {
            super.updateItem(entry, empty);
            if (empty || entry == null) {
                setText(null);
                setGraphic(null);
                setTooltip(null);
                return;
            }
            FileKind kind = FileKind.of(entry.fileName(), entry.fileType(), entry.folder());
            setText(entry.fileName());
            setGraphic(FileIcons.of(kind, 18));
            setTooltip(new Tooltip(entry.fileName() + "\n" + kind.label()));
        }
    }

    @FunctionalInterface
    private interface Work {
        Runnable call() throws Exception;
    }

    private record Level(String label, ShareSession.Listing listing, ShareSession.Entry folder) {
        Level(String label, ShareSession.Listing listing) {
            this(label, listing, null);
        }
    }
}
