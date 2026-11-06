package no.syntakserror.lyngvi.core.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import no.syntakserror.lyngvi.core.contract.HostChange;
import no.syntakserror.lyngvi.core.contract.HostCommitResult;
import no.syntakserror.lyngvi.core.contract.HostStatus;
import no.syntakserror.lyngvi.core.runtime.Platform;
import no.syntakserror.lyngvi.core.runtime.ProcessRunner;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Seeing and committing what is in the user's own working tree. The case that matters most is the one a
 * delivery leaves behind: {@code apply --mode stage} puts files in the index and stops, and until now
 * nothing in Lyngvi could finish the job.
 */
class HostGitChangesTest {

    @TempDir Path tmp;
    ProcessRunner runner;
    Sandbox sandbox;
    HostGitService hostGit;
    Path host;

    String git(String... args) {
        List<String> cmd = new java.util.ArrayList<>(List.of("git", "-C", host.toString()));
        cmd.addAll(List.of(args));
        return runner.run(cmd, host, Duration.ofSeconds(30)).requireSuccess("git " + args[0]).stdout().strip();
    }

    @BeforeEach
    void setUp() throws Exception {
        runner = new ProcessRunner(Platform.current());
        host = Files.createDirectories(tmp.resolve("api"));
        git("init", "-q", "-b", "main");
        git("config", "user.email", "h@example.org");
        git("config", "user.name", "h");
        Files.writeString(host.resolve("README.md"), "# api\n\nline two\n");
        Files.writeString(host.resolve("keep.txt"), "keep\n");
        Files.writeString(host.resolve("gone.txt"), "gone\n");
        git("add", "-A");
        git("commit", "-q", "-m", "init");
        Platform platform = new Platform(Platform.Os.LINUX, tmp.resolve("home"),
                Map.of("XDG_STATE_HOME", tmp.resolve("xdg").toString()), 1234, 5678);
        Sandbox.init(tmp.resolve("sb"), new InitOptions(Optional.empty(), List.of(host), Optional.empty(), false), platform, runner);
        sandbox = Sandbox.open(tmp.resolve("sb"), platform, runner);
        hostGit = sandbox.hostGitService();
    }

    private HostChange change(List<HostChange> changes, String path) {
        return changes.stream().filter(c -> c.path().equals(path)).findFirst().orElseThrow();
    }

    @Test
    void everyKindOfChangeIsListed() throws Exception {
        Files.writeString(host.resolve("README.md"), "# api\n\nline two, edited\n");
        Files.writeString(host.resolve("new.txt"), "new\n");
        Files.delete(host.resolve("gone.txt"));
        // Staged, the way a delivery with --mode stage leaves a file behind.
        Files.writeString(host.resolve("keep.txt"), "keep\nmore\n");
        git("add", "keep.txt");

        List<HostChange> changes = hostGit.changes("api");

        assertThat(changes).extracting(HostChange::path)
                .containsExactlyInAnyOrder("README.md", "new.txt", "gone.txt", "keep.txt");
        assertThat(change(changes, "README.md").status()).isEqualTo("modified");
        assertThat(change(changes, "README.md").staged()).isFalse();
        assertThat(change(changes, "new.txt").untracked()).isTrue();
        assertThat(change(changes, "new.txt").status()).isEqualTo("added");
        assertThat(change(changes, "gone.txt").status()).isEqualTo("deleted");
        assertThat(change(changes, "keep.txt").staged()).as("a delivery left it in the index").isTrue();
    }

    @Test
    void aRenameKeepsTheNameItCameFrom() throws Exception {
        git("mv", "keep.txt", "kept.txt");

        HostChange renamed = change(hostGit.changes("api"), "kept.txt");

        assertThat(renamed.status()).isEqualTo("renamed");
        assertThat(renamed.renamedFrom()).isEqualTo("keep.txt");
        assertThat(renamed.staged()).isTrue();
    }

    @Test
    void theDiffOfAFileCoversStagedAndUnstagedTogether() throws Exception {
        Files.writeString(host.resolve("README.md"), "# api\n\nline two, staged\n");
        git("add", "README.md");
        Files.writeString(host.resolve("README.md"), "# api\n\nline two, staged and then edited again\n");

        String diff = hostGit.diff("api", "README.md", false);

        assertThat(diff).contains("diff --git a/README.md b/README.md")
                .contains("-line two")
                .contains("+line two, staged and then edited again");
    }

    @Test
    void anUntrackedFileIsDiffedAgainstNothing() throws Exception {
        Files.writeString(host.resolve("new.txt"), "first line\nsecond line\n");

        String diff = hostGit.diff("api", "new.txt", true);

        assertThat(diff).contains("+first line").contains("+second line");
        assertThat(diff.lines().filter(l -> l.startsWith("+++")).findFirst().orElse(""))
                .as("named by its path in the repository, not by the one git was handed")
                .isEqualTo("+++ b/new.txt");
    }

    @Test
    void committingTakesTheChosenFilesAndLeavesTheRestAsTheyWere() throws Exception {
        Files.writeString(host.resolve("README.md"), "# api\n\nmine\n");
        Files.writeString(host.resolve("keep.txt"), "keep\ndelivered\n");
        git("add", "keep.txt");
        Files.writeString(host.resolve("new.txt"), "new\n");

        HostCommitResult r = hostGit.commit("api", "Deliver the readme", List.of("README.md"));

        assertThat(r.sha()).isNotNull().isEqualTo(git("rev-parse", "HEAD"));
        assertThat(r.branch()).isEqualTo("main");
        assertThat(r.files()).isEqualTo(1);
        assertThat(git("show", "--name-only", "--format=", "HEAD").lines()).containsExactly("README.md");
        // What the user had staged themselves is still staged, and the untracked file is still untracked.
        List<HostChange> after = hostGit.changes("api");
        assertThat(change(after, "keep.txt").staged()).isTrue();
        assertThat(change(after, "new.txt").untracked()).isTrue();
        assertThat(after).extracting(HostChange::path).doesNotContain("README.md");
    }

    @Test
    void committingAnUntrackedFileAddsIt() throws Exception {
        Files.writeString(host.resolve("new.txt"), "new\n");

        hostGit.commit("api", "Add the new file", List.of("new.txt"));

        assertThat(git("show", "--name-only", "--format=", "HEAD").lines()).containsExactly("new.txt");
        assertThat(hostGit.changes("api")).isEmpty();
    }

    @Test
    void aCommitWithoutAMessageOrWithoutFilesIsRefused() throws Exception {
        Files.writeString(host.resolve("README.md"), "# api\n\nmine\n");

        assertThatThrownBy(() -> hostGit.commit("api", "   ", List.of("README.md")))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("MESSAGE_REQUIRED");

        assertThatThrownBy(() -> hostGit.commit("api", "Something", List.of()))
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("NO_FILES_SELECTED");

        assertThatThrownBy(() -> hostGit.commit("api", "Something", List.of("keep.txt")))
                .as("a path with nothing to commit in it")
                .isInstanceOf(SandboxException.class)
                .extracting(e -> ((SandboxException) e).data().get("code")).isEqualTo("NOTHING_TO_COMMIT");
    }

    /**
     * The branch is not refused — it is the user's own working tree and their own git — but the status says
     * when it is one the sandbox protects, so the app can ask before committing the agent's work onto it.
     */
    @Test
    void theStatusSaysWhenTheBranchIsOneTheSandboxProtects() {
        assertThat(sandbox.profile().git().protectedBranches()).contains("main");

        HostStatus onMain = hostGit.status("api", false);
        assertThat(onMain.branch()).isEqualTo("main");
        assertThat(onMain.protectedBranch()).isTrue();

        git("switch", "-q", "-c", "agent/fix-login");
        assertThat(hostGit.status("api", false).protectedBranch()).isFalse();
    }
}
