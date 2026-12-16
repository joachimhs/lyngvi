package no.syntakserror.lyngvi.core.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import no.syntakserror.lyngvi.core.runtime.Platform;
import no.syntakserror.lyngvi.core.runtime.ProcessRunner;
import no.syntakserror.lyngvi.core.runtime.Runner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Real git with a real remote — a bare repository next to the working one, so pushing and fetching work
 * without a network or credentials. Covers the read model behind «On your machine» (plan M1).
 */
class HostGitReadModelTest {

    @TempDir Path tmp;
    ProcessRunner runner;
    Path repo;
    Path remote;
    HostGit git;

    String cli(Path in, String... args) {
        List<String> cmd = new java.util.ArrayList<>(List.of("git", "-C", in.toString()));
        cmd.addAll(List.of(args));
        return runner.run(cmd, in, Duration.ofSeconds(30)).requireSuccess("git " + args[0]).stdout().strip();
    }

    @BeforeEach
    void setUp() throws Exception {
        runner = new ProcessRunner(Platform.current());
        remote = Files.createDirectories(tmp.resolve("remote.git"));
        runner.run(List.of("git", "init", "--bare", "-q", "-b", "main", remote.toString()), tmp, Duration.ofSeconds(30))
                .requireSuccess("git init --bare");
        repo = Files.createDirectories(tmp.resolve("repo"));
        cli(repo, "init", "-q", "-b", "main");
        cli(repo, "config", "user.email", "h@example.org");
        cli(repo, "config", "user.name", "h");
        Files.writeString(repo.resolve("old.txt"), "content\n");
        cli(repo, "add", "-A");
        cli(repo, "commit", "-q", "-m", "init");
        cli(repo, "remote", "add", "origin", remote.toString());
        cli(repo, "push", "-q", "-u", "origin", "main");
        cli(repo, "remote", "set-head", "origin", "-a");
        git = new HostGit(runner, repo);
    }

    @Test
    void remoteAndDefaultBranchComeFromTheRepository() {
        assertThat(git.isGitRepo()).isTrue();
        assertThat(git.currentBranch()).isEqualTo("main");
        assertThat(git.remoteName()).isEqualTo("origin");
        assertThat(git.remoteUrl("origin")).isEqualTo(remote.toString());
        assertThat(git.defaultBranch("origin")).isEqualTo("main");
        assertThat(git.upstreamOf("main")).isEqualTo("origin/main");
        assertThat(git.aheadBehind("main", "origin/main")).containsExactly(0, 0);
    }

    @Test
    void aheadBehindAndUnpushedCommitsOnAWorkingBranch() throws Exception {
        cli(repo, "switch", "-q", "-c", "agent/fix-auth");
        Files.writeString(repo.resolve("one.txt"), "one\n");
        cli(repo, "add", "-A");
        cli(repo, "commit", "-q", "-m", "delivered: one");
        Files.writeString(repo.resolve("two.txt"), "two\n");
        cli(repo, "add", "-A");
        cli(repo, "commit", "-q", "-m", "delivered: two");

        // A fresh working branch has no upstream of its own; «behind main» is measured against the remote default.
        assertThat(git.upstreamOf("agent/fix-auth")).isNull();
        assertThat(git.aheadBehind("agent/fix-auth", "origin/main")).containsExactly(2, 0);
        assertThat(git.unpushedCommits("agent/fix-auth", "origin")).hasSize(2);

        List<HostGit.LogEntry> log = git.log("agent/fix-auth", 10);
        assertThat(log).extracting(HostGit.LogEntry::subject).containsExactly("delivered: two", "delivered: one", "init");
        // Not which name: a sandbox can set the committer through GIT_CONFIG_* and override the repository's own.
        assertThat(log.getFirst().author()).isNotBlank();
        assertThat(log.getFirst().at()).isGreaterThan(0L);
        assertThat(log.getFirst().sha()).hasSize(40);
    }

    @Test
    void behindTheRemoteDefaultBranchIsVisible() throws Exception {
        // Someone else moves main on the remote: a second clone pushes a commit.
        Path other = tmp.resolve("other");
        runner.run(List.of("git", "clone", "-q", remote.toString(), other.toString()), tmp, Duration.ofSeconds(30))
                .requireSuccess("git clone");
        cli(other, "config", "user.email", "o@example.org");
        cli(other, "config", "user.name", "o");
        Files.writeString(other.resolve("theirs.txt"), "theirs\n");
        cli(other, "add", "-A");
        cli(other, "commit", "-q", "-m", "theirs");
        cli(other, "push", "-q", "origin", "main");

        assertThat(git.aheadBehind("main", "origin/main")).containsExactly(0, 0);  // not fetched yet: nothing known
        assertThat(git.fetch("origin").success()).isTrue();
        assertThat(git.aheadBehind("main", "origin/main")).containsExactly(0, 1);
        assertThat(git.fetchedAt()).isNotNull();
    }

    @Test
    void aFetchThatCannotReachItsRemoteFailsInsteadOfWaiting() {
        cli(repo, "remote", "set-url", "origin", tmp.resolve("gone.git").toString());

        Runner.Result r = git.fetch("origin");

        assertThat(r.success()).isFalse();
        assertThat(HostGit.needsCredentials(r)).isFalse();
    }

    @Test
    void stashesFromADeliveryAreToldApartFromTheUsersOwn() throws Exception {
        Files.writeString(repo.resolve("old.txt"), "mine\n");
        cli(repo, "stash", "push", "-q", "-m", "my own work");
        Files.writeString(repo.resolve("old.txt"), "delivered over\n");
        assertThat(git.stashPush()).isTrue();

        List<HostGit.StashEntry> stashes = git.stashList();

        assertThat(stashes).hasSize(2);
        assertThat(HostGit.isLyngviStash(stashes.get(0).message())).isTrue();
        assertThat(HostGit.isLyngviStash(stashes.get(1).message())).isFalse();
        assertThat(stashes.get(1).message()).contains("my own work");
        assertThat(stashes.getFirst().ref()).isEqualTo("stash@{0}");
    }

    @Test
    void workingTreeCountsSeparateStagedFromUnstagedAndUntracked() throws Exception {
        Files.writeString(repo.resolve("staged.txt"), "staged\n");
        cli(repo, "add", "staged.txt");
        Files.writeString(repo.resolve("old.txt"), "edited\n");
        Files.writeString(repo.resolve("untracked.txt"), "untracked\n");

        assertThat(git.workingTreeCounts()).containsExactly(1, 1, 0, 1);
    }

    @Test
    void aDetachedHeadHasNoCurrentBranchAndAnEmptyDirectoryIsNoRepository() throws Exception {
        cli(repo, "checkout", "-q", "--detach");
        assertThat(git.currentBranch()).isNull();

        Path plain = Files.createDirectories(tmp.resolve("plain"));
        assertThat(new HostGit(runner, plain).isGitRepo()).isFalse();
    }

    @Test
    void aBranchWithoutCommitsYetStillHasAName() throws Exception {
        Path fresh = Files.createDirectories(tmp.resolve("fresh"));
        cli(fresh, "init", "-q", "-b", "main");

        HostGit unborn = new HostGit(runner, fresh);

        assertThat(unborn.isGitRepo()).isTrue();
        assertThat(unborn.currentBranch()).isEqualTo("main");
        assertThat(unborn.log("main", 10)).isEmpty();
        assertThat(unborn.commitCount()).isZero();
        assertThat(unborn.remoteName()).isNull();
        assertThat(unborn.fetchedAt()).isNull();
    }

    @Test
    void commitCountMatchesCommitsReachableFromHead() throws Exception {
        assertThat(git.commitCount()).isEqualTo(1);
        Files.writeString(repo.resolve("second.txt"), "two\n");
        cli(repo, "add", "-A");
        cli(repo, "commit", "-q", "-m", "second");
        assertThat(git.commitCount()).isEqualTo(2);

        Path plain = Files.createDirectories(tmp.resolve("not-a-repo"));
        assertThat(new HostGit(runner, plain).commitCount()).isZero();
    }
}
