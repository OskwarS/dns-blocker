package dnsblocker.panel;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dnsblocker.stats.Outcome;
import dnsblocker.stats.QueryEntry;
import dnsblocker.stats.Stats;
import dnsblocker.stats.StatsSnapshot;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;

/** Strona ze statystykami, tylko do odczytu i tylko dla tego komputera. */
public final class PanelServer implements AutoCloseable {
    private static final String ADDRESS = "127.0.0.1";
    private static final String CHECK_PATH = "/api/check/";
    /** Strona może ładować tylko własne pliki i łączyć się z panelem oraz nazwą testową. */
    private static final String CONTENT_SECURITY_POLICY =
            "default-src 'self'; img-src data:; connect-src 'self' http://*.check.dnsblocker.test; frame-ancestors 'none'";

    private final Stats stats;
    private final LongSupplier dropped;
    private final BypassCheck check;
    private final boolean systemDnsActive;
    private final int requestedPort;
    private final Map<String, Content> files = Map.of(
            "/", load("index.html", "text/html"),
            "/panel.css", load("panel.css", "text/css"),
            "/panel.js", load("panel.js", "text/javascript"));
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    private HttpServer server;

    private record Content(String type, byte[] body) {
        static Content json(Object value) {
            return new Content("application/json", JsonWriter.write(value).getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * @param dropped         liczba zapytań odrzuconych przez limit
     * @param systemDnsActive czy Windows korzysta z blokera; bez tego wykrywanie obejścia nie ma sensu
     */
    public PanelServer(Stats stats, LongSupplier dropped, BypassCheck check, boolean systemDnsActive, int port) {
        this.stats = stats;
        this.dropped = dropped;
        this.check = check;
        this.systemDnsActive = systemDnsActive;
        this.requestedPort = port;
    }

    public void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(ADDRESS, requestedPort), 0);
        server.setExecutor(workers);
        server.createContext("/", this::handle);
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!isLocalHost(exchange.getRequestHeaders().getFirst("Host"))) {
                exchange.sendResponseHeaders(403, -1);
                return;
            }
            if (!exchange.getRequestMethod().equals("GET")) {
                exchange.getResponseHeaders().set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            Content content = contentFor(exchange.getRequestURI().getPath());
            if (content == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", content.type() + "; charset=utf-8");
            exchange.getResponseHeaders().set("Content-Security-Policy", CONTENT_SECURITY_POLICY);
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, content.body().length);
            exchange.getResponseBody().write(content.body());
        }
    }

    /**
     * Ochrona przed DNS rebinding: obca strona może skierować własną domenę na 127.0.0.1,
     * ale przeglądarka wyśle wtedy w nagłówku Host tę domenę, a nie nasz adres.
     */
    private boolean isLocalHost(String host) {
        return (ADDRESS + ":" + port()).equals(host) || ("localhost:" + port()).equalsIgnoreCase(host);
    }

    /** Null oznacza nieznany adres. */
    private Content contentFor(String path) {
        if (path.equals("/api/stats")) {
            return Content.json(statsJson(stats.snapshot()));
        }
        if (path.equals(CHECK_PATH + "new")) {
            return Content.json(Map.of("token", check.newToken()));
        }
        if (path.startsWith(CHECK_PATH) && path.length() > CHECK_PATH.length()) {
            return Content.json(Map.of("seen", check.wasSeen(path.substring(CHECK_PATH.length()))));
        }
        return files.get(path);
    }

    private Map<String, Object> statsJson(StatsSnapshot snapshot) {
        Map<String, Object> json = new LinkedHashMap<>(); // zachowuje kolejność pól
        json.put("uptimeSeconds", snapshot.uptime().toSeconds());
        json.put("systemDns", systemDnsActive);
        json.put("total", snapshot.total());
        json.put("blocked", snapshot.counts().get(Outcome.BLOCKED));
        json.put("cache", snapshot.counts().get(Outcome.CACHE));
        json.put("forwarded", snapshot.counts().get(Outcome.FORWARDED));
        json.put("errors", snapshot.counts().get(Outcome.ERROR));
        json.put("dropped", dropped.getAsLong());
        json.put("medianMicros", snapshot.medianNanos() / 1000);
        json.put("p99Micros", snapshot.p99Nanos() / 1000);
        json.put("topBlocked", snapshot.topBlocked().stream().map(PanelServer::domainJson).toList());
        json.put("recent", snapshot.recent().stream().map(PanelServer::entryJson).toList());
        return json;
    }

    private static Map<String, Object> domainJson(StatsSnapshot.DomainCount entry) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("domain", entry.domain());
        json.put("count", entry.count());
        return json;
    }

    private static Map<String, Object> entryJson(QueryEntry entry) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("time", entry.time().toString());
        json.put("domain", entry.domain());
        json.put("type", entry.type());
        json.put("outcome", entry.outcome().name());
        json.put("micros", entry.nanos() / 1000);
        return json;
    }

    private static Content load(String name, String type) {
        try (InputStream input = PanelServer.class.getResourceAsStream("/panel/" + name)) {
            if (input == null) {
                throw new IllegalStateException("Brak pliku panelu: " + name);
            }
            return new Content(type, input.readAllBytes());
        } catch (IOException e) {
            throw new IllegalStateException("Nie można odczytać pliku panelu: " + name, e);
        }
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
        }
        workers.shutdownNow();
    }
}
