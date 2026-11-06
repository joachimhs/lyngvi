package no.syntakserror.lyngvi.core.contract;

/**
 * One file that differs from {@code HEAD} in a repository on the user's own machine: a candidate for the
 * next commit there.
 *
 * <p>Deliberately not {@link FileChange}, which describes a file in a <em>delivery</em> — classified into
 * apply/hold/reject by the sandbox's policy, with a patch behind it. Nothing is classified here: this is the
 * user's own working tree, and what they commit from it is their decision. Keeping the two records apart
 * keeps the two sides of a delivery apart in the code as well as on the screen.
 *
 * @param status      {@code modified}, {@code added}, {@code deleted} or {@code renamed}
 * @param staged      the change is in the index already, as {@code apply --mode stage} leaves it
 * @param untracked   git does not know the file yet; committing it adds it
 * @param renamedFrom the previous path, or null
 */
public record HostChange(String path, String status, boolean staged, boolean untracked, String renamedFrom) {}
