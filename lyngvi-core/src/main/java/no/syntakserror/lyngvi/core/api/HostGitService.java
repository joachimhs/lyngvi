package no.syntakserror.lyngvi.core.api;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import no.syntakserror.lyngvi.core.config.RepoEntry;
import no.syntakserror.lyngvi.core.contract.HostChange;
import no.syntakserror.lyngvi.core.contract.HostCommit;
import no.syntakserror.lyngvi.core.contract.HostCommitResult;
import no.syntakserror.lyngvi.core.contract.HostStatus;
import no.syntakserror.lyngvi.core.contract.PushResult;
import no.syntakserror.lyngvi.core.delivery.HostGit;
import no.syntakserror.lyngvi.core.runtime.Runner;
import no.syntakserror.lyngvi.core.session.Conversation;
import no.syntakserror.lyngvi.core.session.ConversationStore;

/**
 * The registered repositories on the user's own machine — «On your machine», the far side of a delivery.
 *
 * <p>Per sandbox, not per conversation: a repository has one branch, one remote and one working tree no
 * matter how many conversations deliver into it. A conversation-scoped view is the same data filtered to
 * the branch that conversation delivered to, which is a question the caller can answer from
 * {@code Conversation.Delivery} — so there is one implementation here and the front-ends choose the scope.
 *
 * <p>Read-only by construction: {@link #status} runs no command that writes a ref, an index or a working
 * tree. The one exception is {@code fetch}, which the caller has to ask for, and which only ever updates
 * remote-tracking refs.
 */
public final class HostGitService {

    /** Commits shown per branch unless the caller asks for a different number. */
    public static final int DEFAULT_LOG_LIMIT = 30;

    private final Sandbox sandbox;
    private final ConversationStore store;

    HostGitService(Sandbox sandbox) {
        this.sandbox = sandbox;
        this.store = new ConversationStore(sandbox.paths());
    }

    /** Every registered repository, in registration order. */
    public List<HostStatus> status(boolean fetch) {
        List<HostStatus> out = new ArrayList<>();
        for (RepoEntry e : sandbox.config().repos()) {
            out.add(status(e, fetch, DEFAULT_LOG_LIMIT));
        }
        return List.copyOf(out);
    }

    /** How many commits each registered repository has reachable from {@code HEAD}, keyed by repository name. */
    public Map<String, Integer> commitCounts() {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        for (RepoEntry e : sandbox.config().repos()) {
            HostGit git = new HostGit(sandbox.runner(), e.path());
            out.put(e.name(), git.isGitRepo() ? git.commitCount() : 0);
        }
        return Map.copyOf(out);
    }

    /** One registered repository, by name. */
    public HostStatus status(String repo, boolean fetch) {
        return status(entry(repo), fetch, DEFAULT_LOG_LIMIT);
    }

    public HostStatus status(String repo, boolean fetch, int logLimit) {
        return status(entry(repo), fetch, logLimit);
    }

    /** The commits of one branch, newest first; the repository's current branch when none is given. */
    public List<HostCommit> log(String repo, Optional<String> branch, int limit) {
        RepoEntry e = entry(repo);
        HostGit git = gitIn(e);
        String name = branch.map(String::strip).filter(s -> !s.isEmpty()).orElseGet(git::currentBranch);
        if (name == null) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED, "No branch is checked out in " + e.path(),
                    Map.of("repo", repo, "code", "DETACHED_HEAD"));
        }
        if (!git.branchExists(name)) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED, "'" + name + "' is not a branch in " + e.path(),
                    Map.of("repo", repo, "branch", name, "code", "NO_SUCH_BRANCH"));
        }
        return commits(git, e.name(), name, git.remoteName(), limit);
    }

    /**
     * Everything that differs from {@code HEAD} in one repository: what its next commit could contain.
     *
     * <p>Staged and unstaged alike, in one list. A delivery made with {@code --mode stage} leaves its files
     * in the index and nothing else does anything with them, so «staged» is a state the user has to be able
     * to see and finish — not a separate screen.
     */
    public List<HostChange> changes(String repo) {
        HostGit git = gitIn(entry(repo));
        List<HostChange> out = new ArrayList<>();
        for (HostGit.StatusEntry e : git.status()) {
            boolean untracked = e.index() == '?';
            out.add(new HostChange(e.path(), statusOf(e, untracked),
                    !untracked && e.index() != ' ', untracked, e.renamedFrom()));
        }
        return List.copyOf(out);
    }

    private static String statusOf(HostGit.StatusEntry e, boolean untracked) {
        if (untracked || e.index() == 'A') return "added";
        if (e.index() == 'R' || e.worktree() == 'R') return "renamed";
        if (e.index() == 'D' || e.worktree() == 'D') return "deleted";
        return "modified";
    }

    /** The unified diff of one path against {@code HEAD}: staged and unstaged changes together. */
    public String diff(String repo, String path, boolean untracked) {
        return gitIn(entry(repo)).diffOf(path, untracked);
    }

    /**
     * Commits the chosen paths in the user's own clone.
     *
     * <p>Only the chosen ones: {@code HostGit.commit} names every path explicitly and never uses {@code -a},
     * so whatever else the user had staged stays staged, exactly as a delivery leaves it.
     *
     * <p>No branch is refused here. The rule that deliveries never land on {@code main} is about what
     * {@code apply} does with the agent's work; this is the user committing their own working tree with
     * their own git, and refusing it would make Lyngvi less useful than the terminal it replaces. What the
     * front-end owes the user instead is to name the branch on the button — and to ask first when that
     * branch is one the sandbox protects ({@link HostStatus#protectedBranch()}).
     */
    public HostCommitResult commit(String repo, String message, List<String> paths) {
        RepoEntry e = entry(repo);
        HostGit git = gitIn(e);
        String text = message == null ? "" : message.strip();
        if (text.isEmpty()) {
            throw new SandboxException(ErrorCode.INVALID_ARGUMENT, "A commit message is required",
                    Map.of("repo", repo, "code", "MESSAGE_REQUIRED"));
        }
        if (paths == null || paths.isEmpty()) {
            throw new SandboxException(ErrorCode.INVALID_ARGUMENT, "Select at least one file to commit",
                    Map.of("repo", repo, "code", "NO_FILES_SELECTED"));
        }
        String branch = git.currentBranch();
        if (branch == null) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                    "No branch is checked out in " + e.path() + "; a commit here would not belong to any branch",
                    Map.of("repo", repo, "code", "DETACHED_HEAD"));
        }
        List<String> unmerged = git.unmergedFiles();
        if (!unmerged.isEmpty()) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                    e.path() + " has files left in a conflict; resolve them before committing",
                    Map.of("repo", repo, "files", unmerged, "code", "UNMERGED_FILES"));
        }
        git.stage(paths);
        String sha = git.commit(text, paths);
        if (sha == null) {
            throw new SandboxException(ErrorCode.NO_CHANGES, "Those paths hold nothing to commit",
                    Map.of("repo", repo, "code", "NOTHING_TO_COMMIT"));
        }
        return new HostCommitResult(repo, branch, sha, paths.size());
    }

    /**
     * Sends one branch to its remote: the step that leaves this machine.
     *
     * <p>Kept out of {@code apply} on purpose. A delivery lands on a working branch in the user's own clone
     * and can be undone there; a push cannot, and the two should not share one confirmation. Everything here
     * is validated before git is allowed near the network.
     */
    public PushResult push(PushOptions options) {
        RepoEntry e = entry(options.repo());
        HostGit git = gitIn(e);

        String branch = options.branch() == null ? "" : options.branch().strip();
        if (branch.isEmpty()) {
            throw new SandboxException(ErrorCode.INVALID_ARGUMENT, "A branch to push is required", Map.of("repo", options.repo()));
        }
        if (!git.isValidBranchName(branch)) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED, "'" + branch + "' is not a valid branch name",
                    Map.of("repo", options.repo(), "branch", branch, "code", "INVALID_BRANCH"));
        }
        if (!git.branchExists(branch)) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED, "'" + branch + "' is not a branch in " + e.path(),
                    Map.of("repo", options.repo(), "branch", branch, "code", "NO_SUCH_BRANCH"));
        }

        String remote = options.remote().map(String::strip).filter(s -> !s.isEmpty()).orElseGet(git::remoteName);
        String url = remote == null ? null : git.remoteUrl(remote);
        if (remote == null || url == null) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                    remote == null ? e.path() + " has no remote to push to" : "'" + remote + "' is not a remote of " + e.path(),
                    Map.of("repo", options.repo(), "code", "NO_REMOTE"));
        }

        requireUnprotected(git, options.repo(), remote, branch);

        List<String> unmerged = git.unmergedFiles();
        if (!unmerged.isEmpty()) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                    e.path() + " has files left in a conflict; resolve them before pushing",
                    Map.of("repo", options.repo(), "files", unmerged, "code", "UNMERGED_FILES"));
        }

        boolean created = !git.refExists("refs/remotes/" + remote + "/" + branch);
        int commits = git.unpushedCommits(branch, remote).size();

        Runner.Result r = git.push(remote, branch, options.setUpstream(), options.forceWithLease(), options.dryRun());
        if (!r.success()) {
            throw new SandboxException(ErrorCode.EXTERNAL_COMMAND_FAILED,
                    "Pushing " + branch + " to " + remote + " failed: " + r.stderr().strip(),
                    Map.of("repo", options.repo(), "remote", remote, "branch", branch,
                            "code", HostGit.needsCredentials(r) ? "CREDENTIALS_REQUIRED" : "PUSH_REJECTED",
                            "stderr", r.stderr(), "stdout", r.stdout()));
        }
        return new PushResult(options.repo(), remote, url, branch, remote + "/" + branch,
                commits, created, commits == 0 && !created, options.dryRun());
    }

    /**
     * Refuses a push whose target ref on the remote is protected: the branches the profile lists, and the
     * remote's own default branch whether it is listed or not. The branch name is only half of it — what
     * matters is the ref the remote ends up with, which is why {@link HostGit#push} derives the refspec from
     * this same validated name instead of taking one from the caller.
     */
    private void requireUnprotected(HostGit git, String repo, String remote, String branch) {
        String reason = null;
        if (sandbox.profile().git().protectedBranches().contains(branch)) reason = "PROTECTED_BRANCH";
        if (reason == null && branch.equals(git.defaultBranch(remote))) reason = "DEFAULT_BRANCH";
        if (reason == null) return;
        throw new SandboxException(ErrorCode.VALIDATION_FAILED,
                "'" + branch + "' is protected on " + remote + "; deliveries are pushed to a working branch",
                Map.of("repo", repo, "remote", remote, "branch", branch, "code", "PROTECTED_REF", "reason", reason));
    }

    private HostGit gitIn(RepoEntry entry) {
        HostGit git = new HostGit(sandbox.runner(), entry.path());
        if (!git.isGitRepo()) {
            throw new SandboxException(ErrorCode.VALIDATION_FAILED, entry.path() + " is not a git repository",
                    Map.of("repo", entry.name(), "path", entry.path().toString(), "code", "NOT_A_GIT_REPO"));
        }
        return git;
    }

    private HostStatus status(RepoEntry entry, boolean fetch, int logLimit) {
        HostGit git = new HostGit(sandbox.runner(), entry.path());
        String path = entry.path().toString();
        if (!git.isGitRepo()) {
            return HostStatus.notAGitRepo(entry.name(), path);
        }
        List<String> notices = new ArrayList<>();

        String branch = git.currentBranch();
        if (branch == null) notices.add("DETACHED_HEAD");

        String remoteName = git.remoteName();
        HostStatus.Remote remote = remoteName == null ? null
                : new HostStatus.Remote(remoteName, git.remoteUrl(remoteName));
        if (remoteName == null) {
            notices.add("NO_REMOTE");
        } else if (fetch) {
            Runner.Result r = git.fetch(remoteName);
            if (!r.success()) notices.add(HostGit.needsCredentials(r) ? "CREDENTIALS_REQUIRED" : "FETCH_FAILED");
        }

        String defaultBranch = remoteName == null ? null : git.defaultBranch(remoteName);
        String upstreamRef = branch == null ? null : git.upstreamOf(branch);
        if (branch != null && remoteName != null && upstreamRef == null) notices.add("NO_UPSTREAM");

        HostStatus.Divergence upstream = divergence(git, branch, upstreamRef);
        HostStatus.Divergence base = defaultBranch == null ? null
                : divergence(git, branch, remoteName + "/" + defaultBranch);

        List<HostStatus.Stash> stashes = new ArrayList<>();
        for (HostGit.StashEntry s : git.stashList()) {
            boolean fromLyngvi = HostGit.isLyngviStash(s.message());
            stashes.add(new HostStatus.Stash(s.ref(), s.message(), fromLyngvi));
        }
        if (stashes.stream().anyMatch(HostStatus.Stash::fromLyngvi)) notices.add("LYNGVI_STASH");

        int[] c = git.workingTreeCounts();
        HostStatus.WorkingTree worktree = new HostStatus.WorkingTree(c[0], c[1], c[2], c[3]);
        if (worktree.unmerged() > 0) notices.add("UNMERGED_FILES");

        List<HostCommit> commits = branch == null ? List.of()
                : commits(git, entry.name(), branch, remoteName, logLimit);

        boolean isProtected = branch != null
                && (sandbox.profile().git().protectedBranches().contains(branch) || branch.equals(defaultBranch));
        return new HostStatus(entry.name(), path, true, branch, defaultBranch, isProtected, remote, upstream, base,
                git.fetchedAt(), worktree, stashes, commits, notices);
    }

    private static HostStatus.Divergence divergence(HostGit git, String branch, String ref) {
        if (branch == null || ref == null) return null;
        int[] ab = git.aheadBehind(branch, ref);
        return ab == null ? null : new HostStatus.Divergence(ref, ab[0], ab[1]);
    }

    /**
     * The branch's commits, each marked with whether it has left this machine and whether a delivery made it.
     *
     * <p>Without a remote nothing counts as pushed: there is then nowhere a commit could have gone, and
     * claiming otherwise is the wrong way to be wrong about something the user cannot undo.
     */
    private List<HostCommit> commits(HostGit git, String repo, String branch, String remote, int limit) {
        Set<String> unpushed = remote == null ? Set.of() : git.unpushedCommits(branch, remote);
        Map<String, Delivered> delivered = deliveries(repo);
        List<HostCommit> out = new ArrayList<>();
        for (HostGit.LogEntry e : git.log(branch, limit)) {
            boolean pushed = remote != null && !unpushed.contains(e.sha());
            HostCommit commit = HostCommit.of(e.sha(), e.author(), e.at(), e.subject(), pushed);
            Delivered d = delivered.get(e.sha());
            out.add(d == null ? commit : commit.deliveredBy(d.conversationId(), d.index()));
        }
        return List.copyOf(out);
    }

    private record Delivered(String conversationId, int index) {}

    /** Which conversation delivered which host commit, for one repository. */
    private Map<String, Delivered> deliveries(String repo) {
        Map<String, Delivered> out = new HashMap<>();
        for (Conversation c : store.list()) {
            List<Conversation.Delivery> ds = c.deliveries();
            for (int i = 0; i < ds.size(); i++) {
                Conversation.DeliveryRepo d = ds.get(i).repos().get(repo);
                if (d != null && d.hostCommit() != null && !d.hostCommit().isBlank()) {
                    out.put(d.hostCommit(), new Delivered(c.id(), i));
                }
            }
        }
        return out;
    }

    private RepoEntry entry(String repo) {
        return sandbox.config().repo(repo).orElseThrow(() -> new SandboxException(ErrorCode.VALIDATION_FAILED,
                "Repository '" + repo + "' is not registered", Map.of("repo", repo, "code", "UNKNOWN_REPO")));
    }
}
