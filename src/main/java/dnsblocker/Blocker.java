package dnsblocker;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.cache.DnsCache;
import dnsblocker.panel.BypassCheck;
import dnsblocker.panel.PanelServer;
import dnsblocker.protocol.DnsParser;
import dnsblocker.protocol.DnsResponse;
import dnsblocker.protocol.MalformedPacketException;
import dnsblocker.server.DnsServer;
import dnsblocker.server.QueryHandler;
import dnsblocker.stats.Stats;
import dnsblocker.upstream.NetworkUpstream;
import dnsblocker.upstream.Upstream;
import dnsblocker.windows.AdapterDns;
import dnsblocker.windows.DnsSwitcher;
import dnsblocker.windows.PortOwner;
import dnsblocker.windows.StateFile;
import dnsblocker.windows.SystemDns;
import java.io.IOException;
import java.io.PrintStream;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Function;

/**
 * Uruchamia i zatrzymuje cały program.
 *
 * <p>DNS systemu zmieniamy na samym końcu, gdy wszystko inne już działa, a przywracamy
 * na samym początku zamykania. Dzięki temu Windows nigdy nie pyta serwera, którego nie ma.
 */
final class Blocker implements AutoCloseable {
    private static final int MAX_CONCURRENT = 1000;
    private static final int CACHE_ENTRIES = 10_000;
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(5);
    private static final int RCODE_MASK = 0xF;
    /** Pytanie o adres IPv4 domeny example.com. */
    static final byte[] TEST_QUERY = HexFormat.of().parseHex(
            "000101000001000000000000" + "076578616d706c6503636f6d00" + "00010001");

    interface BlocklistSource {
        Blocklist load() throws IOException;
    }

    private interface Opening {
        void run() throws IOException;
    }

    private final Options options;
    private final SystemDns dns;
    private final StateFile state;
    private final Path lockFile;
    private final PortOwner portOwner;
    private final BlocklistSource blocklists;
    private final Function<List<InetAddress>, Upstream> upstreams;
    private final PrintStream out;

    private final Object closing = new Object();
    // Pola niżej chroni this; Ctrl+C uruchamia close() w osobnym wątku.
    private boolean closed;
    private DnsSwitcher switcher;
    private DnsServer server;
    private PanelServer panel;

    Blocker(Options options, SystemDns dns, StateFile state, Path lockFile, PortOwner portOwner,
            BlocklistSource blocklists, Function<List<InetAddress>, Upstream> upstreams, PrintStream out) {
        this.options = options;
        this.dns = dns;
        this.state = state;
        this.lockFile = lockFile;
        this.portOwner = portOwner;
        this.blocklists = blocklists;
        this.upstreams = upstreams;
        this.out = out;
    }

    /** Po wyjątku trzeba wywołać {@link #close()}, żeby zwolnić to, co zdążyło się otworzyć. */
    void start() throws IOException {
        if (options.systemDns()) {
            openUnlessClosed(() -> switcher = DnsSwitcher.open(dns, state, lockFile));
            if (switcher.restore()) {
                out.println("Przywrócono ustawienia DNS z poprzedniego, przerwanego uruchomienia.");
            }
        }
        List<InetAddress> servers = options.upstreams().isEmpty() ? systemServers() : options.upstreams();
        out.println("Zapytania przekazuję do: " + describe(servers));

        Blocklist blocklist = blocklists.load();
        out.println("Blokowane domeny: " + blocklist.blocked().size()
                + ", wyjątki: " + blocklist.allowed().size());

        Stats stats = new Stats(InstantSource.system());
        BypassCheck bypassCheck = new BypassCheck();
        DnsCache cache = new DnsCache(CACHE_ENTRIES, InstantSource.system());
        QueryHandler handler = new QueryHandler(blocklist, cache, upstreams.apply(servers), stats, bypassCheck);
        openPort(options.port(), () -> {
            // Tylko adresy pętli zwrotnej: serwer jest niedostępny dla innych urządzeń w sieci.
            server = new DnsServer(handler, List.of(new InetSocketAddress("127.0.0.1", options.port()),
                    new InetSocketAddress("::1", options.port())), MAX_CONCURRENT);
            server.start();
        });
        openPort(options.panelPort(), () -> {
            panel = new PanelServer(stats, server::droppedCount, bypassCheck,
                    options.systemDns(), options.panelPort());
            panel.start();
        });

        if (options.systemDns()) {
            testServer(servers);
            switcher.engage();
        }
    }

    /** Ctrl+C przed otwarciem przerywa start, a po otwarciu close() widzi już nowy zasób. */
    private synchronized void openUnlessClosed(Opening opening) throws IOException {
        if (closed) {
            throw new IllegalStateException("Start przerwany");
        }
        opening.run();
    }

    private void openPort(int port, Opening opening) throws IOException {
        try {
            openUnlessClosed(opening);
        } catch (IOException e) {
            String reason = portOwner.find(port)
                    .map(owner -> "zajmuje go " + owner)
                    .orElse(e.getMessage());
            throw new IOException("Nie można otworzyć portu " + port + ": " + reason, e);
        }
    }

    /** Serwery, których Windows używa przed zmianą. IPv4 najpierw, bo IPv6 bywa skonfigurowane tylko częściowo. */
    private List<InetAddress> systemServers() throws IOException {
        List<InetAddress> servers = dns.activeAdapters().stream()
                .map(AdapterDns::realServers)
                .flatMap(List::stream)
                .map(InetAddress::ofLiteral)
                .filter(address -> !address.isLoopbackAddress())
                .distinct()
                .sorted(Comparator.comparing(address -> address instanceof Inet6Address))
                .toList();
        if (servers.isEmpty()) {
            throw new IOException("Nie znaleziono serwera DNS, któremu można przekazywać zapytania."
                    + " Sprawdź połączenie z internetem i wynik polecenia check.");
        }
        return servers;
    }

    /** Zadaje prawdziwe pytanie przez nasze porty. Bez poprawnej odpowiedzi nie wolno zmienić DNS. */
    private void testServer(List<InetAddress> servers) throws IOException {
        for (InetSocketAddress address : server.boundAddresses()) {
            try {
                byte[] response = new NetworkUpstream(List.of(address), TEST_TIMEOUT)
                        .query(TEST_QUERY, DnsParser.parseQuery(TEST_QUERY), false);
                DnsResponse parsed = DnsParser.parseResponse(response);
                if ((parsed.flags() & RCODE_MASK) != 0) {
                    throw new IOException("kod błędu DNS " + (parsed.flags() & RCODE_MASK));
                }
            } catch (IOException | MalformedPacketException e) {
                throw new IOException("Próbne zapytanie się nie udało, więc nie zmieniam DNS. Serwery: "
                        + describe(servers) + ". Powód: " + e.getMessage(), e);
            }
        }
    }

    private static String describe(List<InetAddress> servers) {
        return String.join(", ", servers.stream().map(InetAddress::getHostAddress).toList());
    }

    synchronized List<InetSocketAddress> boundAddresses() {
        return server == null ? List.of() : server.boundAddresses();
    }

    /** Drugie wywołanie czeka na koniec pierwszego, żeby program nie skończył się w połowie sprzątania. */
    @Override
    public void close() throws IOException {
        synchronized (closing) {
            synchronized (this) {
                if (closed) {
                    return;
                }
                closed = true;
            }
            try {
                if (switcher != null) {
                    switcher.close();
                }
            } finally {
                if (panel != null) {
                    panel.close();
                }
                if (server != null) {
                    server.close();
                }
            }
        }
    }
}
