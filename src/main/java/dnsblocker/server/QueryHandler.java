package dnsblocker.server;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.DnsQuery;
import dnsblocker.protocol.MalformedPacketException;
import dnsblocker.protocol.ResponseBuilder;
import dnsblocker.upstream.Upstream;
import java.io.IOException;
import java.util.Optional;

/** Droga jednego zapytania od bajtów do bajtów. Nie wie, skąd pakiet przyszedł. */
public final class QueryHandler {
    private static final int HEADER_LENGTH = 12;
    private static final int OPCODE_MASK = 0x7800;
    private static final int RCODE_SERVER_FAILURE = 2;
    private static final int RCODE_NOT_IMPLEMENTED = 4;

    private final Blocklist blocklist;
    private final Upstream upstream;

    public QueryHandler(Blocklist blocklist, Upstream upstream) {
        this.blocklist = blocklist;
        this.upstream = upstream;
    }

    /** Pusty wynik oznacza, że na ten pakiet nie wolno odpowiadać. */
    public Optional<byte[]> handle(byte[] packet) {
        // Odpowiadanie na odpowiedzi (flaga QR) mogłoby zapętlić dwa serwery.
        if (packet.length < HEADER_LENGTH || (packet[2] & 0x80) != 0) {
            return Optional.empty();
        }
        DnsQuery query;
        try {
            query = DnsParser.parseQuery(packet);
        } catch (MalformedPacketException e) {
            return Optional.of(ResponseBuilder.formatError(packet));
        }
        if ((query.flags() & OPCODE_MASK) != 0) {
            return Optional.of(ResponseBuilder.error(packet, query, RCODE_NOT_IMPLEMENTED));
        }
        if (blocklist.isBlocked(query.question().name())) {
            return Optional.of(ResponseBuilder.blocked(packet, query));
        }
        try {
            return Optional.of(upstream.query(packet, query));
        } catch (IOException e) {
            return Optional.of(ResponseBuilder.error(packet, query, RCODE_SERVER_FAILURE));
        }
    }
}
