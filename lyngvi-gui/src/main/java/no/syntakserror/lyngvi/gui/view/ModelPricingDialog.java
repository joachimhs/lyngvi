package no.syntakserror.lyngvi.gui.view;

import java.util.Locale;
import java.util.Optional;
import java.util.ResourceBundle;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import no.syntakserror.lyngvi.core.config.ModelPricing;

/**
 * Compact modal dialog for setting or updating manual token prices (USD per 1M tokens) directly from the Usage
 * view — for any model or already-run session without leaving the report.
 */
public final class ModelPricingDialog extends Dialog<ModelPricingDialog.Result> {

    public record Result(String model, ModelPricing.Rate rate) {}

    public ModelPricingDialog(Window owner, ResourceBundle b, String initialModel, ModelPricing.Rate existing) {
        initOwner(owner);
        setTitle(b.getString("gui.pricing.dialog.title"));
        setHeaderText(b.getString("gui.pricing.dialog.header"));

        ButtonType save = new ButtonType(b.getString("gui.button.save"), ButtonType.OK.getButtonData());
        getDialogPane().getButtonTypes().addAll(save, ButtonType.CANCEL);

        TextField modelField = new TextField(initialModel == null ? "" : initialModel);
        modelField.setPromptText(b.getString("gui.pricing.model.prompt"));
        modelField.setPrefWidth(320);

        TextField inputField = new TextField(existing == null ? "" : format(existing.inputPerMillion()));
        inputField.setPromptText("0.00");
        TextField outputField = new TextField(existing == null ? "" : format(existing.outputPerMillion()));
        outputField.setPromptText("0.00");
        TextField cacheReadField = new TextField(existing == null ? "" : format(existing.cacheReadPerMillion()));
        cacheReadField.setPromptText("0.00");
        TextField cacheWriteField = new TextField(existing == null ? "" : format(existing.cacheWritePerMillion()));
        cacheWriteField.setPromptText("0.00");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.add(new Label(b.getString("gui.pricing.col.model")), 0, 0);
        grid.add(modelField, 1, 0, 3, 1);
        grid.add(new Label(b.getString("gui.pricing.col.input")), 0, 1);
        grid.add(inputField, 1, 1);
        grid.add(new Label(b.getString("gui.pricing.col.output")), 2, 1);
        grid.add(outputField, 3, 1);
        grid.add(new Label(b.getString("gui.pricing.col.cacheread")), 0, 2);
        grid.add(cacheReadField, 1, 2);
        grid.add(new Label(b.getString("gui.pricing.col.cachewrite")), 2, 2);
        grid.add(cacheWriteField, 3, 2);

        Label error = new Label();
        error.getStyleClass().add("status-warn");
        error.setWrapText(true);
        error.setVisible(false);
        error.setManaged(false);

        VBox content = new VBox(10, grid, error);
        content.setPadding(new Insets(10));
        getDialogPane().setContent(content);

        getDialogPane().lookupButton(save).addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
            if (modelField.getText() == null || modelField.getText().isBlank()) {
                error.setText(b.getString("gui.pricing.model.required"));
                error.setVisible(true);
                error.setManaged(true);
                e.consume();
                return;
            }
            try {
                new ModelPricing.Rate(
                        ModelPricing.parseRate(inputField.getText()),
                        ModelPricing.parseRate(outputField.getText()),
                        ModelPricing.parseRate(cacheReadField.getText()),
                        ModelPricing.parseRate(cacheWriteField.getText()));
            } catch (IllegalArgumentException ex) {
                error.setText(b.getString("gui.pricing.invalid"));
                error.setVisible(true);
                error.setManaged(true);
                e.consume();
            }
        });

        setResultConverter(bt -> {
            if (bt != save) return null;
            return new Result(modelField.getText().strip(), new ModelPricing.Rate(
                    ModelPricing.parseRate(inputField.getText()),
                    ModelPricing.parseRate(outputField.getText()),
                    ModelPricing.parseRate(cacheReadField.getText()),
                    ModelPricing.parseRate(cacheWriteField.getText())));
        });

        setOnShown(e -> {
            if (modelField.getText().isBlank()) modelField.requestFocus();
            else inputField.requestFocus();
        });
    }

    public static Optional<Result> ask(Window owner, ResourceBundle b, String model, ModelPricing.Rate existing) {
        return new ModelPricingDialog(owner, b, model, existing).showAndWait();
    }

    private static String format(double v) {
        return String.format(Locale.ROOT, "%.4f", v).replaceAll("0+$", "").replaceAll("\\.$", ".00");
    }
}
