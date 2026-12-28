package dnsblocker.stats;

import java.time.Instant;

/** Jedno obsłużone zapytanie; {@code nanos} to czas przygotowania odpowiedzi. */
public record QueryEntry(Instant time, String domain, int type, Outcome outcome, long nanos) {
}
