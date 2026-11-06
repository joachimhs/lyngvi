package no.syntakserror.lyngvi.core.contract;

/**
 * A commit made in a repository on the user's own machine.
 *
 * @param sha   the commit; null when the selected paths held nothing to commit
 * @param files how many paths went into it
 */
public record HostCommitResult(String repo, String branch, String sha, int files) {}
