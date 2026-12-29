package dnsblocker;

import dnsblocker.blocklist.Blocklist;
import dnsblocker.blocklist.BlocklistLoader;
import dnsblocker.cache.DnsCache;
import dnsblocker.panel.BypassCheck;
import dnsblocker.panel.PanelServer;
import dnsblocker.server.DnsServer;
import dnsblocker.server.QueryHandler;
import dnsblocker.stats.Stats;
import dnsblocker.upstream.NetworkUpstream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;

public final class Main {
    private static final int DNS_PORT = 53;
    private static final int MAX_CONCURRENT = 1000;
    private static final int CACHE_ENTRIES = 10_000;
    private static final Duration UPSTREAM_TIMEOUT = Duration.ofSeconds(2);

    private Main() {
    }

    public static void main(String[] args) {
        Options options;
        try {
            options = Options.parse(args);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println(Options.USAGE);
            System.exit(2);
            return;
        }

        List<InetSocketAddress> upstreams = options.upstreams().stream()
                .map(address -> new InetSocketAddress(address, DNS_PORT))
                .toList();
        // Tylko adresy pętli zwrotnej: serwer jest niedostępny dla innych urządzeń w sieci.
        List<InetSocketAddress> listen = List.of(
                new InetSocketAddress("127.0.0.1", options.port()),
                new InetSocketAddress("::1", options.port()));

        Path dataDir = Path.of(System.getProperty("dnsblocker.data", "data"));
        Blocklist blocklist;
        try (HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()) {
            blocklist = new BlocklistLoader(client, dataDir).load(options.list(), dataDir.resolve("allow.txt"));
        } catch (IOException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }
        System.out.println("Blokowane domeny: " + blocklist.blocked().size()
                + ", wyjątki: " + blocklist.allowed().size());

        DnsCache cache = new DnsCache(CACHE_ENTRIES, InstantSource.system());
        BypassCheck bypassCheck = new BypassCheck();
        Stats stats = new Stats(InstantSource.system());
        DnsServer server = new DnsServer(
                new QueryHandler(blocklist, cache, new NetworkUpstream(upstreams, UPSTREAM_TIMEOUT), stats,
                        bypassCheck),
                listen, MAX_CONCURRENT);
        try {
            server.start();
        } catch (IOException e) {
            System.err.println("Nie można otworzyć portu " + options.port() + ": " + e.getMessage());
            System.exit(1);
        }
        PanelServer panel = new PanelServer(stats, server::droppedCount, bypassCheck, false, options.panelPort());
        try {
            panel.start();
        } catch (IOException e) {
            System.err.println("Nie można otworzyć portu panelu " + options.panelPort() + ": " + e.getMessage());
            System.exit(1);
        }
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            panel.close();
            server.close();
        }));
        System.out.println("Serwer działa na 127.0.0.1 i ::1, port " + options.port() + ".");
        System.out.println("Panel: http://127.0.0.1:" + options.panelPort() + "  Ctrl+C kończy pracę.");
    }
}
