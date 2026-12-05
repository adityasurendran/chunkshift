package dev.chunkshift.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReservationManagerTest {
    private static final long NOW = 1_800_000_000_000L;

    @Test
    void concurrentStartsCannotClaimTheLastSlot() throws Exception {
        ReservationManager reservations = new ReservationManager();
        int threads = 32;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            String session = "s" + i;
            futures.add(pool.submit(() -> {
                ready.countDown();
                try {
                    go.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                Optional<ReservationManager.Reservation> reservation =
                        reservations.reserve(session, "worker-a", 1, 0, 10_000, NOW);
                if (reservation.isPresent()) {
                    successes.incrementAndGet();
                }
            }));
        }
        ready.await();
        go.countDown();
        for (Future<?> future : futures) {
            future.get();
        }
        pool.shutdown();
        assertEquals(1, successes.get());
        assertEquals(1, reservations.size());
    }

    @Test
    void expiredReservationReturnsSlotAndIsReported() {
        ReservationManager reservations = new ReservationManager();
        assertTrue(reservations.reserve("s1", "worker-a", 1, 0, 1000, NOW).isPresent());
        assertTrue(reservations.reserve("s2", "worker-a", 1, 0, 1000, NOW).isEmpty());
        List<ReservationManager.Reservation> expired = reservations.sweep(NOW + 1000);
        assertEquals(1, expired.size());
        assertTrue(reservations.reserve("s2", "worker-a", 1, 0, 1000, NOW + 1001).isPresent());
    }

    @Test
    void releaseAndConfirmAreIdempotent() {
        ReservationManager reservations = new ReservationManager();
        assertTrue(reservations.reserve("s1", "worker-a", 2, 0, 10_000, NOW).isPresent());
        assertTrue(reservations.confirm("s1"));
        assertFalse(reservations.confirm("s1"));
        assertTrue(reservations.reserve("s2", "worker-a", 2, 0, 10_000, NOW).isPresent());
        assertTrue(reservations.release("s2").isPresent());
        assertFalse(reservations.release("s2").isPresent());
    }
}
