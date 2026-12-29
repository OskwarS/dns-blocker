package dnsblocker.server;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.cache.DnsCache;
import dnsblocker.panel.BypassCheck;
import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.DnsQuery;
import dnsblocker.protocol.MalformedPacketException;
import dnsblocker.protocol.ResponseBuilder;
import dnsblocker.stats.Outcome;
import dnsblocker.stats.Stats;
import dnsblocker.upstream.Upstream;
import java.io.IOException;
import java.util.Optional;

/** Droga jednego zapytania od bajtów do bajtów. Nie wie, skąd pakiet przyszedł. */
public final class QueryHandler {
    private static final int HEADER_LENGTH = 12;
    private static final int OPCODE_MASK = 0x7800;
    private static final int RCODE_SERVER_FAILURE = 2;
    private static final int RCODE_NO_SUCH_DOMAIN = 3;
    private static final int RCODE_NOT_IMPLEMENTED = 4;
    /** Brak tej domeny Firefox rozumie jako prośbę, by sam nie włączał szyfrowanego DNS. */
    private static final String FIREFOX_CANARY = "use-application-dns.net";

    private final Blocklist blocklist;
    private final DnsCache cache;
    private final Upstream upstream;
    private final Stats stats;
    private final BypassCheck bypassCheck;

    public QueryHandler(Blocklist blocklist, DnsCache cache, Upstream upstream, Stats stats,
            BypassCheck bypassCheck) {
        this.blocklist = blocklist;
        this.cache = cache;
        this.upstream = upstream;
        this.stats = stats;
        this.bypassCheck = bypassCheck;
    }

    /** Pusty wynik oznacza, że na ten pakiet nie wolno odpowiadać. */
    public Optional<byte[]> handle(byte[] packet, boolean tcp) {
        long start = System.nanoTime();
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
        byte[] response = respond(packet, query, tcp, start);
        // Klient UDP przyjmie tylko tyle, ile zapowiedział; resztę odbierze po TCP.
        return Optional.of(!tcp && response.length > query.udpPayloadSize()
                ? ResponseBuilder.truncated(response, query.questionEnd())
                : response);
    }

    private byte[] respond(byte[] packet, DnsQuery query, boolean tcp, long start) {
        if ((query.flags() & OPCODE_MASK) != 0) {
            return ResponseBuilder.error(packet, query, RCODE_NOT_IMPLEMENTED);
        }
        String name = query.question().name();
        if (bypassCheck.observe(name) || name.equals(FIREFOX_CANARY)) {
            return ResponseBuilder.error(packet, query, RCODE_NO_SUCH_DOMAIN);
        }
        if (blocklist.isBlocked(name)) {
            return counted(ResponseBuilder.blocked(packet, query), query, Outcome.BLOCKED, start);
        }
        Optional<byte[]> cached = cache.get(packet, query);
        if (cached.isPresent()) {
            return counted(cached.get(), query, Outcome.CACHE, start);
        }
        try {
            byte[] response = upstream.query(packet, query, tcp);
            cache.put(query, response);
            return counted(response, query, Outcome.FORWARDED, start);
        } catch (IOException e) {
            byte[] response = ResponseBuilder.error(packet, query, RCODE_SERVER_FAILURE);
            return counted(response, query, Outcome.ERROR, start);
        }
    }

    private byte[] counted(byte[] response, DnsQuery query, Outcome outcome, long start) {
        // nanoTime, a nie zegar systemowy, bo tamten można przestawić w trakcie pomiaru.
        stats.record(query.question().name(), query.question().type(), outcome, System.nanoTime() - start);
        return response;
    }
}
