package dnsblocker.server;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.cache.DnsCache;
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
    private final DnsCache cache;
    private final Upstream upstream;

    public QueryHandler(Blocklist blocklist, DnsCache cache, Upstream upstream) {
        this.blocklist = blocklist;
        this.cache = cache;
        this.upstream = upstream;
    }

    /** Pusty wynik oznacza, że na ten pakiet nie wolno odpowiadać. */
    public Optional<byte[]> handle(byte[] packet, boolean tcp) {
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
        byte[] response = respond(packet, query, tcp);
        // Klient UDP przyjmie tylko tyle, ile zapowiedział; resztę odbierze po TCP.
        return Optional.of(!tcp && response.length > query.udpPayloadSize()
                ? ResponseBuilder.truncated(response, query.questionEnd())
                : response);
    }

    private byte[] respond(byte[] packet, DnsQuery query, boolean tcp) {
        if ((query.flags() & OPCODE_MASK) != 0) {
            return ResponseBuilder.error(packet, query, RCODE_NOT_IMPLEMENTED);
        }
        if (blocklist.isBlocked(query.question().name())) {
            return ResponseBuilder.blocked(packet, query);
        }
        Optional<byte[]> cached = cache.get(packet, query);
        if (cached.isPresent()) {
            return cached.get();
        }
        try {
            byte[] response = upstream.query(packet, query, tcp);
            cache.put(query, response);
            return response;
        } catch (IOException e) {
            return ResponseBuilder.error(packet, query, RCODE_SERVER_FAILURE);
        }
    }
}
