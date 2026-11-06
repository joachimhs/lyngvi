package no.syntakserror.lyngvi.core.contract;

import java.util.List;

/**
 * One registered repository on the user's own machine: the other end of a delivery.
 *
 * <p>This is deliberately a different shape from {@link ReviewResult}, which describes the working copy
 * <em>in the sandbox</em>. The two views answer different questions — «what did the agent do?» against
 * «what do I have, and what has left this machine?» — and nothing in the product should make them look
 * alike. The vocabulary follows: «in the sandbox» for one, «on your machine» for this one.
 *
 * <p>Every field is filled from a read-only git command, so a status call never changes the user's
 * repository. {@code notices} carries stable codes rather than sentences ({@code NOT_A_GIT_REPO},
 * {@code DETACHED_HEAD}, {@code NO_REMOTE}, {@code NO_UPSTREAM}, {@code FETCH_FAILED},
 * {@code CREDENTIALS_REQUIRED}, {@code LYNGVI_STASH}, {@code UNMERGED_FILES}) so both front-ends can
 * phrase them in the user's language.
 *
 * @param isGit     false when the registered path is not (or no longer) a git repository; everything below is then empty
 * @param branch    the checked-out branch; null on a detached HEAD
 * @param protectedBranch the branch is one this sandbox protects, so a delivery would be refused on it
 * @param upstream  divergence from the branch's tracking ref — this is what «not pushed» means
 * @param base      divergence from the remote's default branch — this is what «behind main» means
 * @param fetchedAt when this repository last fetched, from {@code FETCH_HEAD}; null when it never has
 */
public record HostStatus(String repo, String path, boolean isGit, String branch, String defaultBranch,
                         boolean protectedBranch, Remote remote, Divergence upstream, Divergence base, Long fetchedAt,
                         WorkingTree worktree, List<Stash> stashes, List<HostCommit> commits,
                         List<String> notices) {

    /** The remote a status or a push uses: {@code origin} when it exists, otherwise the first one. */
    public record Remote(String name, String url) {}

    /** Commits {@code ref} is missing from the branch, and commits the branch is missing from {@code ref}. */
    public record Divergence(String ref, int ahead, int behind) {

        public boolean inSync() {
            return ahead == 0 && behind == 0;
        }
    }

    public record WorkingTree(int changed, int staged, int unmerged, int untracked) {

        public static final WorkingTree CLEAN = new WorkingTree(0, 0, 0, 0);

        public boolean isClean() {
            return changed == 0 && staged == 0 && unmerged == 0 && untracked == 0;
        }
    }

    /**
     * A stash entry. {@code fromLyngvi} marks the ones a delivery left behind: {@code apply} stashes the
     * user's dirty state when git will not carry it across a branch switch, and when the pop afterwards
     * conflicts the entry stays. Today that is a notice in the apply result, seen once and then gone —
     * here it is state the view keeps showing until the user deals with it.
     */
    public record Stash(String ref, String message, boolean fromLyngvi) {}

    /** A registered path that git does not recognise; the view says so rather than showing an empty branch. */
    public static HostStatus notAGitRepo(String repo, String path) {
        return new HostStatus(repo, path, false, null, null, false, null, null, null, null,
                WorkingTree.CLEAN, List.of(), List.of(), List.of("NOT_A_GIT_REPO"));
    }

    public HostStatus {
        stashes = List.copyOf(stashes);
        commits = List.copyOf(commits);
        notices = List.copyOf(notices);
    }
}
