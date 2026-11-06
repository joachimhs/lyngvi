package no.syntakserror.lyngvi.core.contract;

/**
 * What a push did. The step that leaves the user's machine, so it reports exactly where the commits went:
 * the remote, its URL, and the ref on the other side.
 *
 * @param commits  commits the remote did not have before this push
 * @param created  the remote had no such branch; this push created it
 * @param upToDate the remote already had everything; nothing was sent
 * @param dryRun   git was asked what it would do and nothing was sent
 */
public record PushResult(String repo, String remote, String url, String branch, String remoteRef,
                         int commits, boolean created, boolean upToDate, boolean dryRun) {}
