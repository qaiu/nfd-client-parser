package cn.qaiu.nfd.desktop;

import cn.qaiu.nfd.core.DownloadManager;
import cn.qaiu.nfd.share.ApiShareSession;
import cn.qaiu.nfd.share.AuthStore;
import cn.qaiu.nfd.share.WebLogin;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputControl;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

final class SettingsPane extends BorderPane {

    SettingsPane(Settings settings, DownloadManager manager, AuthStore auths, Ui.StatusBar status) {
        TextField dir = new TextField(settings.downloadDir().toString());
        dir.setPrefColumnCount(32);
        GridPane.setHgrow(dir, Priority.ALWAYS);
        Button browse = Ui.button("浏览…", null, () -> {
            DirectoryChooser chooser = new DirectoryChooser();
            chooser.setTitle("选择下载目录");
            File current = new File(dir.getText());
            if (current.isDirectory()) {
                chooser.setInitialDirectory(current);
            }
            File picked = chooser.showDialog(getScene().getWindow());
            if (picked != null) {
                dir.setText(picked.getAbsolutePath());
            }
        });
        Button reset = Ui.button("恢复默认", AppPaths.defaultDownloadDir().toString(),
                () -> dir.setText(AppPaths.defaultDownloadDir().toString()));
        Spinner<Integer> concurrent = new Spinner<>(1, 8, settings.maxConcurrent());
        Spinner<Integer> connections = new Spinner<>(1, 16, settings.connections());
        concurrent.setEditable(true);
        connections.setEditable(true);
        concurrent.setPrefWidth(90);
        connections.setPrefWidth(90);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.addRow(0, Ui.label("下载目录"), dir, Ui.row(8, browse, reset));
        grid.addRow(1, Ui.label("同时下载"), Ui.row(8, concurrent, Ui.label("个任务", "muted")));
        grid.addRow(2, Ui.label("每个任务"), Ui.row(8, connections, Ui.label("个连接（网盘限速时调高，被限流时调低）", "muted")));
        Label downloadHint = Ui.label("新目录对之后加入的下载生效；连接数对新开始或继续的任务生效。", "muted");
        downloadHint.setWrapText(true);
        grid.add(downloadHint, 0, 3, 3, 1);
        dir.setMinWidth(80);

        Button save = Ui.accent(Ui.button("保存下载设置", null, () -> {
            String text = dir.getText().trim();
            Path path;
            try {
                path = text.isEmpty() ? AppPaths.defaultDownloadDir() : Path.of(text);
            } catch (InvalidPathException ex) {
                status.error("下载目录格式无效：" + ex.getReason());
                dir.requestFocus();
                return;
            }
            String problem = checkWritable(path);
            if (problem != null) {
                status.error(problem.replace('\n', ' '));
                dir.requestFocus();
                return;
            }
            try {
                concurrent.commitValue();
                connections.commitValue();
            } catch (NumberFormatException ex) {
                status.error("请填写有效的并发任务数和连接数");
                return;
            }
            settings.downloadDir(path);
            settings.downloads(concurrent.getValue(), connections.getValue());
            manager.setMaxConcurrent(settings.maxConcurrent());
            manager.setConnections(settings.connections());
            dir.setText(settings.downloadDir().toString());
            status.info("设置已保存，下载目录：" + settings.downloadDir());
        }));
        VBox downloads = new VBox(12, grid, Ui.row(8, save));
        downloads.setPadding(new Insets(12));
        ScrollPane downloadScroll = new ScrollPane(downloads);
        downloadScroll.setFitToWidth(true);
        downloadScroll.getStyleClass().add("settings-inner-scroll");

        TabPane tabs = new TabPane(new Tab("下载位置与连接", downloadScroll),
                new Tab("在线解析", apiPane(settings, status)),
                new Tab("网盘账号", accountsPane(auths, status,
                        () -> status.info("网盘登录信息已更新，重新解析后生效"))),
                new Tab("外观", appearancePane(settings)));
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        setCenter(tabs);
        getStyleClass().add("settings-pane");
    }

    /** Hosted parser at 189.qaiu.top: the key belongs to the user and never leaves this machine. */
    private static Node apiPane(Settings settings, Ui.StatusBar status) {
        Label intro = Ui.label("在线解析调用 189.qaiu.top 的接口，用自己的 API Key 换取直链，适合本机解析器不支持、"
                + "或手机端不方便等待的场景。开启后分享链接会发给该服务；关闭后恢复本机解析，链接不出本机。"
                + "目录列表和链接详情不消耗额度，每次解析文件消耗 1 次。", "muted");
        intro.setWrapText(true);
        intro.setMinHeight(Region.USE_PREF_SIZE);
        intro.setPrefWidth(660);

        CheckBox use = new CheckBox("使用 189 在线解析");
        use.setSelected(settings.apiMode());
        PasswordField key = new PasswordField();
        key.setPrefColumnCount(34);
        key.setPromptText(settings.apiKey().isBlank() ? "粘贴 API Key" : "已填写，留空则保持不变");
        Label state = Ui.label(settings.apiKey().isBlank() ? "未配置 Key" : "已配置 Key", "muted");

        Button test = Ui.button("测试 Key", "用公开示例链接检查 Key 是否可用，不消耗解析额度", () -> { });
        test.setOnAction(event -> {
            String candidate = key.getText() == null ? "" : key.getText().trim();
            if (candidate.isEmpty()) {
                candidate = settings.apiKey();
            }
            if (candidate.isEmpty()) {
                status.error("请先填写 API Key");
                key.requestFocus();
                return;
            }
            String probe = candidate;
            test.setDisable(true);
            state.setText("正在测试…");
            Thread thread = new Thread(() -> {
                String message = null;
                try {
                    message = ApiShareSession.testKey(probe);
                } catch (RuntimeException ex) {
                    String error = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    Platform.runLater(() -> {
                        test.setDisable(false);
                        state.setText("测试失败：" + error);
                        status.error(error);
                    });
                    return;
                }
                String ok = message;
                Platform.runLater(() -> {
                    test.setDisable(false);
                    state.setText(ok);
                    status.info(ok);
                });
            }, "nfd-api-probe");
            thread.setDaemon(true);
            thread.start();
        });

        Button save = Ui.accent(Ui.button("保存", "保存在线解析设置", () -> {
            String value = key.getText() == null ? "" : key.getText().trim();
            if (value.isEmpty()) {
                value = settings.apiKey();
            }
            if (use.isSelected() && value.isEmpty()) {
                status.error("开启在线解析前请先填写 API Key");
                key.requestFocus();
                return;
            }
            settings.api(use.isSelected(), value);
            key.setText("");
            key.setPromptText(settings.apiKey().isBlank() ? "粘贴 API Key" : "已填写，留空则保持不变");
            state.setText(use.isSelected() ? "在线解析已开启" : "已切换为本机解析");
            status.info(use.isSelected() ? "在线解析已开启，下次解析生效" : "已恢复本机解析");
        }));
        Button clear = Ui.button("清除 Key", "删除保存的 API Key 并恢复本机解析", () -> {
            settings.api(false, "");
            use.setSelected(false);
            key.setText("");
            key.setPromptText("粘贴 API Key");
            state.setText("已清除");
            status.info("已清除 API Key，恢复本机解析");
        });

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.add(use, 0, 0, 3, 1);
        grid.addRow(1, Ui.label("API Key"), key, Ui.row(8, test, save, clear));
        Label hint = Ui.label("Key 保存在本机设置中，不写入下载任务、日志或解析历史。"
                + "在线解析不支持填写网盘账号 Cookie，需要登录的网盘请用本机解析。", "muted");
        hint.setWrapText(true);
        grid.add(hint, 0, 2, 3, 1);

        VBox body = new VBox(12, intro, grid, state);
        body.setPadding(new Insets(12));
        ScrollPane scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.getStyleClass().add("settings-inner-scroll");
        return scroll;
    }

    private static Node appearancePane(Settings settings) {
        ComboBox<Settings.Appearance> theme = new ComboBox<>();
        theme.getItems().setAll(Settings.Appearance.values());
        theme.setValue(settings.appearance());
        theme.setPrefWidth(160);
        theme.setOnAction(event -> {
            Settings.Appearance appearance = theme.getValue();
            appearance.apply();
            settings.appearance(appearance);
        });
        Label label = Ui.label("界面主题");
        label.setLabelFor(theme);
        VBox appearance = new VBox(Ui.row(12, label, theme));
        appearance.setPadding(new Insets(12));
        return appearance;
    }

    /** Null when the folder exists (or was created) and accepts a file; otherwise why not. */
    static String checkWritable(Path dir) {
        if (!dir.isAbsolute()) {
            return "请填写完整路径，例如 " + AppPaths.defaultDownloadDir();
        }
        try {
            Files.createDirectories(dir);
            Path probe = Files.createTempFile(dir, ".nfd-write-test", ".tmp");
            Files.delete(probe);
            return null;
        } catch (IOException | SecurityException ex) {
            return "无法写入 " + dir + "：" + ex.getClass().getSimpleName()
                    + (ex.getMessage() == null ? "" : " " + ex.getMessage()) + "\n请换一个有写入权限的目录。";
        }
    }

    private static Node accountsPane(AuthStore auths, Ui.StatusBar status, Runnable changed) {
        ComboBox<AuthStore.Provider> picker = new ComboBox<>();
        picker.getItems().setAll(AuthStore.PROVIDERS);
        picker.setCellFactory(list -> new ProviderCell(auths));
        picker.setButtonCell(new ProviderCell(auths));
        Label hint = Ui.label("", "muted");
        hint.setWrapText(true);
        hint.setMinHeight(Region.USE_PREF_SIZE);
        hint.setPrefWidth(660);
        GridPane fields = new GridPane();
        fields.setHgap(10);
        fields.setVgap(8);
        Label state = Ui.label("", "muted");
        Map<String, TextInputControl> inputs = new LinkedHashMap<>();
        BorderPane body = new BorderPane();
        WebLoginView[] web = {null};

        Runnable closeWeb = () -> {
            if (web[0] != null) {
                WebLoginView view = web[0];
                web[0] = null;
                view.close();
            }
        };

        Runnable render = () -> {
            AuthStore.Provider provider = picker.getValue();
            fields.getChildren().clear();
            inputs.clear();
            if (provider == null) {
                return;
            }
            hint.setText(provider.hint());
            Map<String, String> stored = auths.get(provider.type());
            int row = 0;
            for (AuthStore.Field field : provider.fields()) {
                TextInputControl input;
                if (field.multiline()) {
                    TextArea area = new TextArea();
                    area.setPrefRowCount(4);
                    area.setWrapText(true);
                    input = area;
                } else if (field.secret()) {
                    input = new PasswordField();
                } else {
                    input = new TextField();
                }
                boolean set = stored.containsKey(field.key());
                if (field.secret()) {
                    input.setPromptText(set ? "已填写，留空则保持不变" : field.hint());
                } else {
                    input.setText(stored.getOrDefault(field.key(), ""));
                    input.setPromptText(field.hint());
                }
                GridPane.setHgrow(input, Priority.ALWAYS);
                fields.addRow(row++, Ui.label(field.label()), input);
                inputs.put(field.key(), input);
            }
            state.setText(auths.configured(provider.type()) ? "已配置" : "未配置");
        };
        picker.valueProperty().addListener((observable, before, after) -> {
            closeWeb.run();
            render.run();
        });

        Button save = Ui.accent(Ui.button("保存", "保存这个网盘的登录信息", () -> {
            AuthStore.Provider provider = picker.getValue();
            if (provider == null) {
                return;
            }
            Map<String, String> changes = new LinkedHashMap<>();
            inputs.forEach((key, input) -> changes.put(key, input.getText() == null ? "" : input.getText()));
            try {
                auths.update(provider.type(), changes);
                changed.run();
                render.run();
                state.setText((auths.configured(provider.type()) ? "已配置" : "未配置") + "，已保存");
            } catch (IOException | IllegalArgumentException ex) {
                state.setText("保存失败：" + ex.getMessage());
            }
        }));
        Button clear = Ui.button("清除", "删除这个网盘的登录信息", () -> {
            AuthStore.Provider provider = picker.getValue();
            if (provider == null) {
                return;
            }
            try {
                auths.clear(provider.type());
                changed.run();
                render.run();
                state.setText("已清除");
            } catch (IOException ex) {
                state.setText("清除失败：" + ex.getMessage());
            }
        });

        Label intro = Ui.label("夸克、UC 等网盘需要登录后才能解析或下载。夸克、UC、123 可以网页登录，也可手动填写。"
                + "登录信息只保存在本机数据目录的 auths.json，不会上传，也不会写入下载任务。"
                + "请只填写自己的账号，不要分享 Cookie 或 Token。", "muted");
        intro.setWrapText(true);
        intro.setMinHeight(Region.USE_PREF_SIZE);
        intro.setPrefWidth(660);
        intro.managedProperty().bind(intro.visibleProperty());

        VBox form = new VBox(10, hint, fields, Ui.row(8, Ui.spacer(), clear, save));
        form.setPadding(new Insets(0, 0, 12, 0));
        Runnable showForm = () -> {
            closeWeb.run();
            intro.setVisible(true);
            body.setCenter(form);
        };

        Button webLogin = Ui.accent(Ui.button("网页登录", "在本机打开官网登录页并保存 Cookie 或 Token", () -> {
            AuthStore.Provider provider = picker.getValue();
            if (provider == null) {
                return;
            }
            WebLogin login = WebLogin.forType(provider.type());
            if (login == null) {
                return;
            }
            closeWeb.run();
            intro.setVisible(false);
            web[0] = new WebLoginView(login, provider.name(), credential -> {
                try {
                    auths.update(login.type(), Map.of(login.field(), credential));
                    changed.run();
                    render.run();
                    state.setText((auths.configured(provider.type()) ? "已配置" : "未配置") + "，已保存");
                    showForm.run();
                } catch (IOException | IllegalArgumentException ex) {
                    state.setText("保存失败：" + ex.getMessage());
                    status.error("写入失败：" + ex.getMessage());
                }
            }, () -> {
                web[0] = null;
                body.setCenter(form);
            });
            body.setCenter(web[0]);
        }));
        Button manual = Ui.button("手动填写 Cookie", "粘贴 Cookie、Token 或账号密码", showForm);

        Runnable syncActions = () -> {
            AuthStore.Provider provider = picker.getValue();
            WebLogin login = provider == null ? null : WebLogin.forType(provider.type());
            boolean webEnabled = login != null;
            webLogin.setVisible(webEnabled);
            webLogin.setManaged(webEnabled);
            manual.setVisible(webEnabled);
            manual.setManaged(webEnabled);
            if (login != null) {
                manual.setText("token".equals(login.field()) ? "手动填写 Token" : "手动填写 Cookie");
            }
        };
        picker.valueProperty().addListener((observable, before, after) -> syncActions.run());

        picker.getSelectionModel().selectFirst();
        syncActions.run();
        showForm.run();

        VBox header = new VBox(10, intro, Ui.row(8, Ui.label("网盘"), picker, state, webLogin, manual));
        header.setPadding(new Insets(12, 12, 8, 12));
        body.setTop(header);
        form.setPadding(new Insets(0, 12, 12, 12));
        return body;
    }

    private static final class ProviderCell extends ListCell<AuthStore.Provider> {
        private final AuthStore auths;

        ProviderCell(AuthStore auths) {
            this.auths = auths;
        }

        @Override
        protected void updateItem(AuthStore.Provider item, boolean empty) {
            super.updateItem(item, empty);
            setText(empty || item == null ? null
                    : item.name() + (auths.configured(item.type()) ? "（已配置）" : ""));
        }
    }
}
