package dnsblocker.panel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dnsblocker.stats.Outcome;
import dnsblocker.stats.Stats;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PanelServerTest {
    private final Stats stats = new Stats(() -> Instant.parse("2026-01-01T12:00:00Z"));
    private final BypassCheck check = new BypassCheck();
    private final PanelServer panel = new PanelServer(stats, () -> 7, check, true, 0);

    @BeforeEach
    void start() throws IOException {
        panel.start();
    }

    @AfterEach
    void stop() {
        panel.close();
    }

    @Test
    void returnsStatsAsJson() throws Exception {
        stats.record("ads.example.com", 1, Outcome.BLOCKED, 1_500);
        stats.record("example.com", 28, Outcome.FORWARDED, 40_000_000);

        Response response = get("/api/stats");
        assertEquals(200, response.status());
        assertTrue(response.head().contains("application/json; charset=utf-8"), response.head());
        assertEquals("{\"uptimeSeconds\":0,\"systemDns\":true,\"total\":2,\"blocked\":1,\"cache\":0,"
                + "\"forwarded\":1,\"errors\":0,\"dropped\":7,\"medianMicros\":1,\"p99Micros\":40000,"
                + "\"topBlocked\":[{\"domain\":\"ads.example.com\",\"count\":1}],"
                + "\"recent\":[{\"time\":\"2026-01-01T12:00:00Z\",\"domain\":\"example.com\",\"type\":28,"
                + "\"outcome\":\"FORWARDED\",\"micros\":40000},"
                + "{\"time\":\"2026-01-01T12:00:00Z\",\"domain\":\"ads.example.com\",\"type\":1,"
                + "\"outcome\":\"BLOCKED\",\"micros\":1}]}", response.body());
    }

    @Test
    void keepsHostileDomainInsideJsonText() throws Exception {
        stats.record("<script>\"\\\\", 1, Outcome.CACHE, 0);

        assertTrue(get("/api/stats").body().contains("\"domain\":\"<script>\\\"\\\\\\\\\""));
    }

    @ParameterizedTest
    @CsvSource({
            "/,          text/html",
            "/panel.css, text/css",
            "/panel.js,  text/javascript"
    })
    void servesPageFiles(String path, String type) throws Exception {
        Response response = get(path);
        assertEquals(200, response.status());
        assertTrue(response.head().contains(type + "; charset=utf-8"), response.head());
        assertTrue(response.head().toLowerCase().contains("content-security-policy: default-src 'self'"),
                response.head());
        assertTrue(response.body().length() > 100);
    }

    @ParameterizedTest
    @CsvSource({
            "localhost,    200",
            "127.0.0.1,    200",
            "LOCALHOST,    200",
            "evil.example, 403",
            "192.168.1.5,  403"
    })
    void acceptsOnlyLocalHostHeader(String host, int status) throws Exception {
        assertEquals(status, request("GET", "/api/stats", host + ":" + panel.port()).status());
        assertEquals(403, request("GET", "/api/stats", host + ":1").status());
    }

    @ParameterizedTest
    @CsvSource({
            "POST, /api/stats,          405",
            "GET,  /unknown,            404",
            "GET,  /api/stats/more,     404",
            "GET,  /../pom.xml,         404",
            "GET,  /api/check/,         404"
    })
    void rejectsOtherRequests(String method, String path, int status) throws Exception {
        assertEquals(status, request(method, path, "127.0.0.1:" + panel.port()).status());
    }

    @Test
    void reportsWhetherBrowserUsedOurDns() throws Exception {
        String token = get("/api/check/new").body().replaceAll("\\{\"token\":\"(.*)\"}", "$1");
        assertEquals("{\"seen\":false}", get("/api/check/" + token).body());

        check.observe(token + ".check.dnsblocker.test");
        assertEquals("{\"seen\":true}", get("/api/check/" + token).body());
    }

    private record Response(int status, String head, String body) {
    }

    private Response get(String path) throws IOException {
        return request("GET", path, "127.0.0.1:" + panel.port());
    }

    /** Zwykłe gniazdo, bo HttpClient nie pozwala ustawić nagłówka Host. */
    private Response request(String method, String path, String host) throws IOException {
        try (Socket socket = new Socket(InetAddress.ofLiteral("127.0.0.1"), panel.port())) {
            socket.setSoTimeout(5000);
            socket.getOutputStream().write((method + " " + path + " HTTP/1.1\r\nHost: " + host
                    + "\r\nConnection: close\r\nContent-Length: 0\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int split = text.indexOf("\r\n\r\n");
            return new Response(Integer.parseInt(text.substring(9, 12)), text.substring(0, split),
                    text.substring(split + 4));
        }
    }
}
