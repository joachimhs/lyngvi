package no.syntakserror.lyngvi.gui.view;

import java.util.List;
import java.util.Map;
import no.syntakserror.lyngvi.core.contract.HostCommit;

/**
 * What a conversation's delivery branch looks like on the user's machine, counted for the right-hand side of
 * the strip above the composer.
 *
 * <p>The strip's whole job is to make the two sides of a delivery impossible to confuse: the left box counts
 * what the agent changed <em>in the sandbox</em>, this counts what has landed <em>on your machine</em> and
 * what of it has left the machine. They are deliberately different numbers of different things —
 * {@link PendingChanges} is files, this is commits — and the strip says which is which.
 *
 * @param repos     repositories that have this branch
 * @param delivered commits on it that this conversation delivered
 * @param unpushed  of those commits, how many the remote does not have
 * @param noRemote  no repository with this branch has a remote, so pushing is not a possibility
 */
public record HostState(String branch, int repos, int delivered, int unpushed, boolean noRemote) {

    public static final HostState NONE = new HostState(null, 0, 0, 0, false);

    /** Nothing has been delivered yet, so there is nothing to say about the far side. */
    public boolean isEmpty() {
        return branch == null || repos == 0;
    }

    public boolean canPush() {
        return !isEmpty() && unpushed > 0 && !noRemote;
    }

    /**
     * Counts the commits of one branch across a conversation's repositories.
     *
     * <p>Only the commits this conversation delivered are counted. A branch can hold the user's own commits
     * and another conversation's as well, and claiming those would make the strip say that work is waiting
     * which this conversation never produced.
     */
    public static HostState of(String branch, Map<String, List<HostCommit>> commitsPerRepo, String conversationId) {
        if (branch == null || branch.isBlank() || commitsPerRepo == null || commitsPerRepo.isEmpty()) return NONE;
        int repos = 0;
        int delivered = 0;
        int unpushed = 0;
        for (List<HostCommit> commits : commitsPerRepo.values()) {
            if (commits == null) continue;
            repos++;
            for (HostCommit c : commits) {
                if (!c.fromDelivery() || !conversationId.equals(c.conversationId())) continue;
                delivered++;
                if (!c.pushed()) unpushed++;
            }
        }
        if (repos == 0) return NONE;
        return new HostState(branch, repos, delivered, unpushed, false);
    }

    /** The same counts, with pushing ruled out because no repository involved has a remote. */
    public HostState withoutRemote() {
        return isEmpty() ? this : new HostState(branch, repos, delivered, unpushed, true);
    }

    /**
     * The repositories a push from the strip would actually affect: the ones holding commits this conversation
     * delivered which the remote does not have.
     *
     * <p>Not simply «the conversation's repositories»: a delivery can have gone to one of them and not the
     * others, and asking git to push a branch a repository has never heard of fails the whole run on the
     * first one — after the user has confirmed a push, which is the worst possible moment to stop.
     */
    public static List<String> reposToPush(Map<String, List<HostCommit>> commitsPerRepo, String conversationId) {
        if (commitsPerRepo == null) return List.of();
        return commitsPerRepo.entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue().stream()
                        .anyMatch(c -> c.fromDelivery() && conversationId.equals(c.conversationId()) && !c.pushed()))
                .map(Map.Entry::getKey)
                .toList();
    }
}
