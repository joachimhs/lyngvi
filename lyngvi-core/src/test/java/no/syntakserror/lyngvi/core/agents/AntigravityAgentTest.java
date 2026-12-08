package no.syntakserror.lyngvi.core.agents;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import no.syntakserror.lyngvi.core.ask.AdapterRegistry;
import no.syntakserror.lyngvi.core.ask.AgentContext;
import no.syntakserror.lyngvi.core.ask.AgentDescriptor;
import no.syntakserror.lyngvi.core.runtime.Platform;
import no.syntakserror.lyngvi.core.stack.SessionVolumes;
import no.syntakserror.lyngvi.core.testing.FakeRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The bundled Antigravity descriptor, and the registry fallback that lets a descriptor be the whole of
 * a new agent. Nothing here runs {@code agy}: it is not obtainable in a sandbox (a Go binary from a host
 * the proxy denies), so what can be tested is the wiring and the safety properties of the templates.
 */
class AntigravityAgentTest {

    private static final Path REPO = Path.of("..").toAbsolutePath().normalize();

    private static AgentContext ctx(Path tmp) {
        Platform platform = new Platform(Platform.Os.LINUX, tmp, java.util.Map.of(), 1, 1);
        return new AgentContext(no.syntakserror.lyngvi.core.config.Paths.of(tmp), platform, new FakeRunner(), null, "2.0.0",
                new SessionVolumes(new FakeRunner(), tmp, tmp.resolve("tmp"), "sb", "img", 1, 1));
    }

    @Test
    void bundledDescriptorParsesAndNamesAMapper() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));

        assertThat(d.id()).isEqualTo("antigravity");
        assertThat(d.label()).isEqualTo("Antigravity");
        // Not claude-stream-json: this CLI's print mode shares nothing with Claude Code's but one JSON
        // object per line, and reading it with that mapper reported an answered turn as «without a result».
        assertThat(d.mapper()).isEqualTo(StreamMappers.ANTIGRAVITY_STREAM_JSON);
        // The login prints its link on accounts.google.com and reads the account from www.googleapis.com;
        // without those two the OAuth flow cannot finish, whatever else is allowed.
        assertThat(d.egress()).contains("accounts.google.com", "www.googleapis.com",
                "oauth2.googleapis.com", "cloudcode-pa.googleapis.com");
        // Hosts the running binary was seen asking for. They have to be in egress rather than optionalEgress:
        // AllowlistRenderer writes egress() and nothing else, so an optional host is a host the proxy denies.
        assertThat(d.egress()).contains("daily-cloudcode-pa.googleapis.com", "aicode.googleapis.com",
                "businessaicode.googleapis.com", "content-autofill.googleapis.com",
                "generativelanguage.googleapis.com", "aiplatform.googleapis.com",
                "play.googleapis.com", "www.gstatic.com", "lh3.googleusercontent.com");
        // Nothing is optional here any more. «Optional» was read as «nice to have» and means «denied»: every
        // host that was marked so had to be added to the allowlist by hand before the agent could work.
        assertThat(d.optionalEgress()).isEmpty();
        // The sandbox's own AGENTS.md is already at /work/AGENTS.md; a non-null instructionFile would make
        // prepare() symlink the file onto itself.
        assertThat(d.instructionFile()).isNull();
        assertThat(d.authFiles()).containsEntry("api-key", "env:GEMINI_API_KEY");
    }

    /**
     * The one thing that made the login impossible rather than merely unverified: every template named
     * {@code agy}, which is the Windows file name. The executable in the Linux archive is {@code antigravity},
     * so {@code podman run … agy} could not have started even with the image built.
     */
    @Test
    void everyTemplateNamesTheExecutableThatIsActuallyInTheLinuxArchive() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));

        // 'ask' and 'suggest' are a shell wrapper now (the prompt has to reach the CLI as an argument, not on
        // stdin), so what has to name the executable is the command the wrapper execs.
        assertThat(String.join(" ", d.commands().get("ask"))).contains("exec antigravity ");
        assertThat(String.join(" ", d.commands().get("suggest"))).contains("exec antigravity ");
        assertThat(d.commands().get("models")).startsWith("antigravity");
        // There is no 'auth' subcommand — 'antigravity --help' lists acp, agent, agents, changelog, help,
        // install, mcp, mic-serve, models, plugin, plugins, remote-control, update and nothing else. Naming
        // one cost nothing only because a container agent's logout never runs it: ContainerCliAdapter.logout()
        // removes the credential file itself.
        assertThat(d.commands().get("logout")).isEmpty();
        for (List<String> cmd : d.commands().values()) {
            assertThat(String.join(" ", cmd)).doesNotContain("agy ");
        }
        assertThat(String.join(" ", d.loginCommands().get("login").get("subscription"))).doesNotContain("agy ");
    }

    /**
     * The CLI refuses to sign in unless {@code <profile>/antigravity-acp/settings.json} already says which
     * auth type to use, and nothing in Lyngvi writes into an agent's state directory before a login. The
     * login template therefore seeds it itself, in the container, before exec'ing the CLI.
     */
    @Test
    void theSubscriptionLoginSeedsTheProfileItNeedsAndThenExecsTheAcpLogin() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));
        String login = String.join(" ", d.loginCommands().get("login").get("subscription"));

        assertThat(login).contains("antigravity-acp/settings.json").contains("oauth-personal");
        assertThat(login).contains("exec antigravity acp").contains("--login");
        // GEMINI_HOME is the profile, and it is the directory Lyngvi mounts the state into.
        assertThat(d.configDir()).isEqualTo("/home/agent/.gemini");
        assertThat(d.env()).containsEntry("GEMINI_HOME", d.configDir());
        // Without file storage the credential goes to an OS keychain that a container does not have, and
        // nothing survives the throwaway login container.
        assertThat(d.env()).containsEntry("AGY_ACP_FORCE_FILE_STORAGE", "1");
    }

    /**
     * Where the login actually leaves the credential, read off a real ACP login rather than guessed. The
     * spec is resolved against {@code state/agents/antigravity/}, and that directory is mounted as the
     * profile ({@code configDir}), so it must be relative to the profile and must not name the mount point
     * again. The guess this replaced did both: {@code .gemini/antigravity-cli/...} sent
     * {@link ContainerCliAdapter#authStatus()} to a path nothing ever writes, and the GUI reported "not
     * logged in" after a login that had succeeded — the one failure mode a wrong value here produces.
     */
    @Test
    void subscriptionAuthFileIsWhereTheAcpLoginWritesTheToken() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));
        String spec = d.authFiles().get("subscription");

        assertThat(spec).isEqualTo("antigravity-acp/antigravity-oauth-token");
        // The login seeds its settings.json in the same app data dir it later stores the token in; if these
        // two ever disagree, the login works and the login state does not.
        assertThat(String.join(" ", d.loginCommands().get("login").get("subscription")))
                .contains("--app-data-dir " + spec.substring(0, spec.indexOf('/')));
        // Relative to the state mount, which already is the profile — not to the container's home.
        assertThat(spec).doesNotStartWith("/").doesNotContain(".gemini");
    }

    /**
     * The login leaves the credential in the ACP app data dir, but {@code ask} and {@code suggest} run the
     * CLI in print mode, and print mode reads its own — {@code antigravity-cli} — and is not told otherwise:
     * {@code --gemini-dir} and {@code --app-data-dir} belong to the {@code acp} subcommand, which is why the
     * integration this descriptor was read from stages the token under {@code antigravity-cli/} before every
     * print-mode call. So the login links the one path to the other. Without the link the failure is the
     * quiet one: the GUI says logged in, because it reads {@code authFiles}, and every turn in the session
     * container runs with no credential at all.
     */
    @Test
    void theLoginMakesTheCredentialVisibleToPrintModeAsWell() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));
        String login = String.join(" ", d.loginCommands().get("login").get("subscription"));

        // A link rather than a copy, because either mode may refresh the token and both must then read the
        // newer one; and a link made of the path authStatus() reads, so the two cannot drift apart.
        assertThat(login).contains("ln -sfn ../" + d.authFiles().get("subscription"))
                .contains("$GEMINI_HOME/antigravity-cli/antigravity-oauth-token");
        // Print mode takes neither flag; a template that passed them would fail before it ran.
        for (String name : List.of("ask", "suggest")) {
            assertThat(String.join(" ", d.commands().get(name)))
                    .doesNotContain("--gemini-dir").doesNotContain("--app-data-dir");
        }
    }

    /**
     * The catalogue comes from the CLI and a chosen model is passed to it. This file said the opposite until
     * the binary's own {@code --help} was read in the container: it has a {@code models} subcommand («List
     * available models») and a {@code --model} flag («Model for the current CLI session»). The integration
     * this descriptor was first written from uses neither — it speaks ACP, where the model is
     * {@code session/set_model} — which is how their absence came to be inferred from a bundle that simply
     * had no reason to call them.
     *
     * <p>{@code models} stays empty here: there is no curated list to put in front of the CLI's own, and a
     * declared id that the account cannot run would be worse than none.
     */
    @Test
    void theCatalogueComesFromTheCliAndAChosenModelIsPassedToIt() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));

        assertThat(d.commands().get("models")).containsExactly("antigravity", "models");
        assertThat(d.models()).isEmpty();
        for (String name : List.of("ask", "suggest")) {
            assertThat(String.join(" ", d.commands().get(name)))
                    .as(name + " must carry the model placeholder").contains("{model:--model}");
        }
    }

    @Test
    void askTemplateKeepsEveryActionInsideTheContainer() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));
        List<String> ask = d.commands().get("ask");

        // The container is the permission boundary. Without this, antigravity soft-denies and exits 0 with no output.
        assertThat(String.join(" ", ask)).contains("--dangerously-skip-permissions");
        // Both of these would run the work outside the container the human is trusting.
        assertThat(String.join(" ", ask)).doesNotContain("--remote-agent").doesNotContain("remote-control");
        for (List<String> cmd : d.commands().values()) {
            assertThat(String.join(" ", cmd)).doesNotContain("--remote-agent").doesNotContain("remote-control");
        }
    }

    /**
     * The prompt is an argument to {@code -p}, not something on stdin. Lyngvi writes it to stdin, so the
     * template is a wrapper that reads it there and attaches it to the flag.
     *
     * <p>This is the binary's own verdict, not a reading of anything: with {@code -p} left bare, a turn ended
     * with exit code 2 and «-p took "--output-format" as its prompt, so the intended prompt was left as an
     * argument and ignored. Attach the prompt to the flag (-p='your prompt')». A bare {@code -p} swallows
     * whatever flag follows it, so the failure is silent whenever that flag is harmless — which is why the
     * test pins the shape rather than the symptom.
     */
    @Test
    void thePromptIsAttachedToTheFlagRatherThanLeftOnStdin() {
        AgentDescriptor d = AgentDescriptor.read(REPO.resolve("agents/antigravity/agent.json"));

        for (String name : List.of("ask", "suggest")) {
            String cmd = String.join(" ", d.commands().get(name));
            assertThat(cmd).as(name + " must attach the prompt to -p").contains("-p=\"$p\"");
            assertThat(cmd).as(name + " must read the prompt Lyngvi writes to stdin").contains("p=$(cat)");
            // A bare '-p' would take the next flag as the prompt, which is the bug this replaced.
            assertThat(cmd).as(name + " must not leave -p bare").doesNotContain("-p ");
        }
    }

    @Test
    void registryGivesAnyDescriptorAnAdapter(@TempDir Path tmp) throws Exception {
        Path agent = Files.createDirectories(tmp.resolve("agents").resolve("brand-new"));
        Files.writeString(agent.resolve("agent.json"), "{\"id\":\"brand-new\",\"label\":\"Brand New\",\"egress\":[]}");

        AdapterRegistry registry = new AdapterRegistry(ctx(tmp));

        // Before DeclarativeCliAdapter this was dropped without a word: listed by AgentService, but unable to answer.
        assertThat(registry.find("brand-new")).isPresent();
        assertThat(registry.find("brand-new").get()).isInstanceOf(DeclarativeCliAdapter.class);
    }

}
