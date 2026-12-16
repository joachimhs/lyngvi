package no.syntakserror.lyngvi.core.delivery;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import no.syntakserror.lyngvi.core.api.SandboxException;
import no.syntakserror.lyngvi.core.runtime.Runner;

/** Git operations on the host repository: during {@code apply} (spec §5.7), and for the «On your machine» view. */
public final class HostGit {

    private static final Duration TIMEOUT = Duration.ofMinutes(5);

    /** Separates the fields of a {@code --format} line; no commit subject or stash message contains it. */
    private static final String SEP = String.valueOf((char) 0x1f);

    /** The message every stash a delivery makes carries, so the view can tell them from the user's own. */
    public static final String STASH_MESSAGE = "lyngvi: before apply";

    /**
     * The environment that keeps git from waiting for a human. A fetch or a push may ask for a passphrase or
     * open a credential dialog, and a call that hangs there looks to the user like a frozen application —
     * whereas a command that fails can be reported as «this needs your credentials». Credential helpers and
     * ssh-agent still work; only the interactive prompts are closed off.
     */
    private static final Map<String, String> NON_INTERACTIVE = Map.of(
            "GIT_TERMINAL_PROMPT", "0",
            "GIT_ASKPASS", "/bin/echo",
            "SSH_ASKPASS", "/bin/echo",
            "SSH_ASKPASS_REQUIRE", "never",
            "GIT_SSH_COMMAND", "ssh -o BatchMode=yes");

    private final Runner runner;
    private final Path repo;

    public HostGit(Runner runner, Path repo) {
        this.runner = runner;
        this.repo = repo;
    }

    public Path repo() {
        return repo;
    }

    public Runner.Result run(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", repo.toString()));
        cmd.addAll(List.of(args));
        return runner.run(cmd, repo, TIMEOUT);
    }

    String ok(String... args) {
        return run(args).requireSuccess("git " + args[0]).stdout().strip();
    }

    public String branch() {
        return ok("rev-parse", "--abbrev-ref", "HEAD");
    }

    public String headSha() {
        return ok("rev-parse", "HEAD");
    }

    public boolean isDirty() {
        return !ok("status", "--porcelain").isBlank();
    }

    /** The branch {@code origin/HEAD} points at, without the remote prefix; null when unknown. */
    public String defaultBranch() {
        return defaultBranch("origin");
    }

    /** The branch {@code <remote>/HEAD} points at, without the remote prefix; null when the remote has no HEAD. */
    public String defaultBranch(String remote) {
        Runner.Result r = run("symbolic-ref", "--short", "refs/remotes/" + remote + "/HEAD");
        if (!r.success()) return null;
        String s = r.stdout().strip();
        String prefix = remote + "/";
        return s.startsWith(prefix) ? s.substring(prefix.length()) : s;
    }

    // ---------------------------------------------------------------------------------------------------
    // The read model behind «On your machine». Every command here is read-only: a status call must never
    // change the user's repository, so nothing below writes a ref, an index or a working tree.
    // ---------------------------------------------------------------------------------------------------

    /** Whether git recognises the registered path at all; a repository can be moved or removed after registration. */
    public boolean isGitRepo() {
        return Files.isDirectory(repo) && run("rev-parse", "--git-dir").success();
    }

    /** The checked-out branch, null on a detached HEAD. Unlike {@link #branch()} this also works before the first commit. */
    public String currentBranch() {
        Runner.Result r = run("symbolic-ref", "--quiet", "--short", "HEAD");
        if (!r.success()) return null;
        String s = r.stdout().strip();
        return s.isEmpty() ? null : s;
    }

    /** The remote to use: {@code origin} when it exists, otherwise the first one; null when there is none. */
    public String remoteName() {
        Runner.Result r = run("remote");
        if (!r.success()) return null;
        List<String> remotes = r.stdout().lines().map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (remotes.isEmpty()) return null;
        return remotes.contains("origin") ? "origin" : remotes.getFirst();
    }

    public String remoteUrl(String remote) {
        Runner.Result r = run("remote", "get-url", remote);
        return r.success() ? r.stdout().strip() : null;
    }

    /** The tracking ref of {@code branch} ({@code origin/main}); null when the branch has no upstream. */
    public String upstreamOf(String branch) {
        Runner.Result r = run("rev-parse", "--abbrev-ref", "--symbolic-full-name", branch + "@{upstream}");
        if (!r.success()) return null;
        String s = r.stdout().strip();
        return s.isEmpty() ? null : s;
    }

    /** How far {@code branch} is ahead of and behind {@code ref}; null when git cannot resolve either of them. */
    public int[] aheadBehind(String branch, String ref) {
        Runner.Result r = run("rev-list", "--left-right", "--count", ref + "..." + "refs/heads/" + branch);
        if (!r.success()) return null;
        String[] parts = r.stdout().strip().split("\\s+");
        if (parts.length != 2) return null;
        try {
            return new int[] {Integer.parseInt(parts[1]), Integer.parseInt(parts[0])};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** How many commits are reachable from {@code HEAD}; {@code 0} before the first commit or outside a git repo. */
    public int commitCount() {
        Runner.Result r = run("rev-list", "--count", "HEAD");
        if (!r.success()) return 0;
        try {
            return Math.max(0, Integer.parseInt(r.stdout().strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** One commit, newest first, from {@link #log}. {@code at} is milliseconds since the epoch. */
    public record LogEntry(String sha, String author, long at, String subject) {}

    /** The last {@code limit} commits of {@code branch}; empty when the branch has none yet. */
    public List<LogEntry> log(String branch, int limit) {
        Runner.Result r = run("log", "--no-color", "--max-count=" + Math.max(1, limit),
                "--format=%H" + SEP + "%an" + SEP + "%at" + SEP + "%s", "refs/heads/" + branch, "--");
        if (!r.success()) return List.of();
        List<LogEntry> out = new ArrayList<>();
        for (String line : r.stdout().split("\n")) {
            String[] f = line.split(SEP, 4);
            if (f.length < 4) continue;
            try {
                out.add(new LogEntry(f[0], f[1], Long.parseLong(f[2]) * 1000L, f[3]));
            } catch (NumberFormatException e) {
                // a commit with an unparsable author date: it is still in the list, just without a time
                out.add(new LogEntry(f[0], f[1], 0L, f[3]));
            }
        }
        return out;
    }

    /**
     * The commits on {@code branch} that no ref of {@code remote} has: the ones that have not left this machine.
     *
     * <p>Measured against every remote-tracking ref rather than against the branch's upstream, because a
     * working branch a delivery just created has no upstream at all — and its ancestors are nevertheless on
     * the remote already. Asking only about the upstream would mark the whole history as unpushed.
     */
    public Set<String> unpushedCommits(String branch, String remote) {
        Runner.Result r = run("rev-list", "refs/heads/" + branch, "--not", "--remotes=" + remote);
        if (!r.success()) return Set.of();
        return new HashSet<>(r.stdout().lines().map(String::strip).filter(s -> !s.isEmpty()).toList());
    }

    /** One stash entry: its ref ({@code stash@{0}}) and the message it was made with. */
    public record StashEntry(String ref, String message) {}

    public List<StashEntry> stashList() {
        Runner.Result r = run("stash", "list", "--format=%gd" + SEP + "%gs");
        if (!r.success()) return List.of();
        List<StashEntry> out = new ArrayList<>();
        for (String line : r.stdout().split("\n")) {
            String[] f = line.split(SEP, 2);
            if (f.length < 2) continue;
            out.add(new StashEntry(f[0].strip(), f[1].strip()));
        }
        return out;
    }

    /** Whether a stash message is one a delivery left behind rather than the user's own. */
    public static boolean isLyngviStash(String message) {
        return message != null && message.contains(STASH_MESSAGE);
    }

    /** How many files are changed, staged, unmerged and untracked right now. */
    public int[] workingTreeCounts() {
        Runner.Result r = run("status", "--porcelain");
        int changed = 0;
        int staged = 0;
        int unmerged = 0;
        int untracked = 0;
        if (!r.success()) return new int[] {0, 0, 0, 0};
        for (String line : r.stdout().split("\n")) {
            if (line.length() < 2) continue;
            char x = line.charAt(0);
            char y = line.charAt(1);
            if (x == '?' && y == '?') {
                untracked++;
            } else if (x == 'U' || y == 'U' || (x == 'D' && y == 'D') || (x == 'A' && y == 'A')) {
                unmerged++;
            } else {
                if (x != ' ') staged++;
                if (y != ' ') changed++;
            }
        }
        return new int[] {changed, staged, unmerged, untracked};
    }

    /** One entry of {@code git status}: the two status letters, the path, and the old path of a rename. */
    public record StatusEntry(char index, char worktree, String path, String renamedFrom) {}

    /**
     * Every path that differs from {@code HEAD}, from {@code status --porcelain -z}.
     *
     * <p>NUL-separated and unparsed by anything else, because git quotes unusual names in its normal output
     * and a path with a space or a quote in it is exactly the kind of file a user ends up unable to commit.
     */
    public List<StatusEntry> status() {
        Runner.Result r = run("status", "--porcelain=v1", "-z", "--untracked-files=all");
        if (!r.success()) return List.of();
        String[] fields = r.stdout().split("\0");
        List<StatusEntry> out = new ArrayList<>();
        for (int i = 0; i < fields.length; i++) {
            String f = fields[i];
            if (f.length() < 4) continue;
            char x = f.charAt(0);
            char y = f.charAt(1);
            String path = f.substring(3);
            String from = null;
            // A rename or a copy is two fields: the new path, then the old one.
            if ((x == 'R' || x == 'C' || y == 'R' || y == 'C') && i + 1 < fields.length) {
                from = fields[++i];
            }
            out.add(new StatusEntry(x, y, path, from));
        }
        return out;
    }

    /**
     * The unified diff of one path against {@code HEAD}: staged and unstaged changes together, which is the
     * whole of what committing that path would record. An untracked file has nothing to compare against, so
     * it is diffed from {@code /dev/null} — {@code --no-index} exits 1 when there is a difference, which is
     * the normal case here and not a failure.
     */
    public String diffOf(String path, boolean untracked) {
        if (untracked) {
            Runner.Result r = run("diff", "--no-color", "--no-index", "--", "/dev/null", path);
            return r.exitCode() > 1 ? "" : stripNoIndexPrefix(r.stdout(), path);
        }
        return run("diff", "--no-color", "HEAD", "--", literal(path)).stdout();
    }

    /**
     * {@code --no-index} names the file by the path it was given, relative to the working directory, and
     * prefixes it {@code b/}; the rest of the app expects repository-relative paths, so the header is
     * rewritten to the plain path. Only the header lines: the content is left exactly as git produced it.
     */
    private static String stripNoIndexPrefix(String diff, String path) {
        return diff.replace("--- a//dev/null", "--- /dev/null")
                .replace("diff --git a//dev/null b/" + path, "diff --git a/" + path + " b/" + path)
                .replace("+++ b/" + path, "+++ b/" + path);
    }

    /** When this repository last fetched, from the mtime of {@code FETCH_HEAD}; null when it never has. */
    public Long fetchedAt() {
        Runner.Result r = run("rev-parse", "--git-path", "FETCH_HEAD");
        if (!r.success()) return null;
        Path p = Path.of(r.stdout().strip());
        if (!p.isAbsolute()) p = repo.resolve(p);
        try {
            return Files.isRegularFile(p) ? Files.getLastModifiedTime(p).toMillis() : null;
        } catch (java.io.IOException e) {
            return null;
        }
    }

    /**
     * Updates the remote-tracking refs of one remote. The only command in the read model that reaches the
     * network, and the only one that can ask for credentials, so it runs {@linkplain #NON_INTERACTIVE
     * without any way to prompt}. Tags are left alone: the user did not ask for them.
     */
    public Runner.Result fetch(String remote) {
        return runNonInteractive("fetch", "--no-tags", "--quiet", remote);
    }

    /** Whether git can resolve {@code ref} at all. */
    public boolean refExists(String ref) {
        return run("rev-parse", "--verify", "--quiet", ref).success();
    }

    /**
     * Pushes one branch to one remote.
     *
     * <p>The refspec is built here and nowhere else. A caller that could pass its own would be able to write
     * to any ref on the remote — {@code HEAD:main} past a check on the local branch name — so the protected
     * branch rule is only worth something as long as the target ref is derived from the branch that was
     * validated. There is no plain {@code --force} either: overwriting history on a shared remote needs the
     * lease, which fails when the remote has moved since this machine last looked.
     */
    public Runner.Result push(String remote, String branch, boolean setUpstream, boolean forceWithLease, boolean dryRun) {
        List<String> args = new ArrayList<>(List.of("push"));
        if (dryRun) args.add("--dry-run");
        if (setUpstream) args.add("--set-upstream");
        if (forceWithLease) args.add("--force-with-lease");
        args.add(remote);
        args.add("refs/heads/" + branch + ":refs/heads/" + branch);
        return runNonInteractive(args.toArray(String[]::new));
    }

    /** Runs git with every interactive prompt closed off; for the commands that can reach the network. */
    public Runner.Result runNonInteractive(String... args) {
        List<String> cmd = new ArrayList<>(List.of("git", "-C", repo.toString()));
        cmd.addAll(List.of(args));
        return runner.run(cmd, repo, TIMEOUT, NON_INTERACTIVE, null);
    }

    /** Whether the failure of a fetch or a push was git asking for credentials it could not get. */
    public static boolean needsCredentials(Runner.Result r) {
        String err = (r.stderr() + "\n" + r.stdout()).toLowerCase(java.util.Locale.ROOT);
        return err.contains("could not read username") || err.contains("could not read password")
                || err.contains("authentication failed") || err.contains("permission denied (publickey)")
                || err.contains("terminal prompts disabled") || err.contains("no such identity")
                || err.contains("host key verification failed");
    }

    /** Writes a file's content into this repository's object database (so {@code git apply --3way} finds the pre-image). */
    public boolean importBlob(Path file) {
        return run("hash-object", "-w", "--", file.toString()).success();
    }

    /**
     * A commit recording the working tree and index as they are now, made <em>without</em> touching either
     * ({@code git stash create}); blank when there is nothing to record. With {@link #applySnapshot(String)} it
     * undoes an apply, so a delivery no longer has to stash the very changes its patch is built on.
     */
    public String snapshot() {
        Runner.Result r = run("stash", "create", STASH_MESSAGE);
        return r.success() ? r.stdout().strip() : "";
    }

    /** Back to HEAD, keeping untracked files (a patch's own leftovers are removed by the caller). */
    public void reset() {
        run("reset", "--hard", "--quiet");
    }

    /** Puts the dirty state {@code snapshot} recorded back on a reset tree, staged files still staged. */
    public void applySnapshot(String snapshot) {
        if (snapshot == null || snapshot.isBlank()) return;
        if (!run("stash", "apply", "--index", "--quiet", snapshot).success()) {
            run("stash", "apply", "--quiet", snapshot);
        }
    }

    /** Local branch names. */
    public List<String> localBranches() {
        Runner.Result r = run("for-each-ref", "--format=%(refname:short)", "refs/heads");
        if (!r.success()) return List.of();
        return r.stdout().lines().map(String::strip).filter(l -> !l.isEmpty()).toList();
    }

    public boolean isValidBranchName(String name) {
        return name != null && !name.isBlank() && run("check-ref-format", "--branch", name).success();
    }

    public boolean branchExists(String name) {
        return run("rev-parse", "--verify", "--quiet", "refs/heads/" + name).success();
    }

    /** Stashes tracked and untracked changes; returns false when there was nothing to stash. */
    public boolean stashPush() {
        if (!isDirty()) return false;
        ok("stash", "push", "--include-untracked", "--quiet", "-m", STASH_MESSAGE);
        return true;
    }

    /** What {@link #stashPop()} did with the entry. */
    public enum StashResult { CLEAN, CONFLICT, KEPT }

    /**
     * Restores the stash. {@code CONFLICT}: the content landed in the tree with markers, so the entry is dropped.
     * {@code KEPT}: git restored nothing (it refuses to pop into an unmerged tree), so the entry is left for the
     * user — dropping it there would throw their local changes away.
     */
    public StashResult stashPop() {
        if (!unmergedFiles().isEmpty()) return StashResult.KEPT;
        if (run("stash", "pop", "--quiet").success()) return StashResult.CLEAN;
        if (unmergedFiles().isEmpty()) return StashResult.KEPT;
        run("stash", "drop", "--quiet");
        return StashResult.CONFLICT;
    }

    /** Switches to {@code branch} (creating it from HEAD when new), carrying local changes along as git allows. */
    public Runner.Result trySwitchTo(String branch) {
        return branchExists(branch) ? run("switch", "--quiet", branch) : run("switch", "--quiet", "-c", branch);
    }

    public void switchTo(String branch) {
        Runner.Result r = trySwitchTo(branch);
        if (!r.success()) throw unexpected("git switch " + branch, r);
    }

    public void deleteBranch(String branch) {
        run("branch", "-D", branch);
    }

    public boolean checkApply(Path patch, String include) {
        return run("apply", "--check", "--include=" + escape(include), patch.toString()).success();
    }

    /** Applies the included files to index and working tree. With {@code threeWay}, conflicts are left as markers. */
    public Runner.Result applyIndex(Path patch, List<String> includes, boolean threeWay) {
        List<String> args = new ArrayList<>(List.of("apply", "--index"));
        if (threeWay) args.add("--3way");
        for (String i : includes) args.add("--include=" + escape(i));
        args.add(patch.toString());
        return run(args.toArray(String[]::new));
    }

    /**
     * Applies the included files to the working tree only. {@code --index} refuses a file whose index and working
     * tree differ; this does not, so a delivered file the user has edited without staging it still gets the change.
     */
    public Runner.Result applyWorkTree(Path patch, List<String> includes) {
        List<String> args = new ArrayList<>(List.of("apply"));
        for (String i : includes) args.add("--include=" + escape(i));
        args.add(patch.toString());
        return run(args.toArray(String[]::new));
    }

    /** Stages {@code paths} as they are in the working tree, deletions included. */
    public void stage(List<String> paths) {
        List<String> known = matchable(paths);
        if (known.isEmpty()) return;
        List<String> args = new ArrayList<>(List.of("add", "-A", "--"));
        for (String p : known) args.add(literal(p));
        ok(args.toArray(String[]::new));
    }

    /**
     * Commits {@code paths} only — never {@code -a}, and never the rest of the index, so local work the user had
     * staged before the delivery stays staged. Null when those paths hold nothing to commit.
     */
    public String commit(String message, List<String> paths) {
        List<String> known = matchable(paths);
        if (known.isEmpty()) return null;
        List<String> staged = new ArrayList<>(List.of("diff", "--cached", "--quiet", "--"));
        for (String p : known) staged.add(literal(p));
        if (run(staged.toArray(String[]::new)).success()) return null;
        List<String> args = new ArrayList<>(List.of("commit", "--quiet", "-m", message, "--"));
        for (String p : known) args.add(literal(p));
        ok(args.toArray(String[]::new));
        return headSha();
    }

    /**
     * Of {@code paths}, the ones git can still resolve: in the index, in {@code HEAD}, or on disk. A path that is
     * in none of the three aborts the whole command — {@code git add} exits 128 and {@code git commit} exits 1 on
     * a pathspec that matches nothing — and a delivery full of renames has such paths whenever the branch already
     * holds the rename: the old name is then gone from the index and from the disk alike. Dropping it loses
     * nothing, because there is nothing left at that path to stage or commit.
     *
     * <p>{@code HEAD} has to be asked separately: staging a deletion takes the path out of the index, so between
     * {@link #stage} and {@link #commit} a deleted file lives only in {@code HEAD}, and leaving it out here would
     * keep the deletion out of the commit.
     */
    private List<String> matchable(List<String> paths) {
        if (paths.isEmpty()) return List.of();
        Set<String> known = new HashSet<>(listPaths(List.of("ls-files", "-z"), paths));
        known.addAll(listPaths(List.of("ls-tree", "-r", "-z", "--name-only", "HEAD"), paths));
        return paths.stream().filter(p -> known.contains(p) || Files.exists(repo.resolve(p))).toList();
    }

    /**
     * The paths {@code command} reports for {@code paths}; empty when git refuses it, which is what an unborn
     * branch does to {@code ls-tree HEAD}. NUL-separated, because git quotes unusual names in its normal output.
     */
    private List<String> listPaths(List<String> command, List<String> paths) {
        List<String> args = new ArrayList<>(command);
        args.add("--");
        for (String p : paths) args.add(literal(p));
        Runner.Result r = run(args.toArray(String[]::new));
        if (!r.success()) return List.of();
        return Arrays.stream(r.stdout().split("\0")).filter(s -> !s.isEmpty()).toList();
    }

    /** Files currently in an unmerged state. */
    public List<String> unmergedFiles() {
        String out = run("diff", "--name-only", "--diff-filter=U").stdout();
        return out.isBlank() ? List.of() : List.of(out.strip().split("\n"));
    }

    /** A pathspec that means exactly this path: no globbing, whatever characters it contains. */
    public static String literal(String path) {
        return ":(literal)" + path;
    }

    static String escape(String path) {
        StringBuilder sb = new StringBuilder();
        for (char ch : path.toCharArray()) {
            if (ch == '*' || ch == '?' || ch == '[' || ch == '\\') sb.append('\\');
            sb.append(ch);
        }
        return sb.toString();
    }

    static SandboxException unexpected(String what, Runner.Result r) {
        return new SandboxException(no.syntakserror.lyngvi.core.api.ErrorCode.EXTERNAL_COMMAND_FAILED,
                what + ": " + r.stderr().strip(), Map.of("stderr", r.stderr(), "stdout", r.stdout()));
    }
}
