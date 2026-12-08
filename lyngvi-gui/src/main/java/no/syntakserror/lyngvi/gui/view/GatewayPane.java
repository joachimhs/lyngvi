package no.syntakserror.lyngvi.gui.view;

import java.net.URI;
import java.util.ResourceBundle;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import no.syntakserror.lyngvi.core.contract.GatewayInstanceInfo;
import no.syntakserror.lyngvi.gateway.api.HostServiceSpec;
import no.syntakserror.lyngvi.gui.viewmodel.GatewayViewModel;

/**
 * One gateway instance: secret (base URL + token, or host/port/database/user/password for host-service plugins),
 * allowlist, and help text (spec §8.8, 1.1.2 GatewayPane).
 */
public final class GatewayPane extends BorderPane {

    private final GatewayViewModel vm;
    private final ResourceBundle bundle;
    private final String id;
    private final HostServiceSpec hostSpec;
    private final Label statusLabel = new Label();
    private final CheckBox writeBox = new CheckBox();
    private boolean syncingWrite;
    private final TextField urlField = new TextField();
    private final PasswordField tokenField = new PasswordField();
    private final TextField hostField = new TextField();
    private final TextField portField = new TextField();
    private final TextField databaseField = new TextField();
    private final TextField userField = new TextField();
    private final PasswordField passwordField = new PasswordField();
    private final ListView<String> allowlist = new ListView<>();
    private final TextField input = new TextField();
    private final Button removeButton;

    public GatewayPane(GatewayViewModel vm, ResourceBundle bundle, GatewayInstanceInfo info) {
        this(vm, bundle, info, null);
    }

    public GatewayPane(GatewayViewModel vm, ResourceBundle bundle, GatewayInstanceInfo info, HostServiceSpec hostSpec) {
        this.vm = vm;
        this.bundle = bundle;
        this.id = info.id();
        this.hostSpec = hostSpec;
        getStyleClass().add("gateway-pane");
        setPadding(new Insets(10));

        statusLabel.getStyleClass().add("status-label");
        writeBox.setText(bundle.getString("gui.gateway.write"));
        writeBox.setTooltip(new Tooltip(bundle.getString("gui.gateway.write.tooltip")));
        writeBox.setSelected(info.writeAllowed());
        writeBox.setOnAction(e -> {
            if (!syncingWrite) vm.setWriteAllowed(id, writeBox.isSelected());
        });
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox statusRow = new HBox(8, statusLabel, spacer, writeBox);
        statusRow.setAlignment(Pos.CENTER_LEFT);
        Label endpoint = new Label(bundle.getString("gui.gateway.endpoint") + "  http://" + info.hostname() + "   $" + info.urlEnvName());
        endpoint.getStyleClass().add("mono");

        VBox top = new VBox(6, statusRow, endpoint);
        if (hostSpec != null) {
            hostField.setPromptText(bundle.getString("gui.gateway.host.prompt"));
            hostField.setText(HostServiceSpec.DEFAULT_HOST);
            portField.setPromptText(bundle.getString("gui.gateway.port.prompt"));
            portField.setPrefWidth(88);
            if (hostSpec.defaultPort() > 0) portField.setText(String.valueOf(hostSpec.defaultPort()));
            HBox targetRow = new HBox(6, hostField, portField);
            HBox.setHgrow(hostField, Priority.ALWAYS);
            if (hostSpec.hasDatabase()) {
                databaseField.setPromptText(bundle.getString("gui.gateway.database.prompt"));
                if (hostSpec.defaultDatabase() != null) databaseField.setText(hostSpec.defaultDatabase());
                targetRow.getChildren().add(databaseField);
                HBox.setHgrow(databaseField, Priority.ALWAYS);
            }

            userField.setPromptText(bundle.getString("gui.gateway.username.prompt"));
            passwordField.setPromptText(bundle.getString("gui.gateway.password.prompt"));
            Button save = new Button(bundle.getString("gui.gateway.secret.save"));
            save.getStyleClass().add("primary");
            save.setOnAction(e -> {
                String url = buildHostServiceUrl();
                String user = hostSpec.hasUsername() && !userField.getText().isBlank() ? userField.getText().strip() : null;
                String pass = passwordField.getText().isBlank() ? null : passwordField.getText();
                vm.secretSet(id, url, user, pass);
                passwordField.clear();
            });
            Button clear = new Button(bundle.getString("gui.gateway.secret.clear"));
            clear.setOnAction(e -> vm.secretClear(id));
            HBox credsRow = new HBox(6);
            if (hostSpec.hasUsername()) {
                credsRow.getChildren().add(userField);
                HBox.setHgrow(userField, Priority.ALWAYS);
            }
            credsRow.getChildren().addAll(passwordField, save, clear);
            HBox.setHgrow(passwordField, Priority.ALWAYS);

            Label help = new Label(bundle.getString("gui.gateway.host.help"));
            help.setWrapText(true);
            help.getStyleClass().add("section-help");
            top.getChildren().addAll(targetRow, credsRow, help);
        } else {
            urlField.setPromptText(bundle.getString("gui.gateway.url.prompt"));
            tokenField.setPromptText(bundle.getString("gui.gateway.token.prompt"));
            Button save = new Button(bundle.getString("gui.gateway.secret.save"));
            save.getStyleClass().add("primary");
            save.setOnAction(e -> {
                String url = urlField.getText().isBlank() ? null : urlField.getText().strip();
                String token = tokenField.getText().isBlank() ? null : tokenField.getText();
                vm.secretSet(id, url, token);
                tokenField.clear();
            });
            Button clear = new Button(bundle.getString("gui.gateway.secret.clear"));
            clear.setOnAction(e -> vm.secretClear(id));
            HBox secretRow = new HBox(6, urlField, tokenField, save, clear);
            HBox.setHgrow(urlField, Priority.ALWAYS);
            HBox.setHgrow(tokenField, Priority.ALWAYS);
            Label help = new Label(bundle.getString("gui.gateway.help"));
            help.setWrapText(true);
            help.getStyleClass().add("section-help");
            top.getChildren().addAll(secretRow, help);
        }
        setTop(top);

        allowlist.getStyleClass().add("allowlist");
        setCenter(allowlist);
        BorderPane.setMargin(allowlist, new Insets(8, 0, 8, 0));

        input.setPromptText(hostSpec != null
                ? bundle.getString("gui.gateway.host.allow.prompt")
                : bundle.getString("gui.gateway.allow.prompt") + " (" + info.allowlistLabel() + ")");
        Button add = new Button(bundle.getString("gui.button.add"));
        add.setOnAction(e -> {
            if (!input.getText().isBlank()) {
                vm.allowAdd(id, input.getText().strip());
                input.clear();
                refresh(info);
            }
        });
        input.setOnAction(add.getOnAction());
        removeButton = new Button(bundle.getString("gui.button.remove.selected"));
        removeButton.setDisable(true);
        removeButton.setOnAction(e -> {
            String sel = allowlist.getSelectionModel().getSelectedItem();
            if (sel != null) {
                vm.allowRemove(id, sel);
                refresh(info);
            }
        });
        allowlist.getSelectionModel().selectedItemProperty().addListener((o, a, b) -> removeButton.setDisable(b == null));
        Button refreshButton = new Button(bundle.getString("gui.button.refresh"));
        refreshButton.setOnAction(e -> refresh(info));
        HBox bottom = new HBox(6, input, add, removeButton, refreshButton);
        HBox.setHgrow(input, Priority.ALWAYS);
        setBottom(bottom);
        refresh(info);
    }

    private String buildHostServiceUrl() {
        String host = hostField.getText().isBlank() ? HostServiceSpec.DEFAULT_HOST : hostField.getText().strip();
        String portText = portField.getText().isBlank() && hostSpec.defaultPort() > 0
                ? String.valueOf(hostSpec.defaultPort()) : portField.getText().strip();
        StringBuilder sb = new StringBuilder(hostSpec.urlScheme()).append("://").append(host);
        if (!portText.isEmpty()) sb.append(':').append(portText);
        if (hostSpec.hasDatabase() && !databaseField.getText().isBlank()) {
            String db = databaseField.getText().strip().replaceAll("^/+", "");
            if (!db.isEmpty()) sb.append('/').append(db);
        }
        return sb.toString();
    }

    public String instanceId() {
        return id;
    }

    /** Re-reads the allowlist and the readiness from the viewmodel. */
    public void refresh(GatewayInstanceInfo info) {
        statusLabel.setText(bundle.getString("gui.gateway.status") + " " + info.status()
                + "  ·  " + bundle.getString("gui.gateway.secret") + " " + (info.secretPresent() ? bundle.getString("gui.gateway.secret.set") : bundle.getString("gui.gateway.secret.missing")));
        statusLabel.getStyleClass().removeAll("status-done", "status-warn");
        statusLabel.getStyleClass().add("ready".equals(info.status()) ? "status-done" : "status-warn");
        syncingWrite = true;
        try {
            writeBox.setSelected(info.writeAllowed());
        } finally {
            syncingWrite = false;
        }
        try {
            allowlist.getItems().setAll(vm.allowlist(id));
        } catch (RuntimeException e) {
            allowlist.getItems().clear();
        }
        vm.secretStatus(id, s -> {
            if (hostSpec != null) {
                if (s.baseUrl() != null && !s.baseUrl().isBlank()) {
                    try {
                        URI u = URI.create(s.baseUrl());
                        if (u.getHost() != null) hostField.setText(u.getHost());
                        if (u.getPort() > 0) portField.setText(String.valueOf(u.getPort()));
                        if (hostSpec.hasDatabase() && u.getPath() != null) {
                            String db = u.getPath().replaceAll("^/+|/+$", "");
                            if (!db.isEmpty()) databaseField.setText(db);
                        }
                    } catch (IllegalArgumentException ignored) {
                        // keep defaults
                    }
                }
                if (hostSpec.hasUsername() && s.username() != null) {
                    userField.setText(s.username());
                }
            } else if (s.baseUrl() != null) {
                urlField.setText(s.baseUrl());
            }
        });
    }
}
