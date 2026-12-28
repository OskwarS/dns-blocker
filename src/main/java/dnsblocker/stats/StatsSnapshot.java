package dnsblocker.stats;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Stan statystyk z jednej chwili.
 *
 * @param counts      liczba zapytań od startu; zawiera każdy wynik, także z zerem
 * @param medianNanos mediana z {@code recent}, zero bez danych
 * @param p99Nanos    99. percentyl z {@code recent}, zero bez danych
 * @param topBlocked  najczęściej blokowane domeny, od największej liczby
 * @param recent      ostatnie zapytania, od najnowszego
 */
public record StatsSnapshot(
        Duration uptime,
        Map<Outcome, Long> counts,
        long medianNanos,
        long p99Nanos,
        List<DomainCount> topBlocked,
        List<QueryEntry> recent) {

    public record DomainCount(String domain, long count) {
    }

    public long total() {
        return counts.values().stream().mapToLong(Long::longValue).sum();
    }
}
