package dev.chunkshift.demo;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.chunkshift.core.Eligibility;
import dev.chunkshift.core.PlacementDecision;
import dev.chunkshift.core.PlacementMode;
import dev.chunkshift.demo.engine.PlacementResult;
import dev.chunkshift.demo.engine.SimulationEngine;
import dev.chunkshift.demo.engine.SimulatedWorker;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * JavaFX desktop app that drives the real ChunkShift placement engine against a
 * simulated two-worker cluster. It reuses {@code core/} classes (Scheduler,
 * ReservationManager, RollingTickWindow, DTOs) so the placement behaviour on
 * screen is exactly what the Velocity proxy runs.
 */
public final class DemoApp extends Application {

    private static final String GREEN = "#3ddc84";
    private static final String AMBER = "#ffc24b";
    private static final String RED = "#ff5d5d";
    private static final String TEXT = "#d7e0ea";

    private final SimulationEngine engine = new SimulationEngine();
    private final Map<String, WorkerCard> cards = new HashMap<>();

    private TableView<PlacementDecision> logTable;
    private TextArea decisionDetail;
    private Label healthLabel;
    private Label healthStats;
    private Label statusLabel;
    private int playerSeq = 0;
    private Stage stage;
    private VBox cardsBox;
    private VBox baseCardsBox;
    private VBox linkedCardsBox;
    private Label linkedHeader;
    private VBox pinList;
    private Button pinToggle;
    private boolean pinExpanded = false;
    private final Gson sessionGson = new Gson();
    private SessionServer sessionServer;

    private static final class WorkerCard {
        Label state;
        Label median;
        Label p95;
        Label tps;
        Label slots;
        Label load;
        Label remaining;
        Label ram;
        Label ramPct;
        HBox sessions;
        Canvas spark;
        Button toggle;
        Region root;
        String lastSessionKey = "";
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;

        // Pre-warm the rolling tick windows so the very first placement is not
        // rejected for "warming up" (the scheduler needs minWindowTicks samples).
        for (int i = 0; i < 40; i++) {
            engine.advanceTick();
        }

        BorderPane root = new BorderPane();
        root.setTop(buildTop());
        root.setCenter(buildCenter());
        root.setBottom(buildBottom());

        Scene scene = new Scene(root, 1260, 840);
        scene.setFill(Color.web("#0b0f14"));
        var css = DemoApp.class.getResource("demo.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }

        stage.setTitle("Aether — load-aware placement demo");
        stage.setScene(scene);
        stage.show();

        // Drive the simulation at 20 ticks/second (Minecraft's tick rate).
        Timeline ticker = new Timeline(new KeyFrame(Duration.millis(50), e -> engine.advanceTick()));
        ticker.setCycleCount(Timeline.INDEFINITE);
        ticker.play();

        Timeline refresh = new Timeline(new KeyFrame(Duration.millis(100), e -> refreshUi()));
        refresh.setCycleCount(Timeline.INDEFINITE);
        refresh.play();
    }

    private VBox buildTop() {
        VBox top = new VBox(8);
        top.setPadding(new Insets(14, 16, 8, 16));

        HBox titleRow = new HBox(10);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("Aether");
        title.getStyleClass().add("title");
        Label subtitle = new Label("load-aware placement demo");
        subtitle.getStyleClass().add("subtitle");
        Label badge = new Label("SIMULATION");
        badge.getStyleClass().add("badge");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label oneAddr = new Label("●  one address  127.0.0.1:25565");
        oneAddr.getStyleClass().add("oneaddr");
        titleRow.getChildren().addAll(title, subtitle, badge, spacer, oneAddr);

        Label hint = new Label(
                "Tip: load a worker, then press “+ Spawn new session” — adaptive skips the loaded worker, pinned forces it. "
                        + "Take a worker down to see new sessions avoid it.");
        hint.getStyleClass().add("hint");
        hint.setWrapText(true);

        FlowPane controls = new FlowPane(10, 8);
        controls.setAlignment(Pos.CENTER_LEFT);

        Button spawn = new Button("+ Spawn new session");
        spawn.getStyleClass().addAll("btn", "btn-primary");
        spawn.setTooltip(new Tooltip("Place a new session using the current mode"));
        spawn.setOnAction(e -> spawnSession());

        Button spawnFive = new Button("Spawn ×5");
        spawnFive.getStyleClass().add("btn");
        spawnFive.setTooltip(new Tooltip("Place five sessions at once — handy for showing pinned vs adaptive"));
        spawnFive.setOnAction(e -> spawnMultiple(5));

        Button reset = new Button("Reset arenas");
        reset.getStyleClass().add("btn");
        reset.setTooltip(new Tooltip("Clear injected load on both workers"));
        reset.setOnAction(e -> {
            engine.resetArenas();
            setStatus("Arenas reset on all workers");
            refreshUi();
        });

        Button clearSessions = new Button("Clear sessions");
        clearSessions.getStyleClass().add("btn");
        clearSessions.setTooltip(new Tooltip("Disconnect all active sessions (players leave)"));
        clearSessions.setOnAction(e -> {
            int n = engine.clearSessions();
            setStatus("Cleared " + n + " active session(s)");
            refreshUi();
        });

        Button export = new Button("Export decisions (JSONL)");
        export.getStyleClass().add("btn");
        export.setTooltip(new Tooltip("Save the decision log as JSON Lines"));
        export.setOnAction(e -> exportDecisions());

        Button linkDevice = new Button("+ Link device…");
        linkDevice.getStyleClass().add("btn");
        linkDevice.setTooltip(new Tooltip("Add another computer by its IP/host and access key"));
        linkDevice.setOnAction(e -> showLinkDeviceDialog());

        Button hostButton = new Button("Host session");
        hostButton.getStyleClass().add("btn");
        hostButton.setTooltip(new Tooltip("Share your cluster so another Aether app on your LAN can join"));
        hostButton.setOnAction(e -> toggleHost(hostButton));

        Button joinButton = new Button("Join session…");
        joinButton.getStyleClass().add("btn");
        joinButton.setTooltip(new Tooltip("Connect to another Aether app by address"));
        joinButton.setOnAction(e -> showJoinDialog());

        controls.getChildren().addAll(spawn, spawnFive, reset, clearSessions,
                export, linkDevice, hostButton, joinButton);

        top.getChildren().addAll(titleRow, hint, controls);
        return top;
    }

    private HBox buildCenter() {
        HBox center = new HBox(14);
        center.setPadding(new Insets(8, 16, 8, 16));

        VBox left = new VBox(14);
        left.setPrefWidth(560);
        left.setFillWidth(true);
        HBox.setHgrow(left, Priority.ALWAYS);

        VBox pinPanel = new VBox(6);
        pinPanel.getStyleClass().add("panel");
        pinPanel.setPadding(new Insets(10));
        pinToggle = new Button();
        pinToggle.getStyleClass().add("pin-header");
        pinToggle.setMaxWidth(Double.MAX_VALUE);
        pinToggle.setAlignment(Pos.CENTER_LEFT);
        pinToggle.setOnAction(e -> {
            pinExpanded = !pinExpanded;
            updatePinVisibility();
        });
        pinList = new VBox(4);
        pinList.setFillWidth(true);
        pinList.setVisible(false);
        pinList.setManaged(false);
        pinPanel.getChildren().addAll(pinToggle, pinList);
        left.getChildren().add(pinPanel);

        baseCardsBox = new VBox(14);
        baseCardsBox.setFillWidth(true);
        linkedCardsBox = new VBox(14);
        linkedCardsBox.setFillWidth(true);
        linkedHeader = new Label("Linked devices · pinned by name");
        linkedHeader.getStyleClass().add("section-title");
        linkedHeader.setVisible(false);
        linkedHeader.setManaged(false);

        cardsBox = new VBox(14);
        cardsBox.setFillWidth(true);
        cardsBox.getChildren().addAll(baseCardsBox, linkedHeader, linkedCardsBox);

        for (SimulatedWorker worker : engine.workers()) {
            addWorkerCard(worker);
        }
        ScrollPane scroller = new ScrollPane(cardsBox);
        scroller.getStyleClass().add("worker-scroll");
        scroller.setFitToWidth(true);
        scroller.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroller.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        VBox.setVgrow(scroller, Priority.ALWAYS);
        left.getChildren().add(scroller);

        VBox right = new VBox(14);
        right.setPrefWidth(640);
        HBox.setHgrow(right, Priority.ALWAYS);
        VBox.setVgrow(right, Priority.ALWAYS);
        right.getChildren().addAll(buildLogPanel(), buildDecisionPanel());

        center.getChildren().addAll(left, right);
        return center;
    }

    private void addWorkerCard(SimulatedWorker worker) {
        WorkerCard card = new WorkerCard();
        Region node = buildWorkerCard(worker, card);
        card.root = node;
        cards.put(worker.id, card);
        if (isBase(worker.id)) {
            baseCardsBox.getChildren().add(node);
        } else {
            linkedCardsBox.getChildren().add(node);
            linkedHeader.setVisible(true);
            linkedHeader.setManaged(true);
            reorderLinkedCards();
        }
        if (pinList != null) {
            rebuildPinList();
        }
    }

    private static boolean isBase(String id) {
        return "worker-a".equals(id) || "worker-b".equals(id);
    }

    /** Keeps the linked-device section sorted alphabetically by device name. */
    private void reorderLinkedCards() {
        List<SimulatedWorker> linked = engine.workers().stream()
                .filter(w -> !isBase(w.id))
                .sorted(java.util.Comparator.comparing(w -> w.label, String.CASE_INSENSITIVE_ORDER))
                .toList();
        linkedCardsBox.getChildren().clear();
        for (SimulatedWorker worker : linked) {
            WorkerCard card = cards.get(worker.id);
            if (card != null && card.root != null) {
                linkedCardsBox.getChildren().add(card.root);
            }
        }
    }

    private void removeDevice(String id) {
        if (engine.removeWorker(id)) {
            WorkerCard card = cards.remove(id);
            if (card != null && card.root != null) {
                baseCardsBox.getChildren().remove(card.root);
                linkedCardsBox.getChildren().remove(card.root);
            }
            boolean anyLinked = engine.workers().stream().anyMatch(w -> !isBase(w.id));
            linkedHeader.setVisible(anyLinked);
            linkedHeader.setManaged(anyLinked);
            if (pinList != null) {
                rebuildPinList();
            }
            setStatus("Removed " + id + " — its sessions were disconnected");
            refreshUi();
        }
    }

    private void rebuildPinList() {
        if (pinList == null) {
            return;
        }
        pinList.getChildren().clear();
        String current = engine.pinnedTarget();
        pinList.getChildren().add(pinButton("Adaptive (auto)", null, current == null));
        for (SimulatedWorker worker : sortedWorkers()) {
            pinList.getChildren().add(pinButton("Pin → " + worker.label, worker.id,
                    worker.id.equals(current)));
        }
        updatePinVisibility();
    }

    private void updatePinVisibility() {
        if (pinList == null || pinToggle == null) {
            return;
        }
        pinList.setVisible(pinExpanded);
        pinList.setManaged(pinExpanded);
        String current = engine.pinnedTarget();
        String label = current == null ? "Adaptive (auto)" : "pinned → " + current;
        pinToggle.setText((pinExpanded ? "▾" : "▸") + "  Pinned placement — " + label
                + (pinExpanded ? "" : "    (click to change)"));
    }

    private Button pinButton(String text, String targetId, boolean active) {
        Button button = new Button(text);
        button.getStyleClass().add("pin-item");
        if (active) {
            button.getStyleClass().add("pin-item-active");
        }
        button.setMaxWidth(Double.MAX_VALUE);
        button.setOnAction(e -> {
            if (targetId == null) {
                engine.setAdaptive();
                setStatus("Placement: adaptive (auto)");
            } else {
                engine.setPinnedTarget(targetId);
                setStatus("New sessions pinned to " + targetId);
            }
            rebuildPinList();
            refreshUi();
        });
        return button;
    }

    private List<SimulatedWorker> sortedWorkers() {
        return engine.workers().stream()
                .sorted(java.util.Comparator
                        .comparing((SimulatedWorker w) -> !isBase(w.id))
                        .thenComparing(w -> w.label, String.CASE_INSENSITIVE_ORDER))
                .toList();
    }

    private void rebuildSessions(HBox row, String workerId, List<String> ids, int pending) {
        row.getChildren().clear();
        Label lead = new Label("sessions:");
        lead.getStyleClass().add("sessions");
        row.getChildren().add(lead);
        if (ids.isEmpty() && pending == 0) {
            Label none = new Label("none");
            none.getStyleClass().add("sessions-none");
            row.getChildren().add(none);
            return;
        }
        for (String sessionId : ids) {
            row.getChildren().add(sessionChip(workerId, sessionId));
        }
        if (pending > 0) {
            Label p = new Label("+" + pending + " pending");
            p.getStyleClass().add("sessions-none");
            row.getChildren().add(p);
        }
    }

    private Region sessionChip(String workerId, String sessionId) {
        Label name = new Label(sessionId);
        name.getStyleClass().add("session-text");
        Button del = new Button("✕");
        del.getStyleClass().add("chip-x");
        del.setTooltip(new Tooltip("Disconnect " + sessionId));
        del.setOnAction(e -> {
            if (engine.removeSession(sessionId)) {
                setStatus("Disconnected " + sessionId + " from " + workerId);
                refreshUi();
            }
        });
        HBox chip = new HBox(2, name, del);
        chip.getStyleClass().add("session-chip");
        chip.setAlignment(Pos.CENTER_LEFT);
        return chip;
    }

    private VBox buildBottom() {
        healthLabel = new Label("healthy · low lag");
        healthLabel.getStyleClass().add("health-ok");
        healthStats = new Label("");
        healthStats.getStyleClass().add("muted");
        statusLabel = new Label("Ready.");
        statusLabel.getStyleClass().add("status");

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);

        HBox bar = new HBox(12);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(10, 16, 12, 16));
        bar.getChildren().addAll(healthLabel, healthStats, spacer, statusLabel);

        return new VBox(bar);
    }

    private Region buildWorkerCard(SimulatedWorker worker, WorkerCard card) {
        VBox box = new VBox(8);
        box.setPadding(new Insets(12));
        box.getStyleClass().add("panel");

        HBox header = new HBox(8);
        header.setAlignment(Pos.CENTER_LEFT);
        Label name = new Label(worker.label);
        name.getStyleClass().add("worker-name");
        String machineText = worker.machine;
        if (!worker.keyFingerprint.isEmpty()) {
            machineText += "  ·  key " + worker.keyFingerprint;
        }
        Label machine = new Label(machineText);
        machine.getStyleClass().add("worker-machine");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        card.state = new Label("ok");
        card.state.getStyleClass().addAll("state-pill", "state-ok");
        header.getChildren().addAll(name, machine, spacer);
        if (!isBase(worker.id)) {
            Button remove = new Button("✕");
            remove.getStyleClass().add("btn-icon");
            remove.setTooltip(new Tooltip("Remove this device from the cluster"));
            remove.setOnAction(e -> removeDevice(worker.id));
            header.getChildren().add(remove);
        }
        header.getChildren().add(card.state);

        GridPane metrics = new GridPane();
        metrics.setHgap(8);
        metrics.setVgap(6);
        card.median = metric(metrics, 0, 0, "median mspt");
        card.p95 = metric(metrics, 1, 0, "p95 mspt");
        card.tps = metric(metrics, 2, 0, "tps");
        card.slots = metric(metrics, 3, 0, "slots");
        card.load = metric(metrics, 0, 1, "load mobs");
        card.remaining = metric(metrics, 1, 1, "load left");
        card.ram = metric(metrics, 2, 1, "ram");
        card.ramPct = metric(metrics, 3, 1, "ram used");

        card.spark = new Canvas(500, 48);
        Label legend = new Label("sparkline · dashed line = 45 ms MSPT cap");
        legend.getStyleClass().add("card-legend");

        HBox actions = new HBox(6);
        actions.setAlignment(Pos.CENTER_LEFT);
        Label loadLabel = new Label("Load");
        loadLabel.getStyleClass().add("muted");
        TextField mobsField = new TextField("600");
        mobsField.getStyleClass().add("num-field");
        mobsField.setPrefWidth(62);
        mobsField.setTooltip(new Tooltip("Number of mobs to spawn (1–5000)"));
        Label mobsUnit = new Label("mobs");
        mobsUnit.getStyleClass().add("muted");
        TextField secsField = new TextField("60");
        secsField.getStyleClass().add("num-field");
        secsField.setPrefWidth(48);
        secsField.setTooltip(new Tooltip("How long the load runs, in seconds"));
        Label secsUnit = new Label("s");
        secsUnit.getStyleClass().add("muted");
        Button inject = new Button("Inject");
        inject.getStyleClass().add("btn");
        inject.setTooltip(new Tooltip("Inject a bounded mob load for the chosen duration"));
        card.toggle = new Button("Take down");
        card.toggle.getStyleClass().addAll("btn", "btn-danger");
        card.toggle.setTooltip(new Tooltip("Simulate this worker going offline; its sessions disconnect"));
        actions.getChildren().addAll(loadLabel, mobsField, mobsUnit, secsField, secsUnit, inject, card.toggle);

        card.sessions = new HBox(4);
        card.sessions.setAlignment(Pos.CENTER_LEFT);

        String id = worker.id;
        inject.setOnAction(e -> {
            int mobs = clampInt(mobsField.getText(), 600, 1, 5000);
            int secs = clampInt(secsField.getText(), 60, 1, 3600);
            engine.startLoad(id, mobs, secs);
            setStatus("Injected " + mobs + " mobs on " + id + " for " + secs + "s");
            refreshUi();
        });
        card.toggle.setOnAction(e -> {
            engine.toggleWorker(id);
            boolean down = engine.worker(id).isDown();
            card.toggle.setText(down ? "Bring up" : "Take down");
            setStatus(id + (down ? " taken down — new sessions will avoid it" : " is back up"));
            refreshUi();
        });

        box.getChildren().addAll(header, metrics, card.spark, legend, actions, card.sessions);
        return box;
    }

    private Label metric(GridPane grid, int column, int row, String key) {
        Label k = new Label(key);
        k.getStyleClass().add("metric-key");
        Label v = new Label("—");
        v.getStyleClass().add("metric-value");
        VBox cell = new VBox(2, k, v);
        grid.add(cell, column, row);
        GridPane.setHgrow(cell, Priority.ALWAYS);
        return v;
    }

    private VBox buildLogPanel() {
        VBox panel = new VBox(8);
        panel.getStyleClass().add("panel");
        panel.setPadding(new Insets(12));
        VBox.setVgrow(panel, Priority.ALWAYS);

        HBox headingRow = new HBox(8);
        headingRow.setAlignment(Pos.CENTER_LEFT);
        Label heading = new Label("Decision log");
        heading.getStyleClass().add("panel-title");
        Label sub = new Label("one row per session placement — why each session went where it did");
        sub.getStyleClass().add("hint");
        headingRow.getChildren().addAll(heading, sub);

        logTable = new TableView<>();
        logTable.getStyleClass().add("decision-log");
        logTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        logTable.setPrefHeight(360);
        logTable.setPlaceholder(new Label("No sessions yet — press “+ Spawn new session” to place one."));

        logTable.getColumns().addAll(
                column("time", 92, d -> d.timestamp.substring(11, 19)),
                column("session", 62, d -> d.sessionId),
                column("mode", 70, d -> d.mode),
                column("worker mspt", 150, this::msptSummary),
                coloredColumn("chosen", 72, d -> d.selectedWorker == null ? "RETRY" : d.selectedWorker,
                        item -> "RETRY".equals(item) ? "cell-retry" : "cell-chosen"),
                coloredColumn("outcome", 68, d -> d.outcome,
                        item -> switch (item) {
                            case "ACTIVE" -> "cell-active";
                            case "RETRY" -> "cell-failed";
                            default -> "cell-pending";
                        }),
                column("reason", 280, d -> d.reason));

        VBox.setVgrow(logTable, Priority.ALWAYS);
        panel.getChildren().addAll(headingRow, logTable);
        return panel;
    }

    private VBox buildDecisionPanel() {
        VBox panel = new VBox(8);
        panel.getStyleClass().add("panel");
        panel.setPadding(new Insets(12));

        Label heading = new Label("Last placement decision — full breakdown");
        heading.getStyleClass().add("panel-title");

        decisionDetail = new TextArea();
        decisionDetail.getStyleClass().add("code-area");
        decisionDetail.setEditable(false);
        decisionDetail.setWrapText(true);
        decisionDetail.setPrefHeight(170);
        decisionDetail.setText("No session placed yet — press “+ Spawn new session”.");

        panel.getChildren().addAll(heading, decisionDetail);
        return panel;
    }

    private TableColumn<PlacementDecision, String> column(String title, double width,
                                                          Function<PlacementDecision, String> fn) {
        TableColumn<PlacementDecision, String> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(cd -> new ReadOnlyStringWrapper(fn.apply(cd.getValue())));
        return column;
    }

    private TableColumn<PlacementDecision, String> coloredColumn(String title, double width,
                                                                 Function<PlacementDecision, String> fn,
                                                                 Function<String, String> classFn) {
        TableColumn<PlacementDecision, String> column = column(title, width, fn);
        column.setCellFactory(c -> new TableCell<>() {
            @Override
            protected void updateItem(String item, boolean empty) {
                super.updateItem(item, empty);
                getStyleClass().removeAll("cell-chosen", "cell-retry", "cell-active", "cell-pending", "cell-failed");
                setText(empty ? null : item);
                if (!empty && item != null) {
                    String cls = classFn.apply(item);
                    if (cls != null) {
                        getStyleClass().add(cls);
                    }
                }
            }
        });
        return column;
    }

    private void spawnSession() {
        playerSeq += 1;
        PlacementResult result = engine.place("Player" + playerSeq);
        String target = result.placement().selectedWorkerId;
        if (result.reserved()) {
            setStatus("Spawned " + result.sessionId() + " → " + target + " (reserving slot…)");
            long delayMs = 600 + (long) (Math.random() * 600);
            PauseTransition pause = new PauseTransition(Duration.millis(delayMs));
            pause.setOnFinished(e -> {
                engine.confirm(result.sessionId());
                setStatus("Spawned " + result.sessionId() + " → " + target + " (ACTIVE)");
                refreshUi();
            });
            pause.play();
        } else {
            setStatus("Spawned " + result.sessionId() + " → RETRY (no eligible worker)");
        }
        refreshUi();
    }

    private void spawnMultiple(int count) {
        int reserved = 0;
        for (int i = 0; i < count; i++) {
            playerSeq++;
            PlacementResult result = engine.place("Player" + playerSeq);
            if (result.reserved()) {
                reserved++;
                long delayMs = 500 + (long) (Math.random() * 600);
                PauseTransition pause = new PauseTransition(Duration.millis(delayMs));
                pause.setOnFinished(e -> {
                    engine.confirm(result.sessionId());
                    refreshUi();
                });
                pause.play();
            }
        }
        setStatus("Spawned " + count + " in " + engine.modeLabel() + " — " + reserved + " reserved");
        refreshUi();
    }

    private void exportDecisions() {
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Export decision log");
        chooser.setInitialFileName("decisions.jsonl");
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("JSON Lines", "*.jsonl"));
        File file = chooser.showSaveDialog(stage);
        if (file == null) {
            return;
        }
        try {
            Gson gson = new GsonBuilder().disableHtmlEscaping().create();
            StringBuilder sb = new StringBuilder();
            List<PlacementDecision> decisions = engine.decisions();
            for (int i = decisions.size() - 1; i >= 0; i--) {
                sb.append(gson.toJson(decisions.get(i))).append('\n');
            }
            Files.writeString(file.toPath(), sb.toString(), StandardCharsets.UTF_8);
            setStatus("Exported " + decisions.size() + " decisions to " + file.getName());
        } catch (Exception ex) {
            setStatus("Export failed: " + ex.getMessage());
        }
    }

    private void showLinkDeviceDialog() {
        Dialog<LinkRequest> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle("Link a device");
        dialog.setHeaderText("Add another computer as an Aether worker");
        var css = DemoApp.class.getResource("demo.css");
        if (css != null) {
            dialog.getDialogPane().getStylesheets().add(css.toExternalForm());
        }

        ButtonType linkType = new ButtonType("Link device", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelType = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
        dialog.getDialogPane().getButtonTypes().addAll(linkType, cancelType);

        TextField nameField = new TextField("My server");
        TextField addressField = new TextField("127.0.0.1");
        TextField portField = new TextField("8081");
        TextField keyField = new TextField();
        keyField.setText(WorkerProbe.randomHex(16));
        keyField.setPrefWidth(240);
        TextField capacityField = new TextField("3");
        Label result = new Label();
        result.setWrapText(true);
        result.getStyleClass().add("probe-result");

        Button generate = new Button("Generate");
        generate.getStyleClass().add("btn");
        Button copyKey = new Button("Copy");
        copyKey.getStyleClass().add("btn");
        copyKey.setTooltip(new Tooltip("Copy the access key to the clipboard"));
        Button test = new Button("Test connection");
        test.getStyleClass().add("btn");

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(8));
        grid.addRow(0, new Label("Name"), nameField);
        grid.addRow(1, new Label("Host / IP"), addressField);
        grid.addRow(2, new Label("Status port"), portField);
        HBox keyRow = new HBox(6, keyField, generate, copyKey);
        HBox.setHgrow(keyField, Priority.ALWAYS);
        grid.add(new Label("Access key"), 0, 3);
        grid.add(keyRow, 1, 3);
        grid.addRow(4, new Label("Capacity"), capacityField);
        grid.add(test, 1, 5);
        grid.add(result, 0, 6, 2, 1);
        Label hint = new Label("On the other laptop, run the worker plugin with this same key (config.yml → http.token) "
                + "and note its IP + status port. Enter them here and press Link. Test connection verifies a real worker; "
                + "this demo simulates a linked device's load.");
        hint.setWrapText(true);
        hint.getStyleClass().add("probe-result");
        hint.setMaxWidth(380);
        grid.add(hint, 0, 7, 2, 1);
        dialog.getDialogPane().setContent(grid);

        generate.setOnAction(e -> keyField.setText(WorkerProbe.randomHex(16)));
        copyKey.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(keyField.getText());
            Clipboard.getSystemClipboard().setContent(content);
            result.setTextFill(Color.web("#3ddc84"));
            result.setText("Access key copied to clipboard.");
        });
        test.setOnAction(e -> {
            result.setTextFill(Color.web("#7d8ba1"));
            result.setText("Testing…");
            String host = addressField.getText().trim();
            int port = parsePort(portField.getText());
            String key = keyField.getText();
            CompletableFuture
                    .supplyAsync(() -> WorkerProbe.probe(host, port, key, java.time.Duration.ofSeconds(3)))
                    .thenAccept(r -> javafx.application.Platform.runLater(() -> {
                        result.setText(r.message());
                        result.setTextFill(Color.web(r.ok() ? "#3ddc84" : "#ff5d5d"));
                    }));
        });

        Button linkBtn = (Button) dialog.getDialogPane().lookupButton(linkType);
        linkBtn.addEventFilter(ActionEvent.ACTION, e -> {
            String problem = null;
            String name = nameField.getText().trim();
            String host = addressField.getText().trim();
            String key = keyField.getText();
            int port = parsePort(portField.getText());
            int cap = parsePort(capacityField.getText());
            if (name.isEmpty()) {
                problem = "Give the device a name.";
            } else if (host.isEmpty()) {
                problem = "Enter the device's host or IP.";
            } else if (port < 1 || port > 65535) {
                problem = "Status port must be 1–65535.";
            } else if (key.length() < 8) {
                problem = "Access key is too short (use at least 8 chars; real tokens are 32).";
            } else if (cap < 1 || cap > 50) {
                problem = "Capacity must be 1–50.";
            }
            if (problem != null) {
                result.setTextFill(Color.web("#ff5d5d"));
                result.setText(problem);
                e.consume();
            }
        });

        dialog.setResultConverter(bt -> {
            if (bt != linkType) {
                return null;
            }
            return new LinkRequest(nameField.getText().trim(), addressField.getText().trim(),
                    parsePort(portField.getText()), keyField.getText(), parsePort(capacityField.getText()));
        });

        dialog.showAndWait().ifPresent(req -> {
            String fp = WorkerProbe.fingerprint(req.key());
            SimulatedWorker worker = engine.addLinkedWorker(req.name(),
                    req.address() + ":" + req.port(), req.capacity(), fp);
            addWorkerCard(worker);
            setStatus("Linked " + req.name() + " at " + req.address() + ":" + req.port()
                    + " (key " + fp + ") — telemetry simulated in this demo");
            refreshUi();
        });
    }

    private record LinkRequest(String name, String address, int port, String key, int capacity) {
    }

    private static int parsePort(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private ClusterView buildClusterView() {
        ClusterView view = new ClusterView();
        view.host = SessionServer.localIPv4();
        view.mode = engine.modeLabel();
        view.timestampMs = System.currentTimeMillis();
        for (SimulatedWorker worker : engine.workers()) {
            ClusterView.Worker w = new ClusterView.Worker();
            w.id = worker.id;
            w.label = worker.label;
            w.machine = worker.machine;
            w.mspt = worker.median();
            w.p95 = worker.p95();
            w.ramUsedMb = worker.usedRamMb(engine.activeOn(worker.id));
            w.ramTotalMb = worker.maxRamMb;
            w.active = engine.activeOn(worker.id);
            w.pending = engine.pendingOn(worker.id);
            w.capacity = worker.capacity;
            w.loadMobs = worker.loadActive() ? worker.loadMobs() : 0;
            w.loadActive = worker.loadActive();
            w.down = worker.isDown();
            view.workers.add(w);
        }
        return view;
    }

    private void toggleHost(Button hostButton) {
        if (sessionServer != null) {
            sessionServer.close();
            sessionServer = null;
            hostButton.setText("Host session");
            setStatus("Stopped hosting the session");
            return;
        }
        try {
            sessionServer = openServer();
            hostButton.setText("Stop hosting");
            String address = SessionServer.localIPv4() + ":" + sessionServer.port();
            setStatus("Hosting on " + address + " — share that with your friend");
            showHostDialog(address, sessionServer.port());
        } catch (IOException ex) {
            setStatus("Could not start hosting: " + ex.getMessage());
        }
    }

    private SessionServer openServer() throws IOException {
        IOException last = null;
        // Prefer a stable port so the shared address doesn't change between runs.
        for (int port : new int[] {17777, 17778, 17779, 17780, 0}) {
            try {
                return new SessionServer(port, () -> sessionGson.toJson(buildClusterView()));
            } catch (IOException e) {
                last = e;
            }
        }
        throw last == null ? new IOException("no local port available") : last;
    }

    private void showHostDialog(String primaryAddress, int port) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle("Hosting a session");
        dialog.setHeaderText("Share an address with your friend");
        var css = DemoApp.class.getResource("demo.css");
        if (css != null) {
            dialog.getDialogPane().getStylesheets().add(css.toExternalForm());
        }
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CLOSE);

        VBox rows = new VBox(6);
        java.util.List<String> addresses = SessionServer.localAddresses();
        if (addresses.isEmpty()) {
            addresses = java.util.List.of(primaryAddress.substring(0, primaryAddress.lastIndexOf(':')));
        }
        for (String ip : addresses) {
            rows.getChildren().add(addressRow(ip + ":" + port));
        }
        rows.getChildren().add(addressRow("127.0.0.1:" + port));

        Label hint = new Label("Your friend must be on the same Wi-Fi (or both on Tailscale). If it still says "
                + "“can't be reached”, the network is likely blocking device-to-device traffic (common on school/guest "
                + "Wi-Fi) — install Tailscale on both laptops and share the 100.x address instead.");
        hint.setWrapText(true);
        hint.getStyleClass().add("probe-result");
        hint.setMaxWidth(330);
        VBox content = new VBox(8, rows, hint);
        content.setPadding(new Insets(8));
        dialog.getDialogPane().setContent(content);
        dialog.show();
    }

    private HBox addressRow(String address) {
        TextField field = new TextField(address);
        field.setEditable(false);
        field.setPrefWidth(220);
        Button copy = new Button("Copy");
        copy.getStyleClass().add("btn");
        copy.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(address);
            Clipboard.getSystemClipboard().setContent(content);
        });
        return new HBox(8, field, copy);
    }

    private void showJoinDialog() {
        Dialog<String> dialog = new Dialog<>();
        dialog.initOwner(stage);
        dialog.setTitle("Join a session");
        dialog.setHeaderText("Enter the host's session address");
        var css = DemoApp.class.getResource("demo.css");
        if (css != null) {
            dialog.getDialogPane().getStylesheets().add(css.toExternalForm());
        }
        ButtonType joinType = new ButtonType("Connect", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(joinType, ButtonType.CANCEL);

        TextField addressField = new TextField("127.0.0.1:17777");
        addressField.setPrefWidth(220);
        Label hint = new Label("Ask the host to press “Host session” and give you the IP:port it shows.");
        hint.setWrapText(true);
        hint.getStyleClass().add("probe-result");
        hint.setMaxWidth(320);
        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(8));
        grid.addRow(0, new Label("Host address"), addressField);
        grid.add(hint, 0, 1, 2, 1);
        dialog.getDialogPane().setContent(grid);
        dialog.setResultConverter(bt -> bt == joinType ? addressField.getText().trim() : null);
        dialog.showAndWait().ifPresent(this::openJoinedWindow);
    }

    private void openJoinedWindow(String address) {
        String host = address;
        int port = 17777;
        int idx = address.lastIndexOf(':');
        if (idx > 0) {
            host = address.substring(0, idx).trim();
            int parsed = parsePort(address.substring(idx + 1));
            if (parsed > 0) {
                port = parsed;
            }
        }
        SessionClient client = new SessionClient(host, port);
        Stage window = new Stage();
        window.initOwner(stage);
        window.setTitle("Aether — connected to " + host + ":" + port);

        TextArea area = new TextArea();
        area.getStyleClass().add("code-area");
        area.setEditable(false);
        area.setText("Connecting to " + host + ":" + port + "…");
        BorderPane pane = new BorderPane(area);
        pane.setPadding(new Insets(10));
        pane.setStyle("-fx-background-color: #0b0f14;");
        Scene scene = new Scene(pane, 580, 440);
        var css = DemoApp.class.getResource("demo.css");
        if (css != null) {
            scene.getStylesheets().add(css.toExternalForm());
        }
        window.setScene(scene);
        window.show();

        Timeline refresh = new Timeline(new KeyFrame(Duration.millis(1000), e -> area.setText(formatRemote(client))));
        refresh.setCycleCount(Timeline.INDEFINITE);
        refresh.play();
        window.setOnHidden(e -> {
            refresh.stop();
            client.close();
        });
    }

    private String formatRemote(SessionClient client) {
        if (client.latest().isEmpty()) {
            String err = client.error() == null ? "connecting…" : client.error();
            return "Can't reach the host yet.\n\n" + err
                    + "\n\nCheck:\n"
                    + "  • the host pressed “Host session” and is still hosting\n"
                    + "  • the address + port match exactly what the host shows\n"
                    + "  • you are on the same Wi-Fi as the host (or both on Tailscale)\n"
                    + "  • if it still fails, the network is likely blocking device-to-device traffic";
        }
        try {
            ClusterView view = sessionGson.fromJson(client.latest(), ClusterView.class);
            if (view == null || view.workers == null) {
                return "No cluster data from the host.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Host: ").append(view.host == null ? "?" : view.host)
                    .append("    mode: ").append(view.mode == null ? "?" : view.mode).append('\n');
            if (client.error() != null) {
                sb.append("(last poll: ").append(client.error()).append(")\n");
            }
            sb.append('\n');
            sb.append(String.format("%-12s %-8s %-12s %-6s %s%n", "device", "mspt", "ram used", "slots", "state"));
            for (ClusterView.Worker w : view.workers) {
                String state = w.down ? "down" : (w.loadActive ? "load" : "ok");
                sb.append(String.format("%-12s %-8s %-12s %-6s %s%n",
                        truncate(w.label, 12),
                        fmt(w.mspt),
                        formatRamPair(w.ramUsedMb, w.ramTotalMb),
                        w.active + "/" + w.capacity,
                        state));
            }
            return sb.toString();
        } catch (Exception ex) {
            return "Could not read the host's data: " + ex.getMessage();
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, Math.max(0, max - 1)) + "…";
    }

    private static String formatRamPair(double usedMb, double totalMb) {
        if (totalMb >= 1024) {
            if (usedMb >= 1024) {
                return String.format("%.1f/%.0f GB", usedMb / 1024.0, totalMb / 1024.0);
            }
            return String.format("%.0f MB/%.0f GB", usedMb, totalMb / 1024.0);
        }
        return String.format("%.0f/%.0f MB", usedMb, totalMb);
    }

    private void setStatus(String message) {
        if (statusLabel != null) {
            statusLabel.setText(message);
        }
    }

    private void refreshUi() {
        for (SimulatedWorker worker : engine.workers()) {
            WorkerCard card = cards.get(worker.id);
            if (card == null) {
                continue;
            }
            double median = worker.median();
            boolean down = worker.isDown();
            boolean warm = worker.windowTicks() < engine.config().minWindowTicks;

            card.median.setText(fmt(median));
            card.p95.setText(fmt(worker.p95()));
            card.tps.setText(String.format("%.1f", tps(median)));
            int active = engine.activeOn(worker.id);
            int pending = engine.pendingOn(worker.id);
            card.slots.setText(active + pending + "/" + worker.capacity);
            card.load.setText(worker.loadActive() ? String.valueOf(worker.loadMobs()) : "0");
            card.load.setStyle("-fx-text-fill: " + (worker.loadActive() ? AMBER : TEXT) + ";");
            card.remaining.setText(worker.loadActive() ? (worker.loadRemainingMs() / 1000) + "s" : "—");

            double usedMb = worker.usedRamMb(active);
            double ramPct = usedMb / worker.maxRamMb * 100.0;
            boolean ramHot = ramPct > 70.0;
            card.ram.setText(formatRamPair(usedMb, worker.maxRamMb));
            card.ramPct.setText(String.format("%.0f%%", ramPct));
            card.ram.setTextFill(Color.web(ramHot ? RED : TEXT));
            card.ramPct.setTextFill(Color.web(ramHot ? RED : TEXT));

            card.state.getStyleClass().removeAll("state-ok", "state-load", "state-down", "state-warm");
            if (down) {
                card.state.setText("down");
                card.state.getStyleClass().add("state-down");
            } else if (worker.loadActive()) {
                card.state.setText("load");
                card.state.getStyleClass().add("state-load");
            } else if (warm) {
                card.state.setText("warm-up");
                card.state.getStyleClass().add("state-warm");
            } else {
                card.state.setText("ok");
                card.state.getStyleClass().add("state-ok");
            }

            List<String> sessionIds = engine.sessionIdsOn(worker.id);
            String sessionKey = String.join(",", sessionIds) + "|" + active + "|" + pending;
            if (!sessionKey.equals(card.lastSessionKey)) {
                card.lastSessionKey = sessionKey;
                rebuildSessions(card.sessions, worker.id, sessionIds, pending);
            }
            drawSpark(card.spark, worker.historySnapshot(), worker.loadActive(), down);
        }

        List<PlacementDecision> decisions = engine.decisions();
        logTable.getItems().setAll(decisions);
        if (!decisions.isEmpty()) {
            decisionDetail.setText(describe(decisions.get(0)));
        }
        updateHealth();
    }

    private void updateHealth() {
        int total = engine.workers().size();
        int up = 0;
        double worstP95 = 0;
        double lowestTps = 20;
        boolean anyLoad = false;
        for (SimulatedWorker worker : engine.workers()) {
            if (!worker.isDown()) {
                up++;
                worstP95 = Math.max(worstP95, worker.p95());
                lowestTps = Math.min(lowestTps, tps(worker.median()));
            }
            if (worker.loadActive()) {
                anyLoad = true;
            }
        }
        healthLabel.getStyleClass().removeAll("health-ok", "health-degraded", "health-down");
        if (up == 0) {
            healthLabel.setText("down · all workers unavailable");
            healthLabel.getStyleClass().add("health-down");
        } else if (anyLoad || worstP95 > 25 || lowestTps < 18) {
            healthLabel.setText("degraded · under load");
            healthLabel.getStyleClass().add("health-degraded");
        } else {
            healthLabel.setText("healthy · low lag");
            healthLabel.getStyleClass().add("health-ok");
        }
        healthStats.setText(up + "/" + total + " healthy · worst p95 " + fmt(worstP95)
                + " ms · lowest tps " + String.format("%.1f", lowestTps)
                + " · decisions " + engine.decisionCount());
    }

    private String describe(PlacementDecision decision) {
        StringBuilder sb = new StringBuilder();
        sb.append("session ").append(decision.sessionId)
                .append(" · mode ").append(decision.mode)
                .append(" · outcome ").append(decision.outcome);
        if (decision.handoffMs != null) {
            sb.append(" · handoff ").append(decision.handoffMs).append(" ms");
        }
        sb.append('\n').append("selected: ")
                .append(decision.selectedWorker == null ? "none" : decision.selectedWorker).append('\n');
        sb.append("reason: ").append(decision.reason).append("\n\n");
        sb.append(String.format("%-10s %-9s %-8s %-6s %s%n",
                "worker", "score", "median", "util", "eligibility"));
        for (Eligibility e : decision.workers) {
            String score = e.score == null ? "—" : String.format("%.4f", e.score);
            String util = e.capacity > 0 ? String.format("%.2f", (double) e.usedSlots / e.capacity) : "—";
            sb.append(String.format("%-10s %-9s %-8s %-6s %s%n",
                    e.workerId, score, fmt(e.msptMedian), util,
                    e.eligible ? "eligible" : e.reason));
        }
        return sb.toString();
    }

    private void drawSpark(Canvas canvas, double[] data, boolean loaded, boolean down) {
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = canvas.getWidth();
        double h = canvas.getHeight();
        g.clearRect(0, 0, w, h);
        if (data.length < 2) {
            return;
        }
        double max = 1.0;
        for (double v : data) {
            max = Math.max(max, v);
        }
        max = Math.max(45.0, max) * 1.15;

        g.setStroke(loaded ? Color.web(AMBER) : (down ? Color.web("#5a6577") : Color.web("#4cc2ff")));
        g.setLineWidth(1.5);
        g.beginPath();
        for (int i = 0; i < data.length; i++) {
            double x = (i / (double) (data.length - 1)) * (w - 2) + 1;
            double y = h - 2 - (data[i] / max) * (h - 4);
            if (i == 0) {
                g.moveTo(x, y);
            } else {
                g.lineTo(x, y);
            }
        }
        g.stroke();

        double yMax = h - 2 - (45.0 / max) * (h - 4);
        g.setStroke(Color.web(RED, 0.5));
        g.setLineDashes(3, 3);
        g.strokeLine(0, yMax, w, yMax);
        g.setLineDashes(0);
    }

    private String msptSummary(PlacementDecision decision) {
        StringBuilder sb = new StringBuilder();
        for (Eligibility e : decision.workers) {
            if (sb.length() > 0) {
                sb.append("  ");
            }
            sb.append(shortId(e.workerId)).append(' ').append(fmt(e.msptMedian));
        }
        return sb.toString();
    }

    private static String shortId(String workerId) {
        return workerId.startsWith("worker-") ? workerId.substring("worker-".length()) : workerId;
    }

    private static double tps(double median) {
        return median > 0 ? Math.min(20.0, 1000.0 / median) : 20.0;
    }

    private static String fmt(double value) {
        if (Double.isNaN(value)) {
            return "—";
        }
        return value >= 10 ? String.format("%.1f", value) : String.format("%.2f", value);
    }

    private static String formatRam(double mb) {
        return mb >= 1024 ? String.format("%.1f GB", mb / 1024.0) : String.format("%.0f MB", mb);
    }

    private static int clampInt(String text, int fallback, int min, int max) {
        try {
            int value = Integer.parseInt(text.trim());
            return Math.max(min, Math.min(max, value));
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
