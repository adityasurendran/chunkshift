package dev.chunkshift.demo;

import dev.chunkshift.demo.engine.PlacementResult;
import dev.chunkshift.demo.engine.SimulationEngine;
import javafx.application.Application;

/**
 * Entry point. Run the desktop GUI normally, or pass {@code --smoke} to run a
 * short headless exercise of the real placement engine and print the result
 * (useful in CI and for a quick sanity check without a display).
 */
public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        for (String arg : args) {
            if ("--smoke".equals(arg)) {
                runSmoke();
                return;
            }
        }
        Application.launch(DemoApp.class, args);
    }

    private static void runSmoke() {
        SimulationEngine engine = new SimulationEngine();
        for (int i = 0; i < 40; i++) {
            engine.advanceTick(); // warm up the rolling tick windows
        }
        System.out.println("[smoke] workers warmed up");

        engine.startLoad("worker-a", 600, 60);
        for (int i = 0; i < 100; i++) {
            engine.advanceTick(); // fill the 100-tick window so the median rises
        }

        PlacementResult result = engine.place("SmokeTester");
        String chosen = result.placement().selectedWorkerId;
        System.out.println("[smoke] adaptive placement -> " + chosen);
        System.out.println("[smoke] reason: " + result.placement().publicReason);
        System.out.println("worker-a median mspt = " + fmt(engine.worker("worker-a").median()));
        System.out.println("worker-b median mspt = " + fmt(engine.worker("worker-b").median()));

        boolean ok = "worker-b".equals(chosen);
        System.out.println(ok ? "SMOKE_OK" : "SMOKE_UNEXPECTED");
        if (!ok) {
            System.exit(1);
        }
    }

    private static String fmt(double v) {
        return String.format("%.2f", v);
    }
}
