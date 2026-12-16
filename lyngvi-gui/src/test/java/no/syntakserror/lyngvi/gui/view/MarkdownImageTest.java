package no.syntakserror.lyngvi.gui.view;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MarkdownImageTest {

    @Test
    void markdownParserParsesImagesLinkedImagesAndHtmlImgTags() {
        List<MarkdownParser.Run> basic = MarkdownParser.inline("See ![Arch](docs/arch.svg) now.");
        assertThat(basic).containsExactly(
                new MarkdownParser.Run("See ", false, false, false, null, null),
                new MarkdownParser.Run("Arch", false, false, false, null, "docs/arch.svg"),
                new MarkdownParser.Run(" now.", false, false, false, null, null));

        List<MarkdownParser.Run> withTitle = MarkdownParser.inline("![Logo](img/logo.png \"Company Logo\")");
        assertThat(withTitle).singleElement()
                .isEqualTo(new MarkdownParser.Run("Logo", false, false, false, null, "img/logo.png"));

        List<MarkdownParser.Run> emptyAlt = MarkdownParser.inline("![](shot.png)");
        assertThat(emptyAlt).singleElement()
                .isEqualTo(new MarkdownParser.Run("", false, false, false, null, "shot.png"));

        List<MarkdownParser.Run> angleBrackets = MarkdownParser.inline("![Spaced](<my folder/a b.svg>)");
        assertThat(angleBrackets).singleElement()
                .isEqualTo(new MarkdownParser.Run("Spaced", false, false, false, null, "my folder/a b.svg"));

        List<MarkdownParser.Run> linked = MarkdownParser.inline("[![Build](badge.svg)](https://example.com/ci)");
        assertThat(linked).singleElement()
                .isEqualTo(new MarkdownParser.Run("Build", false, false, false, "https://example.com/ci", "badge.svg"));

        List<MarkdownParser.Run> html = MarkdownParser.inline("<img src=\"docs/flow.svg\" alt=\"Flow\" width=\"400\"/>");
        assertThat(html).singleElement()
                .isEqualTo(new MarkdownParser.Run("Flow", false, false, false, null, "docs/flow.svg"));

        List<MarkdownParser.Run> code = MarkdownParser.inline("`![not](an-image.png)`");
        assertThat(code).singleElement()
                .isEqualTo(new MarkdownParser.Run("![not](an-image.png)", false, false, true, null, null));

        List<MarkdownParser.Run> normalLink = MarkdownParser.inline("[Docs](https://example.com)");
        assertThat(normalLink).singleElement()
                .isEqualTo(new MarkdownParser.Run("Docs", false, false, false, "https://example.com", null));

        assertThat(MarkdownParser.plainText("See ![Diagram](a.svg) here")).isEqualTo("See Diagram here");
    }

    @Test
    void filesControllerResolvesLocalMarkdownImagePathsInsideRoots() {
        List<String> roots = List.of("repo", "output");

        assertThat(FilesController.resolveImagePath("repo/docs/guide.md", "arch.svg", roots))
                .isEqualTo("repo/docs/arch.svg");
        assertThat(FilesController.resolveImagePath("repo/docs/guide.md", "./img/shot.png", roots))
                .isEqualTo("repo/docs/img/shot.png");
        assertThat(FilesController.resolveImagePath("repo/docs/guide.md", "../assets/logo.svg", roots))
                .isEqualTo("repo/assets/logo.svg");
        assertThat(FilesController.resolveImagePath("repo/README.md", "img/c++%20arch.svg?raw=1#top", roots))
                .isEqualTo("repo/img/c++ arch.svg");
        assertThat(FilesController.resolveImagePath("repo/docs/guide.md", "/assets/banner.png", roots))
                .isEqualTo("repo/assets/banner.png");
        assertThat(FilesController.resolveImagePath("repo/README.md", "/work/output/chart.svg", roots))
                .isEqualTo("output/chart.svg");

        // external URLs and path traversals outside the session's roots are rejected
        assertThat(FilesController.resolveImagePath("repo/README.md", "https://example.com/a.png", roots)).isNull();
        assertThat(FilesController.resolveImagePath("repo/README.md", "http://example.com/a.svg", roots)).isNull();
        assertThat(FilesController.resolveImagePath("repo/README.md", "data:image/png;base64,AAA", roots)).isNull();
        assertThat(FilesController.resolveImagePath("repo/README.md", "file:///etc/passwd", roots)).isNull();
        assertThat(FilesController.resolveImagePath("repo/docs/guide.md", "../../../etc/passwd", roots)).isNull();
        assertThat(FilesController.resolveImagePath("repo/docs/guide.md", "../../other/secret.png", roots)).isNull();
        assertThat(FilesController.resolveImagePath("repo/README.md", "", roots)).isNull();
    }

    @Test
    void filesControllerDistinguishesSvgFromRasterImages() {
        assertThat(FilesController.isSvg("repo/logo.svg")).isTrue();
        assertThat(FilesController.isSvg("repo/LOGO.SVG")).isTrue();
        assertThat(FilesController.isSvg("repo/shot.png")).isFalse();
        assertThat(FilesController.isImage("repo/shot.png")).isTrue();
        assertThat(FilesController.isImage("repo/logo.svg")).isFalse();
    }
}
