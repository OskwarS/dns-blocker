package dnsblocker.stats;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.stats.StatsSnapshot.DomainCount;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

class StatsTest {
    private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

    private volatile Instant now = START;
    private final Stats stats = new Stats(() -> now);

    @Test
    void isEmptyAtStart() {
        assertEquals(
                new StatsSnapshot(Duration.ZERO, counts(0, 0, 0, 0), 0, 0, List.of(), List.of()),
                stats.snapshot());
    }

    @Test
    void countsOutcomesAndUptime() {
        stats.record("ads.example.com", 1, Outcome.BLOCKED, 10);
        stats.record("ads.example.com", 28, Outcome.BLOCKED, 10);
        stats.record("example.com", 1, Outcome.FORWARDED, 10);
        stats.record("example.com", 1, Outcome.CACHE, 10);
        stats.record("down.example.com", 1, Outcome.ERROR, 10);
        now = START.plusSeconds(90);

        StatsSnapshot snapshot = stats.snapshot();
        assertEquals(counts(2, 1, 1, 1), snapshot.counts());
        assertEquals(5, snapshot.total());
        assertEquals(Duration.ofSeconds(90), snapshot.uptime());
    }

    @Test
    void remembersEntryDetailsFromNewest() {
        stats.record("first.example.com", 1, Outcome.CACHE, 111);
        now = START.plusSeconds(5);
        stats.record("second.example.com", 28, Outcome.BLOCKED, 222);

        assertEquals(List.of(
                new QueryEntry(START.plusSeconds(5), "second.example.com", 28, Outcome.BLOCKED, 222),
                new QueryEntry(START, "first.example.com", 1, Outcome.CACHE, 111)), stats.snapshot().recent());
    }

    @Test
    void keepsOnlyLastThousandButCountsAll() {
        for (int i = 1; i <= 1500; i++) {
            stats.record("d" + i + ".example.com", 1, Outcome.CACHE, i);
        }

        StatsSnapshot snapshot = stats.snapshot();
        assertEquals(1500, snapshot.total());
        assertEquals(LongStream.iterate(1500, i -> i - 1).limit(1000).boxed().toList(),
                snapshot.recent().stream().map(QueryEntry::nanos).toList());
        // Czasy 501..1500: starsze nie wpływają już na percentyle.
        assertEquals(1000, snapshot.medianNanos());
        assertEquals(1490, snapshot.p99Nanos());
    }

    @Test
    void computesPercentilesRegardlessOfOrder() {
        List<Long> times = new ArrayList<>(LongStream.rangeClosed(1, 100).boxed().toList());
        Collections.shuffle(times, new Random(7));
        times.forEach(nanos -> stats.record("example.com", 1, Outcome.CACHE, nanos));

        assertEquals(50, stats.snapshot().medianNanos());
        assertEquals(99, stats.snapshot().p99Nanos());
    }

    @Test
    void computesPercentilesOfSingleEntry() {
        stats.record("example.com", 1, Outcome.CACHE, 42);

        assertEquals(42, stats.snapshot().medianNanos());
        assertEquals(42, stats.snapshot().p99Nanos());
    }

    @Test
    void ranksTenMostBlockedDomains() {
        for (int domain = 1; domain <= 12; domain++) {
            for (int i = 0; i < domain; i++) {
                stats.record("d" + domain + ".example.com", 1, Outcome.BLOCKED, 1);
            }
        }
        for (int i = 0; i < 50; i++) {
            stats.record("allowed.example.com", 1, Outcome.FORWARDED, 1);
        }

        List<DomainCount> top = stats.snapshot().topBlocked();
        assertEquals(10, top.size());
        assertEquals(new DomainCount("d12.example.com", 12), top.getFirst());
        assertEquals(new DomainCount("d3.example.com", 3), top.getLast());
    }

    @Test
    void limitsNumberOfRankedDomains() {
        stats.record("known.example.com", 1, Outcome.BLOCKED, 1);
        for (int i = 1; i < 10_000; i++) {
            stats.record("d" + i + ".example.com", 1, Outcome.BLOCKED, 1);
        }
        for (int i = 0; i < 5; i++) {
            stats.record("late.example.com", 1, Outcome.BLOCKED, 1);
            stats.record("known.example.com", 1, Outcome.BLOCKED, 1);
        }

        List<DomainCount> top = stats.snapshot().topBlocked();
        assertEquals(new DomainCount("known.example.com", 6), top.getFirst());
        assertTrue(top.stream().noneMatch(entry -> entry.domain().equals("late.example.com")), top.toString());
        assertEquals(10_010, stats.snapshot().total()); // w liczniku ogólnym są wszystkie
    }

    @Test
    void losesNothingWithManyThreads() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> writers = new ArrayList<>();
        for (int t = 0; t < 16; t++) {
            writers.add(Thread.ofPlatform().start(() -> {
                awaitQuietly(start);
                for (int i = 0; i < 10_000; i++) {
                    stats.record("ads.example.com", 1, Outcome.BLOCKED, 1);
                }
            }));
        }
        AtomicBoolean consistent = new AtomicBoolean(true);
        AtomicBoolean finished = new AtomicBoolean();
        Thread reader = Thread.ofPlatform().start(() -> {
            awaitQuietly(start);
            while (!finished.get()) {
                StatsSnapshot snapshot = stats.snapshot();
                long ranked = snapshot.topBlocked().stream().mapToLong(DomainCount::count).sum();
                if (ranked != snapshot.total() || snapshot.recent().size() != Math.min(1000, snapshot.total())) {
                    consistent.set(false);
                }
            }
        });
        start.countDown();
        for (Thread writer : writers) {
            writer.join();
        }
        finished.set(true);
        reader.join();

        assertEquals(160_000, stats.snapshot().total());
        assertTrue(consistent.get(), "odczyt w trakcie zapisu pokazał niespójne liczby");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static Map<Outcome, Long> counts(long blocked, long cache, long forwarded, long error) {
        return Map.of(Outcome.BLOCKED, blocked, Outcome.CACHE, cache,
                Outcome.FORWARDED, forwarded, Outcome.ERROR, error);
    }
}
