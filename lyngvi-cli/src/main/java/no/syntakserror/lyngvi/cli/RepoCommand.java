package no.syntakserror.lyngvi.cli;

import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import no.syntakserror.lyngvi.core.api.ErrorCode;
import no.syntakserror.lyngvi.core.api.HostGitService;
import no.syntakserror.lyngvi.core.api.PushOptions;
import no.syntakserror.lyngvi.core.api.Sandbox;
import no.syntakserror.lyngvi.core.api.SandboxException;
import no.syntakserror.lyngvi.core.config.History;
import no.syntakserror.lyngvi.core.config.RepoEntry;
import no.syntakserror.lyngvi.core.contract.HostCommit;
import no.syntakserror.lyngvi.core.contract.HostStatus;
import no.syntakserror.lyngvi.core.contract.PushResult;
import no.syntakserror.lyngvi.core.contract.RepoInfo;
import no.syntakserror.lyngvi.core.i18n.Messages;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.ParentCommand;

/** {@code lyngvi repo list|add|remove|status|log|push}. */
@Command(name = "repo", description = "Manage registered repositories.",
        subcommands = {RepoCommand.ListCommand.class, RepoCommand.AddCommand.class, RepoCommand.RemoveCommand.class,
                RepoCommand.StatusCommand.class, RepoCommand.LogCommand.class, RepoCommand.PushCommand.class})
final class RepoCommand implements Callable<Integer> {

    @ParentCommand
    private Main main;

    Main main() {
        return main;
    }

    @Override
    public Integer call() {
        return new ListCommand(this).call();
    }

    /** JSON payload of {@code repo list}. */
    record RepoList(List<RepoInfo> repos) {}

    @Command(name = "list", description = "List registered repositories.")
    static final class ListCommand implements Callable<Integer> {
        @ParentCommand
        private RepoCommand parent;

        ListCommand() {}

        ListCommand(RepoCommand parent) {
            this.parent = parent;
        }

        @Override
        public Integer call() {
            Context ctx = parent.main().context();
            Sandbox sandbox = ctx.open();
            List<RepoInfo> repos = sandbox.configService().repos().stream().map(RepoInfo::of).toList();
            if (ctx.json()) {
                ctx.printJson(new RepoList(repos));
                return 0;
            }
            Messages m = ctx.messages(sandbox);
            if (repos.isEmpty()) {
                ctx.out().println(m.get("repo.list.empty"));
                return 0;
            }
            ctx.out().println(m.get("repo.list.header"));
            for (RepoInfo r : repos) {
                ctx.out().println(m.get("status.repo", r.path(), r.name()) + (r.history() == null ? "" : " (history=" + r.history() + ")"));
            }
            return 0;
        }
    }

    @Command(name = "add", description = "Register a repository.")
    static final class AddCommand implements Callable<Integer> {
        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<path>", description = "Path to a git work tree on this machine.")
        private Path path;

        @Option(names = "--name", paramLabel = "<name>", description = "Mount name under /work (default: the directory name).")
        private String name;

        @Option(names = "--history", paramLabel = "<none|shallow|full>", description = "Override the profile's copy.history for this repository.")
        private String history;

        @Override
        public Integer call() {
            Context ctx = parent.main().context();
            Sandbox sandbox = ctx.open();
            Optional<History> h;
            try {
                h = Optional.ofNullable(history).map(History::parse);
            } catch (IllegalArgumentException e) {
                throw new SandboxException(ErrorCode.INVALID_ARGUMENT, e.getMessage());
            }
            RepoEntry added = sandbox.configService().addRepo(path, Optional.ofNullable(name), h);
            if (ctx.json()) {
                ctx.printJson(RepoInfo.of(added));
            } else {
                ctx.out().println(ctx.messages(sandbox).get("repo.added", added.path(), added.name()));
            }
            return 0;
        }
    }

    /** JSON payload of {@code repo status}. */
    record HostReport(List<HostStatus> repos) {}

    /** JSON payload of {@code repo log}. */
    record HostLog(String repo, String branch, List<HostCommit> commits) {}

    @Command(name = "status", description = "What the registered repositories look like on your machine: branch, remote, what is not pushed.")
    static final class StatusCommand implements Callable<Integer> {
        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", arity = "0..1", paramLabel = "<name>", description = "One repository; default: all of them.")
        private String repo;

        @Option(names = "--fetch", description = "Update the remote-tracking refs first (reaches the network).")
        private boolean fetch;

        @Override
        public Integer call() {
            Context ctx = parent.main().context();
            Sandbox sandbox = ctx.open();
            HostGitService hostGit = sandbox.hostGitService();
            List<HostStatus> repos = repo == null ? hostGit.status(fetch) : List.of(hostGit.status(repo, fetch));
            if (ctx.json()) {
                ctx.printJson(new HostReport(repos));
                return 0;
            }
            Messages m = ctx.messages(sandbox);
            ctx.out().println(m.get("repo.machine.header"));
            for (HostStatus s : repos) {
                print(ctx, m, s);
            }
            return 0;
        }

        private static void print(Context ctx, Messages m, HostStatus s) {
            ctx.out().println(m.get("repo.machine.repo", s.repo(), s.path()));
            if (!s.isGit()) {
                ctx.out().println(m.get("repo.machine.notrepo"));
                return;
            }
            ctx.out().println(s.branch() == null ? m.get("repo.machine.detached") : m.get("repo.machine.branch", s.branch()));
            ctx.out().println(s.remote() == null ? m.get("repo.machine.noremote")
                    : m.get("repo.machine.remote", s.remote().name(), s.remote().url()));
            if (s.upstream() != null) {
                ctx.out().println(s.upstream().ahead() == 0
                        ? m.get("repo.machine.insync", s.upstream().ref())
                        : m.get("repo.machine.unpushed", s.upstream().ahead(), s.upstream().ref()));
            }
            if (s.base() != null && (s.upstream() == null || !s.base().ref().equals(s.upstream().ref()))) {
                ctx.out().println(m.get("repo.machine.divergence", s.base().ref(), s.base().ahead(), s.base().behind()));
            }
            ctx.out().println(s.worktree().isClean() ? m.get("repo.machine.clean")
                    : m.get("repo.machine.worktree", s.worktree().changed(), s.worktree().staged(), s.worktree().untracked()));
            ctx.out().println(s.fetchedAt() == null ? m.get("repo.machine.neverfetched")
                    : m.get("repo.machine.fetched", TIME.format(Instant.ofEpochMilli(s.fetchedAt()).atZone(ZoneId.systemDefault()))));
            for (String note : s.notices()) {
                ctx.out().println(m.get("repo.machine.note", m.get("repo.note." + note)));
            }
            if (!s.commits().isEmpty()) {
                ctx.out().println(m.get("repo.machine.commits", s.branch()));
                printCommits(ctx, m, s.commits());
            }
        }
    }

    @Command(name = "log", description = "The commits of one branch on your machine, newest first.")
    static final class LogCommand implements Callable<Integer> {
        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<name>")
        private String repo;

        @Option(names = "--branch", paramLabel = "<branch>", description = "Default: the checked-out branch.")
        private String branch;

        @Option(names = "--limit", paramLabel = "<n>", description = "How many commits (default: 30).")
        private int limit = HostGitService.DEFAULT_LOG_LIMIT;

        @Override
        public Integer call() {
            Context ctx = parent.main().context();
            Sandbox sandbox = ctx.open();
            List<HostCommit> commits = sandbox.hostGitService().log(repo, Optional.ofNullable(branch), limit);
            if (ctx.json()) {
                ctx.printJson(new HostLog(repo, branch, commits));
                return 0;
            }
            printCommits(ctx, ctx.messages(sandbox), commits);
            return 0;
        }
    }

    /**
     * {@code repo push}: the one command in Lyngvi that sends something off this machine.
     *
     * <p>Separate from {@code session apply} on purpose — a delivery lands in the user's own clone and can be
     * undone there, a push cannot — and {@code --force-with-lease} needs {@code --yes} on top of being asked for.
     */
    @Command(name = "push", description = "Push one branch to its remote. Protected branches and the remote's default branch are refused.")
    static final class PushCommand implements Callable<Integer> {
        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<name>")
        private String repo;

        @Option(names = "--branch", required = true, paramLabel = "<branch>", description = "The branch to push.")
        private String branch;

        @Option(names = "--remote", paramLabel = "<remote>", description = "Default: the repository's own remote.")
        private String remote;

        @Option(names = "--no-set-upstream", description = "Do not record the remote branch as this branch's upstream.")
        private boolean noSetUpstream;

        @Option(names = "--force-with-lease", description = "Overwrite the remote branch if it is still where this machine last saw it. Needs --yes.")
        private boolean forceWithLease;

        @Option(names = "--dry-run", description = "Ask git what it would do; send nothing.")
        private boolean dryRun;

        @Override
        public Integer call() {
            Context ctx = parent.main().context();
            Sandbox sandbox = ctx.open();
            Messages m = ctx.messages(sandbox);
            if (forceWithLease && !parent.main().global().yes) {
                throw new SandboxException(ErrorCode.VALIDATION_FAILED, m.get("repo.push.force.needsyes"),
                        java.util.Map.of("repo", repo, "branch", branch, "code", "CONFIRMATION_REQUIRED"));
            }
            PushResult r = sandbox.hostGitService().push(new PushOptions(repo, branch,
                    Optional.ofNullable(remote), !noSetUpstream, forceWithLease, dryRun));
            if (ctx.json()) {
                ctx.printJson(r);
                return 0;
            }
            if (r.dryRun()) {
                ctx.out().println(m.get("repo.push.dryrun", r.commits(), r.remoteRef()));
            } else if (r.upToDate()) {
                ctx.out().println(m.get("repo.push.uptodate", r.remoteRef()));
            } else if (r.created()) {
                ctx.out().println(m.get("repo.push.created", r.remoteRef(), r.url(), r.commits()));
            } else {
                ctx.out().println(m.get("repo.push.updated", r.commits(), r.remoteRef()));
            }
            return 0;
        }
    }

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    /** One line per commit, saying whether a delivery made it and whether it has left this machine. */
    private static void printCommits(Context ctx, Messages m, List<HostCommit> commits) {
        for (HostCommit c : commits) {
            String key = c.fromDelivery()
                    ? (c.pushed() ? "repo.machine.commit.delivered" : "repo.machine.commit.both")
                    : (c.pushed() ? "repo.machine.commit" : "repo.machine.commit.unpushed");
            ctx.out().println(m.get(key, c.shortSha(), c.subject()));
        }
    }

    @Command(name = "remove", description = "Remove a registered repository (by name or path).")
    static final class RemoveCommand implements Callable<Integer> {
        @ParentCommand
        private RepoCommand parent;

        @Parameters(index = "0", paramLabel = "<name|path>")
        private String repo;

        @Override
        public Integer call() {
            Context ctx = parent.main().context();
            Sandbox sandbox = ctx.open();
            RepoEntry removed = sandbox.configService().removeRepo(repo);
            if (ctx.json()) {
                ctx.printJson(RepoInfo.of(removed));
            } else {
                ctx.out().println(ctx.messages(sandbox).get("repo.removed", removed.path()));
            }
            return 0;
        }
    }
}
