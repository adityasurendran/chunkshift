package dev.chunkshift.demo;

import java.util.ArrayList;
import java.util.List;

/** Wire format shared between a hosting Aether app and a joining one. */
public final class ClusterView {
    public String host;
    public String mode;
    public long timestampMs;
    public List<Worker> workers = new ArrayList<>();

    public static final class Worker {
        public String id;
        public String label;
        public String machine;
        public double mspt;
        public double p95;
        public double ramUsedMb;
        public double ramTotalMb;
        public int active;
        public int pending;
        public int capacity;
        public int loadMobs;
        public boolean loadActive;
        public boolean down;
    }
}
