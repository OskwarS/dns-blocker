package dnsblocker.blocklist;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.PrintStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlocklistLoaderTest {
    @TempDir
    Path dir;

    private final HttpClient client = HttpClient.newHttpClient();
    private final AtomicInteger downloads = new AtomicInteger();
    private volatile int status = 200;
    private volatile String body = list("old");
    private volatile boolean stallBody;
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            downloads.incrementAndGet();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, stallBody ? bytes.length + 1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.getResponseBody().flush();
            if (!stallBody) {
                exchange.close();
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        client.close();
    }

    @Test
    void downloadsListAndReusesFreshCopy() throws Exception {
        assertTrue(load("/list").isBlocked("old1.example.com"));
        assertTrue(load("/list").isBlocked("old1.example.com"));

        assertEquals(1, downloads.get()); // druga kopia z dysku, bez zużycia transferu z telefonu
    }

    @Test
    void refreshesCopyOlderThanDay() throws Exception {
        load("/list");
        ageCopies();
        body = list("new");

        assertTrue(load("/list").isBlocked("new1.example.com"));
        assertFalse(load("/list").isBlocked("old1.example.com"));
    }

    @Test
    void usesOldCopyWhenServerFails() throws Exception {
        load("/list");
        ageCopies();
        status = 500;
        body = list("error");

        assertTrue(load("/list").isBlocked("old1.example.com"));
    }

    @Test
    void doesNotReplaceGoodCopyWithLoginPage() throws Exception {
        load("/list");
        ageCopies();
        body = "<html><body>Zaloguj się do sieci</body></html>";

        assertTrue(load("/list").isBlocked("old1.example.com"));
        ageCopies();
        assertTrue(load("/list").isBlocked("old1.example.com"));
    }

    @Test
    void usesOldCopyWhenDownloadStalls() throws Exception {
        load("/list");
        ageCopies();
        stallBody = true;

        BlocklistLoader impatient = new BlocklistLoader(client, dir, Duration.ofMillis(300));
        assertTrue(impatient.load(uri("/list"), dir.resolve("allow.txt")).isBlocked("old1.example.com"));
    }

    @Test
    void doesNotMixCopiesOfDifferentLists() throws Exception {
        load("/first");
        body = list("second");

        assertTrue(load("/second").isBlocked("second1.example.com"));
        assertTrue(load("/first").isBlocked("old1.example.com"));
    }

    @Test
    void failsClearlyWithoutListAndCopy() {
        status = 500;

        IOException e = assertThrows(IOException.class, () -> load("/list"));
        assertTrue(e.getMessage().contains("Nie udało się pobrać listy"), e.getMessage());
        assertTrue(e.getMessage().contains("500"), e.getMessage());
    }

    @Test
    void readsExceptionsWrittenInAnyCase() throws Exception {
        Files.writeString(dir.resolve("allow.txt"), "OLD1.example.com.\n");

        Blocklist blocklist = load("/list");
        assertFalse(blocklist.isBlocked("old1.example.com"));
        assertTrue(blocklist.isBlocked("old2.example.com"));
    }

    private Blocklist load(String path) throws IOException {
        return new BlocklistLoader(client, dir).load(uri(path), dir.resolve("allow.txt"));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
    }

    private void ageCopies() throws IOException {
        List<Path> files;
        try (var stream = Files.list(dir)) {
            files = stream.toList();
        }
        for (Path file : files) {
            Files.setLastModifiedTime(file, FileTime.from(Instant.now().minus(Duration.ofHours(25))));
        }
    }

    private static String list(String prefix) {
        return IntStream.rangeClosed(1, 1000)
                .mapToObj(i -> "0.0.0.0 " + prefix + i + ".example.com")
                .collect(Collectors.joining("\n"));
    }

    /** Tak zapisuje plik przekierowanie {@code >} w Windows PowerShell 5.1. */
    @Test
    void readsAllowFileSavedAsUtf16() throws Exception {
        Files.write(dir.resolve("allow.txt"), "\uFEFFold1.example.com\r\n".getBytes(StandardCharsets.UTF_16LE));

        assertFalse(load("/list").isBlocked("old1.example.com"));
    }

    @Test
    void warnsAboutAllowFileLineItCannotUse() throws Exception {
        Files.writeString(dir.resolve("allow.txt"), "# komentarz\n\nhttps://old1.example.com/strona\nold2.example.com\n");
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            load("/list");
        } finally {
            System.setErr(original);
        }
        String warnings = captured.toString(StandardCharsets.UTF_8);
        assertTrue(warnings.contains("https://old1.example.com/strona"), warnings);
        assertEquals(1, warnings.lines().count(), warnings);
    }
}
