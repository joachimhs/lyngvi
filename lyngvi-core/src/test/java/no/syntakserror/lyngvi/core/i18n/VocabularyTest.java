package no.syntakserror.lyngvi.core.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Lyngvi has two sides — the agent's working copy <em>in the sandbox</em>, and the user's own clone <em>on
 * your machine</em> — and a delivery is the one thing that crosses between them. A user who cannot tell the
 * two apart cannot use the product safely, so the words are part of the design and not a matter of taste.
 *
 * <p>This is what keeps them that way through the next text change. It is cheap and it is narrow: it says
 * nothing about how anything is phrased, only that the two sides are never named the same thing, that
 * neither is labelled with a bare «Git», and that every notice code the core can produce has words to go
 * with it in both languages.
 */
class VocabularyTest {

    private static final Path SERVICE = Path.of("src/main/java/no/syntakserror/lyngvi/core/api/HostGitService.java");

    private static String value(Locale locale, String key) {
        return Messages.of(locale).get(key);
    }

    private static final List<Locale> LANGUAGES = List.of(Locale.ENGLISH, Locale.forLanguageTag("nb"));

    /** The words for each side, in both languages: one marks the sandbox, the other the user's own machine. */
    @Test
    void theTwoSidesOfADeliveryAreNeverNamedTheSameThing() {
        for (Locale l : LANGUAGES) {
            String sandbox = value(l, "gui.chat.stage.sandbox").toLowerCase(Locale.ROOT);
            String machine = value(l, "gui.chat.stage.host").toLowerCase(Locale.ROOT);

            assertThat(sandbox).as("sandbox caption in " + l).containsAnyOf("sandbox", "sandkass");
            assertThat(machine).as("machine caption in " + l).containsAnyOf("machine", "maskinen");
            assertThat(machine).as("machine caption must not claim to be the sandbox (" + l + ")")
                    .doesNotContain("sandbox").doesNotContain("sandkass");
            assertThat(sandbox).isNotEqualTo(machine);
            // The page and the rail name the same place as the strip does.
            assertThat(value(l, "gui.nav.host").toLowerCase(Locale.ROOT)).containsAnyOf("machine", "maskinen");
        }
    }

    /**
     * «Git Diff» was the old label, and it was true of both sides at once — which is exactly why it had to go.
     * No view of either side is named after the tool rather than after the place it shows.
     *
     * <p>The rail's own short label ({@code gui.nav.short.host}) is left out of this on purpose: it reads
     * «HOST GIT», which is the product owner's choice, and it is a four-character-wide abbreviation sitting
     * under an icon with the full name in its tooltip — not a name for the view.
     */
    @Test
    void neitherSideIsLabelledGit() {
        for (Locale l : LANGUAGES) {
            for (String key : List.of("gui.chat.diff", "gui.diff.title", "gui.nav.host",
                    "gui.chat.stage.sandbox", "gui.chat.stage.host")) {
                assertThat(value(l, key).toLowerCase(Locale.ROOT))
                        .as(key + " in " + l + " must not be labelled with the bare tool name")
                        .doesNotContain("git diff")
                        .isNotEqualTo("git");
            }
        }
    }

    /**
     * Every notice {@code HostGitService} can report has words in both languages. A missing one shows up in the
     * app as {@code [repo.note.SOMETHING]}, which is the kind of thing nobody notices until a user reports it,
     * so the codes are read out of the source rather than listed here where they could drift.
     */
    @Test
    void everyNoticeCodeTheCoreProducesHasWordsInBothLanguages() throws Exception {
        // Every upper-case literal on a line that adds a notice: one of them is chosen by a conditional
        // («credentials or just unreachable»), so matching the call shape alone would miss a code.
        Set<String> codes = new java.util.TreeSet<>();
        for (String line : Files.readString(SERVICE).lines().filter(l -> l.contains("notices.add")).toList()) {
            Matcher m = Pattern.compile("\"([A-Z_]{4,})\"").matcher(line);
            while (m.find()) codes.add(m.group(1));
        }
        // The one that is produced without going through notices.add, because it is the whole of that status.
        codes.add("NOT_A_GIT_REPO");

        assertThat(codes).as("notice codes found in " + SERVICE).hasSizeGreaterThanOrEqualTo(7);
        List<String> missing = new ArrayList<>();
        for (String code : codes) {
            for (Locale l : LANGUAGES) {
                String text = value(l, "repo.note." + code);
                if (text.startsWith("[")) missing.add(code + " (" + l + ")");
            }
        }
        assertThat(missing).as("notice codes without a phrase").isEmpty();
    }
}
