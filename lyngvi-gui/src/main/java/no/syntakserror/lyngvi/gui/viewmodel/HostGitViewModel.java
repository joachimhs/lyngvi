package no.syntakserror.lyngvi.gui.viewmodel;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import no.syntakserror.lyngvi.core.api.PushOptions;
import no.syntakserror.lyngvi.core.contract.HostChange;
import no.syntakserror.lyngvi.core.contract.HostCommit;
import no.syntakserror.lyngvi.core.contract.HostCommitResult;
import no.syntakserror.lyngvi.core.contract.HostStatus;
import no.syntakserror.lyngvi.core.contract.PushResult;

/**
 * «On your machine»: the registered repositories as they stand in the user's own clones.
 *
 * <p>Per sandbox, not per conversation — a repository has one branch and one remote however many
 * conversations deliver into it. The conversation-scoped question the chat strip asks is answered from the
 * same data: {@link #commitsOn} takes the branch a delivery went to, which works whatever the repository
 * happens to have checked out right now.
 *
 * <p>Nothing here reaches the network unless it is asked to: only {@code fetch = true} does.
 */
public final class HostGitViewModel extends BaseViewModel {

    /** How many commits a page or a strip reads at a time. */
    private static final int LOG_LIMIT = 50;

    private final ObservableList<HostStatus> repos = FXCollections.observableArrayList();

    public HostGitViewModel(SandboxContext ctx, Async async, AppLog log) {
        super(ctx, async, log);
    }

    public ObservableList<HostStatus> repos() {
        return repos;
    }

    public void clear() {
        repos.clear();
    }

    /** Every registered repository. With {@code fetch}, updates the remote-tracking refs first. */
    public void refresh(boolean fetch) {
        if (!ctx.isOpen()) {
            repos.clear();
            return;
        }
        call(() -> sandbox().hostGitService().status(fetch), list -> {
            repos.setAll(list);
            if (fetch) log.info("fetched " + list.size() + " repositor" + (list.size() == 1 ? "y" : "ies"));
        });
    }

    public void status(String repo, boolean fetch, Consumer<HostStatus> onResult) {
        call(() -> sandbox().hostGitService().status(repo, fetch), onResult);
    }

    /** How many commits each registered repository holds on its current branch, keyed by repository name. */
    public void commitCounts(Consumer<Map<String, Integer>> onResult) {
        call(() -> sandbox().hostGitService().commitCounts(), onResult);
    }

    /** The commits of one branch in one repository; the checked-out branch when none is given. */
    public void commitsOn(String repo, Optional<String> branch, Consumer<List<HostCommit>> onResult) {
        call(() -> sandbox().hostGitService().log(repo, branch, LOG_LIMIT), onResult);
    }

    /**
     * The commits of one branch across several repositories, keyed by repository and in the order given.
     *
     * <p>A repository where that branch does not exist is left out rather than reported as an error: a
     * delivery can have gone to one repository of a conversation and not another, and a strip that refuses
     * to say anything because of the second one would be useless.
     */
    public void commitsOn(List<String> repoNames, String branch, Consumer<Map<String, List<HostCommit>>> onResult) {
        call(() -> {
            Map<String, List<HostCommit>> out = new LinkedHashMap<>();
            for (String repo : repoNames) {
                try {
                    out.put(repo, sandbox().hostGitService().log(repo, Optional.of(branch), LOG_LIMIT));
                } catch (RuntimeException e) {
                    log.warn(repo + ": " + e.getMessage());
                }
            }
            return out;
        }, onResult);
    }

    /** Everything that differs from {@code HEAD} in one repository: the candidates for its next commit. */
    public void changes(String repo, Consumer<List<HostChange>> onResult) {
        call(() -> sandbox().hostGitService().changes(repo), onResult);
    }

    /** The unified diff of one path, for the pane beside the list. */
    public void diff(String repo, String path, boolean untracked, Consumer<String> onResult) {
        call(() -> sandbox().hostGitService().diff(repo, path, untracked), onResult);
    }

    /**
     * Commits the chosen paths in the user's own clone. Local and undoable there, unlike a push — so this
     * one does not ask by itself; the view asks only when the branch is one the sandbox protects.
     */
    public void commit(String repo, String message, List<String> paths,
                       Consumer<HostCommitResult> onResult, Consumer<Throwable> onError) {
        call(() -> sandbox().hostGitService().commit(repo, message, paths), r -> {
            log.info("committed " + r.files() + " file(s) to " + r.branch() + " in " + r.repo() + " (" + r.sha() + ")");
            onResult.accept(r);
        }, onError);
    }

    /**
     * Sends one branch to its remote. The one call in the GUI that puts something outside the user's machine,
     * so the view asks before it gets here — never a remembered choice.
     */
    public void push(PushOptions options, Consumer<PushResult> onResult, Consumer<Throwable> onError) {
        call(() -> sandbox().hostGitService().push(options), r -> {
            log.info("pushed " + r.branch() + " to " + r.remoteRef() + " (" + r.commits() + " commits)");
            onResult.accept(r);
        }, onError);
    }
}
