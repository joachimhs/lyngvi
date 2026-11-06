package no.syntakserror.lyngvi.core.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import no.syntakserror.lyngvi.core.contract.HostStatus;
import no.syntakserror.lyngvi.core.contract.PushResult;
import no.syntakserror.lyngvi.core.runtime.Platform;
import no.syntakserror.lyngvi.core.runtime.ProcessRunner;
import no.syntakserror.lyngvi.core.runtime.Runner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Push from the user's own machine, against a bare repository next door: real git, no network and no
 * credentials. The refusals matter as much as the push — a push is the one step in the product that cannot
 * be undone from here.
 */
class HostGitPushTest {

    @TempDir Path tmp;
    ProcessRunner runner;
    Sandbox sandbox;
    HostGitService hostGit;
    Path host;
    Path remote;

    String git(Path repo, String... args) {
        List<String> cmd = new java.util.ArrayList<>(List.of("git", "-C", repo.toString()));
        cmd.addAll(List.of(args));
        return runner.run(cmd, repo, Duration.ofSeconds(30)).requireSuccess("git " + args[0]).stdout().strip();
    }

    /** A bare repository with one branch pushed into it, and a clone registered as a sandbox repository. */
    private Path repository(String name, String branch) throws Exception {
        Path bare = Files.createDirectories(tmp.resolve(name + ".git"));
        runner.run(List.of("git", "init", "--bare", "-q", "-b", branch, bare.toString()), tmp, Duration.ofSeconds(30))
                .requireSuccess("git init --bare");
        Path work = Files.createDirectories(tmp.resolve(name));
        git(work, "init", "-q", "-b", branch);
        git(work, "config", "user.email", "h@example.org");
        git(work, "config", "user.name", "h");
        Files.writeString(work.resolve("README.md"), "# " + name + "\n");
        git(work, "add", "-A");
        git(work, "commit", "-q", "-m", "init");
        git(work, "remote", "add", "origin", bare.toString());
        git(work, "push", "-q", "-u", "origin", branch);
        git(work, "remote", "set-head", "origin", "-a");
        return work;
    }

    @BeforeEach
    void setUp() throws Exception {
        runner = new ProcessRunner(Platform.current());
        host = repository("api", "main");
        remote = tmp.resolve("api.git");
        Platform platform = new Platform(Platform.Os.LINUX, tmp.resolve("home"),
                Map.of("XDG_STATE_HOME", tmp.resolve("xdg").toString()), 1234, 5678);
        Sandbox.init(tmp.resolve("sb"), new InitOptions(Optional.empty(), List.of(host), Optional.empty(), false), platform, runner);
        sandbox = Sandbox.open(tmp.resolve("sb"), platform, runner);
        hostGit = sandbox.hostGitService();
    }

    /** A working branch with one commit on it, as a delivery would leave behind. */
    private void workingBranch(String branch) throws Exception {
        git(host, "switch", "-q", "-c", branch);
        Files.writeString(host.resolve("delivered.txt"), "delivered\n");
        git(host, "add", "-A");
        git(host, "commit", "-q", "-m", "Fix login");
    }

    @Test
    void pushingAWorkingBranchCreatesItOnTheRemoteAndStartsTrackingIt() throws Exception {
        workingBranch("agent/fix-login");

        PushResult r = hostGit.push(PushOptions.of("api", "agent/fix-login"));

        assertThat(r.remote()).isEqualTo("origin");
        assertThat(r.url()).isEqualTo(remote.toString());
        assertThat(r.remoteRef()).isEqualTo("origin/agent/fix-login");
        assertThat(r.created()).isTrue();
        assertThat(r.commits()).isEqualTo(1);
        assertThat(r.upToDate()).isFalse();
        assertThat(r.dryRun()).isFalse();
        assertThat(git(remote, "rev-parse", "refs/heads/agent/fix-login")).isEqualTo(git(host, "rev-parse", "HEAD"));

        // And the view now says the commit has left this machine.
        HostStatus s = hostGit.status("api", false);
        assertThat(s.upstream().ref()).isEqualTo("origin/agent/fix-login");
        assertThat(s.upstream().inSync()).isTrue();
        assertThat(s.commits().getFirst().pushed()).isTrue();
        assertThat(s.notices()).doesNotContain("NO_UPSTREAM");
    }

    @Test
    void aDryRunReportsWhatWouldHappenAndSendsNothing() throws Exception {
        workingBranch("agent/fix-login");

        PushResult r = hostGit.push(new PushOptions("api", "agent/fix-login", Optional.empty(), true, false, true));

        assertThat(r.dryRun()).isTrue();
        assertThat(r.commits()).isEqualTo(1);
        assertThat(runner.run(List.of("git", "-C", remote.toString(), "rev-parse", "--verify", "--quiet",
                "refs/heads/agent/fix-login"), remote, Duration.ofSeconds(30)).success()).isFalse();
    }

    @Test
    void aSecondPushWithNothingNewIsReportedAsUpToDate() throws Exception {
        workingBranch("agent/fix-login");
        hostGit.push(PushOptions.of("api", "agent/fix-login"));

        PushResult again = hostGit.push(PushOptions.of("api", "agent/fix-login"));

        assertThat(again.created()).isFalse();
        assertThat(again.commits()).isZero();
        assertThat(again.upToDate()).isTrue();
    }

    @Test
    void aBranchTheProfileProtectsIsRefused() {
        assertThatThrownBy(() -> hostGit.push(PushOptions.of("api", "main")))
                .isInstanceOf(SandboxException.class)
                .satisfies(e -> {
                    assertThat(((SandboxException) e).data().get("code")).isEqualTo("PROTECTED_REF");
                    assertThat(((SandboxException) e).data().get("reason")).isEqualTo("PROTECTED_BRANCH");
                    assertThat(sandbox.profile().git().protectedBranches()).contains("main");
                });
    }

    /**
     * The remote's own default branch is refused whether the profile lists it or not: a repository whose
     * main line is called something else is still a repository whose main line must not be pushed to from
     * here. The default profile protects {@code main}, {@code master} and {@code develop} — not {@code trunk}.
     */
    @Test
    void theRemotesDefaultBranchIsRefusedEvenWhenTheProfileDoesNotListIt() throws Exception {
        Path other = repository("web", "trunk");
        sandbox.configService().addRepo(other, Optional.of("web"), Optional.empty());

        assertThat(sandbox.profile().git().protectedBranches()).doesNotContain("trunk");
        assertThatThrownBy(() -> hostGit.push(PushOptions.of("web", "trunk")))
                .isInstanceOf(SandboxException.class)
                .satisfies(e -> {
                    assertThat(((SandboxException) e).data().get("code")).isEqualTo("PROTECTED_REF");
                    assertThat(((SandboxException) e).data().get("reason")).isEqualTo("DEFAULT_BRANCH");
                });
    }

    @Test
    void aBranchThatDivergedFromTheRemoteIsRejectedUntilTheLeaseIsGiven() throws Exception {
        workingBranch("agent/fix-login");
        hostGit.push(PushOptions.of("api", "agent/fix-login"));
        git(host, "commit", "-q", "--amend", "-m", "Fix login, again");

        assertThatThrownBy(() -> hostGit.push(PushOptions.of("api", "agent/fix-login")))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("PUSH_REJECTED");

        PushResult forced = hostGit.push(new PushOptions("api", "agent/fix-login", Optional.empty(), true, true, false));

        assertThat(forced.commits()).isEqualTo(1);
        assertThat(git(remote, "log", "-1", "--format=%s", "refs/heads/agent/fix-login")).isEqualTo("Fix login, again");
    }

    @Test
    void anUnresolvedConflictStopsThePush() throws Exception {
        git(host, "switch", "-q", "-c", "theirs");
        Files.writeString(host.resolve("README.md"), "# theirs\n");
        git(host, "commit", "-q", "-am", "theirs");
        git(host, "switch", "-q", "main");
        Files.writeString(host.resolve("README.md"), "# mine\n");
        git(host, "commit", "-q", "-am", "mine");
        git(host, "switch", "-q", "-c", "agent/fix-login");
        Runner.Result merge = runner.run(List.of("git", "-C", host.toString(), "merge", "theirs"), host, Duration.ofSeconds(30));
        assertThat(merge.success()).isFalse();

        assertThatThrownBy(() -> hostGit.push(PushOptions.of("api", "agent/fix-login")))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("UNMERGED_FILES");
    }

    @Test
    void aRepositoryWithoutARemoteSaysSoRatherThanFailingInGit() throws Exception {
        git(host, "remote", "remove", "origin");
        workingBranch("agent/fix-login");

        assertThatThrownBy(() -> hostGit.push(PushOptions.of("api", "agent/fix-login")))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("NO_REMOTE");

        assertThatThrownBy(() -> hostGit.push(new PushOptions("api", "agent/fix-login", Optional.of("upstream"), true, false, false)))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("NO_REMOTE");
    }

    @Test
    void aBranchThatDoesNotExistIsRefusedBeforeGitIsAskedToPush() {
        assertThatThrownBy(() -> hostGit.push(PushOptions.of("api", "agent/nope")))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("NO_SUCH_BRANCH");

        assertThatThrownBy(() -> hostGit.push(PushOptions.of("api", "not a branch name")))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("INVALID_BRANCH");
    }
}
