package no.syntakserror.lyngvi.core.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import no.syntakserror.lyngvi.core.config.History;
import no.syntakserror.lyngvi.core.contract.HostCommit;
import no.syntakserror.lyngvi.core.contract.HostStatus;
import no.syntakserror.lyngvi.core.delivery.HostGit;
import no.syntakserror.lyngvi.core.runtime.Platform;
import no.syntakserror.lyngvi.core.runtime.Runner;
import no.syntakserror.lyngvi.core.session.Conversation;
import no.syntakserror.lyngvi.core.testing.HybridRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * «On your machine», end to end: a real host repository with a real (bare, local) remote, and a real
 * delivery into it. The point of the milestone is the last test — that a commit a delivery made can be
 * told from one the user made — because that is what the view needs in order to be readable at all.
 */
class HostGitServiceTest {

    @TempDir Path tmp;
    HybridRunner runner;
    Sandbox sandbox;
    HostGitService hostGit;
    Path host;
    Path remote;

    static String git(Runner r, Path repo, String... args) {
        List<String> cmd = new java.util.ArrayList<>(List.of("git", "-C", repo.toString()));
        cmd.addAll(List.of(args));
        return r.run(cmd, repo, Duration.ofSeconds(30)).requireSuccess("git " + args[0]).stdout().strip();
    }

    @BeforeEach
    void setUp() throws Exception {
        runner = new HybridRunner(tmp.resolve("volumes"));
        runner.fake.ok("podman network ls", "[]").ok("podman ps", "[]").ok("podman image exists", "");
        remote = Files.createDirectories(tmp.resolve("remote.git"));
        runner.real.run(List.of("git", "init", "--bare", "-q", "-b", "main", remote.toString()), tmp, Duration.ofSeconds(30))
                .requireSuccess("git init --bare");
        host = Files.createDirectories(tmp.resolve("api"));
        git(runner.real, host, "init", "-q", "-b", "main");
        git(runner.real, host, "config", "user.email", "h@example.org");
        git(runner.real, host, "config", "user.name", "h");
        Files.writeString(host.resolve("README.md"), "# api\n\nline two\n");
        git(runner.real, host, "add", "-A");
        git(runner.real, host, "commit", "-q", "-m", "init");
        git(runner.real, host, "remote", "add", "origin", remote.toString());
        git(runner.real, host, "push", "-q", "-u", "origin", "main");
        git(runner.real, host, "remote", "set-head", "origin", "-a");
        Platform platform = new Platform(Platform.Os.LINUX, tmp.resolve("home"),
                Map.of("XDG_STATE_HOME", tmp.resolve("xdg").toString()), 1234, 5678);
        Sandbox.init(tmp.resolve("sb"), new InitOptions(Optional.empty(), List.of(host), Optional.empty(), false), platform, runner);
        sandbox = Sandbox.open(tmp.resolve("sb"), platform, runner);
        hostGit = sandbox.hostGitService();
    }

    private Conversation session() {
        return sandbox.sessionService().create(new NewSessionOptions(Optional.of("Fix login"), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.of(History.NONE), Optional.empty(), Optional.empty(), false));
    }

    /** The working copy as the test sees it: the volume is a directory on disk, and git runs in it for real. */
    private Path copy(Conversation c) {
        return runner.volumes.dir(c.container() + "-work").resolve("api");
    }

    @Test
    void statusReportsTheBranchTheRemoteAndWhatHasLeftTheMachine() {
        List<HostStatus> all = hostGit.status(false);

        assertThat(all).hasSize(1);
        HostStatus s = all.getFirst();
        assertThat(s.repo()).isEqualTo("api");
        assertThat(s.path()).isEqualTo(host.toString());
        assertThat(s.isGit()).isTrue();
        assertThat(s.branch()).isEqualTo("main");
        assertThat(s.defaultBranch()).isEqualTo("main");
        assertThat(s.remote().name()).isEqualTo("origin");
        assertThat(s.remote().url()).isEqualTo(remote.toString());
        assertThat(s.upstream().ref()).isEqualTo("origin/main");
        assertThat(s.upstream().inSync()).isTrue();
        assertThat(s.worktree().isClean()).isTrue();
        assertThat(s.notices()).isEmpty();
        assertThat(s.commits()).hasSize(1);
        assertThat(s.commits().getFirst().pushed()).isTrue();
        assertThat(s.commits().getFirst().fromDelivery()).isFalse();
        assertThat(hostGit.commitCounts()).containsEntry("api", 1);
    }

    @Test
    void deliveredCommitsCarryTheConversationThatMadeThem() throws Exception {
        Conversation c = session();
        Files.writeString(copy(c).resolve("README.md"), "# api\n\nline two, improved\n");
        sandbox.deliveryService().apply(c.id(), new ApplyOptions("agent/fix-login", Optional.of("Fix login"),
                "commit", List.of(), List.of(), Optional.empty()));

        HostStatus s = hostGit.status("api", false);

        assertThat(s.branch()).isEqualTo("agent/fix-login");
        // A fresh working branch has no upstream, so nothing on it counts as pushed and the view says why.
        assertThat(s.upstream()).isNull();
        assertThat(s.notices()).contains("NO_UPSTREAM");
        assertThat(s.base().ref()).isEqualTo("origin/main");
        assertThat(s.base().ahead()).isEqualTo(1);
        assertThat(s.base().behind()).isZero();

        HostCommit delivered = s.commits().getFirst();
        assertThat(delivered.subject()).isEqualTo("Fix login");
        assertThat(delivered.fromDelivery()).isTrue();
        assertThat(delivered.deliveryIndex()).isZero();
        assertThat(delivered.conversationId()).isEqualTo(c.id());
        assertThat(delivered.pushed()).isFalse();
        assertThat(delivered.shortSha()).isEqualTo(delivered.sha().substring(0, 8));

        // The user's own history is left alone, and is not claimed by any conversation.
        assertThat(s.commits().getLast().subject()).isEqualTo("init");
        assertThat(s.commits().getLast().fromDelivery()).isFalse();
        assertThat(s.commits().getLast().conversationId()).isNull();
        // And it counts as pushed: the branch has no upstream, but this commit is on the remote all the same.
        // Measuring «pushed» against the upstream alone marked a whole delivery branch's history as unpushed.
        assertThat(s.commits().getLast().pushed()).isTrue();
    }

    @Test
    void aStashLeftBehindByADeliveryKeepsShowingUp() throws Exception {
        Files.writeString(host.resolve("README.md"), "# api\n\nmine\n");
        assertThat(new HostGit(runner.real, host).stashPush()).isTrue();

        HostStatus s = hostGit.status("api", false);

        assertThat(s.notices()).contains("LYNGVI_STASH");
        assertThat(s.stashes()).hasSize(1);
        assertThat(s.stashes().getFirst().fromLyngvi()).isTrue();
    }

    @Test
    void aRegisteredPathThatIsNoLongerARepositoryIsSaidToBeOne() throws Exception {
        deleteTree(host.resolve(".git"));

        HostStatus s = hostGit.status("api", false);

        assertThat(s.isGit()).isFalse();
        assertThat(s.notices()).containsExactly("NOT_A_GIT_REPO");
        assertThat(s.branch()).isNull();
        assertThat(s.commits()).isEmpty();
    }

    @Test
    void anUnknownRepositoryOrBranchIsRefusedWithACode() {
        assertThatThrownBy(() -> hostGit.status("nope", false))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("UNKNOWN_REPO");

        assertThatThrownBy(() -> hostGit.log("api", Optional.of("no-such-branch"), 10))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("NO_SUCH_BRANCH");
    }

    @Test
    void logFollowsTheCurrentBranchWhenNoneIsNamed() throws Exception {
        Files.writeString(host.resolve("README.md"), "# api\n\nagain\n");
        git(runner.real, host, "commit", "-q", "-am", "second");

        List<HostCommit> log = hostGit.log("api", Optional.empty(), 10);

        assertThat(log).extracting(HostCommit::subject).containsExactly("second", "init");
        assertThat(log.getFirst().pushed()).isFalse();
        assertThat(log.getLast().pushed()).isTrue();
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }
}
