package no.syntakserror.lyngvi.gui.view;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.ResourceBundle;
import java.util.Set;
import javafx.beans.property.SimpleStringProperty;
import javafx.fxml.FXML;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import no.syntakserror.lyngvi.core.api.PushOptions;
import no.syntakserror.lyngvi.core.contract.HostChange;
import no.syntakserror.lyngvi.core.contract.HostCommit;
import no.syntakserror.lyngvi.core.contract.HostStatus;
import no.syntakserror.lyngvi.core.i18n.Messages;
import no.syntakserror.lyngvi.gui.Services;
import no.syntakserror.lyngvi.gui.viewmodel.Errors;

/**
 * «On your machine» ({@code host.fxml}): the user's own clones, the far side of a delivery.
 *
 * <p>Per sandbox rather than per conversation — a repository has one branch, one remote and one working tree
 * however many conversations deliver into it. The conversation-scoped question the chat strip asks is
 * answered from the same data; this page is where the strip's «Show…» lands.
 *
 * <p>Nothing here reaches the network unless it is asked to: only «Fetch» does.
 */
public final class HostController {

    private final Services s;
    private final Stage stage;
    private final ResourceBundle b;
    private final Messages m;
    private Dialogs dialogs;

    @FXML private Button refreshButton;
    @FXML private Button fetchButton;
    @FXML private ComboBox<String> repoPicker;
    @FXML private Label pathLabel;
    @FXML private Label branchLabel;
    @FXML private Label protectedChip;
    @FXML private Label remoteLabel;
    @FXML private Label divergenceLabel;
    @FXML private Label fetchedLabel;
    @FXML private VBox notices;

    @FXML private TabPane tabs;
    @FXML private Tab changesTab;
    @FXML private Tab historyTab;
    @FXML private CheckBox selectAll;
    @FXML private Label changeCountLabel;
    @FXML private ListView<HostChange> changeList;
    @FXML private StackPane diffHolder;

    @FXML private TableView<HostCommit> commitTable;
    @FXML private TableColumn<HostCommit, String> shaColumn;
    @FXML private TableColumn<HostCommit, String> subjectColumn;
    @FXML private TableColumn<HostCommit, String> authorColumn;
    @FXML private TableColumn<HostCommit, String> whenColumn;
    @FXML private TableColumn<HostCommit, String> stateColumn;

    @FXML private VBox commitBox;
    @FXML private TextField summary;
    @FXML private TextArea description;
    @FXML private Button commitButton;
    @FXML private Label pushedLabel;
    @FXML private Button pushButton;

    /** The paths ticked for the next commit; everything new starts ticked, as a changes list should. */
    private final Set<String> selected = new LinkedHashSet<>();
    /** The repository on screen; null until a sandbox with repositories is open. */
    private HostStatus current;
    /** Bumped by every diff request, so a slow reply from an earlier one never overwrites a newer one. */
    private int diffGeneration;

    public HostController(Services services, Stage stage) {
        this.s = services;
        this.stage = stage;
        this.b = services.bundle();
        this.m = services.messages();
    }

    @FXML
    private void initialize() {
        dialogs = new Dialogs(b, stage);
        refreshButton.disableProperty().bind(s.hostGit().busyProperty());
        fetchButton.disableProperty().bind(s.hostGit().busyProperty());

        changeList.setCellFactory(v -> new ChangeCell());
        changeList.getSelectionModel().selectedItemProperty().addListener((o, a, c) -> showDiff(c));
        diffHolder.getChildren().setAll(placeholder("gui.host.changes.pick"));

        summary.textProperty().addListener((o, a, v) -> updateCommitButton());
        // The commit box belongs to the Changes tab, but lives below it so a short window cannot clip it.
        tabs.getSelectionModel().selectedItemProperty().addListener((o, a, tab) -> {
            boolean onChanges = tab == changesTab;
            commitBox.setVisible(onChanges);
            commitBox.setManaged(onChanges);
        });

        shaColumn.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().shortSha()));
        subjectColumn.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().subject()));
        authorColumn.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().author()));
        whenColumn.setCellValueFactory(c -> new SimpleStringProperty(age(c.getValue().at())));
        stateColumn.setCellValueFactory(c -> new SimpleStringProperty(marks(c.getValue())));
        commitTable.setPlaceholder(new Label(b.getString("gui.host.commits.none")));

        s.hostGit().repos().addListener((javafx.collections.ListChangeListener<HostStatus>) c -> fill());
        fill();
    }

    // ---- actions from the FXML ------------------------------------------------------------------------

    @FXML private void onRefresh() {
        s.hostGit().refresh(false);
    }

    @FXML private void onFetch() {
        s.hostGit().refresh(true);
    }

    @FXML private void onRepoChosen() {
        show(repoPicker.getValue());
    }

    @FXML private void onSelectAll() {
        selected.clear();
        if (selectAll.isSelected()) changeList.getItems().forEach(c -> selected.add(c.path()));
        changeList.refresh();
        updateCommitButton();
    }

    // ---- changes --------------------------------------------------------------------------------------

    /** One changed file: a tick for the next commit, the status badge, the name, and the directory beneath. */
    private final class ChangeCell extends ListCell<HostChange> {
        private final CheckBox tick = new CheckBox();

        @Override
        protected void updateItem(HostChange c, boolean empty) {
            super.updateItem(c, empty);
            setText(null);
            if (empty || c == null) {
                setGraphic(null);
                setTooltip(null);
                return;
            }
            tick.setSelected(selected.contains(c.path()));
            tick.setOnAction(e -> {
                if (tick.isSelected()) selected.add(c.path());
                else selected.remove(c.path());
                updateSelectAll();
                updateCommitButton();
            });
            Label name = new Label(name(c.path()));
            name.getStyleClass().add("diff-file-name");
            name.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(name, Priority.ALWAYS);
            HBox line = new HBox(6, tick, statusBadge(c), name);
            line.setAlignment(Pos.CENTER_LEFT);
            VBox box = new VBox(2, line);
            box.getStyleClass().add("diff-file-cell");
            String dir = directory(c.path());
            if (!dir.isEmpty()) {
                Label d = new Label(dir);
                d.getStyleClass().add("diff-file-dir");
                d.setTextOverrun(OverrunStyle.LEADING_ELLIPSIS);
                d.setMaxWidth(Double.MAX_VALUE);
                box.getChildren().add(d);
            }
            setGraphic(box);
            String tip = c.renamedFrom() == null ? c.path() : c.renamedFrom() + " → " + c.path();
            if (c.staged()) tip += "  (" + b.getString("gui.host.staged") + ")";
            setTooltip(new Tooltip(tip));
        }
    }

    /** The same badge the sandbox's diff uses, so a changed file looks like a changed file everywhere. */
    private static Label statusBadge(HostChange c) {
        return DiffArea.changeBadge(switch (c.status()) {
            case "added" -> DiffPaneBuilder.Change.ADDED;
            case "deleted" -> DiffPaneBuilder.Change.DELETED;
            case "renamed" -> DiffPaneBuilder.Change.RENAMED;
            default -> DiffPaneBuilder.Change.MODIFIED;
        });
    }

    private static String name(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private static String directory(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    private void showDiff(HostChange c) {
        int generation = ++diffGeneration;
        if (c == null || current == null) {
            diffHolder.getChildren().setAll(placeholder("gui.host.changes.pick"));
            return;
        }
        s.hostGit().diff(current.repo(), c.path(), c.untracked(), text -> {
            if (generation != diffGeneration) return;
            List<DiffPaneBuilder.FileDiff> parsed = DiffPaneBuilder.parse(text);
            if (parsed.isEmpty()) {
                diffHolder.getChildren().setAll(placeholder("gui.host.changes.nodiff"));
                return;
            }
            diffHolder.getChildren().setAll(DiffArea.fileView(parsed.getFirst(), b, () -> {}));
        });
    }

    private Label placeholder(String key) {
        Label l = new Label(b.getString(key));
        l.getStyleClass().add("diff-empty");
        return l;
    }

    private void refreshChanges() {
        if (current == null || !current.isGit()) {
            changeList.getItems().clear();
            selected.clear();
            renderChangeCount();
            return;
        }
        String repo = current.repo();
        s.hostGit().changes(repo, list -> {
            if (current == null || !current.repo().equals(repo)) return;
            // Everything new starts ticked, and a path the user had unticked stays unticked across refreshes.
            Set<String> keepUnticked = new LinkedHashSet<>();
            for (HostChange c : changeList.getItems()) {
                if (!selected.contains(c.path())) keepUnticked.add(c.path());
            }
            selected.clear();
            list.stream().map(HostChange::path).filter(p -> !keepUnticked.contains(p)).forEach(selected::add);
            changeList.getItems().setAll(list);
            renderChangeCount();
        });
    }

    private void renderChangeCount() {
        int n = changeList.getItems().size();
        changeCountLabel.setText(n == 0 ? b.getString("gui.host.changes.none")
                : n == 1 ? b.getString("gui.host.changes.count.one") : m.get("gui.host.changes.count", n));
        selectAll.setDisable(n == 0);
        updateSelectAll();
        updateCommitButton();
    }

    private void updateSelectAll() {
        int n = changeList.getItems().size();
        selectAll.setSelected(n > 0 && selected.size() == n);
        selectAll.setIndeterminate(!selected.isEmpty() && selected.size() < n);
    }

    private void updateCommitButton() {
        int n = selected.size();
        String branch = current == null || current.branch() == null ? "?" : current.branch();
        commitButton.setText(n == 1 ? m.get("gui.host.commit.one", branch) : m.get("gui.host.commit", n, branch));
        commitButton.setDisable(n == 0 || summary.getText().isBlank() || current == null || current.branch() == null);
    }

    /**
     * Commits what is ticked. The branch is on the button, the way a changes list should say where its commit
     * goes — and when that branch is one the sandbox protects, the user is asked first: a delivery is never
     * applied to it, so committing the agent's work there by hand should be a decision, not a click.
     */
    @FXML private void onCommit() {
        if (current == null || current.branch() == null || selected.isEmpty()) return;
        String repo = current.repo();
        String branch = current.branch();
        List<String> paths = new ArrayList<>(selected);
        if (current.protectedBranch() && !dialogs.confirm(m.get("gui.host.commit.protected.title", branch),
                m.get("gui.host.commit.protected.text", branch, paths.size()),
                b.getString("gui.host.commit.protected.ok"))) {
            return;
        }
        String message = description.getText().isBlank()
                ? summary.getText().strip()
                : summary.getText().strip() + "\n\n" + description.getText().strip();
        commitButton.setDisable(true);
        s.hostGit().commit(repo, message, paths,
                r -> {
                    summary.clear();
                    description.clear();
                    s.hostGit().refresh(false);
                    dialogs.info(b.getString("gui.host.commit.done.title"),
                            m.get("gui.host.commit.done", r.files(), r.branch(), r.sha().substring(0, 8)));
                },
                t -> {
                    updateCommitButton();
                    dialogs.error(Errors.map(t, m));
                });
    }

    // ---- history --------------------------------------------------------------------------------------

    private String age(long at) {
        if (at <= 0) return "";
        RelativeTime.Age a = RelativeTime.of(System.currentTimeMillis() - at);
        return m.get(a.key(), a.value());
    }

    private String marks(HostCommit c) {
        StringBuilder sb = new StringBuilder();
        if (c.fromDelivery()) sb.append(b.getString("gui.host.mark.delivered"));
        if (!c.pushed()) {
            if (!sb.isEmpty()) sb.append("  ·  ");
            sb.append(b.getString("gui.host.mark.unpushed"));
        }
        return sb.toString();
    }

    // ---- the repository on screen ---------------------------------------------------------------------

    /** Refills the picker from the viewmodel, keeping the repository on screen when it is still there. */
    private void fill() {
        List<String> names = s.hostGit().repos().stream().map(HostStatus::repo).toList();
        String keep = repoPicker.getValue();
        repoPicker.getItems().setAll(names);
        repoPicker.setDisable(names.isEmpty());
        if (names.isEmpty()) {
            current = null;
            clearFacts();
            return;
        }
        repoPicker.setValue(names.contains(keep) ? keep : names.getFirst());
        show(repoPicker.getValue());
    }

    private void clearFacts() {
        pathLabel.setText("");
        branchLabel.setText("");
        protectedChip.setVisible(false);
        protectedChip.setManaged(false);
        remoteLabel.setText("");
        divergenceLabel.setText("");
        fetchedLabel.setText("");
        pushedLabel.setText("");
        notices.getChildren().setAll(note(b.getString("gui.host.norepos")));
        commitTable.getItems().clear();
        changeList.getItems().clear();
        selected.clear();
        renderChangeCount();
        pushButton.setDisable(true);
    }

    private void show(String repo) {
        current = s.hostGit().repos().stream().filter(x -> x.repo().equals(repo)).findFirst().orElse(null);
        if (current == null) {
            clearFacts();
            return;
        }
        HostStatus st = current;
        pathLabel.setText(st.path());
        pathLabel.setTooltip(new Tooltip(st.path()));
        notices.getChildren().setAll(st.notices().stream().map(code -> note(m.get("repo.note." + code))).toList());
        if (!st.isGit()) {
            clearFacts();
            pathLabel.setText(st.path());
            notices.getChildren().setAll(note(m.get("repo.note.NOT_A_GIT_REPO")));
            return;
        }
        branchLabel.setText(st.branch() == null ? b.getString("gui.host.detached") : st.branch());
        protectedChip.setVisible(st.protectedBranch());
        protectedChip.setManaged(st.protectedBranch());
        // The name only: the URL belongs in the push confirmation, where it is the thing being decided.
        remoteLabel.setText(st.remote() == null ? b.getString("gui.host.remote.none") : st.remote().name());
        remoteLabel.setTooltip(st.remote() == null ? null : new Tooltip(st.remote().url()));
        String divergence = divergence(st);
        divergenceLabel.setText(divergence);
        divergenceLabel.setTooltip(divergence.isEmpty() ? null : new Tooltip(divergence));
        fetchedLabel.setText(st.fetchedAt() == null
                ? b.getString("gui.host.fetched.never.bar") : m.get("gui.host.fetched.bar", age(st.fetchedAt())));
        commitTable.getItems().setAll(st.commits());
        refreshChanges();

        long unpushed = st.commits().stream().filter(c -> !c.pushed()).count();
        pushButton.setDisable(st.branch() == null || st.remote() == null || unpushed == 0);
        pushedLabel.setText(st.remote() == null ? ""
                : unpushed == 0 ? m.get("gui.host.push.nothing", st.remote().name())
                : m.get("gui.host.unpushed", unpushed));
    }

    /**
     * Where the branch stands: against its upstream when it has one, and against the remote's default branch
     * when that is a different ref — which is the «behind main» a working branch wants to know about.
     */
    private String divergence(HostStatus st) {
        StringBuilder sb = new StringBuilder();
        if (st.upstream() != null) {
            sb.append(st.upstream().ref()).append(": ").append(st.upstream().inSync()
                    ? b.getString("gui.host.insync")
                    : m.get("gui.host.divergence", st.upstream().ahead(), st.upstream().behind()));
        } else if (st.remote() != null) {
            sb.append(b.getString("gui.host.upstream.none"));
        }
        if (st.base() != null && (st.upstream() == null || !st.base().ref().equals(st.upstream().ref()))) {
            if (!sb.isEmpty()) sb.append("   ·   ");
            sb.append(st.base().ref()).append(": ").append(st.base().inSync()
                    ? b.getString("gui.host.insync")
                    : m.get("gui.host.divergence", st.base().ahead(), st.base().behind()));
        }
        return sb.toString();
    }

    private Label note(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("host-note");
        return l;
    }

    /**
     * Asks before pushing, every time, naming the remote and the ref the commits land on. The one action in
     * the product that cannot be undone from here, so it is never a remembered choice and never a tick box on
     * another dialog.
     */
    @FXML private void onPush() {
        if (current == null || current.branch() == null || current.remote() == null) return;
        String repo = current.repo();
        String branch = current.branch();
        long unpushed = current.commits().stream().filter(c -> !c.pushed()).count();
        String target = current.remote().name() + "/" + branch;
        if (!dialogs.confirm(m.get("gui.host.push.title", branch),
                m.get("gui.host.push.text", unpushed, target, current.remote().url()),
                b.getString("gui.host.push.ok"))) {
            return;
        }
        pushButton.setDisable(true);
        s.hostGit().push(PushOptions.of(repo, branch),
                r -> {
                    // Refresh first: the dialog is modal, so a page that updated afterwards would sit behind
                    // it still saying «not pushed» for as long as the user reads the message.
                    s.hostGit().refresh(false);
                    dialogs.info(b.getString("gui.host.push.done.title"),
                            r.upToDate() ? m.get("gui.host.push.nothing", r.remote())
                                    : m.get("gui.host.push.done", r.commits(), r.remoteRef()));
                },
                t -> {
                    pushButton.setDisable(false);
                    dialogs.error(Errors.map(t, m));
                });
    }

    /** The repository the page has on screen, for whoever opens the page on a repository. */
    public Optional<String> shown() {
        return Optional.ofNullable(current).map(HostStatus::repo);
    }

    /** Opens the page on one repository, when something else (the chat strip) says which one is interesting. */
    public void select(String repo) {
        if (repoPicker.getItems().contains(repo)) repoPicker.setValue(repo);
    }
}
