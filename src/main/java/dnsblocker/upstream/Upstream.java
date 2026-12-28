package dnsblocker.upstream;

import dnsblocker.protocol.DnsQuery;
import java.io.IOException;

/** Serwer DNS, który zna odpowiedzi na zapytania, których nie blokujemy. */
public interface Upstream {
    /** Zwraca odpowiedź z identyfikatorem klienta albo zgłasza wyjątek, gdy odpowiedzi nie ma. */
    byte[] query(byte[] query, DnsQuery parsed, boolean tcp) throws IOException;
}
