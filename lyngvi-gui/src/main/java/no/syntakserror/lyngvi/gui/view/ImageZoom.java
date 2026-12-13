package no.syntakserror.lyngvi.gui.view;

/**
 * Pure zoom and scroll-preservation arithmetic for {@link ImageZoomPane}, kept free of JavaFX {@code Node}
 * inheritance so it can be unit-tested without a toolkit.
 */
final class ImageZoom {

    static final double MIN_ZOOM = 0.1;
    static final double MAX_ZOOM = 16.0;
    static final double PADDING = 16.0;

    /** Discrete zoom stops for toolbar buttons and keyboard shortcuts, so stepping in and out lands on 100%. */
    private static final double[] STOPS = {
            0.1, 0.15, 0.25, 0.33, 0.5, 0.67, 0.75, 1.0,
            1.25, 1.5, 2.0, 3.0, 4.0, 6.0, 8.0, 12.0, 16.0
    };

    private ImageZoom() {}

    static double clamp(double zoom) {
        if (!Double.isFinite(zoom)) return 1.0;
        return Math.max(MIN_ZOOM, Math.min(MAX_ZOOM, zoom));
    }

    static double nextZoomIn(double current) {
        double c = clamp(current);
        for (double stop : STOPS) {
            if (stop > c * 1.001) return stop;
        }
        return MAX_ZOOM;
    }

    static double nextZoomOut(double current) {
        double c = clamp(current);
        for (int i = STOPS.length - 1; i >= 0; i--) {
            if (STOPS[i] < c * 0.999) return STOPS[i];
        }
        return MIN_ZOOM;
    }

    /** Scale that fits an image into the viewport (minus padding), capped at 100% so small images are not upscaled. */
    static double fitScale(double imageWidth, double imageHeight, double viewportWidth, double viewportHeight) {
        double availW = viewportWidth - 2 * PADDING;
        double availH = viewportHeight - 2 * PADDING;
        if (imageWidth <= 0 || imageHeight <= 0 || availW <= 0 || availH <= 0) return 1.0;
        double fit = Math.min(availW / imageWidth, availH / imageHeight);
        return clamp(Math.min(1.0, fit));
    }

    /** Smooth multiplicative zoom factor for a scroll event delta. */
    static double scrollZoomFactor(double deltaY) {
        if (!Double.isFinite(deltaY) || deltaY == 0) return 1.0;
        double clamped = Math.max(-240.0, Math.min(240.0, deltaY));
        return Math.exp(clamped * 0.0025);
    }

    /** Formats a zoom scale as a whole percentage, e.g. {@code 1.25} -> {@code "125%"}. */
    static String formatPercent(double zoom) {
        return Math.round(clamp(zoom) * 100.0) + "%";
    }

    /**
     * ScrollPane hvalue/vvalue that keeps the content point under {@code anchorRatio} (0..1 across the viewport)
     * in place as the content grows or shrinks from {@code oldContent} to {@code newContent}.
     */
    static double scrollValueAfterZoom(double currentValue, double oldContent, double newContent,
                                       double viewport, double anchorRatio) {
        if (viewport <= 0 || oldContent <= 0 || newContent <= viewport) return 0.5;
        double anchor = clampUnit(anchorRatio);
        double vx = anchor * viewport;
        double oldCx = oldContent > viewport
                ? clampUnit(currentValue) * (oldContent - viewport) + vx
                : vx - (viewport - oldContent) / 2.0;
        double u = oldCx / oldContent;
        double newOffset = u * newContent - vx;
        return clampUnit(newOffset / (newContent - viewport));
    }

    static double clampUnit(double v) {
        if (!Double.isFinite(v)) return 0.5;
        return Math.max(0.0, Math.min(1.0, v));
    }
}
