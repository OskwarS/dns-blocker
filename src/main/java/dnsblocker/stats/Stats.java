package dnsblocker.stats;

import dnsblocker.stats.StatsSnapshot.DomainCount;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Statystyki trzymane tylko w pamięci, o stałym górnym rozmiarze.
 *
 * <p>Jedna blokada chroni całość, dzięki czemu liczniki, ranking i historia zawsze do siebie pasują.
 */
public final class Stats {
    private static final int HISTORY_SIZE = 1000;
    private static final int MAX_RANKED_DOMAINS = 10_000;
    private static final int TOP_SIZE = 10;

    private final InstantSource clock;
    private final Instant startedAt;
    private final ReentrantLock lock = new ReentrantLock();

    // Pola niżej wolno czytać i zmieniać tylko pod blokadą.
    private final long[] counts = new long[Outcome.values().length];
    private final Map<String, Long> blockedDomains = new HashMap<>();
    /** Bufor cykliczny: wpis numer n leży na pozycji n % rozmiar, więc nowy nadpisuje najstarszy. */
    private final QueryEntry[] history = new QueryEntry[HISTORY_SIZE];
    private long recorded;

    public Stats(InstantSource clock) {
        this.clock = clock;
        this.startedAt = clock.instant();
    }

    public void record(String domain, int type, Outcome outcome, long nanos) {
        lock.lock();
        try {
            history[(int) (recorded % HISTORY_SIZE)] = new QueryEntry(clock.instant(), domain, type, outcome, nanos);
            recorded++;
            counts[outcome.ordinal()]++;
            // Limit chroni pamięć przed programem, który pyta o coraz to nowe subdomeny.
            if (outcome == Outcome.BLOCKED
                    && (blockedDomains.size() < MAX_RANKED_DOMAINS || blockedDomains.containsKey(domain))) {
                blockedDomains.merge(domain, 1L, Long::sum);
            }
        } finally {
            lock.unlock();
        }
    }

    public StatsSnapshot snapshot() {
        Map<Outcome, Long> countsCopy = new EnumMap<>(Outcome.class);
        List<QueryEntry> recent = new ArrayList<>(HISTORY_SIZE);
        Map<String, Long> blockedCopy;
        lock.lock();
        try {
            for (Outcome outcome : Outcome.values()) {
                countsCopy.put(outcome, counts[outcome.ordinal()]);
            }
            for (long n = recorded - 1; n >= Math.max(0, recorded - HISTORY_SIZE); n--) {
                recent.add(history[(int) (n % HISTORY_SIZE)]);
            }
            blockedCopy = new HashMap<>(blockedDomains);
        } finally {
            lock.unlock();
        }
        // Sortowanie działa już na kopiach, więc nie wstrzymuje zapytań.
        long[] sortedNanos = recent.stream().mapToLong(QueryEntry::nanos).sorted().toArray();
        return new StatsSnapshot(
                Duration.between(startedAt, clock.instant()),
                countsCopy,
                percentile(sortedNanos, 50),
                percentile(sortedNanos, 99),
                top(blockedCopy),
                List.copyOf(recent));
    }

    /** Najmniejsza wartość, od której nie większych jest co najmniej {@code percent} procent wyników. */
    private static long percentile(long[] sorted, int percent) {
        if (sorted.length == 0) {
            return 0;
        }
        int rank = Math.ceilDiv(sorted.length * percent, 100);
        return sorted[rank - 1];
    }

    private static List<DomainCount> top(Map<String, Long> blocked) {
        return blocked.entrySet().stream()
                .map(entry -> new DomainCount(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparingLong(DomainCount::count).reversed().thenComparing(DomainCount::domain))
                .limit(TOP_SIZE)
                .toList();
    }
}
