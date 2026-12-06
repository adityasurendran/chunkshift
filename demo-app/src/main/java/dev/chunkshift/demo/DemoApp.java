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
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * JavaFX desktop app that drives the real ChunkShift placement engine against a
 * simulated two-worker cluster. It reuses {@code core/} classes (Scheduler,
 * ReservationManager, RollingTickWindow, DTOs) so the placement behaviour on
 * screen is exactly what the Velocity proxy runs.
 */
public final class DemoApp extends Application {

    private static final String BG = "#0b0f14";
    private static final String PANEL = "#121821";
    private static final String PANEL2 = "#161d28";
    private static final String BORDER = "#223042";
    private static final String TEXT = "#d7e0ea";
    private static final String MUTED = "#7d8ba1";
    private static final String ACCENT = "#4cc2ff";
    private static final String GREEN = "#3ddc84";
    private static final String AMBER = "#ffc24b";
    private static final String RED = "#ff5d5d";

    private final SimulationEngine engine = new SimulationEngine();
    private final Map<String, WorkerCard> cards = new HashMap<>();
    private final Map<String, ToggleButton> modeButtons = new HashMap<>();

    private TableView<PlacementDecision> logTable;
    private TextArea decisionDetail;
    private Label healthLabel;
    private Label healthStats;
    private int playerSeq = 0;
    private Stage stage;

    private static final class WorkerCard {
        Label state;
        Label median;
        Label p95;
        Label tps;
        Label slots;
        Label load;
        Label remaining;
        Label sessions;
        Canvas spark;
        Button toggle;
        Button load600;
        Button load1200;
    }

    @Override
    public void start(Stage stage) {
        this.stage = stage;
        BorderPane root = new BorderPane();
        root.setStyle("-fx-background-color: " + BG + ";");
        root.setTop(buildTop());
        root.setCenter(buildCenter());
        root.setBottom(buildBottom());

        Scene scene = new Scene(root, 1240, 820);
        scene.setFill(Color.web(BG));
        stage.setTitle("ChunkShift — load-aware placement demo");
        stage.setScene(scene);
        stage.show();

        Timeline refresh = new Timeline(new KeyFrame(Duration.millis(100), e -> refreshUi()));
        refresh.setCycleCount(Timeline.INDEFINITE);
        refresh.play();
    }

    private VBox buildTop() {
        VBox top = new VBox(6);
        top.setPadding(new Insets(14, 16, 6, 16));

        HBox titleRow = new HBox(10);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        Label title = new Label("ChunkShift");
        title.setFont(Font.font(null, FontWeight.BOLD, 22));
        title.setTextFill(Color.web(ACCENT));
        Label subtitle = new Label("· load-aware placement demo (real scheduler, simulated telemetry)");
        subtitle.setTextFill(Color.web(MUTED));
        titleRow.getChildren().addAll(title, subtitle);

        HBox controls = new HBox(12);
        controls.setAlignment(Pos.CENTER_LEFT);
        controls.setPadding(new Insets(6, 0, 0, 0));

        Label modeLabel = new Label("Placement mode:");
        modeLabel.setTextFill(Color.web(MUTED));

        ToggleGroup group = new ToggleGroup();
        for (PlacementMode mode : PlacementMode.values()) {
            ToggleButton button = new ToggleButton(mode.id());
            button.setToggleGroup(group);
            button.setUserData(mode);
            button.setTextFill(Color.web(TEXT));
            button.setStyle(toggleStyle(false));
            modeButtons.put(mode.id(), button);
            controls.getChildren().add(button);
        }
        modeButtons.get(PlacementMode.ADAPTIVE.id()).setSelected(true);
        group.selectedToggleProperty().addListener((obs, old, selected) -> {
            if (selected != null) {
                PlacementMode mode = (PlacementMode) selected.getUserData();
                engine.setMode(mode);
                for (ToggleButton button : modeButtons.values()) {
                    button.setStyle(toggleStyle(button.isSelected()));
                }
            }
        });
        for (ToggleButton button : modeButtons.values()) {
            button.setStyle(toggleStyle(button.isSelected()));
        }

        Button spawn = new Button("+ Spawn new session");
        spawn.setStyle(accentButtonStyle());
        spawn.setOnAction(e -> spawnSession());

        Button reset = new Button("Reset arenas");
        reset.setStyle(neutralButtonStyle());
        reset.setOnAction(e -> {
            engine.resetArenas();
            refreshUi();
        });

        Button export = new Button("Export decisions (JSONL)");
        export.setStyle(neutralButtonStyle());
        export.setOnAction(e -> exportDecisions(this.stage));

        controls.getChildren().addAll(modeLabel, spawn, reset, export);

        top.getChildren().addAll(titleRow, controls);
        return top;
    }

    private HBox buildCenter() {
        HBox center = new HBox(14);
        center.setPadding(new Insets(8, 16, 8, 16));

        VBox left = new VBox(14);
        left.setPrefWidth(560);
        left.setFillWidth(true);
        HBox.setHgrow(left, Priority.ALWAYS);

        VBox cardsBox = new VBox(14);
        cardsBox.setFillWidth(true);
        for (SimulatedWorker worker : engine.workers()) {
            WorkerCard card = new WorkerCard();
            cardsBox.getChildren().add(buildWorkerCard(worker, card));
            cards.put(worker.id, card);
        }
        left.getChildren().add(cardsBox);

        VBox right = new VBox(14);
        right.setPrefWidth(640);
        HBox.setHgrow(right, Priority.ALWAYS);
        right.getChildren().addAll(buildLogPanel(), buildDecisionPanel());

        center.getChildren().addAll(left, right);
        return center;
    }

    private VBox buildBottom() {
        healthLabel = new Label("healthy · low lag");
        healthLabel.setFont(Font.font(null, FontWeight.BOLD, 14));
        healthLabel.setTextFill(Color.web(GREEN));
        healthStats = new Label("");
        healthStats.setTextFill(Color.web(MUTED));

        HBox bar = new HBox(12);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(8, 16, 12, 16));
        bar.getChildren().addAll(healthLabel, healthStats);
        return new VBox(bar);
    }

    private Region buildWorkerCard(SimulatedWorker worker, WorkerCard card) {
        VBox box = new VBox(8);
        box.setPadding(new Insets(12));
        box.setStyle(panelStyle());
        box.setUserData(worker.id);

        HBox header = new HBox(8);
        header.setAlignment(Pos.CENTER_LEFT);
        Label name = new Label(worker.label);
        name.setFont(Font.font(null, FontWeight.BOLD, 15));
        name.setTextFill(Color.web(TEXT));
        Label machine = new Label(worker.machine);
        machine.setTextFill(Color.web(MUTED));
        machine.setFont(Font.font("Consolas", 11));
        card.state = new Label("ok");
        card.state.setFont(Font.font(null, FontWeight.BOLD, 11));
        card.state.setTextFill(Color.web(GREEN));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        header.getChildren().addAll(name, machine, spacer, card.state);

        GridPane metrics = new GridPane();
        metrics.setHgap(8);
        metrics.setVgap(6);
        card.median = metric(metrics, 0, "median mspt");
        card.p95 = metric(metrics, 1, "p95 mspt");
        card.tps = metric(metrics, 2, "tps");
        card.slots = metric(metrics, 3, "slots");
        card.load = metric(metrics, 4, "load mobs");
        card.remaining = metric(metrics, 5, "load left");

        card.spark = new Canvas(500, 48);

        HBox actions = new HBox(8);
        card.load600 = new Button("Load 600 · 60s");
        card.load600.setStyle(neutralButtonStyle());
        card.load1200 = new Button("Load 1200 · 60s");
        card.load1200.setStyle(neutralButtonStyle());
        card.toggle = new Button("Take down");
        card.toggle.setStyle(dangerButtonStyle());
        actions.getChildren().addAll(card.load600, card.load1200, card.toggle);

        card.sessions = new Label("sessions: none");
        card.sessions.setTextFill(Color.web(MUTED));
        card.sessions.setFont(Font.font("Consolas", 11));

        String id = worker.id;
        card.load600.setOnAction(e -> {
            engine.startLoad(id, 600, 60);
            refreshUi();
        });
        card.load1200.setOnAction(e -> {
            engine.startLoad(id, 1200, 60);
            refreshUi();
        });
        card.toggle.setOnAction(e -> {
            engine.toggleWorker(id);
            card.toggle.setText(engine.worker(id).isDown() ? "Bring up" : "Take down");
            refreshUi();
        });

        box.getChildren().addAll(header, metrics, card.spark, actions, card.sessions);
        return box;
    }

    private Label metric(GridPane grid, int column, String key) {
        Label k = new Label(key);
        k.setTextFill(Color.web(MUTED));
        k.setFont(Font.font(null, FontWeight.NORMAL, 10));
        Label v = new Label("—");
        v.setTextFill(Color.web(TEXT));
        v.setFont(Font.font("Consolas", FontWeight.BOLD, 17));
        VBox cell = new VBox(2, k, v);
        grid.add(cell, column, 0);
        GridPane.setHgrow(cell, Priority.ALWAYS);
        return v;
    }

    private VBox buildLogPanel() {
        VBox panel = new VBox(6);
        panel.setStyle(panelStyle());
        panel.setPadding(new Insets(10));

        Label heading = new Label("Decision log");
        heading.setFont(Font.font(null, FontWeight.BOLD, 12));
        heading.setTextFill(Color.web(MUTED));

        logTable = new TableView<>();
        logTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);
        logTable.setPrefHeight(340);

        logTable.getColumns().addAll(
                column("time", 110, d -> d.timestamp.substring(11, 19)),
                column("session", 70, d -> d.sessionId),
                column("mode", 76, d -> d.mode),
                column("A mspt", 62, d -> fmt(medianFor(d, "worker-a"))),
                column("B mspt", 62, d -> fmt(medianFor(d, "worker-b"))),
                column("chosen", 76, d -> d.selectedWorker == null ? "RETRY" : d.selectedWorker),
                column("outcome", 72, d -> d.outcome),
                column("reason", 320, d -> d.reason));

        VBox.setVgrow(logTable, Priority.ALWAYS);
        panel.getChildren().addAll(heading, logTable);
        return panel;
    }

    private VBox buildDecisionPanel() {
        VBox panel = new VBox(6);
        panel.setStyle(panelStyle());
        panel.setPadding(new Insets(10));

        Label heading = new Label("Last placement decision");
        heading.setFont(Font.font(null, FontWeight.BOLD, 12));
        heading.setTextFill(Color.web(MUTED));

        decisionDetail = new TextArea();
        decisionDetail.setEditable(false);
        decisionDetail.setWrapText(true);
        decisionDetail.setPrefHeight(170);
        decisionDetail.setStyle("-fx-control-inner-background: " + PANEL2 + "; -fx-text-fill: " + ACCENT + "; "
                + "-fx-font-family: Consolas; -fx-font-size: 12px; -fx-highlight-fill: #223042;");

        VBox.setVgrow(decisionDetail, Priority.ALWAYS);
        panel.getChildren().addAll(heading, decisionDetail);
        return panel;
    }

    private TableColumn<PlacementDecision, String> column(String title, double width,
                                                          java.util.function.Function<PlacementDecision, String> fn) {
        TableColumn<PlacementDecision, String> column = new TableColumn<>(title);
        column.setPrefWidth(width);
        column.setCellValueFactory(cd -> new ReadOnlyStringWrapper(fn.apply(cd.getValue())));
        return column;
    }

    private void spawnSession() {
        playerSeq += 1;
        PlacementResult result = engine.place("Player" + playerSeq);
        if (result.reserved()) {
            long delayMs = 600 + (long) (Math.random() * 600);
            PauseTransition pause = new PauseTransition(Duration.millis(delayMs));
            pause.setOnFinished(e -> {
                engine.confirm(result.sessionId());
                refreshUi();
            });
            pause.play();
        }
        refreshUi();
    }

    private void exportDecisions(Stage stage) {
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
            healthStats.setText("exported " + decisions.size() + " decisions to " + file.getAbsolutePath());
        } catch (Exception ex) {
            healthStats.setText("export failed: " + ex.getMessage());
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
            card.remaining.setText(worker.loadActive()
                    ? (worker.loadRemainingMs() / 1000) + "s"
                    : "—");

            if (down) {
                card.state.setText("down");
                card.state.setTextFill(Color.web(RED));
            } else if (worker.loadActive()) {
                card.state.setText("load");
                card.state.setTextFill(Color.web(AMBER));
            } else if (warm) {
                card.state.setText("warm-up");
                card.state.setTextFill(Color.web(MUTED));
            } else {
                card.state.setText("ok");
                card.state.setTextFill(Color.web(GREEN));
            }

            card.sessions.setText("sessions: " + active + " active, " + pending + " pending");

            drawSpark(card.spark, worker.historySnapshot(), worker.loadActive(), down);
        }

        List<PlacementDecision> decisions = engine.decisions();
        logTable.getItems().setAll(decisions);

        if (!decisions.isEmpty()) {
            decisionDetail.setText(describe(decisions.get(0)));
        } else {
            decisionDetail.setText("No session placed yet — press “+ Spawn new session”.");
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
        if (up == 0) {
            healthLabel.setText("down · all workers unavailable");
            healthLabel.setTextFill(Color.web(RED));
        } else if (anyLoad || worstP95 > 25 || lowestTps < 18) {
            healthLabel.setText("degraded · under load");
            healthLabel.setTextFill(Color.web(AMBER));
        } else {
            healthLabel.setText("healthy · low lag");
            healthLabel.setTextFill(Color.web(GREEN));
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

        g.setStroke(loaded ? Color.web(AMBER) : (down ? Color.web("#5a6577") : Color.web(ACCENT)));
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

    private static double medianFor(PlacementDecision decision, String workerId) {
        for (Eligibility e : decision.workers) {
            if (workerId.equals(e.workerId)) {
                return e.msptMedian;
            }
        }
        return Double.NaN;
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

    private static String panelStyle() {
        return "-fx-background-color: " + PANEL + "; -fx-border-color: " + BORDER
                + "; -fx-border-radius: 12; -fx-background-radius: 12;";
    }

    private static String neutralButtonStyle() {
        return "-fx-background-color: " + PANEL2 + "; -fx-text-fill: " + TEXT
                + "; -fx-border-color: " + BORDER + "; -fx-border-radius: 8; -fx-background-radius: 8;";
    }

    private static String dangerButtonStyle() {
        return "-fx-background-color: " + PANEL2 + "; -fx-text-fill: #ffb3b3"
                + "; -fx-border-color: #6b2b2b; -fx-border-radius: 8; -fx-background-radius: 8;";
    }

    private static String accentButtonStyle() {
        return "-fx-background-color: #1d4a6b; -fx-text-fill: #dff1ff; -fx-border-color: #2b6ea3"
                + "; -fx-border-radius: 8; -fx-background-radius: 8; -fx-font-weight: bold;";
    }

    private static String toggleStyle(boolean selected) {
        return "-fx-background-color: " + (selected ? "#16324a" : PANEL2)
                + "; -fx-text-fill: " + (selected ? "#55ffff" : TEXT)
                + "; -fx-border-color: " + (selected ? ACCENT : BORDER)
                + "; -fx-border-radius: 8; -fx-background-radius: 8;";
    }
}
