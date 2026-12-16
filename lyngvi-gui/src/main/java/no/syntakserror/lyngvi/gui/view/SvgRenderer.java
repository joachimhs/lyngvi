package no.syntakserror.lyngvi.gui.view;

import com.github.weisj.jsvg.SVGDocument;
import com.github.weisj.jsvg.parser.LoaderContext;
import com.github.weisj.jsvg.parser.SVGLoader;
import com.github.weisj.jsvg.parser.resources.ResourcePolicy;
import com.github.weisj.jsvg.view.FloatSize;
import com.github.weisj.jsvg.view.ViewBox;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.util.Locale;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

/**
 * Renders SVG documents to JavaFX {@link Image}s via JSVG. External resource fetching is denied so an SVG from a
 * session's working copy cannot read host files or reach the network.
 */
final class SvgRenderer {

    /** Upper bound on either axis of the rasterised image so a pathological SVG cannot exhaust memory. */
    static final int MAX_DIMENSION = 4096;

    private static final LoaderContext CONTEXT = LoaderContext.builder()
            .externalResourcePolicy(ResourcePolicy.DENY_EXTERNAL)
            .build();

    private SvgRenderer() {}

    /** True when the path names an SVG file (ignoring any trailing query or fragment). */
    static boolean isSvg(String path) {
        if (path == null || path.isBlank()) return false;
        String clean = stripQueryAndFragment(path).toLowerCase(Locale.ROOT);
        return clean.endsWith(".svg");
    }

    static String stripQueryAndFragment(String path) {
        int q = path.indexOf('?');
        int h = path.indexOf('#');
        int cut = q < 0 ? h : h < 0 ? q : Math.min(q, h);
        return cut < 0 ? path : path.substring(0, cut);
    }

    /** Renders SVG bytes into a JavaFX image, or {@code null} if the bytes are not a valid SVG. */
    static Image render(byte[] bytes) {
        BufferedImage bi = renderToBufferedImage(bytes);
        if (bi == null) return null;
        return toFxImage(bi);
    }

    /** Renders SVG bytes into an ARGB-premultiplied {@link BufferedImage}, or {@code null} on invalid input. */
    static BufferedImage renderToBufferedImage(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            SVGLoader loader = new SVGLoader();
            SVGDocument doc = loader.load(new ByteArrayInputStream(bytes), null, CONTEXT);
            if (doc == null) return null;
            double width = 0;
            double height = 0;
            FloatSize size = doc.size();
            if (size != null && Double.isFinite(size.width) && Double.isFinite(size.height)
                    && size.width > 0 && size.height > 0) {
                width = size.width;
                height = size.height;
            } else {
                ViewBox vb = doc.viewBox();
                if (vb != null && Double.isFinite(vb.width) && Double.isFinite(vb.height)
                        && vb.width > 0 && vb.height > 0) {
                    width = vb.width;
                    height = vb.height;
                }
            }
            if (width <= 0 || height <= 0) return null;
            double longest = Math.max(width, height);
            double scale = longest > MAX_DIMENSION ? MAX_DIMENSION / longest : 1.0;
            int w = Math.max(1, (int) Math.round(width * scale));
            int h = Math.max(1, (int) Math.round(height * scale));
            BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE);
            Graphics2D g = bi.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                doc.render(null, g, new ViewBox(0, 0, w, h));
            } finally {
                g.dispose();
            }
            return bi;
        } catch (Exception e) {
            return null;
        }
    }

    private static Image toFxImage(BufferedImage bi) {
        int w = bi.getWidth();
        int h = bi.getHeight();
        int[] pixels = ((DataBufferInt) bi.getRaster().getDataBuffer()).getData();
        WritableImage fx = new WritableImage(w, h);
        fx.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getIntArgbPreInstance(), pixels, 0, w);
        return fx;
    }
}
