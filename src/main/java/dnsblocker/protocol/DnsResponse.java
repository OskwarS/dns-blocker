package dnsblocker.protocol;

import java.util.List;

/** Odczytana odpowiedź. {@code questionEnd} to pozycja pierwszego bajtu za pytaniem. */
public record DnsResponse(
        int id,
        int flags,
        int rcode,
        boolean truncated,
        Question question,
        int questionEnd,
        List<RecordInfo> records) {
}
