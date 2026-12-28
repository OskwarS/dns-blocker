package dnsblocker.protocol;

/**
 * Położenie rekordu w pakiecie. Nie kopiujemy jego danych: cache zmienia tylko TTL
 * bezpośrednio w bajtach, a reszta odpowiedzi wraca do klienta bez zmian.
 */
public record RecordInfo(Section section, int type, long ttl, int ttlOffset, int rdataOffset, int rdataLength) {
    public enum Section {
        ANSWER, AUTHORITY, ADDITIONAL
    }
}
