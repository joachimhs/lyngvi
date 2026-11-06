package no.syntakserror.lyngvi.core.doctor;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import no.syntakserror.lyngvi.core.api.InitOptions;
import no.syntakserror.lyngvi.core.api.Sandbox;
import no.syntakserror.lyngvi.core.runtime.Platform;
import no.syntakserror.lyngvi.core.runtime.ProcessRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The B6 warning (spec §6.6): a forge in the allowlist together with a token in a sandbox means the agent can
 * push past the review. It was an accepted limitation while pushing could only happen from inside the sandbox;
 * {@code repo push} removes the reason to keep the token there, so {@code doctor} now says so.
 */
class GitCredentialsCheckTest {

    @TempDir Path tmp;
    Sandbox sandbox;

    @BeforeEach
    void setUp() {
        ProcessRunner runner = new ProcessRunner(Platform.current());
        Platform platform = new Platform(Platform.Os.LINUX, tmp.resolve("home"),
                Map.of("XDG_STATE_HOME", tmp.resolve("xdg").toString()), 1234, 5678);
        Sandbox.init(tmp.resolve("sb"), new InitOptions(Optional.empty(), List.of(), Optional.empty(), false), platform, runner);
        sandbox = Sandbox.open(tmp.resolve("sb"), platform, runner);
        // The allowlist is a rendered file; without it there is no allowlist to read and the check says nothing.
        new no.syntakserror.lyngvi.core.render.Renderer(sandbox).render();
    }

    private Optional<Check> warning() {
        return HostChecks.run(sandbox).stream().filter(c -> c.id().equals("git-credentials")).findFirst();
    }

    /** Straight into the user section of the allowlist: {@code domain add} would want the proxy reloaded. */
    private void allowForge(String domain) throws Exception {
        Path file = sandbox.paths().allowedDomains();
        Files.writeString(file, Files.readString(file) + "\n" + domain + "\n");
    }

    private void giveAgentAToken(String line) throws Exception {
        Path env = sandbox.paths().agentState("claude-code").resolve("env");
        Files.createDirectories(env.getParent());
        Files.writeString(env, line + "\n");
    }

    @Test
    void bothHalvesOfTheRiskAreNeededBeforeAnythingIsSaid() throws Exception {
        assertThat(warning()).as("no forge, no token").isEmpty();

        allowForge("github.com");
        assertThat(warning()).as("forge allowed but no token anywhere").isEmpty();

        giveAgentAToken("SOME_OTHER_SETTING=1");
        assertThat(warning()).as("a credentials file without a token in it").isEmpty();

        giveAgentAToken("GITHUB_TOKEN=ghp_example");
        assertThat(warning()).isPresent();
        Check c = warning().orElseThrow();
        assertThat(c.level()).isEqualTo(Check.Level.WARN);
        assertThat(c.message()).contains("github.com").contains("claude-code").contains("past the review");
        assertThat(c.hint()).contains("repo push");
    }

    @Test
    void aTokenWithNoForgeToReachIsNotWorthWarningAbout() throws Exception {
        giveAgentAToken("CLAUDE_CODE_OAUTH_TOKEN=secret");

        // The agent's own provider is allowed by its descriptor; no git forge is, so nothing can be pushed.
        assertThat(sandbox.domainService().list()).noneMatch(d -> d.domain().contains("github.com"));
        assertThat(warning()).isEmpty();
    }
}
