package no.syntakserror.lyngvi.gui.view;

import java.text.MessageFormat;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import no.syntakserror.lyngvi.core.api.ConfigService;
import no.syntakserror.lyngvi.core.api.SandboxException;

/**
 * Modal dialog for creating, editing or inspecting a toolchain Containerfile segment under
 * {@code image/fragments/}, plus its optional {@code .md} agent note.
 */
public final class CustomToolchainDialog extends Dialog<CustomToolchainDialog.Result> {

    public record Result(String name, String description, String content, String note) {}

    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    private static final Pattern HEADER_LINE = Pattern.compile("#\\s*---\\s*toolchain:\\s*\\S+\\s*(?:\\(.*\\))?\\s*---\\s*");

    private static final String DEFAULT_TEMPLATE = """
            USER root
            RUN apt-get update \\
             && apt-get install -y --no-install-recommends \\
                  # add apt packages here
             && rm -rf /var/lib/apt/lists/*
            USER agent
            """;

    private CustomToolchainDialog(Window owner, ResourceBundle b, ConfigService.ToolchainFragment existing,
            boolean readOnly, Predicate<String> isBundled) {
        initOwner(owner);
        setResizable(true);
        boolean isNew = existing == null;
        if (readOnly) {
            setTitle(b.getString("gui.toolchain.custom.dialog.title.view"));
            setHeaderText(MessageFormat.format(b.getString("gui.toolchain.custom.dialog.header.view"), existing.name()));
        } else if (isNew) {
            setTitle(b.getString("gui.toolchain.custom.dialog.title.new"));
            setHeaderText(b.getString("gui.toolchain.custom.dialog.header.new"));
        } else {
            setTitle(b.getString("gui.toolchain.custom.dialog.title.edit"));
            setHeaderText(MessageFormat.format(b.getString("gui.toolchain.custom.dialog.header.edit"), existing.name()));
        }

        ButtonType save = new ButtonType(b.getString("gui.button.save"), ButtonType.OK.getButtonData());
        if (readOnly) {
            getDialogPane().getButtonTypes().add(ButtonType.CLOSE);
        } else {
            getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);
        }

        TextField nameField = new TextField(isNew ? "" : existing.name());
        nameField.setPromptText(b.getString("gui.toolchain.custom.field.name.prompt"));
        nameField.setEditable(isNew && !readOnly);
        nameField.setDisable(!isNew || readOnly);

        TextField descField = new TextField(isNew ? "" : existing.description());
        descField.setPromptText(b.getString("gui.toolchain.custom.field.description.prompt"));
        descField.setEditable(!readOnly);

        GridPane meta = new GridPane();
        meta.setHgap(10);
        meta.setVgap(8);
        meta.add(new Label(b.getString("gui.toolchain.custom.field.name")), 0, 0);
        meta.add(nameField, 1, 0);
        meta.add(new Label(b.getString("gui.toolchain.custom.field.description")), 0, 1);
        meta.add(descField, 1, 1);
        GridPane.setHgrow(nameField, Priority.ALWAYS);
        GridPane.setHgrow(descField, Priority.ALWAYS);

        Label contentLabel = new Label(b.getString("gui.toolchain.custom.field.content"));
        contentLabel.getStyleClass().add("field-label");
        Label contentHelp = new Label(b.getString("gui.toolchain.custom.field.content.help"));
        contentHelp.getStyleClass().add("section-help");
        contentHelp.setWrapText(true);
        contentHelp.setMaxWidth(620);

        String initialBody = isNew ? DEFAULT_TEMPLATE : (readOnly ? existing.content() : stripHeader(existing.content()));
        TextArea contentArea = new TextArea(initialBody);
        contentArea.getStyleClass().add("mono");
        contentArea.setEditable(!readOnly);
        contentArea.setPrefRowCount(12);
        contentArea.setPrefWidth(620);
        VBox.setVgrow(contentArea, Priority.ALWAYS);

        Label noteLabel = new Label(b.getString("gui.toolchain.custom.field.note"));
        noteLabel.getStyleClass().add("field-label");
        TextArea noteArea = new TextArea(isNew ? "" : existing.note());
        noteArea.setPromptText(b.getString("gui.toolchain.custom.field.note.prompt"));
        noteArea.setEditable(!readOnly);
        noteArea.setWrapText(true);
        noteArea.setPrefRowCount(4);

        Label error = new Label();
        error.getStyleClass().add("status-warn");
        error.setWrapText(true);
        error.setVisible(false);
        error.setManaged(false);

        VBox content = new VBox(8, meta, contentLabel, contentHelp, contentArea, noteLabel, noteArea, error);
        content.setPadding(new Insets(10));
        content.setPrefWidth(650);
        getDialogPane().setContent(content);

        if (!readOnly) {
            getDialogPane().lookupButton(save).addEventFilter(ActionEvent.ACTION, e -> {
                String name = nameField.getText() == null ? "" : nameField.getText().strip();
                if (!NAME_PATTERN.matcher(name).matches()) {
                    showError(error, b.getString("gui.toolchain.custom.error.name"));
                    e.consume();
                    return;
                }
                if (isNew && isBundled.test(name)) {
                    showError(error, MessageFormat.format(b.getString("gui.toolchain.custom.error.bundled"), name));
                    e.consume();
                    return;
                }
                try {
                    ConfigService.validateCustomToolchainContent(contentArea.getText());
                } catch (SandboxException ex) {
                    Object directive = ex.data().get("directive");
                    String msg = directive != null
                            ? MessageFormat.format(b.getString("gui.toolchain.custom.error.forbidden"), directive)
                            : b.getString("gui.toolchain.custom.error.content");
                    showError(error, msg);
                    e.consume();
                }
            });
        }

        setResultConverter(bt -> {
            if (readOnly || bt != save) return null;
            return new Result(
                    nameField.getText().strip(),
                    descField.getText() == null ? "" : descField.getText().strip(),
                    contentArea.getText(),
                    noteArea.getText() == null ? "" : noteArea.getText().strip());
        });

        setOnShown(e -> {
            if (!readOnly) {
                if (isNew) nameField.requestFocus();
                else contentArea.requestFocus();
            }
        });
    }

    public static Optional<Result> create(Window owner, ResourceBundle b, Predicate<String> isBundled) {
        return new CustomToolchainDialog(owner, b, null, false, isBundled).showAndWait();
    }

    public static Optional<Result> edit(Window owner, ResourceBundle b, ConfigService.ToolchainFragment existing) {
        return new CustomToolchainDialog(owner, b, existing, false, n -> false).showAndWait();
    }

    public static void view(Window owner, ResourceBundle b, ConfigService.ToolchainFragment bundled) {
        new CustomToolchainDialog(owner, b, bundled, true, n -> true).showAndWait();
    }

    private static void showError(Label error, String text) {
        error.setText(text);
        error.setVisible(true);
        error.setManaged(true);
    }

    private static String stripHeader(String raw) {
        if (raw == null) return "";
        String normalized = raw.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", 2);
        if (lines.length > 0 && HEADER_LINE.matcher(lines[0]).matches()) {
            return lines.length > 1 ? lines[1].stripLeading() : "";
        }
        return normalized;
    }
}
