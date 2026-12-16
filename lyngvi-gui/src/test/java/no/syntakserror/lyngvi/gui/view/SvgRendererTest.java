package no.syntakserror.lyngvi.gui.view;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class SvgRendererTest {

    @Test
    void detectsSvgPathsIgnoringCaseQueryAndFragment() {
        assertThat(SvgRenderer.isSvg("repo/diagram.svg")).isTrue();
        assertThat(SvgRenderer.isSvg("repo/LOGO.SVG")).isTrue();
        assertThat(SvgRenderer.isSvg("docs/arch.svg?raw=true#layer1")).isTrue();
        assertThat(SvgRenderer.isSvg("repo/photo.png")).isFalse();
        assertThat(SvgRenderer.isSvg("repo/README.md")).isFalse();
        assertThat(SvgRenderer.isSvg("")).isFalse();
        assertThat(SvgRenderer.isSvg(null)).isFalse();
    }

    @Test
    void rendersExplicitlySizedSvgToPixels() {
        String svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="80" height="40">
                  <rect x="0" y="0" width="80" height="40" fill="#ff0000"/>
                </svg>
                """;
        BufferedImage img = SvgRenderer.renderToBufferedImage(svg.getBytes(StandardCharsets.UTF_8));
        assertThat(img).isNotNull();
        assertThat(img.getWidth()).isEqualTo(80);
        assertThat(img.getHeight()).isEqualTo(40);
        assertThat(img.getRGB(40, 20)).isEqualTo(0xFFFF0000);
    }

    @Test
    void rendersViewBoxOnlySvg() {
        String svg = """
                <svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 120 60">
                  <rect width="120" height="60" fill="#0000ff"/>
                </svg>
                """;
        BufferedImage img = SvgRenderer.renderToBufferedImage(svg.getBytes(StandardCharsets.UTF_8));
        assertThat(img).isNotNull();
        assertThat(img.getWidth()).isEqualTo(120);
        assertThat(img.getHeight()).isEqualTo(60);
        assertThat(img.getRGB(60, 30)).isEqualTo(0xFF0000FF);
    }

    @Test
    void clampsOversizedSvgsPreservingAspectRatio() {
        String svg = """
                <svg xmlns="http://www.w3.org/2000/svg" width="10000" height="5000">
                  <rect width="10000" height="5000" fill="#00ff00"/>
                </svg>
                """;
        BufferedImage img = SvgRenderer.renderToBufferedImage(svg.getBytes(StandardCharsets.UTF_8));
        assertThat(img).isNotNull();
        assertThat(img.getWidth()).isEqualTo(SvgRenderer.MAX_DIMENSION);
        assertThat(img.getHeight()).isEqualTo(SvgRenderer.MAX_DIMENSION / 2);
    }

    @Test
    void returnsNullForInvalidOrEmptySvgInput() {
        assertThat(SvgRenderer.renderToBufferedImage(null)).isNull();
        assertThat(SvgRenderer.renderToBufferedImage(new byte[0])).isNull();
        assertThat(SvgRenderer.renderToBufferedImage("not xml at all".getBytes(StandardCharsets.UTF_8))).isNull();
        assertThat(SvgRenderer.renderToBufferedImage("<svg><broken".getBytes(StandardCharsets.UTF_8))).isNull();
    }
}
