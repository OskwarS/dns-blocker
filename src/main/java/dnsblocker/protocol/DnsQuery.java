package dnsblocker.protocol;

/**
 * Odczytane zapytanie.
 *
 * @param questionEnd    pozycja pierwszego bajtu za pytaniem
 * @param udpPayloadSize największa odpowiedź UDP, jaką przyjmie klient
 */
public record DnsQuery(
        int id,
        int flags,
        Question question,
        int questionEnd,
        boolean hasEdns,
        int udpPayloadSize,
        boolean dnssecOk,
        boolean checkingDisabled) {
}
