package no.syntakserror.lyngvi.core.contract;

/**
 * One commit on a host branch, as the «On your machine» view shows it.
 *
 * <p>{@code fromDelivery} is what makes the view readable: a branch holds the sandbox's deliveries and the
 * user's own commits side by side, and only the delivery records can tell them apart. Every {@code apply}
 * stores the commit it made ({@code Conversation.Delivery.repos().hostCommit()}), so the match is exact
 * rather than guessed from the commit message or the committer.
 *
 * @param pushed         reachable from the branch's remote-tracking ref, so it has left this machine
 * @param deliveryIndex  index into the conversation's deliveries; null unless {@code fromDelivery}
 * @param conversationId the conversation that delivered it; null unless {@code fromDelivery}
 */
public record HostCommit(String sha, String shortSha, String subject, String author, long at,
                         boolean pushed, boolean fromDelivery, Integer deliveryIndex, String conversationId) {

    public static HostCommit of(String sha, String author, long at, String subject, boolean pushed) {
        return new HostCommit(sha, sha.length() > 8 ? sha.substring(0, 8) : sha, subject, author, at, pushed,
                false, null, null);
    }

    public HostCommit deliveredBy(String conversationId, int deliveryIndex) {
        return new HostCommit(sha, shortSha, subject, author, at, pushed, true, deliveryIndex, conversationId);
    }
}
