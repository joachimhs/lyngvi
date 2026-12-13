package no.syntakserror.lyngvi.gui.view;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.Test;

class ImageZoomTest {

    @Test
    void clampBoundsZoomAndHandlesNonFiniteValues() {
        assertThat(ImageZoom.clamp(0.01)).isEqualTo(ImageZoom.MIN_ZOOM);
        assertThat(ImageZoom.clamp(99.0)).isEqualTo(ImageZoom.MAX_ZOOM);
        assertThat(ImageZoom.clamp(1.5)).isEqualTo(1.5);
        assertThat(ImageZoom.clamp(Double.NaN)).isEqualTo(1.0);
        assertThat(ImageZoom.clamp(Double.POSITIVE_INFINITY)).isEqualTo(1.0);
    }

    @Test
    void steppingInAndOutMovesAcrossStopsAndReturnsToOneHundredPercent() {
        double up = ImageZoom.nextZoomIn(1.0);
        assertThat(up).isGreaterThan(1.0);
        assertThat(ImageZoom.nextZoomOut(up)).isEqualTo(1.0);

        double down = ImageZoom.nextZoomOut(1.0);
        assertThat(down).isLessThan(1.0);
        assertThat(ImageZoom.nextZoomIn(down)).isEqualTo(1.0);

        // From an arbitrary fitted scale between stops, stepping moves to the nearest stop in that direction
        assertThat(ImageZoom.nextZoomIn(0.62)).isEqualTo(0.67);
        assertThat(ImageZoom.nextZoomOut(0.62)).isEqualTo(0.5);

        assertThat(ImageZoom.nextZoomIn(ImageZoom.MAX_ZOOM)).isEqualTo(ImageZoom.MAX_ZOOM);
        assertThat(ImageZoom.nextZoomOut(ImageZoom.MIN_ZOOM)).isEqualTo(ImageZoom.MIN_ZOOM);
    }

    @Test
    void fitScaleShrinksLargeImagesAndNeverUpscalesSmallOnes() {
        double pad = 2 * ImageZoom.PADDING;
        // 1000x500 image in a 500x500 usable area -> limited by width (0.5)
        assertThat(ImageZoom.fitScale(1000, 500, 500 + pad, 500 + pad)).isCloseTo(0.5, within(1e-6));
        // 500x2000 image in a 500x500 usable area -> limited by height (0.25)
        assertThat(ImageZoom.fitScale(500, 2000, 500 + pad, 500 + pad)).isCloseTo(0.25, within(1e-6));
        // Small 100x80 image in a large viewport -> capped at 100%
        assertThat(ImageZoom.fitScale(100, 80, 800, 600)).isEqualTo(1.0);
        // Invalid dimensions fall back to 100%
        assertThat(ImageZoom.fitScale(0, 100, 800, 600)).isEqualTo(1.0);
        assertThat(ImageZoom.fitScale(100, 100, 10, 10)).isEqualTo(1.0);
    }

    @Test
    void scrollZoomFactorScalesSmoothlyAndSymmetrically() {
        assertThat(ImageZoom.scrollZoomFactor(0)).isEqualTo(1.0);
        assertThat(ImageZoom.scrollZoomFactor(Double.NaN)).isEqualTo(1.0);
        double up = ImageZoom.scrollZoomFactor(40);
        double down = ImageZoom.scrollZoomFactor(-40);
        assertThat(up).isGreaterThan(1.0);
        assertThat(down).isLessThan(1.0);
        assertThat(up * down).isCloseTo(1.0, within(1e-9));
    }

    @Test
    void formatPercentRoundsToWholePercent() {
        assertThat(ImageZoom.formatPercent(1.0)).isEqualTo("100%");
        assertThat(ImageZoom.formatPercent(0.333)).isEqualTo("33%");
        assertThat(ImageZoom.formatPercent(2.5)).isEqualTo("250%");
    }

    @Test
    void scrollValueAfterZoomKeepsFocalPointUnderAnchor() {
        // Zooming in at the centre keeps the scroll bar centred
        assertThat(ImageZoom.scrollValueAfterZoom(0.5, 400, 800, 500, 0.5)).isCloseTo(0.5, within(1e-6));
        // Zooming out so content fits inside viewport resets to centred
        assertThat(ImageZoom.scrollValueAfterZoom(0.8, 1000, 400, 500, 0.2)).isEqualTo(0.5);
        // Zooming at the left/right edges stays pinned to those edges
        assertThat(ImageZoom.scrollValueAfterZoom(0.0, 800, 1600, 400, 0.0)).isCloseTo(0.0, within(1e-6));
        assertThat(ImageZoom.scrollValueAfterZoom(1.0, 800, 1600, 400, 1.0)).isCloseTo(1.0, within(1e-6));

        // Arbitrary focal point: old offset = 0.25 * (1000 - 400) = 150; anchor at 0.25 * 400 = 100 -> oldCx = 250 (u = 0.25)
        // At newContent = 2000: newCx = 500, newOffset = 500 - 100 = 400, newValue = 400 / (2000 - 400) = 0.25
        assertThat(ImageZoom.scrollValueAfterZoom(0.25, 1000, 2000, 400, 0.25)).isCloseTo(0.25, within(1e-6));
    }
}
