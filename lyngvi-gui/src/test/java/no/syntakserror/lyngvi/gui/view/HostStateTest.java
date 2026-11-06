package no.syntakserror.lyngvi.gui.view;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import no.syntakserror.lyngvi.core.contract.HostCommit;
import org.junit.jupiter.api.Test;

/** The right-hand half of the strip: what this conversation delivered, and what of it has left the machine. */
class HostStateTest {

    private static final String MINE = "conv-1";
    private static final String THEIRS = "conv-2";

    private static HostCommit own(String sha, boolean pushed) {
        return HostCommit.of(sha, "someone", 1_000L, "their own commit", pushed);
    }

    private static HostCommit delivered(String sha, boolean pushed, String conversationId) {
        return HostCommit.of(sha, "lyngvi", 1_000L, "Fix login", pushed).deliveredBy(conversationId, 0);
    }

    @Test
    void countsOnlyTheCommitsThisConversationDelivered() {
        Map<String, List<HostCommit>> commits = Map.of("api", List.of(
                delivered("a1", false, MINE),
                delivered("a2", true, MINE),
                delivered("a3", false, THEIRS),
                own("a4", false)));

        HostState s = HostState.of("agent/fix-login", commits, MINE);

        assertThat(s.branch()).isEqualTo("agent/fix-login");
        assertThat(s.repos()).isEqualTo(1);
        assertThat(s.delivered()).isEqualTo(2);
        assertThat(s.unpushed()).isEqualTo(1);
        assertThat(s.canPush()).isTrue();
        assertThat(s.isEmpty()).isFalse();
    }

    @Test
    void sumsAcrossTheRepositoriesABranchExistsIn() {
        Map<String, List<HostCommit>> commits = new java.util.LinkedHashMap<>();
        commits.put("api", List.of(delivered("a1", false, MINE)));
        commits.put("web", List.of(delivered("b1", false, MINE), delivered("b2", true, MINE)));

        HostState s = HostState.of("agent/fix-login", commits, MINE);

        assertThat(s.repos()).isEqualTo(2);
        assertThat(s.delivered()).isEqualTo(3);
        assertThat(s.unpushed()).isEqualTo(2);
    }

    @Test
    void everythingPushedMeansNothingToPush() {
        HostState s = HostState.of("agent/fix-login", Map.of("api", List.of(delivered("a1", true, MINE))), MINE);

        assertThat(s.delivered()).isEqualTo(1);
        assertThat(s.unpushed()).isZero();
        assertThat(s.canPush()).isFalse();
    }

    @Test
    void withoutARemoteThereIsNothingToPushTo() {
        HostState s = HostState.of("agent/fix-login", Map.of("api", List.of(delivered("a1", false, MINE))), MINE)
                .withoutRemote();

        assertThat(s.unpushed()).isEqualTo(1);
        assertThat(s.canPush()).isFalse();
    }

    @Test
    void noBranchNoRepositoriesAndNoCommitsAllMeanNothingHasBeenDelivered() {
        assertThat(HostState.of(null, Map.of("api", List.of(own("a1", true))), MINE).isEmpty()).isTrue();
        assertThat(HostState.of("agent/x", Map.of(), MINE).isEmpty()).isTrue();
        assertThat(HostState.of("agent/x", null, MINE).isEmpty()).isTrue();
        assertThat(HostState.NONE.canPush()).isFalse();
        // A branch that exists but holds none of this conversation's work: something to look at, nothing to push.
        HostState foreign = HostState.of("agent/x", Map.of("api", List.of(own("a1", false))), MINE);
        assertThat(foreign.isEmpty()).isFalse();
        assertThat(foreign.delivered()).isZero();
        assertThat(foreign.canPush()).isFalse();
    }

    /**
     * The list a push actually walks. A delivery can have gone to one repository of a conversation and not
     * another, and asking git for a branch a repository has never heard of fails the whole run — after the
     * user has already confirmed the push.
     */
    @Test
    void onlyTheRepositoriesWithUnpushedDeliveredCommitsArePushed() {
        Map<String, List<HostCommit>> commits = new java.util.LinkedHashMap<>();
        commits.put("api", List.of(delivered("a1", false, MINE)));
        commits.put("web", List.of(delivered("b1", true, MINE)));
        commits.put("docs", List.of(own("c1", false)));
        commits.put("other", List.of(delivered("d1", false, THEIRS)));

        assertThat(HostState.reposToPush(commits, MINE)).containsExactly("api");
        assertThat(HostState.reposToPush(Map.of(), MINE)).isEmpty();
        assertThat(HostState.reposToPush(null, MINE)).isEmpty();
    }
}
