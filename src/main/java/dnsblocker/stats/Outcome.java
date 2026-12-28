package dnsblocker.stats;

/** Skąd wzięła się odpowiedź. ERROR oznacza, że serwer nadrzędny nie odpowiedział. */
public enum Outcome {
    BLOCKED, CACHE, FORWARDED, ERROR
}
