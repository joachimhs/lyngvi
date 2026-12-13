package no.syntakserror.lyngvi.gui.view;

import java.util.function.DoubleConsumer;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.input.ScrollEvent;
import javafx.scene.input.ZoomEvent;
import javafx.scene.layout.StackPane;

/**
 * A scrollable, pannable image viewer for the Files pane. An image opens fitted to the viewport without upscaling
 * past 100%, and stays fitted as the pane resizes until the user zooms in or out via the toolbar, keyboard
 * shortcuts, Ctrl/⌘+scroll, trackpad pinch, or double-click.
 */
final class ImageZoomPane extends ScrollPane {

    private final ImageView view = new ImageView();
    private final StackPane canvas = new StackPane(view);
    private Image image;
    private double scale = 1.0;
    private boolean fitToView = true;
    private DoubleConsumer onZoomChanged;

    ImageZoomPane() {
        getStyleClass().add("image-viewer");
        view.setPreserveRatio(true);
        view.setSmooth(true);
        canvas.setAlignment(Pos.CENTER);
        canvas.setPadding(new Insets(ImageZoom.PADDING));
        canvas.getStyleClass().add("image-viewer-canvas");
        setContent(canvas);
        setPannable(true);
        setFocusTraversable(true);

        viewportBoundsProperty().addListener((o, a, bounds) -> onViewportResized(bounds));

        addEventFilter(ScrollEvent.SCROLL, e -> {
            if (image == null || (!e.isShortcutDown() && !e.isControlDown()) || e.getDeltaY() == 0) return;
            e.consume();
            double factor = ImageZoom.scrollZoomFactor(e.getDeltaY());
            Bounds vp = getViewportBounds();
            double ax = vp.getWidth() > 0 ? ImageZoom.clampUnit(e.getX() / vp.getWidth()) : 0.5;
            double ay = vp.getHeight() > 0 ? ImageZoom.clampUnit(e.getY() / vp.getHeight()) : 0.5;
            zoomTo(scale * factor, ax, ay);
        });

        addEventFilter(ZoomEvent.ZOOM, e -> {
            if (image == null || !Double.isFinite(e.getZoomFactor()) || e.getZoomFactor() <= 0 || e.getZoomFactor() == 1.0) return;
            e.consume();
            Bounds vp = getViewportBounds();
            double ax = vp.getWidth() > 0 ? ImageZoom.clampUnit(e.getX() / vp.getWidth()) : 0.5;
            double ay = vp.getHeight() > 0 ? ImageZoom.clampUnit(e.getY() / vp.getHeight()) : 0.5;
            zoomTo(scale * e.getZoomFactor(), ax, ay);
        });

        addEventHandler(MouseEvent.MOUSE_CLICKED, e -> {
            requestFocus();
            if (image == null || e.getButton() != MouseButton.PRIMARY || e.getClickCount() != 2) return;
            if (fitToView && scale < 0.99) {
                Bounds vp = getViewportBounds();
                double ax = vp.getWidth() > 0 ? ImageZoom.clampUnit(e.getX() / vp.getWidth()) : 0.5;
                double ay = vp.getHeight() > 0 ? ImageZoom.clampUnit(e.getY() / vp.getHeight()) : 0.5;
                zoomTo(1.0, ax, ay);
            } else {
                zoomFit();
            }
        });
    }

    void setOnZoomChanged(DoubleConsumer listener) {
        this.onZoomChanged = listener;
    }

    void setImage(Image img) {
        if (img == null || img.isError() || img.getWidth() <= 0 || img.getHeight() <= 0) {
            this.image = null;
            view.setImage(null);
            scale = 1.0;
            fitToView = true;
            notifyZoom();
            return;
        }
        this.image = img;
        view.setImage(img);
        fitToView = true;
        applyFit();
    }

    double zoom() {
        return scale;
    }

    boolean canZoomIn() {
        return image != null && scale < ImageZoom.MAX_ZOOM - 1e-6;
    }

    boolean canZoomOut() {
        return image != null && scale > ImageZoom.MIN_ZOOM + 1e-6;
    }

    void zoomIn() {
        if (image == null) return;
        zoomTo(ImageZoom.nextZoomIn(scale), 0.5, 0.5);
    }

    void zoomOut() {
        if (image == null) return;
        zoomTo(ImageZoom.nextZoomOut(scale), 0.5, 0.5);
    }

    void zoomActual() {
        if (image == null) return;
        zoomTo(1.0, 0.5, 0.5);
    }

    void zoomFit() {
        if (image == null) return;
        fitToView = true;
        applyFit();
    }

    private void onViewportResized(Bounds bounds) {
        if (bounds == null) return;
        canvas.setMinSize(bounds.getWidth(), bounds.getHeight());
        if (fitToView && image != null) applyFit();
    }

    private void applyFit() {
        Bounds vp = getViewportBounds();
        double target = (vp != null && vp.getWidth() > 0 && vp.getHeight() > 0)
                ? ImageZoom.fitScale(image.getWidth(), image.getHeight(), vp.getWidth(), vp.getHeight())
                : 1.0;
        scale = target;
        view.setFitWidth(image.getWidth() * scale);
        view.setFitHeight(image.getHeight() * scale);
        setHvalue(0.5);
        setVvalue(0.5);
        notifyZoom();
    }

    private void zoomTo(double requested, double anchorX, double anchorY) {
        fitToView = false;
        double target = ImageZoom.clamp(requested);
        if (Math.abs(target - scale) < 1e-6) {
            notifyZoom();
            return;
        }
        Bounds vp = getViewportBounds();
        double vw = vp != null ? vp.getWidth() : 0;
        double vh = vp != null ? vp.getHeight() : 0;
        double oldW = image.getWidth() * scale + 2 * ImageZoom.PADDING;
        double oldH = image.getHeight() * scale + 2 * ImageZoom.PADDING;
        double newW = image.getWidth() * target + 2 * ImageZoom.PADDING;
        double newH = image.getHeight() * target + 2 * ImageZoom.PADDING;
        double nextH = ImageZoom.scrollValueAfterZoom(getHvalue(), oldW, newW, vw, anchorX);
        double nextV = ImageZoom.scrollValueAfterZoom(getVvalue(), oldH, newH, vh, anchorY);
        scale = target;
        view.setFitWidth(image.getWidth() * scale);
        view.setFitHeight(image.getHeight() * scale);
        layout();
        setHvalue(nextH);
        setVvalue(nextV);
        notifyZoom();
    }

    private void notifyZoom() {
        if (onZoomChanged != null) onZoomChanged.accept(scale);
    }
}
