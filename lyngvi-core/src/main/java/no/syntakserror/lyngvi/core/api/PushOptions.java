package no.syntakserror.lyngvi.core.api;

import java.util.Optional;

/**
 * Arguments of a push from the user's own machine.
 *
 * <p>There is deliberately no refspec here, and no {@code force}. The refspec is built inside
 * {@link no.syntakserror.lyngvi.core.delivery.HostGit#push} from {@code branch} alone, so no caller can
 * name a target ref of its own — {@code HEAD:main} would walk straight past a check on the local branch
 * name and make the protected-branch rule a formality. Force is only available as
 * {@code --force-with-lease}, and only when the caller asks for it explicitly.
 *
 * @param remote         the remote to push to; empty means the repository's own ({@code origin} when it has one)
 * @param setUpstream    record the remote branch as this branch's upstream
 * @param forceWithLease overwrite the remote branch, but only if it is still where this machine last saw it
 * @param dryRun         ask git what it would do, change nothing
 */
public record PushOptions(String repo, String branch, Optional<String> remote, boolean setUpstream,
                          boolean forceWithLease, boolean dryRun) {

    /** The ordinary case: push this branch to its repository's remote and start tracking it. */
    public static PushOptions of(String repo, String branch) {
        return new PushOptions(repo, branch, Optional.empty(), true, false, false);
    }
}
